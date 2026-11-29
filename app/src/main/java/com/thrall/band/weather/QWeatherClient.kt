package com.thrall.band.weather

import com.thrall.band.ble.protocol.WeatherDay
import com.thrall.band.ble.protocol.WeatherHour
import com.thrall.band.ble.protocol.WeatherTide
import com.thrall.band.ble.protocol.WeatherTideStation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.supervisorScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.GZIPInputStream
import javax.net.ssl.HttpsURLConnection
import kotlin.math.roundToInt

internal enum class QWeatherAuth { API_KEY, JWT }

internal data class WeatherPlace(val name: String, val latitude: Double, val longitude: Double, val zoneId: String) {
    val coordinates: String get() = String.format(Locale.ROOT, "%.2f/%.2f", latitude, longitude)
}

internal data class WeatherObservation(
    val publishedAt: Long, val phenomenon: Int, val celsius: Int, val windDirection: Int, val windLevel: Int,
    val pressureHundredths: Int?, val pm25: Int?, val aqi: Int?,
    val hours: List<WeatherHour>, val days: List<WeatherDay>, val tides: WeatherTideStation?,
    val airAttributions: List<String>
)

internal class QWeatherHttpFailure(val status: Int) : IOException()

internal fun qWeatherHost(input: String): String? {
    val raw = input.trim().trimEnd('/')
    val uri = runCatching { URI(if ("://" in raw) raw else "https://$raw") }.getOrNull() ?: return null
    val host = uri.host?.lowercase(Locale.ROOT) ?: return null
    return host.takeIf { uri.scheme.equals("https", true) && uri.port == -1 && uri.userInfo == null &&
        uri.rawPath.orEmpty().isEmpty() && uri.query == null && uri.fragment == null &&
        host.endsWith(".qweatherapi.com") && host.length > ".qweatherapi.com".length }
}

internal class QWeatherClient(private val host: String, private val auth: QWeatherAuth, private val secret: String) {
    suspend fun findPlace(query: String): WeatherPlace? =
        request("/geo/v2/city/lookup?number=1&lang=zh&location=${URLEncoder.encode(query, Charsets.UTF_8.name())}")
            .records("location").firstNotNullOfOrNull { location ->
                val name = location.string("name")?.takeIf(String::isNotBlank) ?: return@firstNotNullOfOrNull null
                val lat = location.number("lat")?.takeIf { it in -90.0..90.0 } ?: return@firstNotNullOfOrNull null
                val lon = location.number("lon")?.takeIf { it in -180.0..180.0 } ?: return@firstNotNullOfOrNull null
                val tz = location.string("tz") ?: return@firstNotNullOfOrNull null
                if (runCatching { ZoneId.of(tz) }.isFailure) null else WeatherPlace(name, lat, lon, tz)
            }

    suspend fun fetch(place: WeatherPlace, tideStation: String): JsonObject = supervisorScope {
        val coords = place.coordinates
        val current = async { request("/weather/v1/current/$coords?lang=zh") }
        val hourly = async { optional("/weather/v1/hourly/$coords?hours=24&lang=zh") }
        val daily = async { optional("/weather/v1/daily/$coords?days=7&lang=zh") }
        val air = async { optional("/airquality/v1/current/$coords?lang=zh") }
        val tides = async { if (tideStation.isEmpty()) null else fetchTides(place, tideStation) }
        val sections = mutableMapOf<String, kotlinx.serialization.json.JsonElement>("current" to current.await())
        hourly.await()?.let { sections["hourly"] = it }
        daily.await()?.let { sections["daily"] = it }
        air.await()?.let { sections["air"] = it }
        tides.await()?.let { sections["tides"] = it }
        JsonObject(sections)
    }

