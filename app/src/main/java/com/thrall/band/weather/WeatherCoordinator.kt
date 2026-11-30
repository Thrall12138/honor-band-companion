package com.thrall.band.weather

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.CancellationSignal
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.thrall.band.ble.BandConnectionManager
import com.thrall.band.ble.BandSession
import com.thrall.band.ble.BandTransport
import com.thrall.band.ble.BandWeatherPusher
import com.thrall.band.ble.MbbPacket
import com.thrall.band.ble.WeatherDraft
import com.thrall.band.ble.protocol.DailyToolsProtocol
import com.thrall.band.ble.protocol.SettingProtocol
import com.thrall.band.data.DevicePreferencesStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.abs

internal enum class WeatherTrigger { CONNECT, BAND, PAGE, ENABLE, POWER, MANUAL, PRESSURE }
internal data class OnlineWeatherState(
    val busy: Boolean = false, val city: String? = null, val observation: WeatherObservation? = null,
    val message: String? = null
)

internal class WeatherCoordinator(
    private val context: Context,
    private val connection: BandConnectionManager,
    private val preferences: DevicePreferencesStore,
    private val scope: CoroutineScope
) {
    private companion object {
        const val TAG = "BandCompanion"
        const val POWER_ACTION = "hihonor.intent.action.PG_USER_MODE"
        const val POWER_SENDER_PERMISSION = "com.hihonor.powergenie.receiverPermission"
        const val CACHE_FRESH_SEC = 1800L
        const val CACHE_MAX_SEC = 21600L
        const val FORECAST_REFUSAL = 115001L
    }

    private data class Capabilities(val session: BandSession, val base: Int, val extra: Int, val astronomy: Int?)
    private enum class DeliveryResult { FULL, CURRENT_ONLY, FORECAST_REFUSED, FAILED }
    private data class Delivery(
        val session: BandSession, val snapshotSec: Long, val fahrenheit: Boolean, val sentAt: Long,
        val result: DeliveryResult
    )

    private val store = WeatherSettingsStore(context)
    val settings = store.settings
    private val _state = MutableStateFlow(OnlineWeatherState())
    val state = _state.asStateFlow()
    private val refreshLock = Mutex()
    private val deliveryLock = Mutex()
    private var capabilities: Capabilities? = null
    private var delivery: Delivery? = null
    private var failedFetch: Triple<Long, Long, String>? = null
    private var previousDayAttempt: Triple<Long, WeatherPlace, LocalDate>? = null
    @Volatile var foreground = false

    fun start() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == POWER_ACTION && intent.hasExtra("isSleep") &&
                    !intent.getBooleanExtra("isSleep", true)) request(WeatherTrigger.POWER)
            }
        }
        runCatching {
            ContextCompat.registerReceiver(context, receiver, IntentFilter(POWER_ACTION), POWER_SENDER_PERMISSION,
                null, ContextCompat.RECEIVER_EXPORTED)
        }.onFailure { Log.d(TAG, "WEATHER_POWER_EVENT_UNAVAILABLE") }
    }

    fun onConnection(session: BandSession) {
        scope.launch { refresh(WeatherTrigger.CONNECT, session) }
    }

    fun onPacket(session: BandSession, packet: MbbPacket) {
        if (packet.isEncrypted || packet.serviceId != 0x0F || packet.errorCode >= 0) return
        when (packet.commandId) {
            4 -> DailyToolsProtocol.weatherRequestType(packet.body)?.let {
                Log.i(TAG, "WEATHER_REQUEST type=$it")
                scope.launch { refresh(WeatherTrigger.BAND, session) }
            }
            3 -> if (DailyToolsProtocol.weatherField(packet.body, 2) == 1) {
                scope.launch { refresh(WeatherTrigger.PRESSURE, session) }
            }
        }
    }

    fun request(trigger: WeatherTrigger) {
        val session = connection.session.value
        scope.launch { refresh(trigger, session) }
    }

    fun setEnabled(enabled: Boolean) {
        preferences.update { it.copy(weatherPushEnabled = enabled) }
        if (enabled) request(WeatherTrigger.ENABLE)
        else {
            _state.value = _state.value.copy(busy = false, message = null)
            val session = connection.session.value ?: return
            scope.launch {
                deliveryLock.withLock {
                    if (!preferences.state.value.weatherPushEnabled) {
                        delivery = null
                        sendError(session, 2)
                    }
                }
            }
        }
    }

    fun save(host: String, auth: QWeatherAuth, city: String, location: Boolean, secret: String, tideStation: String): String? {
        val error = store.save(host, auth, city, location, secret, tideStation)
        if (error == null) {
            _state.value = OnlineWeatherState()
            if (preferences.state.value.weatherPushEnabled) request(WeatherTrigger.MANUAL)
        }
        return error
    }

    suspend fun setUnit(fahrenheit: Boolean): Boolean = deliveryLock.withLock {
        val session = connection.session.value
        if (session == null) {
            preferences.update { it.copy(weatherFahrenheit = fahrenheit) }
            return@withLock true
        }
        val transport = connection.transportFor(session)
        if (!transport.ack(DailyToolsProtocol.buildTempUnitSet(fahrenheit))) return@withLock false
        preferences.update { it.copy(weatherFahrenheit = fahrenheit) }
        if (!preferences.state.value.weatherPushEnabled) return@withLock true
        val config = settings.value
        val place = store.place(config)
        val cached = place?.let { store.cache(config, it) }?.takeIf { age(it) in 0..CACHE_MAX_SEC }
        val data = cached?.let { parseQWeather(it.data, it.place, now()) }
        if (cached != null && data != null) deliver(session, config, cached, data, fahrenheit, sendUnit = false)
        else sendManualCache(session, sendUnit = false)
        true
    }

    suspend fun pushManual(draft: WeatherDraft): Boolean {
        if (!preferences.state.value.weatherPushEnabled || !connection.ensureConnected()) return false
        val session = connection.session.value ?: return false
        return deliveryLock.withLock {
            if (!preferences.state.value.weatherPushEnabled) return@withLock false
            val ok = BandWeatherPusher.pushWeather(connection.transportFor(session), draft)
            if (ok && connection.session.value == session) {
                delivery = null
                preferences.update {
                    it.copy(weatherCity = draft.city, weatherPhenomenon = draft.phenomenon, weatherCurC = draft.currentC,
                        weatherLowC = draft.lowC, weatherHighC = draft.highC, weatherAqi = draft.aqi,
                        weatherFahrenheit = draft.fahrenheit, weatherUpdatedSec = now())
                }
            }
            ok
        }
    }

    private suspend fun refresh(trigger: WeatherTrigger, session: BandSession?) {
        if (session == null && trigger in setOf(WeatherTrigger.BAND, WeatherTrigger.PRESSURE, WeatherTrigger.POWER)) return
        refreshLock.withLock {
            if (session != null && connection.session.value != session) return
            if (!preferences.state.value.weatherPushEnabled) {
                if (session != null && trigger in setOf(WeatherTrigger.CONNECT, WeatherTrigger.BAND)) {
                    deliveryLock.withLock { if (!preferences.state.value.weatherPushEnabled) sendError(session, 2) }
                }
                return
            }
            val config = settings.value
            if (!config.hasCredential) {
                if (session != null && trigger in setOf(WeatherTrigger.BAND, WeatherTrigger.CONNECT)) {
                    deliveryLock.withLock {
                        if (preferences.state.value.weatherPushEnabled && !sendManualCache(session) &&
                            trigger == WeatherTrigger.BAND) sendError(session, 0)
                    }
                }
                if (trigger == WeatherTrigger.MANUAL) _state.value = OnlineWeatherState(message = "请先配置和风天气")
                return
            }
            _state.value = _state.value.copy(busy = true, message = null)
            try {
                val secret = store.credential(config) ?: throw WeatherIssue("请重新保存和风天气凭据", 0)
                val client = QWeatherClient(config.host, config.auth, secret)
                val place = locate(config, client)
                if (!stillEnabled(config)) return
                val previous = store.cache(config, place)
                var cached = previous?.takeIf { age(it) in 0..CACHE_MAX_SEC }
                var observation = cached?.let { parseQWeather(it.data, place, now()) }
                var fallbackReason: String? = null
                if (trigger == WeatherTrigger.MANUAL || cached == null || observation == null || age(cached) >= CACHE_FRESH_SEC) {
                    val previousFailure = failedFetch?.takeIf { it.first == config.revision && now() - it.second in 0..59 }
                    try {
                        if (previousFailure != null && trigger != WeatherTrigger.MANUAL) {
                            throw WeatherIssue(previousFailure.third, 0)
                        }
                        if (!stillEnabled(config)) return
                        val raw = client.fetch(place, config.tideStation)
                        val json = retainYesterdayForecast(raw, previous?.data, ZoneId.of(place.zoneId), now())
                        val fetched = parseQWeather(json, place, now()) ?: throw WeatherIssue("和风天气实况不完整", 0)
                        cached = CachedWeather(place, now(), json)
                        observation = fetched
                        store.putCache(config, cached)
                        failedFetch = null
                    } catch (e: IOException) {
                        val message = weatherErrorMessage(e)
                        failedFetch = Triple(config.revision, now(), message)
                        if (cached == null || observation == null) throw WeatherIssue(message, 0)
                        fallbackReason = message
                    }
                }
                var snapshot = cached ?: return
                var weather = observation ?: return
                if (!stillEnabled(config)) return
                if (trigger != WeatherTrigger.PRESSURE) {
                    val enriched = addYesterdayIfMissing(client, config, place, snapshot.data, trigger)
                    if (!stillEnabled(config)) return
                    if (enriched != null) {
                        val updated = parseQWeather(enriched, place, now())
                        if (updated != null) {
                            snapshot = snapshot.copy(data = enriched)
                            weather = updated
                            store.putCache(config, snapshot)
                        }
                    }
                }
                val result = if (session != null) deliveryLock.withLock {
                    if (!stillEnabled(config) || connection.session.value != session) DeliveryResult.FAILED
                    else if (trigger == WeatherTrigger.PRESSURE) {
                        if (sendPressure(session, weather)) DeliveryResult.FULL else DeliveryResult.FAILED
                    } else deliver(session, config, snapshot, weather, preferences.state.value.weatherFahrenheit,
                        force = trigger == WeatherTrigger.MANUAL)
                } else DeliveryResult.FAILED
                if (!stillEnabled(config)) return
                val message = when {
                    trigger == WeatherTrigger.PRESSURE -> _state.value.message
                    result == DeliveryResult.FORECAST_REFUSED -> if (fallbackReason == null) {
                        "手环已收到实况，当前连接无法推送预报"
                    } else "手环已收到缓存实况，当前连接无法推送预报"
                    fallbackReason != null -> "$fallbackReason，已使用缓存"
                    session == null -> "天气已更新，连接手环后推送"
                    result == DeliveryResult.FAILED -> "天气已更新，手环推送未完成"
                    result == DeliveryResult.CURRENT_ONLY || weather.hours.isEmpty() || weather.days.isEmpty() ->
                        "已推送实况，部分预报暂不可用"
                    else -> "已更新并推送到手环"
                }
                _state.value = OnlineWeatherState(city = place.name, observation = weather, message = message)
                Log.i(TAG, "WEATHER_REFRESH trigger=$trigger result=$result hours=${weather.hours.size} days=${weather.days.size}")
            } catch (e: IOException) {
                if (!stillEnabled(config)) return
                _state.value = _state.value.copy(message = weatherErrorMessage(e))
                val code = (e as? WeatherIssue)?.bandCode ?: 0
                if (session != null && trigger != WeatherTrigger.PRESSURE) deliveryLock.withLock {
                    if (stillEnabled(config)) sendError(session, code)
                }
                Log.i(TAG, "WEATHER_REFRESH_FAILED trigger=$trigger code=$code")
            } finally {
                _state.value = _state.value.copy(busy = false)
            }
        }
    }

    private suspend fun addYesterdayIfMissing(
        client: QWeatherClient, config: WeatherSettings, place: WeatherPlace,
        data: JsonObject, trigger: WeatherTrigger
    ): JsonObject? {
        val zone = ZoneId.of(place.zoneId)
        val now = now()
        val date = Instant.ofEpochSecond(now).atZone(zone).toLocalDate().minusDays(1)
        val attempt = Triple(config.revision, place, date)
        if (hasWeatherDay(data, date, zone) || (trigger != WeatherTrigger.MANUAL && previousDayAttempt == attempt)) {
            return null
        }
        previousDayAttempt = attempt
        val row = try {
            withTimeoutOrNull(4000) { client.fetchPreviousDay(place, date) }
        } catch (_: IOException) {
            null
        }
        Log.i(TAG, "WEATHER_PREVIOUS_DAY available=${row != null}")
        return row?.let { JsonObject(data + ("previousDay" to it)) }
    }

    private suspend fun locate(config: WeatherSettings, client: QWeatherClient): WeatherPlace {
        val previous = store.place(config)
        if (!config.usePhoneLocation) {
            previous?.let { return it }
            return findPlace(client, config.city).also { store.putPlace(config, it) }
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            throw WeatherIssue("请允许「环」使用大致位置，或选择固定城市", 3)
        }
        val location = context.getSystemService(LocationManager::class.java)
        if (location?.isLocationEnabled != true) throw WeatherIssue("手机定位已关闭", 1)
        val query = if (foreground) getApproximateLocation(location) else null
        if (query == null && previous != null) return previous
        if (query == null) throw WeatherIssue("还没有可用位置，请打开天气设置或选择固定城市", 1)
        val (lat, lon) = query
        if (previous != null && abs(previous.latitude - lat) < 0.05 && abs(previous.longitude - lon) < 0.05) return previous
        val coordinates = String.format(Locale.ROOT, "%.2f,%.2f", lon, lat)
        val city = findPlace(client, coordinates)
        return city.copy(latitude = lat, longitude = lon).also { store.putPlace(config, it) }
    }

    private suspend fun findPlace(client: QWeatherClient, query: String): WeatherPlace = try {
        client.findPlace(query) ?: throw WeatherIssue("找不到该城市或位置", 1)
    } catch (failure: QWeatherHttpFailure) {
        if (failure.status == 404) throw WeatherIssue("找不到该城市或位置", 1)
        throw failure
    }

    @SuppressLint("MissingPermission")
    private suspend fun getApproximateLocation(manager: LocationManager): Pair<Double, Double>? {
        val providers = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.FUSED_PROVIDER)
        val recent = providers.mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
            .filter { SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos in 0..900_000_000_000L }
            .maxByOrNull { it.elapsedRealtimeNanos }
        val provider = providers.firstOrNull { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
        val result = recent ?: provider?.let {
            withTimeoutOrNull(5000) {
                suspendCancellableCoroutine { cont ->
                    val cancel = CancellationSignal()
                    cont.invokeOnCancellation { cancel.cancel() }
                    try {
                        manager.getCurrentLocation(it, cancel, context.mainExecutor) { fix -> cont.resume(fix) }
                    } catch (_: IllegalArgumentException) {
                        cont.resume(null)
                    } catch (_: SecurityException) {
                        cont.resume(null)
                    }
                }
            }
        }
        return result?.let { it.latitude to it.longitude }
    }

    private suspend fun deliver(
        session: BandSession, config: WeatherSettings, snapshot: CachedWeather, data: WeatherObservation, fahrenheit: Boolean,
        sendUnit: Boolean = true, force: Boolean = false
    ): DeliveryResult {
        val previous = delivery
        if (!force && sendUnit && previous?.session == session && previous.snapshotSec == snapshot.fetchedAt &&
            previous.fahrenheit == fahrenheit && now() - previous.sentAt in 0..5) return previous.result
        val transport = connection.transportFor(session)
        val caps = capabilities?.takeIf { it.session == session } ?: run {
            val base = transport.readMask(DailyToolsProtocol.buildWeatherCapabilityQuery(), 1) ?: 0xFF
            val extra = transport.readMask(DailyToolsProtocol.weatherExtraQuery(), 2) ?: 0
            val astronomy = transport.readMask(DailyToolsProtocol.weatherForecastQuery(), 4)
            Capabilities(session, base, extra, astronomy).also { capabilities = it }
        }
        if (!stillEnabled(config) || connection.session.value != session) return DeliveryResult.FAILED
        val zone = ZoneId.of(snapshot.place.zoneId)
        val currentTime = now()
        val hours = bandForecastHours(data, zone, currentTime)
        val supportsForecast = caps.extra and 4 != 0 || caps.astronomy != null
        val hasForecast = supportsForecast && (hours.isNotEmpty() || data.days.isNotEmpty())
        val astronomy = caps.astronomy ?: 0
        val flags = 1 or if (astronomy and 3 != 0 || data.tides != null) 2 else 0
        val flagsReply = if (hasForecast) transport.request(DailyToolsProtocol.weatherForecastFlags(flags), timeoutMs = 3500) else null
        if (!stillEnabled(config)) return DeliveryResult.FAILED
        val midnight = Instant.ofEpochSecond(currentTime).atZone(zone).toLocalDate().atStartOfDay(zone).toEpochSecond()
        val today = data.days.firstOrNull { it.time == midnight }
        val current = transport.ack(DailyToolsProtocol.buildTodayWeatherPush(
            data.phenomenon, data.windDirection, data.windLevel, data.pm25.takeIf { caps.base and 4 != 0 },
            today?.lowC, today?.highC, DailyToolsProtocol.truncateUtf8ByBytes(snapshot.place.name, 64), data.celsius, 0,
            data.aqi.takeIf { caps.base and 0x80 != 0 }, data.publishedAt.takeIf { caps.extra and 1 != 0 },
            "和风天气".takeIf { caps.extra and 2 != 0 }
        ))
        val forecastStatus = if (current && hasForecast && stillEnabled(config)) {
            val payload = DailyToolsProtocol.futureWeather(hours, data.days, astronomy)
            val forecastReply = transport.request(payload, timeoutMs = 3500)
            val status = forecastReply?.takeUnless { it.isEncrypted }?.errorCode
            Log.i(TAG, "WEATHER_FORECAST hours=${hours.size} days=${data.days.size} bytes=${payload.size} " +
                "flagsStatus=${flagsReply?.errorCode} status=$status")
            status
        } else null
        val future = forecastStatus == SettingProtocol.STATUS_SUCCESS
        if (current && future && data.tides != null && caps.astronomy != null && stillEnabled(config)) {
            val tides = transport.ack(DailyToolsProtocol.weatherTides(data.tides))
            Log.i(TAG, "WEATHER_TIDE sent=$tides")
        }
        if (!stillEnabled(config)) return DeliveryResult.FAILED
        val unitOk = !sendUnit || caps.base and 0x40 == 0 || transport.ack(DailyToolsProtocol.buildTempUnitSet(fahrenheit))
        val result = when {
            !current || !unitOk -> DeliveryResult.FAILED
            future -> DeliveryResult.FULL
            forecastStatus == FORECAST_REFUSAL -> DeliveryResult.FORECAST_REFUSED
            !hasForecast -> DeliveryResult.CURRENT_ONLY
            else -> DeliveryResult.FAILED
        }
        if (result != DeliveryResult.FAILED) delivery = Delivery(session, snapshot.fetchedAt, fahrenheit, now(), result)
        Log.i(TAG, "WEATHER_SEND current=$current forecast=$future forecastSupported=$supportsForecast")
        return result
    }

    private suspend fun sendPressure(session: BandSession, data: WeatherObservation): Boolean {
        val pressure = data.pressureHundredths ?: return false
        return connection.transportFor(session).sendNoReply(DailyToolsProtocol.weatherPressure(pressure / 100, pressure % 100))
    }

    private suspend fun sendManualCache(session: BandSession, sendUnit: Boolean = true): Boolean {
        val state = preferences.state.value
        if (state.weatherUpdatedSec == 0L || now() - state.weatherUpdatedSec !in 0..CACHE_MAX_SEC) return false
        return BandWeatherPusher.pushWeather(connection.transportFor(session), WeatherDraft(
            city = state.weatherCity, phenomenon = state.weatherPhenomenon, currentC = state.weatherCurC,
            lowC = state.weatherLowC, highC = state.weatherHighC, fahrenheit = state.weatherFahrenheit, aqi = state.weatherAqi
        ), nowSec = state.weatherUpdatedSec, sendUnit = sendUnit)
    }

    private suspend fun sendError(session: BandSession, code: Int) {
        val transport = connection.transportFor(session)
        val reply = transport.request(DailyToolsProtocol.weatherError(code), timeoutMs = 2500)
        if (reply != null && reply.errorCode == 100003L) transport.ack(DailyToolsProtocol.weatherError(code, legacy = true))
    }

    private suspend fun BandTransport.readMask(payload: ByteArray, width: Int): Int? =
        request(payload, timeoutMs = 2500)?.takeIf { !it.isEncrypted && (it.errorCode < 0 || it.errorCode == SettingProtocol.STATUS_SUCCESS) }
            ?.let { DailyToolsProtocol.weatherField(it.body, width) }

    private suspend fun BandTransport.ack(payload: ByteArray): Boolean =
        request(payload, timeoutMs = 3500)?.let { !it.isEncrypted && it.errorCode == SettingProtocol.STATUS_SUCCESS } == true

    private fun stillEnabled(config: WeatherSettings) = preferences.state.value.weatherPushEnabled && settings.value == config
    private fun now() = System.currentTimeMillis() / 1000L
    private fun age(cached: CachedWeather) = now() - cached.fetchedAt

    private class WeatherIssue(val detail: String, val bandCode: Int) : IOException()

    private fun weatherErrorMessage(error: IOException): String = when (error) {
        is WeatherIssue -> error.detail
        is QWeatherHttpFailure -> when (error.status) {
            401, 403 -> "和风天气认证失败，请检查 Host、凭据及有效期"
            429 -> "和风天气请求较频繁，请稍后再试"
            else -> "和风天气请求失败（${error.status}）"
        }
        else -> "无法连接和风天气"
    }
}
