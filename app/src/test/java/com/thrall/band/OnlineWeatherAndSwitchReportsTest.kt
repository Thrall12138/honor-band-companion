package com.thrall.band

import com.thrall.band.ble.MbbPacket
import com.thrall.band.ble.TlvBuilder
import com.thrall.band.ble.TlvCursor
import com.thrall.band.ble.protocol.DailyToolsProtocol
import com.thrall.band.data.DeviceMetadataUiState
import com.thrall.band.data.decodeBandSwitchReport
import com.thrall.band.weather.WeatherPlace
import com.thrall.band.weather.parseQWeather
import com.thrall.band.weather.qWeatherHost
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class OnlineWeatherAndSwitchReportsTest {
    @Test
    fun deviceReportChangesOnlyTheBitsThatWereReported() {
        val existing = DeviceMetadataUiState(disconnectReminder = true, dndEnabled = true, scheduleEnabled = false)
        val partial = packet(1, 0x9A, TlvBuilder().putByte(1, 0x0D).putByte(2, 1).putByte(3, 0))
        val changed = requireNotNull(decodeBandSwitchReport(partial)).apply(existing)
        assertEquals(false, changed.disconnectReminder)
        assertTrue(changed.dndEnabled)
        assertEquals(false, changed.scheduleEnabled)
        assertNull(decodeBandSwitchReport(partial.copy(isEncrypted = true)))
        assertNull(decodeBandSwitchReport(partial.copy(errorCode = 100003)))
    }

    @Test
    fun monitorsApplyBothOffAndOnStatesWithoutWaitingForOtherSettings() {
        val existing = DeviceMetadataUiState(sciSleepEnabled = true, periodicSpo2Enabled = true)
        val heart = TlvBuilder().putContainer(0x81) {
            putByte(2, 1).putByte(3, 110).putByte(4, 0).putByte(5, 50).putByte(6, 0).putByte(7, 1)
        }
        fun update(previous: DeviceMetadataUiState, command: Int, fields: TlvBuilder) =
            requireNotNull(decodeBandSwitchReport(packet(7, command, fields))).apply(previous)
        val heartOn = update(existing, 0x2F, heart)
        assertEquals(true, heartOn.smartHeartRate)
        assertFalse(heartOn.continuousHrEnabled)
        assertEquals(110, heartOn.heartHighAlert)
        assertEquals(0, heartOn.heartLowAlert)
        val oxygenOff = update(heartOn, 0x30, TlvBuilder().putByte(2, 0).putByte(3, 0).putByte(4, 0))
        val sleepOff = update(oxygenOff, 0x31, TlvBuilder().putByte(2, 0))
        val stressOn = update(sleepOff, 0x32, TlvBuilder().putByte(2, 1))
        val hrvOn = update(stressOn, 0x3F, TlvBuilder().putByte(1, 1))
        assertFalse(hrvOn.periodicSpo2Enabled)
        assertFalse(hrvOn.sciSleepEnabled)
        assertEquals(true, hrvOn.stressMonitoring)
        assertTrue(hrvOn.hrvAutoDetectEnabled)
        assertNull(decodeBandSwitchReport(packet(7, 0x3F, TlvBuilder().putU32BE(0x7F, 100000))))
    }

    @Test
    fun qWeatherForecastKeepsSignedValuesLocalCalendarAndAttribution() {
        val place = WeatherPlace("北京", 39.917, 116.418, "Asia/Shanghai")
        val now = Instant.parse("2026-11-29T01:10:00Z").epochSecond
        val json = Json.parseToJsonElement("""
            {"current":{"validTime":"2026-11-29T01:05Z","condition":{"code":"400"},
                        "temperature":{"value":-9.2},"wind":{"direction":{"degree":360},"scale":5},
                        "pressure":{"value":1013.25}},
             "hourly":{"hours":[{"forecastTime":"2026-11-29T02:00Z","temperature":{"value":-8.2},"condition":{"code":"400"}}]},
             "daily":{"days":[{"forecastStartTime":"2026-11-28T16:00Z",
                   "daytime":{"forecastStartTime":"2026-11-28T23:00Z","condition":{"code":"314"}},
                   "temperatureMax":{"value":-3},"temperatureMin":{"value":-12},
                   "astro":{"sunrise":"2026-11-28T23:10Z","sunset":"2026-11-29T09:20Z","moonPhase":"waning-gibbous"}}]},
             "air":{"indexes":[{"code":"qaqi","aqi":1.2},{"code":"cn-mee","aqi":77}],
                    "pollutants":[{"code":"pm2p5","concentration":{"value":43.2}}],
                    "metadata":{"attributions":["https://developer.qweather.com/attribution.html"]}},
             "tides":{"name":"测试港","table":[{"fxTime":"2026-11-29T20:18+08:00","height":"-0.30","type":"L"}]}}
        """.trimIndent()).jsonObject
        val weather = requireNotNull(parseQWeather(json, place, now))
        assertEquals(-9, weather.celsius)
        assertEquals(8, weather.windDirection)
        assertEquals(3, weather.windLevel)
        assertEquals(101325, weather.pressureHundredths)
        assertEquals(77, weather.aqi)
        assertEquals(43, weather.pm25)
        assertEquals(1, weather.airAttributions.size)
        assertEquals(-8, weather.hours.single().temperatureC)
        val day = weather.days.single()
        assertEquals(Instant.parse("2026-11-28T16:00:00Z").epochSecond, day.time)
        assertEquals(21, day.phenomenon)
        assertEquals(6, day.phase)
        assertNull(day.moonrise)
        val forecastPacket = DailyToolsProtocol.futureWeather(weather.hours, weather.days, 3)
        val forecast = fields(forecastPacket.copyOfRange(2, forecastPacket.size))
        val hourFields = fields(fields(forecast.getValue(0x81)).getValue(0x82))
        val dayFields = fields(fields(forecast.getValue(0x90)).getValue(0x91))
        assertEquals(0xF8.toByte(), hourFields.getValue(5).single())
        assertEquals(0xF4.toByte(), dayFields.getValue(0x15).single())
        assertEquals(0, dayFields.getValue(0x1A).size)
        val tide = requireNotNull(weather.tides)
        assertEquals(-30, tide.tides.single().centimeters)
        val packet = DailyToolsProtocol.weatherTides(tide)
        val station = fields(fields(packet.copyOfRange(2, packet.size)).getValue(0x81)).getValue(0x82)
        val tideFields = fields(fields(fields(station).getValue(0x84)).getValue(0x85))
        assertEquals(listOf(0xFF.toByte(), 0xE2.toByte()), tideFields.getValue(8).toList())
    }

    @Test
    fun bothBandWeatherRequestsAndOnlyDedicatedHttpsHostsAreAccepted() {
        assertEquals(1, DailyToolsProtocol.weatherRequestType(byteArrayOf(1, 1, 1)))
        assertEquals(2, DailyToolsProtocol.weatherRequestType(byteArrayOf(1, 1, 2)))
        assertNull(DailyToolsProtocol.weatherRequestType(byteArrayOf(1, 1, 2, 1)))
        assertNull(DailyToolsProtocol.weatherRequestType(byteArrayOf(1, 1, 3)))
        assertEquals("sample.re.qweatherapi.com", qWeatherHost("https://Sample.re.qweatherapi.com/"))
        assertNull(qWeatherHost("http://sample.qweatherapi.com"))
        assertNull(qWeatherHost("https://sample.qweatherapi.com@invalid.example"))
        assertNull(qWeatherHost("https://sample.qweatherapi.com/redirect"))
    }

    private fun packet(service: Int, command: Int, fields: TlvBuilder) =
        MbbPacket(service, command, fields.toByteArray(), false, -1)

    private fun fields(body: ByteArray): Map<Int, ByteArray> = buildMap {
        val cursor = TlvCursor(body)
        while (cursor.next()) put(cursor.tag, cursor.copyValue())
        assertTrue(cursor.valid)
    }
}
