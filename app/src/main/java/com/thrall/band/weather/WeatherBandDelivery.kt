package com.thrall.band.weather

import com.thrall.band.ble.BandSession
import com.thrall.band.ble.BandTransport
import com.thrall.band.ble.protocol.DailyToolsProtocol
import com.thrall.band.ble.protocol.SettingProtocol
import com.thrall.band.ble.protocol.WeatherTideStation
import java.time.ZoneId

private const val FORECAST_REFUSAL = 115001L
private const val WEATHER_BLE_TIMEOUT_MS = 3500L

internal enum class WeatherDeliveryStatus {
    FULL, CURRENT_ONLY, FORECAST_INCOMPLETE, FORECAST_REFUSED, UNIT_FAILED, FAILED, NO_PERMISSION
}

internal data class WeatherDeliveryResult(
    val status: WeatherDeliveryStatus, val hourCount: Int = 0, val dayCount: Int = 0
) {
    val message: String
        get() = when (status) {
            WeatherDeliveryStatus.FULL -> "已更新并发送到手环"
            WeatherDeliveryStatus.CURRENT_ONLY -> "手环已收到实况，当前连接无法推送预报"
            WeatherDeliveryStatus.FORECAST_INCOMPLETE, WeatherDeliveryStatus.FORECAST_REFUSED ->
                if (hourCount < 24 || dayCount < 8) "手环已收到实况，预报数据暂不完整（${hourCount}小时/${dayCount}天）"
                else "手环已收到实况，当前连接无法推送预报"
            WeatherDeliveryStatus.UNIT_FAILED -> "手环已收到天气，温度单位更新失败"
            WeatherDeliveryStatus.FAILED -> "天气已更新，手环接收未完成"
            WeatherDeliveryStatus.NO_PERMISSION -> "手环重启后未鉴权，请打开一次荣耀运动健康恢复连接"
        }
}

internal fun weatherForecastFlags(astronomy: Int?, tides: WeatherTideStation?): Int =
    if (astronomy != null && !tides?.tides.isNullOrEmpty()) 3 else 1

internal class WeatherBandDelivery(private val now: () -> Long) {
    private data class Capabilities(val session: BandSession, val base: Int?, val extra: Int?, val astronomy: Int?)
    private data class Delivery(
        val session: BandSession, val snapshot: CachedWeather, val fahrenheit: Boolean, val sentAt: Long,
        val result: WeatherDeliveryResult
    )

    private var capabilities: Capabilities? = null
    private var delivery: Delivery? = null

    fun clearDelivery() {
        delivery = null
    }