    private suspend fun fetchTides(place: WeatherPlace, station: String): JsonObject = supervisorScope {
        val info = async {
            optional("/geo/v2/poi/lookup?type=TSTA&location=$station&number=1&lang=zh")
                ?.records("poi")?.firstOrNull()?.string("name")
        }
        val today = LocalDate.now(ZoneId.of(place.zoneId))
        val dates = (0L..2L).map { offset -> async {
            val date = today.plusDays(offset).format(DateTimeFormatter.BASIC_ISO_DATE)
            optional("/v7/ocean/tide?location=$station&date=$date")?.records("tideTable").orEmpty()
        } }
        JsonObject(mapOf("name" to JsonPrimitive(info.await() ?: station), "table" to JsonArray(dates.flatMap { it.await() })))
    }

    private suspend fun optional(path: String): JsonObject? = try {
        request(path)
    } catch (_: IOException) {
        null
    }

    private suspend fun request(path: String): JsonObject = runInterruptible(Dispatchers.IO) {
        val connection = URI("https://$host$path").toURL().openConnection() as HttpsURLConnection
        try {
            connection.connectTimeout = 8_000
            connection.readTimeout = 10_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept-Encoding", "gzip")
            connection.setRequestProperty("Accept", "application/json")
            when (auth) {
                QWeatherAuth.API_KEY -> connection.setRequestProperty("X-QW-Api-Key", secret)
                QWeatherAuth.JWT -> connection.setRequestProperty("Authorization", "Bearer $secret")
            }
            val status = connection.responseCode
            if (status !in 200..299) throw QWeatherHttpFailure(status)
            val input = connection.inputStream
            val stream = if (connection.contentEncoding.equals("gzip", true)) GZIPInputStream(input) else input
            val json = stream.use { it.readNBytes(512 * 1024 + 1) }
            if (json.size > 512 * 1024) throw IOException()
            val body = runCatching { Json.parseToJsonElement(json.toString(Charsets.UTF_8)) as? JsonObject }
                .getOrNull() ?: throw IOException()
            val code = body.string("code")?.toIntOrNull()
            if (code != null && code != 200) throw QWeatherHttpFailure(code)
            body
        } finally {
            connection.disconnect()
        }
    }
}

