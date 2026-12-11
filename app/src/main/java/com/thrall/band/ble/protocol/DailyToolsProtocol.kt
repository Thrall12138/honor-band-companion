package com.thrall.band.ble.protocol

import com.thrall.band.ble.TlvBuilder
import com.thrall.band.ble.TlvCodec
import com.thrall.band.ble.TlvCursor

data class MusicControlEventParsed(val op: Int?, val vol: Int?)
data class QuickSmsReplyRequest(val kind: Int, val number: String, val content: String, val outgoingNumber: String? = null)
internal data class WeatherHour(val time: Long, val phenomenon: Int, val temperatureC: Int)
internal data class WeatherDay(
    val time: Long, val phenomenon: Int, val highC: Int, val lowC: Int,
    val sunrise: Long?, val sunset: Long?, val moonrise: Long?, val moonset: Long?, val phase: Int?
)
internal data class WeatherTide(val time: Long, val high: Boolean, val centimeters: Int)
internal data class WeatherTideStation(val name: String, val tides: List<WeatherTide>)

object DailyToolsProtocol {
    const val SVC_NOTIFICATION = 0x02
    const val SVC_CALL = 0x04
    const val CMD_NOTIFICATION_PUSH = 0x01
    const val CMD_NOTIFICATION_CONFIG = 0x04
    const val CMD_CALL_OPERATION_REPORT = 0x01
    const val CMD_SEND_SMS_REQUEST = 0x02
    const val MSG_TYPE_INCOMING_CALL = 0x01
    const val MSG_TYPE_CALL_HANG_UP = 0x0C
    const val MSG_TYPE_CALL_ANSWER = 0x0D
    const val MSG_TYPE_MISSED_CALL = 0x0E
    const val CALL_OP_HANG_UP = 0x01
    const val CALL_OP_MUTE = 0x02
    private const val SVC_WEATHER = 0x0F
    private const val SVC_MUSIC = 0x25
    private const val TITLE_MAX_BYTES = 61
    private const val CONTACT_MAX_BYTES = 120
    private const val CONTENT_MAX_BYTES = 500
    private const val PHONE_MAX_BYTES = 64

    fun buildNotificationConfig(notificationEnabled: Boolean, incomingCallEnabled: Boolean): ByteArray =
        TlvCodec.buildMessage(SVC_NOTIFICATION, CMD_NOTIFICATION_CONFIG) {
            putContainer(0x81) {
                putByte(0x02, if (notificationEnabled) 1 else 0)
                putByte(0x03, if (incomingCallEnabled) 1 else 0)
            }
        }

    fun buildIncomingCallPush(name: String?, number: String?, vibrate: Boolean = true): ByteArray =
        TlvCodec.buildMessage(SVC_NOTIFICATION, CMD_NOTIFICATION_PUSH) {
            putByte(0x02, MSG_TYPE_INCOMING_CALL)
            putByte(0x03, if (vibrate) 1 else 0)
            putContainer(0x84) {
                putContainer(0x8C) {
                    putOptionalNotificationText(0x01, name, CONTACT_MAX_BYTES)
                    putOptionalNotificationText(0x07, number, PHONE_MAX_BYTES)
                }
            }
        }

    fun buildCallAnsweredPush(): ByteArray = buildCallEndPush(MSG_TYPE_CALL_ANSWER)

    fun buildCallHangupPush(): ByteArray = buildCallEndPush(MSG_TYPE_CALL_HANG_UP)

    private fun buildCallEndPush(messageType: Int): ByteArray =
        TlvCodec.buildMessage(SVC_NOTIFICATION, CMD_NOTIFICATION_PUSH) {
            putByte(0x02, messageType)
            putByte(0x03, 0)
            putContainer(0x84) {
                putContainer(0x8C) {
                    putOptionalNotificationText(0x01, null, CONTACT_MAX_BYTES)
                }
            }
        }

    fun buildMissedCallPush(name: String?, number: String?, vibrate: Boolean = true): ByteArray =
        TlvCodec.buildMessage(SVC_NOTIFICATION, CMD_NOTIFICATION_PUSH) {
            putByte(0x02, MSG_TYPE_MISSED_CALL)
            putByte(0x03, if (vibrate) 1 else 0)
            putContainer(0x84) {
                putContainer(0x8C) {
                    putOptionalNotificationText(0x03, name, CONTACT_MAX_BYTES)
                    putOptionalNotificationText(0x07, number, PHONE_MAX_BYTES)
                }
            }
        }

    fun parseCallOperationReport(body: ByteArray): Int? {
        val cursor = TlvCursor(body)
        var op: Int? = null
        while (cursor.next()) {
            if (cursor.tag == 0x01 && cursor.len == 1) op = cursor.asInt()
        }
        return if (cursor.valid && op in CALL_OP_HANG_UP..CALL_OP_MUTE) op else null
    }