    suspend fun deliver(
        session: BandSession, transport: BandTransport, snapshot: CachedWeather, data: WeatherObservation, fahrenheit: Boolean,
        sendUnit: Boolean = true, force: Boolean = false, isActive: () -> Boolean = { true }
    ): WeatherDeliveryResult {
        if (!isActive()) return WeatherDeliveryResult(WeatherDeliveryStatus.FAILED)
        val known = capabilities?.takeIf { it.session == session }
        val zone = ZoneId.of(snapshot.place.zoneId)
        val previous = delivery
        if (!force && sendUnit && previous?.session == session && previous.snapshot == snapshot &&
            previous.fahrenheit == fahrenheit && known?.base != null && known.extra != null && known.astronomy != null &&
            now() - previous.sentAt in 0..5 &&
            forecastHourStart(zone, previous.sentAt) == forecastHourStart(zone, now())) return previous.result

        val caps = Capabilities(
            session,
            known?.base ?: transport.readWeatherMask(DailyToolsProtocol.buildWeatherCapabilityQuery(), 1),
            known?.extra ?: transport.readWeatherMask(DailyToolsProtocol.weatherExtraQuery(), 2),
            known?.astronomy ?: transport.readWeatherMask(DailyToolsProtocol.weatherForecastQuery(), 4)
        )
        capabilities = caps
        if (!isActive()) return WeatherDeliveryResult(WeatherDeliveryStatus.FAILED)

        val base = caps.base ?: 0xFF
        val extra = caps.extra ?: 0
        val supportsForecast = extra and 4 != 0 || caps.astronomy != null
        val currentTime = now()
        val date = forecastDayStart(zone, currentTime)
        val hours = bandForecastHours(data, zone, currentTime)
        val days = data.days.filter { it.time in date.minusDays(1).atStartOfDay(zone).toEpochSecond()..
            date.plusDays(6).atStartOfDay(zone).toEpochSecond() }
        val complete = hours.size == 24 && days.size == 8 && data.hasForecastDays(zone, date, firstOffset = -1)
        val sendForecast = supportsForecast && complete
        val flags = weatherForecastFlags(caps.astronomy, data.tides)
        val flagsStatus = if (sendForecast) transport.weatherStatus(DailyToolsProtocol.weatherForecastFlags(flags)) else null
        if (flagsStatus == SettingProtocol.STATUS_NO_PERMISSION) return WeatherDeliveryResult(WeatherDeliveryStatus.NO_PERMISSION)
        if (!isActive()) return WeatherDeliveryResult(WeatherDeliveryStatus.FAILED)

        val midnight = date.atStartOfDay(zone).toEpochSecond()
        val today = days.firstOrNull { it.time == midnight }
        val current = transport.weatherStatus(DailyToolsProtocol.buildTodayWeatherPush(
            data.phenomenon, data.windDirection, data.windLevel, data.pm25.takeIf { base and 4 != 0 },
            today?.lowC, today?.highC, DailyToolsProtocol.truncateUtf8ByBytes(snapshot.place.name, 64), data.celsius, 0,
            data.aqi.takeIf { base and 0x80 != 0 }, data.publishedAt.takeIf { extra and 1 != 0 },
            "和风天气".takeIf { extra and 2 != 0 }
        ))
        if (current == SettingProtocol.STATUS_NO_PERMISSION) return WeatherDeliveryResult(WeatherDeliveryStatus.NO_PERMISSION)
        if (current != SettingProtocol.STATUS_SUCCESS || !isActive()) return WeatherDeliveryResult(WeatherDeliveryStatus.FAILED)

        val forecast = if (sendForecast) {
            transport.weatherStatus(DailyToolsProtocol.futureWeather(hours, days, caps.astronomy ?: 0))
        } else null
        if (forecast == SettingProtocol.STATUS_NO_PERMISSION) return WeatherDeliveryResult(WeatherDeliveryStatus.NO_PERMISSION)
        if (forecast == SettingProtocol.STATUS_SUCCESS && flags and 2 != 0 && isActive()) {
            data.tides?.let { transport.weatherStatus(DailyToolsProtocol.weatherTides(it)) }
        }
        if (!isActive()) return WeatherDeliveryResult(WeatherDeliveryStatus.FAILED)

        val unitOk = !sendUnit || base and 0x40 == 0 || transport.setWeatherUnit(fahrenheit)
        val status = when {
            forecast == FORECAST_REFUSAL -> WeatherDeliveryStatus.FORECAST_REFUSED
            !complete -> WeatherDeliveryStatus.FORECAST_INCOMPLETE
            !unitOk && forecast == SettingProtocol.STATUS_SUCCESS -> WeatherDeliveryStatus.UNIT_FAILED
            forecast == SettingProtocol.STATUS_SUCCESS && unitOk -> WeatherDeliveryStatus.FULL
            else -> WeatherDeliveryStatus.CURRENT_ONLY
        }
        val result = WeatherDeliveryResult(status, hours.size, days.size)
        if (status == WeatherDeliveryStatus.FULL) delivery = Delivery(session, snapshot, fahrenheit, now(), result)
        return result
    }
}

internal suspend fun BandTransport.setWeatherUnit(fahrenheit: Boolean): Boolean =
    weatherStatus(DailyToolsProtocol.buildTempUnitSet(fahrenheit)) == SettingProtocol.STATUS_SUCCESS

private suspend fun BandTransport.weatherStatus(payload: ByteArray): Long? =
    request(payload, timeoutMs = WEATHER_BLE_TIMEOUT_MS)?.takeUnless { it.isEncrypted }?.errorCode

private suspend fun BandTransport.readWeatherMask(payload: ByteArray, width: Int): Int? =
    request(payload, timeoutMs = WEATHER_BLE_TIMEOUT_MS)
        ?.takeIf { !it.isEncrypted && (it.errorCode < 0 || it.errorCode == SettingProtocol.STATUS_SUCCESS) }
        ?.let { DailyToolsProtocol.weatherField(it.body, width) }
