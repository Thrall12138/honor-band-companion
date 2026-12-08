package com.thrall.band.weather

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.location.LocationRequest
import android.os.CancellationSignal
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.thrall.band.ble.BandConnectionManager
import com.thrall.band.ble.BandSession
import com.thrall.band.ble.MbbPacket
import com.thrall.band.ble.protocol.DailyToolsProtocol
import com.thrall.band.ble.protocol.SettingProtocol
import com.thrall.band.data.DevicePreferencesStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal class OnceGuard {
    private val acquired = AtomicBoolean(false)

    fun tryAcquire(): Boolean = acquired.compareAndSet(false, true)
}

internal data class OnlineWeatherState(
    val busy: Boolean = false, val city: String? = null, val observation: WeatherObservation? = null,
    val message: String? = null, val warning: Boolean = false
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
        const val LOCATION_RETRY_SEC = 120L
        const val FRESH_LOCATION_NANOS = 900_000_000_000L
    }

    private data class FetchAttempt(
        val revision: Long, val place: WeatherPlace, val at: Long, val failure: String?
    )

    private val store = WeatherSettingsStore(context)
    val settings = store.settings
    private val _state = MutableStateFlow(OnlineWeatherState())
    val state = _state.asStateFlow()
    private val refreshLock = Mutex()
    private val deliveryLock = Mutex()
    private val refreshRequests = WeatherRefreshRequests()
    private val delivery = WeatherBandDelivery(::now)
    private var fetchAttempt: FetchAttempt? = null
    private var previousDayFailure: PreviousDayFailure? = null
    private var locationFailedAt: Long? = null
    private val startGuard = OnceGuard()
    @Volatile var foreground = false

    internal fun markStarted(): Boolean = startGuard.tryAcquire()

    fun start() {
        if (!markStarted()) return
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
            4 -> DailyToolsProtocol.weatherRequestType(packet.body)?.let { type ->
                Log.i(TAG, "WEATHER_REQUEST type=$type")
                if (!refreshRequests.merge(session, type)) {
                    scope.launch { refresh(WeatherTrigger.BAND, session, type) }
                }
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
            _state.value = _state.value.copy(busy = false, message = null, warning = false)
            val session = connection.session.value ?: return
            scope.launch {
                deliveryLock.withLock {
                    if (!preferences.state.value.weatherPushEnabled) {
                        delivery.clearDelivery()
                        sendError(session, 2)
                    }
                }
            }
        }
    }

    fun save(host: String, city: String, location: Boolean, secret: String, tideStation: String): String? {
        val error = store.save(host, city, location, secret, tideStation)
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
        if (!transport.setWeatherUnit(fahrenheit)) return@withLock false
        preferences.update { it.copy(weatherFahrenheit = fahrenheit) }
        if (!preferences.state.value.weatherPushEnabled) return@withLock true
        val config = settings.value
        val place = store.place(config)
        val currentTime = now()
        val cached = place?.let { store.cache(config, it) }
            ?.takeIf { currentTime - it.fetchedAt in 0..CACHE_MAX_SEC }?.withValidForecasts(currentTime)
        val data = cached?.let { parseQWeather(it.data, it.place, currentTime) }
        if (cached != null && data != null) {
            val result = delivery.deliver(session, transport, cached, data, fahrenheit, sendUnit = false) {
                stillEnabled(config) && connection.session.value == session
            }
            _state.value = _state.value.copy(city = cached.place.name, observation = data, message = result.message,
                warning = result.status != WeatherDeliveryStatus.FULL)
        }
        true
    }

    private suspend fun refresh(trigger: WeatherTrigger, session: BandSession?, requestType: Int? = null) {
        if (session == null && trigger in setOf(WeatherTrigger.BAND, WeatherTrigger.PRESSURE, WeatherTrigger.POWER)) return
        refreshLock.withLock {
            if (session != null && connection.session.value != session) return
            val collection = if (trigger == WeatherTrigger.PRESSURE) null else refreshRequests.begin(session, requestType)
            val config = settings.value
            try {
                if (!preferences.state.value.weatherPushEnabled) throw WeatherIssue("天气推送已关闭", 2)
                if (!config.hasCredential) throw WeatherIssue("请先配置和风天气", 0)
                _state.value = _state.value.copy(busy = true)
                val secret = store.credential(config) ?: throw WeatherIssue("请重新保存和风天气凭据", 0)
                val client = QWeatherClient(config.host, secret)
                val located = locate(config, client, trigger, collection)
                val place = located.place
                val zone = ZoneId.of(place.zoneId)
                val previous = store.cache(config, place)
                var cached = previous?.takeIf { now() - it.fetchedAt in 0..CACHE_MAX_SEC }?.withValidForecasts(now())
                var fetchChecked = false
                var historyChecked = false
                var historyCheckedForDetails = false
                var fallbackReason: String? = null

                while (true) {
                    checkWeatherEnabled(config)
                    val bandType = collection?.bandType
                    val effectiveTrigger = if (bandType != null && trigger != WeatherTrigger.MANUAL) WeatherTrigger.BAND else trigger
                    val currentTime = now()
                    val existing = cached?.let { parseQWeather(it.data, place, currentTime) }
                    if (!fetchChecked && needsWeatherFetch(effectiveTrigger, cached, existing, zone, currentTime)) {
                        fetchChecked = true
                        val recent = fetchAttempt?.takeIf { it.revision == config.revision && it.place == place &&
                            currentTime - it.at in 0 until BAND_FRESH_SEC }
                        val recentFailure = recent?.failure
                        val repeatedBandFetch = effectiveTrigger == WeatherTrigger.BAND && recent != null &&
                            forecastHourStart(zone, recent.at) == forecastHourStart(zone, currentTime) && existing != null
                        try {
                            if (effectiveTrigger != WeatherTrigger.MANUAL && recentFailure != null) {
                                throw WeatherIssue(recentFailure, 0)
                            }
                            if (!repeatedBandFetch) {
                                val raw = client.fetch(place, config.tideStation)
                                checkWeatherEnabled(config)
                                val fetchedAt = now()
                                val merged = mergeWeatherForecasts(raw, place, previous, fetchedAt)
                                val retained = retainYesterdayForecast(merged.data, previous?.data, zone, fetchedAt)
                                val json = retainYesterdayForecast(retained, store.nearbyYesterday(config), zone, fetchedAt)
                                if (parseQWeather(json, place, fetchedAt) == null) throw WeatherIssue("和风天气实况数据无效", 0)
                                cached = merged.copy(data = json).also { store.putCache(config, it) }
                                fetchAttempt = FetchAttempt(config.revision, place, fetchedAt, null)
                            }
                        } catch (e: IOException) {
                            checkWeatherEnabled(config)
                            val message = weatherErrorMessage(e)
                            if (recentFailure == null || effectiveTrigger == WeatherTrigger.MANUAL) {
                                fetchAttempt = FetchAttempt(config.revision, place, now(), message)
                            }
                            if (existing == null) throw WeatherIssue(message, 0)
                            fallbackReason = "$message，已使用缓存"
                        }
                    }

                    var snapshot = cached ?: throw WeatherIssue("没有可用的天气数据", 0)
                    val detailedHistory = effectiveTrigger == WeatherTrigger.BAND && bandType == 2
                    if (trigger != WeatherTrigger.PRESSURE && (!historyChecked || (detailedHistory && !historyCheckedForDetails))) {
                        historyChecked = true
                        historyCheckedForDetails = detailedHistory
                        val enriched = addYesterdayIfMissing(client, config, place, snapshot.data, effectiveTrigger, bandType)
                        checkWeatherEnabled(config)
                        if (enriched != null) snapshot = snapshot.copy(data = enriched).also { store.putCache(config, it) }
                    }
                    snapshot = snapshot.withValidForecasts(now())
                    cached = snapshot
                    val weather = parseQWeather(snapshot.data, place, now()) ?: throw WeatherIssue("天气实况数据无效", 0)

                    val result = if (session != null) deliveryLock.withLock {
                        if (collection != null && !refreshRequests.finishIfUnchanged(collection, bandType)) return@withLock null
                        checkWeatherEnabled(config)
                        val result = if (trigger == WeatherTrigger.PRESSURE) {
                            WeatherDeliveryResult(if (sendPressure(session, weather)) WeatherDeliveryStatus.FULL else WeatherDeliveryStatus.FAILED)
                        } else {
                            delivery.deliver(session, connection.transportFor(session), snapshot, weather,
                                preferences.state.value.weatherFahrenheit, force = bandType != null || trigger == WeatherTrigger.MANUAL) {
                                stillEnabled(config) && connection.session.value == session
                            }
                        }
                        if (bandType != null && result.status in setOf(WeatherDeliveryStatus.FAILED, WeatherDeliveryStatus.NO_PERMISSION)) {
                            sendError(session, if (preferences.state.value.weatherPushEnabled) 0 else 2)
                        }
                        result
                    } else null
                    if (session != null && result == null) continue

                    if (stillEnabled(config)) {
                        val status = result?.status
                        val partialCache = (snapshot.hourlyAt != snapshot.fetchedAt && "hourly" in snapshot.data) ||
                            (snapshot.dailyAt != snapshot.fetchedAt && "daily" in snapshot.data)
                        val message = listOfNotNull(
                            result?.message ?: "天气已更新，等待手环连接",
                            fallbackReason ?: "部分预报已使用缓存".takeIf { partialCache },
                            "定位暂不可用，已沿用上次位置".takeIf { located.usedPreviousLocation }
                        ).joinToString("。")
                        _state.value = if (trigger == WeatherTrigger.PRESSURE) {
                            _state.value.copy(city = place.name, observation = weather)
                        } else {
                            OnlineWeatherState(city = place.name, observation = weather, message = message,
                                warning = (status != null && status != WeatherDeliveryStatus.FULL) ||
                                    fallbackReason != null || partialCache || located.usedPreviousLocation)
                        }
                        Log.i(TAG, "WEATHER_REFRESH trigger=$effectiveTrigger result=$status " +
                            "hours=${result?.hourCount ?: weather.hours.size} days=${result?.dayCount ?: weather.days.size}")
                    }
                    break
                }
            } catch (e: IOException) {
                val code = (e as? WeatherIssue)?.bandCode ?: 0
                if (session != null && trigger != WeatherTrigger.PRESSURE) deliveryLock.withLock {
                    val bandType = collection?.let(refreshRequests::finish)
                    if (bandType != null || (trigger == WeatherTrigger.CONNECT && code == 2) ||
                        (stillEnabled(config) && config.hasCredential)) {
                        sendError(session, if (preferences.state.value.weatherPushEnabled) code else 2)
                    }
                }
                if (settings.value == config && preferences.state.value.weatherPushEnabled &&
                    (config.hasCredential || trigger == WeatherTrigger.MANUAL || requestType != null)) {
                    _state.value = _state.value.copy(message = weatherErrorMessage(e), warning = true)
                }
                Log.i(TAG, "WEATHER_REFRESH_FAILED trigger=$trigger code=$code")
            } finally {
                collection?.let(refreshRequests::finish)
                _state.value = _state.value.copy(busy = false)
            }
        }
    }

    private suspend fun addYesterdayIfMissing(
        client: QWeatherClient, config: WeatherSettings, place: WeatherPlace,
        data: JsonObject, trigger: WeatherTrigger, bandType: Int?
    ): JsonObject? {
        val zone = ZoneId.of(place.zoneId)
        val date = forecastDayStart(zone, now()).minusDays(1)
        if (hasWeatherDay(data, date, zone) ||
            previousDayFailure?.isCoolingDown(config.revision, place, date, now(), trigger, bandType) == true) return null

        val row = try {
            withTimeoutOrNull(10_000) { client.fetchPreviousDay(place, date) }
        } catch (_: IOException) {
            null
        }
        if (row == null) previousDayFailure = PreviousDayFailure(config.revision, place, date, now())
        else previousDayFailure = null
        Log.i(TAG, "WEATHER_PREVIOUS_DAY available=${row != null}")
        return row?.let { JsonObject(data + ("previousDay" to it)) }
    }

    private suspend fun locate(
        config: WeatherSettings, client: QWeatherClient, trigger: WeatherTrigger,
        collection: WeatherRefreshRequests.Collection?
    ): LocatedWeatherPlace {
        val previous = store.place(config)
        if (!config.usePhoneLocation) {
            val place = previous ?: findPlace(client, config.city).also { store.putPlace(config, it, now()) }
            return LocatedWeatherPlace(place)
        }
        val fineGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val backgroundGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val permission = hasRequiredWeatherLocationPermission(fineGranted, backgroundGranted)
        val manager = context.getSystemService(LocationManager::class.java)
        val enabled = runCatching { manager?.isLocationEnabled == true }.getOrDefault(false)
        val bandWaiting = trigger in setOf(WeatherTrigger.BAND, WeatherTrigger.PRESSURE) || collection?.bandType != null
        val coolingDown = locationFailedAt?.let { now() - it in 0 until LOCATION_RETRY_SEC } == true
        return resolvePhoneWeatherPlace(previous, permission, enabled,
            allowActiveFix = shouldRequestActiveWeatherLocation(trigger, foreground, previous != null, bandWaiting, coolingDown),
            lastKnown = { manager?.let { lastKnownLocation(it, FRESH_LOCATION_NANOS) }?.coordinates() },
            activeFix = {
                manager?.let {
                    if (previous == null || collection == null) currentLocation(it)?.coordinates()
                    else currentLocationUntilBandRequest(it, collection)?.coordinates()
                }
            },
            staleLastKnown = { manager?.let { lastKnownLocation(it, maxAgeNanos = null) }?.coordinates() }
        ) { lat, lon ->
            val coordinates = String.format(Locale.ROOT, "%.2f,%.2f", lon, lat)
            findPlace(client, coordinates).copy(latitude = lat, longitude = lon).also { store.putPlace(config, it, now()) }
        }
    }

    private suspend fun findPlace(client: QWeatherClient, query: String): WeatherPlace = try {
        client.findPlace(query) ?: throw WeatherIssue("找不到该城市或位置", 1)
    } catch (failure: QWeatherHttpFailure) {
        if (failure.status == 404) throw WeatherIssue("找不到该城市或位置", 1)
        throw failure
    }

    private val activeLocationProviders = listOf(
        LocationManager.FUSED_PROVIDER,
        LocationManager.GPS_PROVIDER,
        LocationManager.NETWORK_PROVIDER
    )
    private val cachedLocationProviders = activeLocationProviders + LocationManager.PASSIVE_PROVIDER

    @SuppressLint("MissingPermission")
    private fun lastKnownLocation(manager: LocationManager, maxAgeNanos: Long?): Location? {
        val nowNanos = SystemClock.elapsedRealtimeNanos()
        val candidates = cachedLocationProviders.mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
            .filter {
                it.latitude.isFinite() && it.longitude.isFinite() &&
                    !(it.latitude == 0.0 && it.longitude == 0.0)
            }
            .filter { maxAgeNanos == null || (nowNanos - it.elapsedRealtimeNanos in 0..maxAgeNanos) }
        val accurate = candidates.filter { !it.hasAccuracy() || it.accuracy <= 500f }
        return (if (accurate.isNotEmpty()) accurate else candidates).maxByOrNull { it.elapsedRealtimeNanos }
    }

    private suspend fun currentLocationUntilBandRequest(
        manager: LocationManager, collection: WeatherRefreshRequests.Collection
    ): Location? = coroutineScope {
        val fix = async { currentLocation(manager) }
        try {
            select {
                collection.bandRequested.onAwait { null }
                fix.onAwait { it }
            }
        } finally {
            fix.cancel()
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun currentLocation(manager: LocationManager): Location? {
        val enabledProviders = activeLocationProviders.filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
        if (enabledProviders.isEmpty()) {
            locationFailedAt = now()
            return null
        }
        val request = LocationRequest.Builder(0L)
            .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
            .build()
        val signals = enabledProviders.map { CancellationSignal() }
        val result = try {
            withTimeoutOrNull(5_000L) {
                val winner = CompletableDeferred<Location?>()
                val remaining = AtomicInteger(enabledProviders.size)
                enabledProviders.forEachIndexed { index, provider ->
                    try {
                        manager.getCurrentLocation(provider, request, signals[index], context.mainExecutor) { fix ->
                            val validFix = fix?.takeIf {
                                it.latitude.isFinite() && it.longitude.isFinite() &&
                                    !(it.latitude == 0.0 && it.longitude == 0.0)
                            }
                            if (validFix != null) {
                                if (winner.complete(validFix)) {
                                    signals.forEach { signal -> runCatching { signal.cancel() } }
                                }
                            } else if (remaining.decrementAndGet() <= 0) {
                                winner.complete(null)
                            }
                        }
                    } catch (_: IllegalArgumentException) {
                        if (remaining.decrementAndGet() <= 0) winner.complete(null)
                    } catch (_: SecurityException) {
                        if (remaining.decrementAndGet() <= 0) winner.complete(null)
                    }
                }
                winner.await()
            }
        } finally {
            signals.forEach { signal -> runCatching { signal.cancel() } }
        }
        locationFailedAt = if (result == null) now() else null
        return result
    }

    private fun Location.coordinates(): Pair<Double, Double> = latitude to longitude

    private suspend fun sendPressure(session: BandSession, data: WeatherObservation): Boolean {
        val pressure = data.pressureHundredths ?: return false
        return connection.transportFor(session).sendNoReply(DailyToolsProtocol.weatherPressure(pressure / 100, pressure % 100))
    }

    private suspend fun sendError(session: BandSession, code: Int) {
        val transport = connection.transportFor(session)
        val reply = transport.request(DailyToolsProtocol.weatherError(code), timeoutMs = 2500)
        if (reply != null && reply.errorCode == SettingProtocol.STATUS_UNSUPPORTED && !reply.isEncrypted) {
            transport.request(DailyToolsProtocol.weatherError(code, legacy = true), timeoutMs = 2500)
        }
    }

    private fun checkWeatherEnabled(config: WeatherSettings) {
        if (!preferences.state.value.weatherPushEnabled) throw WeatherIssue("天气推送已关闭", 2)
        if (settings.value != config) throw WeatherIssue("天气配置已变更", 0)
    }

    private fun stillEnabled(config: WeatherSettings) = preferences.state.value.weatherPushEnabled && settings.value == config
    private fun now() = System.currentTimeMillis() / 1000L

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