    fun parseQuickSmsRequest(body: ByteArray): QuickSmsReplyRequest? {
        val cursor = TlvCursor(body)
        var kind = 0
        var number = ""
        var content = ""
        var outgoingNumber: String? = null
        while (cursor.next()) {
            when (cursor.tag) {
                0x01 -> if (cursor.len == 1) kind = cursor.asInt()
                0x02 -> number = cursor.asUtf8().trim()
                0x03 -> content = cursor.asUtf8()
                0x04 -> outgoingNumber = cursor.asUtf8().trim().takeIf { it.isNotEmpty() }
            }
        }
        return if (cursor.valid && content.isNotBlank()) {
            QuickSmsReplyRequest(kind = kind, number = number, content = content, outgoingNumber = outgoingNumber)
        } else null
    }

    fun buildNotificationPush(
        msgId: Int,
        messageType: Int = 0x7F,
        vibrate: Boolean = true,
        title: String?,
        contact: String?,
        content: String?,
        sourcePackage: String?
    ): ByteArray = TlvCodec.buildMessage(SVC_NOTIFICATION, CMD_NOTIFICATION_PUSH) {
        putU16BE(0x01, msgId)
        putByte(0x02, messageType)
        putByte(0x03, if (vibrate) 1 else 0)
        putContainer(0x84) {
            putContainer(0x8C) {
                if (title != null) putNotificationText(3, title, TITLE_MAX_BYTES)
                if (contact != null) putNotificationText(2, contact, CONTACT_MAX_BYTES)
                if (content != null) putNotificationText(1, content, CONTENT_MAX_BYTES)
            }
        }
        if (sourcePackage != null) putUtf8(0x11, sourcePackage)
        putU16BE(0x13, msgId)
    }

    private fun TlvBuilder.putOptionalNotificationText(textType: Int, text: String?, maxBytes: Int) {
        putContainer(0x8D) {
            putByte(0x0E, textType)
            putByte(0x0F, 2)
            val clean = text?.trim()?.takeIf { it.isNotEmpty() }
            if (clean != null) putUtf8(0x10, truncateUtf8ByBytes(clean, maxBytes))
        }
    }

    private fun TlvBuilder.putNotificationText(textType: Int, text: String, maxBytes: Int) {
        putContainer(0x8D) {
            putByte(0x0E, textType)
            putByte(0x0F, 2)
            putUtf8(0x10, truncateUtf8ByBytes(text, maxBytes))
        }
    }

