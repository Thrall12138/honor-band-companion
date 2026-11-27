package dev.honorband.companion.ble.protocol

import dev.honorband.companion.ble.TlvBuilder
import dev.honorband.companion.ble.TlvCodec
import dev.honorband.companion.ble.TlvCursor

data class MusicControlEventParsed(val op: Int?, val vol: Int?)

object DailyToolsProtocol {
    private const val SVC_NOTIFICATION = 0x02
    private const val SVC_WEATHER = 0x0F
    private const val SVC_MUSIC = 0x25
    private const val TITLE_MAX_BYTES = 61
    private const val CONTACT_MAX_BYTES = 120
    private const val CONTENT_MAX_BYTES = 500

    fun buildNotificationPush(
        msgId: Int,
        messageType: Int = 0x7F,
        vibrate: Boolean = true,
        title: String?,
        contact: String?,
        content: String?,
        sourcePackage: String?
    ): ByteArray = TlvCodec.buildMessage(SVC_NOTIFICATION, 0x01) {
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

    fun buildTempUnitSet(fahrenheit: Boolean): ByteArray =
        TlvCodec.buildMessage(SVC_WEATHER, 0x05) { putByte(0x01, if (fahrenheit) 1 else 0) }

    fun buildTodayWeatherPush(
        phenomenon: Int,
        dir: Int,
        level: Int,
        pm25: Int,
        lowC: Int,
        highC: Int,
        city: String,
        curC: Int,
        unit: Int,
        aqi: Int,
        publishSec: Long,
        source: String? = null
    ): ByteArray = TlvCodec.buildMessage(SVC_WEATHER, 0x01) {
        putContainer(0x81) {
            putByte(0x02, phenomenon)
            putU16BE(0x03, (dir shl 8) or (level and 0xFF))
        }
        putU16BE(0x04, pm25)
        putContainer(0x85) {
            putI8(0x06, lowC)
            putI8(0x07, highC)
        }
        putUtf8(0x08, city)
        putI8(0x09, curC)
        putByte(0x0A, unit)
        putU16BE(0x0B, aqi)
        putU32BE(0x0C, publishSec)
        if (source != null) putUtf8(0x0E, source)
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
