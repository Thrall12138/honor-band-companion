package com.thrall.band

import com.thrall.band.ble.BandSession
import com.thrall.band.ble.BandTransport
import com.thrall.band.ble.MbbPacket
import com.thrall.band.ble.TlvBuilder
import com.thrall.band.ble.protocol.SettingProtocol
import com.thrall.band.ble.protocol.WeatherTide
import com.thrall.band.ble.protocol.WeatherTideStation
import com.thrall.band.weather.CACHE_MAX_SEC
import com.thrall.band.weather.CachedWeather
import com.thrall.band.weather.PreviousDayFailure
import com.thrall.band.weather.QWeatherClient
import com.thrall.band.weather.QWeatherHttpFailure
import com.thrall.band.weather.WeatherBandDelivery
import com.thrall.band.weather.WeatherDeliveryResult
import com.thrall.band.weather.WeatherDeliveryStatus
import com.thrall.band.weather.WeatherIssue
import com.thrall.band.weather.WeatherPlace
import com.thrall.band.weather.WeatherRefreshRequests
import com.thrall.band.weather.WeatherSettings
import com.thrall.band.weather.WeatherTrigger
import com.thrall.band.weather.bandForecastHours
import com.thrall.band.weather.decodeWeatherPlace
import com.thrall.band.weather.encodeWeatherPlace
import com.thrall.band.weather.hasWeatherDay
import com.thrall.band.weather.hasRequiredWeatherLocationPermission
import com.thrall.band.weather.mergeWeatherForecasts
import com.thrall.band.weather.needsWeatherFetch
import com.thrall.band.weather.parseQWeather
import com.thrall.band.weather.resolvePhoneWeatherPlace
import com.thrall.band.weather.retainNearbyYesterday
import com.thrall.band.weather.retainYesterdayForecast
import com.thrall.band.weather.shouldRequestActiveWeatherLocation
import com.thrall.band.weather.weatherForecastFlags
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class WeatherRefreshTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val place = WeatherPlace("测试城市", 0.0, 0.0, zone.id, "testCity7")
    private val hour = Instant.parse("2026-11-29T03:00:00Z").epochSecond
    private val now = hour + 300
    private val today = LocalDate.parse("2026-11-29")
    private val session = BandSession(1, "test-band")

    @Test
    fun parsingKeepsTheCompleteFutureWindowEvenWithExtraOrUnorderedRows() {
        val data = snapshot(hours = (0..24).reversed() + 24)
        val weather = requireNotNull(parseQWeather(data.data, place, now))
        assertEquals(25, weather.hours.size)
        assertEquals((1..24).map { hour + 3600 * it }, bandForecastHours(weather, zone, now).map { it.time })
    }

    @Test
    fun crossingAnHourRequiresARefreshButCanUseTheCachedHourOrCurrentWeatherOffline() {
        val after = hour + 3601
        val cached = snapshot().copy(fetchedAt = hour + 3595)
        val weather = requireNotNull(parseQWeather(cached.data, place, after))
        assertTrue(needsWeatherFetch(WeatherTrigger.PAGE, cached, weather, zone, after))
        val retained = bandForecastHours(weather, zone, after)
        assertEquals((1..24).map { hour + 3600 * it }, retained.map { it.time })
        assertEquals(1, retained.first().temperatureC)
        val noCurrentHour = weather.copy(hours = weather.hours.drop(1))
        assertEquals(retained.map { it.time }, bandForecastHours(noCurrentHour, zone, after).map { it.time })
        assertEquals(weather.celsius, bandForecastHours(noCurrentHour, zone, after).first().temperatureC)
        assertEquals(23, bandForecastHours(weather.copy(hours = weather.hours.filter { it.time != hour + 7200 }), zone, now).size)

        val noToday = snapshot(days = listOf(-1L, 1L, 2L, 3L, 4L, 5L, 6L))
        assertTrue(needsWeatherFetch(WeatherTrigger.PAGE, noToday, parseQWeather(noToday.data, place, now), zone, now))
    }

    @Test
    fun placeIdRoundTripsAndHistoryUsesItWithoutAnotherCityLookup() = runTest {
        val requests = mutableListOf<String>()
        val client = QWeatherClient { path ->
            requests += path
            if (path.startsWith("/geo")) json("""
                {"location":[{"id":"testCity7","name":"测试城市","lat":"0","lon":"0","tz":"Asia/Shanghai"}]}
            """) else json("""{"weatherDaily":{"date":"2026-11-28","tempMax":"11","tempMin":"1"}}""")
        }
        val located = requireNotNull(client.findPlace("测试城市"))
        assertEquals(place, located)
        assertEquals(place, decodeWeatherPlace(encodeWeatherPlace(located)))
        val legacy = requireNotNull(decodeWeatherPlace(JsonObject(encodeWeatherPlace(place) - "id")))
        assertNull(legacy.id)
        assertNull(decodeWeatherPlace(JsonObject(encodeWeatherPlace(place) + ("id" to JsonPrimitive("bad/path"))))?.id)
        requests.clear()
        assertNotNull(client.fetchPreviousDay(located, today.minusDays(1)))
        assertEquals(listOf("/v7/historical/weather?location=testCity7&date=20261128&lang=en"), requests)
        requests.clear()
        assertNotNull(client.fetchPreviousDay(legacy, today.minusDays(1)))
        assertEquals(2, requests.size)
        assertTrue(requests.first().startsWith("/geo"))
    }

    @Test
    fun movingNearbyPreservesOnlyYesterdayAcrossSuccessivePlaceChanges() {
        val original = snapshot().data
        val moved = place.copy(latitude = 0.06, id = null)
        val config = WeatherSettings(usePhoneLocation = true)
        val retained = requireNotNull(retainNearbyYesterday(config, place, moved, original, null, now))
        assertEquals(setOf("previousDay"), retained.keys)
        val movedAgain = moved.copy(longitude = 0.1)
        assertEquals(retained, retainNearbyYesterday(config, moved, movedAgain, null, retained, now))
        val fresh = snapshot(days = (0L..6L).toList()).data
        val complete = retainYesterdayForecast(fresh, retained, zone, now)
        assertTrue(hasWeatherDay(complete, today.minusDays(1), zone))
        assertEquals(8, parseQWeather(complete, movedAgain, now)?.days?.size)
        assertNotNull(retainNearbyYesterday(config, place, place.copy(latitude = 1.0), original, null, now))
        assertNull(retainNearbyYesterday(config, moved, place.copy(latitude = 1.0), original, null, now))
        assertNull(retainNearbyYesterday(config.copy(usePhoneLocation = false), place, moved, original, null, now))
    }

    @Test
    fun failedYesterdayLookupCoolsDownPerTriggerAndCanRecoverThatDay() = runTest {
        val yesterday = today.minusDays(1)
        var calls = 0
        val client = QWeatherClient {
            if (++calls == 1) throw QWeatherHttpFailure(204)
            json("""{"weatherDaily":{"date":"2026-11-28","tempMax":"11","tempMin":"1"}}""")
        }
        assertNull(client.fetchPreviousDay(place, yesterday))
        val failure = PreviousDayFailure(3, place, yesterday, now)
        fun cooling(trigger: WeatherTrigger, seconds: Long, type: Int? = null) =
            failure.isCoolingDown(3, place.copy(latitude = 0.08), yesterday, now + seconds, trigger, type)
        for (trigger in listOf(WeatherTrigger.CONNECT, WeatherTrigger.PAGE, WeatherTrigger.POWER, WeatherTrigger.BAND)) {
            assertTrue(cooling(trigger, 899, 1))
            assertFalse(cooling(trigger, 900, 1))
        }
        assertTrue(cooling(WeatherTrigger.BAND, 59, 2))
        assertFalse(cooling(WeatherTrigger.BAND, 60, 2))
        assertFalse(cooling(WeatherTrigger.MANUAL, 0))
        assertFalse(failure.isCoolingDown(3, place, today, now, WeatherTrigger.CONNECT, null))
        assertNotNull(client.fetchPreviousDay(place, yesterday))
        assertEquals(2, calls)
    }

    @Test
    fun incompleteNetworkResponseFillsOnlyUsableSamePlaceSectionsWithoutRenewingTheirAge() = runTest {
        val old = snapshot()
        val client = QWeatherClient { path ->
            when {
                "/current/" in path && path.startsWith("/weather") -> old.data.getValue("current").jsonObject
                "/hourly/" in path -> {
                    assertTrue(path.endsWith("?hours=24&lang=zh"))
                    throw QWeatherHttpFailure(429)
                }
                else -> throw QWeatherHttpFailure(503)
            }
        }
        val raw = client.fetch(place, "")
        assertEquals(setOf("current"), raw.keys)
        val currentOnly = JsonObject(raw + ("hourly" to json("""{"hours":[]}""")))
        val merged = mergeWeatherForecasts(currentOnly, place, old, now + 5)
        assertEquals(old.data["hourly"], merged.data["hourly"])
        assertEquals(old.data["daily"], merged.data["daily"])
        assertEquals(old.fetchedAt, merged.hourlyAt)
        assertEquals(old.fetchedAt, merged.dailyAt)
        val newDaily = requireNotNull(snapshot(days = (0L..6L).toList()).data["daily"])
        val partial = mergeWeatherForecasts(JsonObject(currentOnly + ("daily" to newDaily)), place, merged, now + 10)
        assertEquals(newDaily, partial.data["daily"])
        assertEquals(now + 10, partial.dailyAt)
        val expired = mergeWeatherForecasts(JsonObject(currentOnly - "hourly"), place, partial, now + CACHE_MAX_SEC + 1)
        assertNull(expired.data["hourly"])
        assertEquals(newDaily, expired.data["daily"])
        val elsewhere = mergeWeatherForecasts(JsonObject(currentOnly - "hourly"), place.copy(latitude = 0.06), old, now + 5)
        assertNull(elsewhere.data["hourly"])
        assertNull(elsewhere.data["daily"])
    }

    @Test
    fun timedOutMalformedAndEncryptedCapabilitiesAreRetriedButSuccessfulMasksAreReused() = runTest {
        val cached = snapshot()
        val weather = requireNotNull(parseQWeather(cached.data, place, now))
        val band = RecordingBand { command, count ->
            when {
                command in listOf(6, 10) && count == 1 -> null
                command == 6 && count == 2 -> reply(command, body = byteArrayOf(1, 2, 0))
                command == 10 && count == 2 -> reply(command, encrypted = true)
                else -> defaultReply(command)
            }
        }
        val delivery = WeatherBandDelivery { now }
        repeat(2) {
            assertEquals(WeatherDeliveryStatus.CURRENT_ONLY, delivery.deliver(session, band, cached, weather, false).status)
        }
        assertEquals(WeatherDeliveryStatus.FULL, delivery.deliver(session, band, cached, weather, false).status)
        assertEquals(listOf(2, 6, 10, 1, 6, 10, 1, 6, 10, 9, 1, 8), band.commands)
        assertTrue(band.timeouts.all { it == 3500L })
        assertEquals(696, band.payloads.last().size)
        delivery.deliver(session, band, cached, weather, false, force = true)
        assertEquals(listOf(9, 1, 8), band.commands.takeLast(3))
        delivery.deliver(session.copy(generation = 2), band, cached, weather, false, force = true)
        assertEquals(listOf(2, 6, 10, 9, 1, 8), band.commands.takeLast(6))
    }

    @Test
    fun flagsRequireSupportedNonemptyTidesAndIncompleteForecastsSendOnlyCurrent() = runTest {
        val cached = snapshot()
        val weather = requireNotNull(parseQWeather(cached.data, place, now))
        val tides = WeatherTideStation("测试站", listOf(WeatherTide(now, true, 15)))
        assertEquals(1, weatherForecastFlags(3, null))
        assertEquals(1, weatherForecastFlags(3, tides.copy(tides = emptyList())))
        assertEquals(1, weatherForecastFlags(null, tides))
        assertEquals(3, weatherForecastFlags(0, tides))
        val band = RecordingBand()
        val delivery = WeatherBandDelivery { now }
        val partial = delivery.deliver(session, band, cached, weather.copy(days = weather.days.drop(1)), false)
        assertEquals(WeatherDeliveryStatus.FORECAST_INCOMPLETE, partial.status)
        assertTrue(partial.message.contains("24小时/7天"))
        assertEquals(listOf(2, 6, 10, 1), band.commands)
        delivery.deliver(session, band, cached, weather, false, force = true)
        assertEquals(1.toByte(), band.payloads.first { it[1] == 9.toByte() }.last())
        delivery.deliver(session, band, cached, weather.copy(tides = tides), false, force = true)
        assertEquals(3.toByte(), band.payloads.last { it[1] == 9.toByte() }.last())
        assertEquals(11, band.commands.last())
    }

    @Test
    fun deliveryIdentifiesUnauthenticatedStatusFromEachWeatherPushAndForecastRefusal() = runTest {
        val cached = snapshot()
        val weather = requireNotNull(parseQWeather(cached.data, place, now))
        for (rejected in listOf(9, 1, 8)) {
            val band = RecordingBand { command, _ ->
                if (command == rejected) reply(command, SettingProtocol.STATUS_NO_PERMISSION) else defaultReply(command)
            }
            val result = WeatherBandDelivery { now }.deliver(session, band, cached, weather, false)
            assertEquals(WeatherDeliveryStatus.NO_PERMISSION, result.status)
            assertEquals("手环重启后未鉴权，请打开一次荣耀运动健康恢复连接", result.message)
        }
        val band = RecordingBand { command, _ -> if (command == 8) reply(command, 115001) else defaultReply(command) }
        val result = WeatherBandDelivery { now }.deliver(session, band, cached, weather, false)
        assertEquals(WeatherDeliveryStatus.FORECAST_REFUSED, result.status)
        assertEquals("手环已收到实况，当前连接无法推送预报", result.message)
        assertTrue(WeatherDeliveryResult(WeatherDeliveryStatus.FORECAST_REFUSED, 23, 7).message.contains("23小时/7天"))
    }

    @Test
    fun detailedBandRequestsUseSixtySecondFreshnessAndForceEveryDeliveryAfterCollection() = runTest {
        var time = now
        val cached = snapshot()
        val weather = requireNotNull(parseQWeather(cached.data, place, now))
        assertFalse(needsWeatherFetch(WeatherTrigger.BAND, cached, weather, zone, now + 59))
        assertTrue(needsWeatherFetch(WeatherTrigger.BAND, cached, weather, zone, now + 60))
        assertFalse(needsWeatherFetch(WeatherTrigger.PAGE, cached, weather, zone, now + 60))

        val requests = WeatherRefreshRequests()
        val collecting = requests.begin(session, null)
        assertTrue(requests.merge(session, 1))
        assertTrue(requests.merge(session, 2))
        assertTrue(requests.merge(session, 1))
        assertEquals(2, collecting.bandType)
        assertFalse(requests.merge(session.copy(generation = 2), 2))
        assertFalse(requests.finishIfUnchanged(collecting, 1))
        assertTrue(requests.finishIfUnchanged(collecting, 2))
        assertFalse(requests.merge(session, 2))

        val delivery = WeatherBandDelivery { time }
        val band = RecordingBand()
        delivery.deliver(session, band, cached, weather, false, force = true)
        repeat(2) {
            time++
            assertFalse(needsWeatherFetch(WeatherTrigger.BAND, cached, weather, zone, time))
            val bandRefresh = requests.begin(session, 2)
            val force = requests.finish(bandRefresh) != null
            delivery.deliver(session, band, cached, weather, false, force = force)
        }
        assertEquals(listOf(2, 6, 10, 9, 1, 8, 9, 1, 8, 9, 1, 8), band.commands)
    }

    @Test
    fun bandAndPressureUsePreviousLocationWithoutWaitingAndMissingLocationReportsTheRightError() = runTest {
        for (trigger in listOf(WeatherTrigger.BAND, WeatherTrigger.PRESSURE)) {
            val active = shouldRequestActiveWeatherLocation(trigger, true, true, false, false)
            assertFalse(active)
            val result = resolvePhoneWeatherPlace(place, permission = true, enabled = true, allowActiveFix = active,
                lastKnown = { null }, activeFix = { error("Unexpected active location") }) { _, _ -> error("Unexpected lookup") }
            assertEquals(place, result.place)
            assertTrue(result.usedPreviousLocation)
        }
        for ((permission, enabled) in listOf(true to false, false to true)) {
            suspend fun locate(previous: WeatherPlace?) = resolvePhoneWeatherPlace(previous, permission, enabled,
                allowActiveFix = true, lastKnown = { error("Unexpected location access") },
                activeFix = { error("Unexpected active location") }) { _, _ -> error("Unexpected lookup") }
            assertEquals(place, locate(place).place)
            val failure = runCatching { locate(null) }.exceptionOrNull() as WeatherIssue
            assertEquals(if (permission) 1 else 3, failure.bandCode)
        }
        val moved = resolvePhoneWeatherPlace(place, true, true, false, { 0.06 to 0.0 },
            { error("Unexpected active location") }) { lat, lon -> place.copy(latitude = lat, longitude = lon) }
        assertEquals(0.06, moved.place.latitude, 0.0)
        assertFalse(shouldRequestActiveWeatherLocation(WeatherTrigger.PAGE, true, true, false, true))
        assertTrue(shouldRequestActiveWeatherLocation(WeatherTrigger.MANUAL, true, true, false, true))
    }

    @Test
    fun preciseBackgroundLocationIsRequiredAndAllowsBackgroundActiveUpdates() = runTest {
        assertFalse(hasRequiredWeatherLocationPermission(fineLocation = false, backgroundLocation = false))
        assertFalse(hasRequiredWeatherLocationPermission(fineLocation = true, backgroundLocation = false))
        assertFalse(hasRequiredWeatherLocationPermission(fineLocation = false, backgroundLocation = true))
        assertTrue(hasRequiredWeatherLocationPermission(fineLocation = true, backgroundLocation = true))

        assertTrue(shouldRequestActiveWeatherLocation(WeatherTrigger.CONNECT, foreground = false, hasPrevious = true, bandWaiting = false, coolingDown = false))
        assertTrue(shouldRequestActiveWeatherLocation(WeatherTrigger.POWER, foreground = false, hasPrevious = true, bandWaiting = false, coolingDown = false))
        assertTrue(shouldRequestActiveWeatherLocation(WeatherTrigger.BAND, foreground = false, hasPrevious = false, bandWaiting = true, coolingDown = false))

        var lookupCount = 0
        val near = resolvePhoneWeatherPlace(place, permission = true, enabled = true, allowActiveFix = true,
            lastKnown = { 0.004 to 0.0 }, activeFix = { null }) { _, _ ->
            lookupCount++
            place
        }
        assertEquals(place, near.place)
        assertEquals(0, lookupCount)

        val nearbyShift = resolvePhoneWeatherPlace(place, permission = true, enabled = true, allowActiveFix = true,
            lastKnown = { 0.02 to 0.0 }, activeFix = { null }) { lat, lon ->
            lookupCount++
            place.copy(latitude = lat, longitude = lon)
        }
        assertEquals(0.02, nearbyShift.place.latitude, 0.0)
        assertEquals(1, lookupCount)

        val staleFallback = resolvePhoneWeatherPlace(place, permission = true, enabled = true, allowActiveFix = true,
            lastKnown = { null }, activeFix = { null }, staleLastKnown = { 0.04 to 0.0 }) { lat, lon ->
            place.copy(latitude = lat, longitude = lon)
        }
        assertEquals(0.04, staleFallback.place.latitude, 0.0)
        assertFalse(staleFallback.usedPreviousLocation)

        val noLocation = resolvePhoneWeatherPlace(place, permission = true, enabled = true, allowActiveFix = true,
            lastKnown = { null }, activeFix = { null }, staleLastKnown = { null }) { _, _ ->
            error("Unexpected lookup")
        }
        assertEquals(place, noLocation.place)
        assertTrue(noLocation.usedPreviousLocation)
    }

    private fun snapshot(
        hours: List<Int> = (1..24).toList(), days: List<Long> = (-1L..6L).toList()
    ): CachedWeather {
        val published = Instant.ofEpochSecond(hour - 600)
        val hourly = JsonArray(hours.map {
            json("""{"forecastTime":"${Instant.ofEpochSecond(hour + 3600 * it)}","temperature":{"value":$it}}""")
        })
        val daily = JsonArray(days.map {
            val start = today.plusDays(it).atStartOfDay(zone).toOffsetDateTime()
            json("""{"forecastStartTime":"$start","temperatureMax":{"value":12},"temperatureMin":{"value":0}}""")
        })
        return CachedWeather(place, now, JsonObject(mapOf(
            "current" to json("""{"validTime":"$published","temperature":{"value":-5}}"""),
            "hourly" to JsonObject(mapOf("hours" to hourly)),
            "daily" to JsonObject(mapOf("days" to daily))
        )))
    }

    private class RecordingBand(private val response: (Int, Int) -> MbbPacket? = { command, _ -> defaultReply(command) }) : BandTransport {
        override val incomingPackets = MutableSharedFlow<MbbPacket>()
        val payloads = mutableListOf<ByteArray>()
        val timeouts = mutableListOf<Long>()
        val commands get() = payloads.map { it[1].toInt() }
        override suspend fun ensureConnected() = true
        override suspend fun sendNoReply(mbbPayload: ByteArray) = error("Unexpected GATT write without a reply")
        override suspend fun request(mbbPayload: ByteArray, timeoutMs: Long): MbbPacket? {
            payloads += mbbPayload
            timeouts += timeoutMs
            val command = mbbPayload[1].toInt()
            return response(command, commands.count { it == command })
        }
    }

    private companion object {
        fun json(text: String) = Json.parseToJsonElement(text).jsonObject
        fun reply(command: Int, status: Long = SettingProtocol.STATUS_SUCCESS, body: ByteArray = byteArrayOf(),
                  encrypted: Boolean = false) = MbbPacket(0x0F, command, body, encrypted, status)
        fun defaultReply(command: Int) = when (command) {
            2 -> reply(command, body = TlvBuilder().putByte(1, 0).toByteArray())
            6 -> reply(command, body = TlvBuilder().putU16BE(1, 4).toByteArray())
            10 -> reply(command, body = TlvBuilder().putU32BE(1, 3).toByteArray())
            else -> reply(command)
        }
    }
}
