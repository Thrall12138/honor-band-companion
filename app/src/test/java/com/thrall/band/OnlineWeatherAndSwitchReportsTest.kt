package com.thrall.band

import com.thrall.band.ble.MbbPacket
import com.thrall.band.ble.TlvBuilder
import com.thrall.band.ble.TlvCursor
import com.thrall.band.ble.protocol.DailyToolsProtocol
import com.thrall.band.ble.protocol.WeatherDay
import com.thrall.band.ble.protocol.WeatherHour
import com.thrall.band.weather.WeatherObservation
import com.thrall.band.data.BandSwitchGroup
import com.thrall.band.data.DeviceMetadataUiState
import com.thrall.band.data.decodeBandSwitchReport
import com.thrall.band.weather.WeatherPlace
import com.thrall.band.weather.bandForecastHours
import com.thrall.band.weather.parseQWeather
import com.thrall.band.weather.parseQWeatherHistory
import com.thrall.band.weather.qWeatherHost
import com.thrall.band.weather.retainYesterdayForecast
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class OnlineWeatherAndSwitchReportsTest {
    @Test
    fun bandForecastIncludesTheTwentyFourthFutureHourWhileCurrentWeatherLags() {
        val zone = ZoneId.of("Asia/Shanghai")
        val hour = Instant.parse("2026-11-29T03:00:00Z").epochSecond
        val weather = WeatherObservation(
            hour - 600, 0, -9, 0, 0, null, null, null,
            (1..24).map { WeatherHour(hour + it * 3600, 1, it) },
            emptyList(), null, emptyList()
        )
        val hours = bandForecastHours(weather, zone, hour + 300)
        assertEquals((1..24).map { hour + it * 3600 }, hours.map { it.time })
        assertEquals(1, hours.first().temperatureC)
        val day = WeatherDay(hour, 1, -3, -10, hour, hour, hour, hour, 6)
        val packet = DailyToolsProtocol.futureWeather(hours, List(8) { day.copy(time = hour + it * 86400) }, 3)
        assertEquals(696, packet.size)
    }

    @Test
    fun historicalWeatherUsesTheRequestedLocalDateAndDaylightObservations() {
        val zone = ZoneId.of("Asia/Shanghai")
        val date = LocalDate.parse("2026-11-29")
        val history = Json.parseToJsonElement("""
            {"weatherDaily":{"date":"2026-11-29","tempMax":"-2","tempMin":"-9",
              "sunrise":"07:00","moonPhase":"Waxing Gibbous"},
             "weatherHourly":[{"time":"2026-11-29 01:00","icon":"150"},
                 {"time":"2026-11-29 10:00","icon":"100"},{"time":"2026-11-29 11:00","icon":"100"}]}
        """.trimIndent()).jsonObject
        val previousDay = requireNotNull(parseQWeatherHistory(history, date, zone))
        assertNull(parseQWeatherHistory(history, date.minusDays(1), zone))
        val current = Json.parseToJsonElement("""
            {"current":{"validTime":"2026-11-30T01:05Z","temperature":{"value":-5}}}
        """.trimIndent()).jsonObject
        val data = JsonObject(current + ("previousDay" to previousDay))
        val observation = requireNotNull(parseQWeather(data, WeatherPlace("测试城市", 0.0, 0.0, zone.id),
            Instant.parse("2026-11-30T02:00:00Z").epochSecond))
        val day = observation.days.single()
        assertEquals(-9, day.lowC)
        assertEquals(0, day.phenomenon)
        assertEquals(4, day.phase)
        assertEquals(Instant.parse("2026-11-28T23:00:00Z").epochSecond, day.sunrise)
    }

    @Test
    fun retainsOnlyThePreviousLocalCalendarDayAcrossSuccessiveRefreshes() {
        val place = WeatherPlace("测试城市", 0.0, 0.0, "Asia/Shanghai")
        val zone = ZoneId.of(place.zoneId)
        val now = Instant.parse("2026-11-30T13:00:00Z").epochSecond
        val response = Json.parseToJsonElement("""
            {"current":{"validTime":"2026-11-30T12:55Z","temperature":{"value":-2}},
             "daily":{"days":[{"forecastStartTime":"2026-11-29T16:00Z",
                                "temperatureMax":{"value":3},"temperatureMin":{"value":-5}}]}}
        """.trimIndent()).jsonObject
        val old = Json.parseToJsonElement("""
            {"daily":{"days":[{"forecastStartTime":"2026-11-27T16:00Z","temperatureMax":{"value":2},"temperatureMin":{"value":-7}},
                             {"forecastStartTime":"2026-11-28T16:00Z","temperatureMax":{"value":1},"temperatureMin":{"value":-9}}]}}
        """.trimIndent()).jsonObject
        val refreshed = retainYesterdayForecast(response, old, zone, now)
        val repeated = retainYesterdayForecast(response, refreshed, zone, now)
        val weather = requireNotNull(parseQWeather(repeated, place, now))
        assertEquals(listOf(1, 3), weather.days.map { it.highC })
        assertEquals(-9, weather.days.first().lowC)
    }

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
        val place = WeatherPlace("测试城市", 0.0, 0.0, "Asia/Shanghai")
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
        assertEquals(listOf<Byte>(0, 0, 0, 0), dayFields.getValue(0x1A).toList())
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

    @Test
    fun batteryPacketsUpdatePercentAndChargeStateAndRejectErrors() {
        val existing = DeviceMetadataUiState(batteryPercent = 90, chargeState = 0)
        val notify = packet(1, 0x08, TlvBuilder().putByte(1, 72).putByte(3, 1))
        val report = requireNotNull(decodeBandSwitchReport(notify))
        assertEquals(BandSwitchGroup.BATTERY, report.group)
        val updated = report.apply(existing)
        assertEquals(72, updated.batteryPercent)
        assertEquals(1, updated.chargeState)
        assertNull(decodeBandSwitchReport(notify.copy(isEncrypted = true)))
        assertNull(decodeBandSwitchReport(notify.copy(errorCode = 100003)))
    }

    private fun packet(service: Int, command: Int, fields: TlvBuilder) =
        MbbPacket(service, command, fields.toByteArray(), false, -1)

    private fun fields(body: ByteArray): Map<Int, ByteArray> = buildMap {
        val cursor = TlvCursor(body)
        while (cursor.next()) put(cursor.tag, cursor.copyValue())
        assertTrue(cursor.valid)
    }
}