internal fun parseQWeather(data: JsonObject, place: WeatherPlace, now: Long): WeatherObservation? {
    val current = data.obj("current") ?: return null
    val temperature = current.temp("temperature") ?: return null
    val validTime = current.epoch("validTime") ?: return null
    val wind = current.obj("wind")
    val compass = wind?.obj("direction")
    val dir = when (compass?.string("compass")) {
        "none" -> 0
        "vrb" -> 9
        else -> compass?.number("degree")?.let { ((it / 45.0).roundToInt() + 7) % 8 + 1 } ?: 0
    }
    val air = data.obj("air")
    val aqi = air?.records("indexes")?.filter { it.string("code") != "qaqi" }
        ?.let { indexes -> indexes.firstOrNull { it.string("code") == "cn-mee" } ?: indexes.firstOrNull() }
        ?.number("aqi")?.roundToInt()?.takeIf { it in 0..65535 }
    val pm25 = air?.records("pollutants")?.firstOrNull { it.string("code") == "pm2p5" }
        ?.obj("concentration")?.number("value")?.roundToInt()?.takeIf { it in 0..65535 }
    val airAttributions = (air?.obj("refer")?.strings("sources").orEmpty() +
        air?.obj("metadata")?.strings("attributions").orEmpty()).distinct()
    val zone = ZoneId.of(place.zoneId)
    val today = Instant.ofEpochSecond(now).atZone(zone).toLocalDate()
    val days = data.obj("daily")?.records("days").orEmpty().mapNotNull { row ->
        val date = row.obj("daytime")?.epoch("forecastStartTime") ?: row.epoch("forecastStartTime") ?: return@mapNotNull null
        val time = Instant.ofEpochSecond(date).atZone(zone).toLocalDate()
        if (time < today) return@mapNotNull null
        val high = row.temp("temperatureMax") ?: return@mapNotNull null
        val low = row.temp("temperatureMin") ?: return@mapNotNull null
        val astro = row.obj("astro")
        WeatherDay(
            time.atStartOfDay(zone).toEpochSecond(), row.obj("daytime")?.phenomenon() ?: 99, high, low,
            astro?.epoch("sunrise"), astro?.epoch("sunset"), astro?.epoch("moonrise"), astro?.epoch("moonset"),
            astro?.string("moonPhase")?.let(moonPhases::get)
        )
    }.distinctBy { it.time }.sortedBy { it.time }.take(7)
    val hours = data.obj("hourly")?.records("hours").orEmpty().mapNotNull { row ->
        val time = row.epoch("forecastTime")?.takeIf { it >= now - 3600 } ?: return@mapNotNull null
        val temp = row.temp("temperature") ?: return@mapNotNull null
        WeatherHour(time, row.phenomenon(), temp)
    }.distinctBy { it.time }.sortedBy { it.time }.take(24)
    val tideData = data.obj("tides")
    val tideRows = tideData?.records("table").orEmpty().mapNotNull { row ->
        val time = row.epoch("fxTime") ?: return@mapNotNull null
        val centimeters = row.number("height")?.times(100)?.toInt()?.takeIf { it in Short.MIN_VALUE..Short.MAX_VALUE }
            ?: return@mapNotNull null
        val high = when (row.string("type")) { "H" -> true; "L" -> false; else -> return@mapNotNull null }
        WeatherTide(time, high, centimeters)
    }.distinctBy { it.time }.sortedBy { it.time }
    val station = tideData?.string("name")?.takeIf { tideRows.isNotEmpty() }?.let { WeatherTideStation(it, tideRows) }
    return WeatherObservation(
        validTime, current.phenomenon(), temperature, dir, ((wind?.number("scale")?.roundToInt() ?: 0) - 2).coerceIn(0, 9),
        current.obj("pressure")?.number("value")?.times(100)?.roundToInt()?.takeIf { it in 80_000..115_000 },
        pm25, aqi, hours, days, station, airAttributions
    )
}

private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.number(key: String): Double? = string(key)?.toDoubleOrNull()?.takeIf(Double::isFinite)
private fun JsonObject.records(key: String): List<JsonObject> =
    (this[key] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
private fun JsonObject.strings(key: String): List<String> =
    (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
private fun JsonObject.temp(key: String): Int? = obj(key)?.number("value")?.roundToInt()?.takeIf { it in -128..127 }
private fun JsonObject.epoch(key: String): Long? =
    string(key)?.let { runCatching { OffsetDateTime.parse(it).toEpochSecond() }.getOrNull() }?.takeIf { it in 1..0xFFFFFFFFL }

private fun JsonObject.phenomenon(): Int {
    val code = obj("condition")?.string("code")?.toIntOrNull() ?: return 99
    return when (code) {
    100, 150 -> 0
    in 101..103, in 151..153 -> 1
    104 -> 2
    300, 301, 350, 351, 399 -> 3
    302, 303 -> 4
    304 -> 5
    404, 405, 406, 456 -> 6
    305, 309 -> 7
    306 -> 8
    307, 308 -> 9
    310 -> 10
    311 -> 11
    312 -> 12
    407, 457, 499 -> 13
    400 -> 14
    401 -> 15
    402 -> 16
    403 -> 17
    500, 501, 509, 510, 514, 515 -> 18
    313 -> 19
    507 -> 20
    in 314..318 -> code - 293
    in 408..410 -> code - 382
    504 -> 29
    503 -> 30
    508 -> 31
    502, 511, 512, 513 -> 53
    else -> 99
    }
}

private val moonPhases = mapOf(
    "new-moon" to 1, "waxing-crescent" to 2, "first-quarter" to 3, "waxing-gibbous" to 4,
    "full-moon" to 5, "waning-gibbous" to 6, "last-quarter" to 7, "waning-crescent" to 8
)