    fun truncateUtf8ByBytes(text: String, maxBytes: Int): String {
        if (maxBytes <= 0) return ""
        var index = 0
        var remaining = maxBytes
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            val width = when (codePoint) {
                in 0..0x7F, in 0xD800..0xDFFF -> 1 // A lone surrogate encodes as the JVM replacement byte.
                in 0x80..0x7FF -> 2
                in 0x800..0xFFFF -> 3
                else -> 4
            }
            if (remaining < width) break
            remaining -= width
            index += Character.charCount(codePoint)
        }
        return text.substring(0, index)
    }

    fun buildDeleteNotification(messageType: Int = 0x7F, msgId: Int): ByteArray =
        TlvCodec.buildMessage(SVC_NOTIFICATION, 0x06) {
            putByte(0x01, messageType)
            putU16BE(0x02, msgId)
        }

    fun buildWeatherCapabilityQuery(): ByteArray =
        TlvCodec.buildMessage(SVC_WEATHER, 0x02) { putEmpty(0x01) }

    internal fun weatherExtraQuery() = TlvCodec.buildMessage(SVC_WEATHER, 0x06) { putEmpty(1) }
    internal fun weatherForecastQuery() = TlvCodec.buildMessage(SVC_WEATHER, 0x0A) { putEmpty(1) }
    internal fun weatherForecastFlags(flags: Int) = TlvCodec.buildMessage(SVC_WEATHER, 0x09) { putByte(1, flags) }
    internal fun weatherError(reason: Int, legacy: Boolean = false) =
        TlvCodec.buildMessage(SVC_WEATHER, if (legacy) 0x07 else 0x0C) {
            if (legacy) putByte(1, reason) else putContainer(0x81) { putByte(2, reason) }
        }

    internal fun weatherField(body: ByteArray, width: Int): Int? {
        val cursor = TlvCursor(body)
        var result: Int? = null
        while (cursor.next()) if (cursor.tag == 1 && cursor.len == width) result = cursor.asInt()
        return result.takeIf { cursor.valid }
    }

    internal fun weatherRequestType(body: ByteArray) = weatherField(body, 1)?.takeIf { it in 1..2 }
    internal fun weatherPressure(whole: Int, decimals: Int) =
        TlvCodec.buildMessage(SVC_WEATHER, 0x03) {
            putU16BE(1, 1)
            putU16BE(2, whole)
            putByte(3, 1)
            putU16BE(4, decimals)
        }

    internal fun weatherTides(station: WeatherTideStation) =
        TlvCodec.buildMessage(SVC_WEATHER, 0x0B) {
            putContainer(0x81) {
                putContainer(0x82) {
                    putUtf8(3, truncateUtf8ByBytes(station.name, 64))
                    putContainer(0x84) {
                        station.tides.forEach { tide ->
                            putContainer(0x85) {
                                putU32BE(6, tide.time)
                                putByte(7, if (tide.high) 2 else 1)
                                putU16BE(8, tide.centimeters)
                            }
                        }
                    }
                }
            }
        }

    fun buildTempUnitSet(fahrenheit: Boolean): ByteArray =
        TlvCodec.buildMessage(SVC_WEATHER, 0x05) { putByte(0x01, if (fahrenheit) 1 else 0) }

    fun buildTodayWeatherPush(
        phenomenon: Int,
        dir: Int,
        level: Int,
        pm25: Int?,
        lowC: Int?,
        highC: Int?,
        city: String,
        curC: Int,
        unit: Int,
        aqi: Int?,
        publishSec: Long?,
        source: String? = null
    ): ByteArray = TlvCodec.buildMessage(SVC_WEATHER, 0x01) {
        putContainer(0x81) {
            putByte(0x02, phenomenon)
            putU16BE(0x03, (dir shl 8) or (level and 0xFF))
        }
        if (pm25 == null) putEmpty(0x04) else putU16BE(0x04, pm25)
        putContainer(0x85) {
            if (lowC == null) putEmpty(0x06) else putI8(0x06, lowC)
            if (highC == null) putEmpty(0x07) else putI8(0x07, highC)
        }
        putUtf8(0x08, city)
        putI8(0x09, curC)
        putByte(0x0A, unit)
        if (aqi == null) putEmpty(0x0B) else putU16BE(0x0B, aqi)
        putWeatherTime(0x0C, publishSec)
        if (source != null) putUtf8(0x0E, source)
    }

    internal fun futureWeather(hours: List<WeatherHour>, days: List<WeatherDay>, astronomy: Int): ByteArray =
        TlvCodec.buildMessage(SVC_WEATHER, 0x08) {
            putContainer(0x81) {
                hours.forEach { hour ->
                    putContainer(0x82) {
                        putU32BE(3, hour.time)
                        putByte(4, hour.phenomenon)
                        putI8(5, hour.temperatureC)
                    }
                }
            }
            putContainer(0x90) {
                days.forEach { day ->
                    putContainer(0x91) {
                        putU32BE(0x12, day.time)
                        putByte(0x13, day.phenomenon)
                        putI8(0x14, day.highC)
                        putI8(0x15, day.lowC)
                        putU32BE(0x16, day.sunrise.takeIf { astronomy and 1 != 0 } ?: 0)
                        putU32BE(0x17, day.sunset.takeIf { astronomy and 1 != 0 } ?: 0)
                        putU32BE(0x1A, day.moonrise.takeIf { astronomy and 2 != 0 } ?: 0)
                        putU32BE(0x1B, day.moonset.takeIf { astronomy and 2 != 0 } ?: 0)
                        putByte(0x1E, day.phase.takeIf { astronomy and 2 != 0 } ?: 0)
                    }
                }
            }
        }

    private fun TlvBuilder.putWeatherTime(tag: Int, epoch: Long?) {
        if (epoch == null) putEmpty(tag) else putU32BE(tag, epoch)
    }

    fun buildMusicPlayInfo(singer: String, song: String, state: Int, maxVol: Int, curVol: Int): ByteArray =
        TlvCodec.buildMessage(SVC_MUSIC, 0x02) {
            putUtf8(0x01, singer)
            putUtf8(0x02, song)
            putByte(0x03, state)
            putByte(0x04, maxVol)
            putByte(0x05, curVol)
        }

    fun parseMusicControlEvent(body: ByteArray): MusicControlEventParsed? {
        val cursor = TlvCursor(body)
        var op: Int? = null
        var vol: Int? = null
        while (cursor.next()) {
            if (cursor.len != 1) continue
            when (cursor.tag) {
                0x01 -> op = cursor.asInt()
                0x02 -> vol = cursor.asInt()
            }
        }
        return if (cursor.valid && (op != null || vol != null)) MusicControlEventParsed(op, vol) else null
    }

    fun buildMusicControlAck(): ByteArray =
        TlvCodec.buildMessage(SVC_MUSIC, 0x03) { putU32BE(0x7F, SettingProtocol.STATUS_SUCCESS) }
}
