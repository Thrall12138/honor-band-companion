package com.thrall.band.weather

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.security.KeyStore
import java.time.ZoneId
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal data class WeatherSettings(
    val host: String = "",
    val city: String = "", val usePhoneLocation: Boolean = false, val hasCredential: Boolean = false,
    val tideStation: String = "", val revision: Long = 0
)

internal data class CachedWeather(
    val place: WeatherPlace, val fetchedAt: Long, val data: JsonObject,
    val hourlyAt: Long = fetchedAt, val dailyAt: Long = fetchedAt
)

internal fun encodeWeatherPlace(place: WeatherPlace): JsonObject = JsonObject(buildMap {
    put("name", JsonPrimitive(place.name))
    put("latitude", JsonPrimitive(place.latitude))
    put("longitude", JsonPrimitive(place.longitude))
    put("zone", JsonPrimitive(place.zoneId))
    place.id.validWeatherPlaceId()?.let { put("id", JsonPrimitive(it)) }
})

internal fun decodeWeatherPlace(data: JsonObject): WeatherPlace? {
    val name = data.value("name") ?: return null
    val latitude = data.value("latitude")?.toDoubleOrNull()?.takeIf { it in -90.0..90.0 } ?: return null
    val longitude = data.value("longitude")?.toDoubleOrNull()?.takeIf { it in -180.0..180.0 } ?: return null
    val zone = data.value("zone")?.takeIf { runCatching { ZoneId.of(it) }.isSuccess } ?: return null
    return WeatherPlace(name, latitude, longitude, zone, data.value("id").validWeatherPlaceId())
}

private fun JsonObject.value(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull

internal class WeatherSettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("qweather_settings", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(WeatherSettings(
        host = prefs.getString("host", "").orEmpty(),
        city = prefs.getString("city", "").orEmpty(),
        usePhoneLocation = prefs.getBoolean("location", false),
        hasCredential = prefs.contains("credential") && prefs.getString("auth", "API_KEY") == "API_KEY",
        tideStation = prefs.getString("tide_station", "").orEmpty()
    ))
    val settings = _settings.asStateFlow()

    @Synchronized
    fun save(host: String, city: String, useLocation: Boolean, secret: String, tideStation: String): String? {
        val domain = qWeatherHost(host) ?: return "请输入和风控制台的 API Host"
        val text = secret.trim()
        val previous = _settings.value
        val station = tideStation.trim().uppercase(java.util.Locale.ROOT)
        if (station.isNotEmpty() && !station.matches(Regex("P[0-9]{3,12}"))) return "请输入有效的潮汐站 Location ID"
        if (city.trim().isEmpty() && !useLocation) return "请输入城市名称或 Location ID"
        if (text.isEmpty() && (!previous.hasCredential || previous.host != domain)) {
            return "请输入对应的和风天气 API Key"
        }
        if (text.any { it <= ' ' || it >= '\u007f' } || text.length > 8192) return "API Key 格式无效"
        val encrypted = if (text.isNotEmpty()) {
            runCatching { encrypt(text) }.getOrNull() ?: return "无法保存天气凭据"
        } else null
        val next = WeatherSettings(domain, city.trim(), useLocation, true, station, previous.revision + 1)
        val edit = prefs.edit().putString("host", domain).putString("auth", "API_KEY")
            .putString("city", next.city).putBoolean("location", useLocation).putString("tide_station", station)
        if (encrypted != null) edit.putString("credential", encrypted)
        if (next.city != previous.city || next.usePhoneLocation != previous.usePhoneLocation || next.host != previous.host) {
            edit.remove("place").removeWeatherCache().remove("nearby_yesterday")
        } else if (station != previous.tideStation) {
            edit.removeWeatherCache().remove("nearby_yesterday")
        }
        edit.apply()
        _settings.value = next
        return null
    }

    @Synchronized
    fun credential(settings: WeatherSettings): String? {
        if (_settings.value != settings || !settings.hasCredential) return null
        val encrypted = prefs.getString("credential", null) ?: return null
        return runCatching {
            val (iv, blob) = encrypted.split(':', limit = 2)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(create = false), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
            cipher.doFinal(Base64.decode(blob, Base64.NO_WRAP)).toString(Charsets.UTF_8)
        }.getOrNull()
    }

    @Synchronized
    fun place(settings: WeatherSettings): WeatherPlace? {
        if (_settings.value != settings) return null
        return prefs.getString("place", null)?.let(::parseObject)?.let(::decodeWeatherPlace)
    }

    @Synchronized
    fun putPlace(settings: WeatherSettings, place: WeatherPlace, now: Long) {
        if (_settings.value != settings) return
        val previous = place(settings)
        if (previous == place) return
        val yesterday = previous?.let {
            retainNearbyYesterday(settings, it, place, cache(settings, it)?.data, nearbyYesterday(settings), now)
        }
        val edit = prefs.edit().putString("place", encodeWeatherPlace(place).toString()).removeWeatherCache()
        if (yesterday == null) edit.remove("nearby_yesterday")
        else edit.putString("nearby_yesterday", yesterday.toString())
        edit.apply()
    }

    @Synchronized
    fun nearbyYesterday(settings: WeatherSettings): JsonObject? {
        if (_settings.value != settings) return null
        return prefs.getString("nearby_yesterday", null)?.let(::parseObject)
    }

    @Synchronized
    fun cache(settings: WeatherSettings, place: WeatherPlace): CachedWeather? {
        if (place(settings) != place) return null
        val data = prefs.getString("cache", null)?.let(::parseObject) ?: return null
        val fetchedAt = prefs.getLong("cache_at", 0)
        return CachedWeather(place, fetchedAt, data,
            prefs.getLong("cache_hourly_at", fetchedAt), prefs.getLong("cache_daily_at", fetchedAt))
    }

    @Synchronized
    fun putCache(settings: WeatherSettings, cached: CachedWeather) {
        if (place(settings) != cached.place) return
        prefs.edit().putString("cache", cached.data.toString()).putLong("cache_at", cached.fetchedAt)
            .putLong("cache_hourly_at", cached.hourlyAt).putLong("cache_daily_at", cached.dailyAt).apply()
    }

    private fun parseObject(raw: String) = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
    private fun android.content.SharedPreferences.Editor.removeWeatherCache() =
        remove("cache").remove("cache_at").remove("cache_hourly_at").remove("cache_daily_at")

    private fun encrypt(secret: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
        return Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(cipher.doFinal(secret.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    private fun key(create: Boolean): SecretKey {
        val alias = "qweather_weather_credential_v1"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
            generateKey()
        }
    }
}
