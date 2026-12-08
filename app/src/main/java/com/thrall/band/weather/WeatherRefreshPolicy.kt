package com.thrall.band.weather

import com.thrall.band.ble.BandSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs

internal const val BAND_FRESH_SEC = 60L
internal const val CACHE_MAX_SEC = 21_600L
private const val CACHE_FRESH_SEC = 1_800L

internal enum class WeatherTrigger { CONNECT, BAND, PAGE, ENABLE, POWER, MANUAL, PRESSURE }

internal class WeatherIssue(val detail: String, val bandCode: Int) : IOException()

internal fun WeatherPlace.isNear(other: WeatherPlace): Boolean =
    (id != null && id == other.id) ||
        (zoneId == other.zoneId && abs(latitude - other.latitude) < 0.25 && abs(longitude - other.longitude) < 0.25)

internal fun retainNearbyYesterday(
    settings: WeatherSettings, previous: WeatherPlace, place: WeatherPlace,
    cached: JsonObject?, retained: JsonObject?, now: Long
): JsonObject? {
    if (!settings.usePhoneLocation || !previous.isNear(place)) return null
    val zone = ZoneId.of(place.zoneId)
    val fromCache = retainYesterdayForecast(JsonObject(emptyMap()), cached, zone, now)
    return retainYesterdayForecast(fromCache, retained, zone, now).takeIf { it.isNotEmpty() }
}

internal fun WeatherObservation.hasForecastDays(zone: ZoneId, today: LocalDate, firstOffset: Long): Boolean =
    (firstOffset..6L).all { offset -> days.any { it.time == today.plusDays(offset).atStartOfDay(zone).toEpochSecond() } }

internal fun needsWeatherFetch(
    trigger: WeatherTrigger, cached: CachedWeather?, weather: WeatherObservation?, zone: ZoneId, now: Long
): Boolean {
    if (trigger == WeatherTrigger.MANUAL || cached == null || weather == null) return true
    val freshFor = if (trigger == WeatherTrigger.BAND) BAND_FRESH_SEC else CACHE_FRESH_SEC
    return now - cached.fetchedAt !in 0 until freshFor ||
        futureForecastHours(weather, forecastHourStart(zone, now)).size != 24 ||
        !weather.hasForecastDays(zone, forecastDayStart(zone, now), firstOffset = 0)
}

internal fun CachedWeather.withValidForecasts(now: Long): CachedWeather {
    var valid = data
    if (now - hourlyAt !in 0..CACHE_MAX_SEC) valid = JsonObject(valid - "hourly")
    if (now - dailyAt !in 0..CACHE_MAX_SEC) valid = JsonObject(valid - "daily")
    return copy(data = valid)
}

internal fun mergeWeatherForecasts(raw: JsonObject, place: WeatherPlace, previous: CachedWeather?, now: Long): CachedWeather {
    val valid = previous?.takeIf { it.place == place && now - it.fetchedAt in 0..CACHE_MAX_SEC }?.withValidForecasts(now)
    val hourly = valid?.data?.let { usableForecastSection(it, "hourly") }
        ?.takeIf { usableForecastSection(raw, "hourly") == null }
    val daily = valid?.data?.let { usableForecastSection(it, "daily") }
        ?.takeIf { usableForecastSection(raw, "daily") == null }
    val data = JsonObject(raw + buildMap {
        hourly?.let { put("hourly", it) }
        daily?.let { put("daily", it) }
    })
    return CachedWeather(place, now, data,
        hourlyAt = if (hourly != null) requireNotNull(valid).hourlyAt else now,
        dailyAt = if (daily != null) requireNotNull(valid).dailyAt else now)
}

internal data class PreviousDayFailure(val revision: Long, val place: WeatherPlace, val date: LocalDate, val at: Long) {
    fun isCoolingDown(
        revision: Long, place: WeatherPlace, date: LocalDate, now: Long, trigger: WeatherTrigger, bandType: Int?
    ): Boolean {
        val cooldown = if (trigger == WeatherTrigger.BAND && bandType == 2) 60L else 900L
        return trigger != WeatherTrigger.MANUAL && this.revision == revision && this.date == date &&
            this.place.isNear(place) && now - at in 0 until cooldown
    }
}

internal class WeatherRefreshRequests {
    class Collection(val session: BandSession?, initialBandType: Int?) {
        @Volatile var bandType = initialBandType
        val bandRequested = CompletableDeferred<Unit>().apply { if (initialBandType != null) complete(Unit) }
    }

    private var collecting: Collection? = null

    @Synchronized
    fun begin(session: BandSession?, bandType: Int?): Collection =
        Collection(session, bandType).also { collecting = it }

    @Synchronized
    fun merge(session: BandSession, bandType: Int): Boolean {
        val active = collecting?.takeIf { it.session == session } ?: return false
        active.bandType = maxOf(active.bandType ?: bandType, bandType)
        active.bandRequested.complete(Unit)
        return true
    }

    @Synchronized
    fun finish(collection: Collection): Int? {
        if (collecting === collection) collecting = null
        return collection.bandType
    }

    @Synchronized
    fun finishIfUnchanged(collection: Collection, bandType: Int?): Boolean {
        if (collection.bandType != bandType) return false
        finish(collection)
        return true
    }
}

internal data class LocatedWeatherPlace(val place: WeatherPlace, val usedPreviousLocation: Boolean = false)

internal fun hasRequiredWeatherLocationPermission(fineLocation: Boolean, backgroundLocation: Boolean): Boolean =
    fineLocation && backgroundLocation

@Suppress("UNUSED_PARAMETER")
internal fun shouldRequestActiveWeatherLocation(
    trigger: WeatherTrigger, foreground: Boolean, hasPrevious: Boolean, bandWaiting: Boolean, coolingDown: Boolean
): Boolean = !(hasPrevious && (bandWaiting || trigger == WeatherTrigger.PRESSURE || trigger == WeatherTrigger.BAND)) &&
    (!coolingDown || trigger == WeatherTrigger.MANUAL)

internal suspend fun resolvePhoneWeatherPlace(
    previous: WeatherPlace?, permission: Boolean, enabled: Boolean, allowActiveFix: Boolean,
    lastKnown: () -> Pair<Double, Double>?, activeFix: suspend () -> Pair<Double, Double>?,
    staleLastKnown: () -> Pair<Double, Double>? = { null },
    resolve: suspend (Double, Double) -> WeatherPlace
): LocatedWeatherPlace {
    fun fallback(message: String, code: Int): LocatedWeatherPlace =
        previous?.let { LocatedWeatherPlace(it, usedPreviousLocation = true) } ?: throw WeatherIssue(message, code)

    if (!permission) return fallback("请允许「环」使用精确位置并设为「始终允许」后台定位，或选择固定城市", 3)
    if (!enabled) return fallback("手机定位已关闭", 1)
    val fix = lastKnown() ?: (if (allowActiveFix) activeFix() else null) ?: staleLastKnown()
        ?: return fallback("还没有可用位置，请检查定位授权或选择固定城市", 1)
    val (lat, lon) = fix
    if (previous != null && abs(previous.latitude - lat) < 0.01 && abs(previous.longitude - lon) < 0.01) {
        return LocatedWeatherPlace(previous)
    }
    return try {
        LocatedWeatherPlace(resolve(lat, lon))
    } catch (failure: IOException) {
        if (previous == null) throw failure
        LocatedWeatherPlace(previous, usedPreviousLocation = true)
    }
}
