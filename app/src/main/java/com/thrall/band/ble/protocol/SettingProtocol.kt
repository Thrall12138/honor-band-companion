package com.thrall.band.ble.protocol

import com.thrall.band.ble.TlvCodec
import com.thrall.band.ble.TlvCursor
import java.util.TimeZone
import kotlin.math.abs

data class LinkNegotiationResult(
    val protocolVersion: Int,
    val maxFrameSize: Int,
    val mtuSize: Int,
    val authVersion: Int
)

data class BatteryInfo(
    val percent: Int,
    val chargeState: Int
)

data class SafeDeviceInfo(
    val protocolVersion: String,
    val deviceType: Int,
    val firmwareVersion: String,
    val systemVersion: String,
    val model: String,
    val btModel: String
)

data class BandClockInfo(
    val epochSec: Long,
    val tzByte0: Int,
    val tzByte1: Int
) {
    val offsetMinutes: Int
        get() {
            val negative = (tzByte0 and 0x80) != 0
            val total = (tzByte0 and 0x7F) * 60 + (tzByte1 and 0x7F)
            return if (negative) -total else total
        }
}

data class DeviceSwitchStatusParsed(val capMask: Int, val queryMask: Int, val valMask: Int)

object SettingProtocol {
    const val SVC_SETTING = 0x01
    const val SVC_LOST = 0x0B
    const val STATUS_SUCCESS = 100000L
    const val STATUS_INVALID_FORMAT_BASE = 100001L
    const val STATUS_UNSUPPORTED = 100003L
    const val STATUS_NO_PERMISSION = 100004L

    const val CMD_LINK_NEGOTIATE = 0x01
    const val CMD_SET_TIME = 0x05
    const val CMD_GET_TIME = 0x06
    const val CMD_DEVICE_INFO = 0x07
    const val CMD_BATTERY_INFO = 0x08
    const val CMD_SCREEN_AUTO_LIGHT_GET = 0x43
    const val CMD_FIND_BAND = 0x46

    fun buildLinkNegotiate(): ByteArray = TlvCodec.buildMessage(SVC_SETTING, CMD_LINK_NEGOTIATE) {
        putEmpty(0x01)
        putEmpty(0x02)
        putEmpty(0x03)
        putEmpty(0x04)
        putBytes(0x7B, byteArrayOf(0x01, 0x00))
    }

    fun parseLinkNegotiate(body: ByteArray): LinkNegotiationResult? {
        val c = TlvCursor(body)
        var proto: Int? = null
        var maxFrame: Int? = null
        var mtu: Int? = null
        var authVer = -1
        while (c.next()) {
            when (c.tag) {
                0x01 -> if (c.len in 1..2) proto = c.asInt()
                0x02 -> if (c.len in 1..2) maxFrame = c.asInt()
                0x03 -> if (c.len in 1..2) mtu = c.asInt()
                0x05 -> if (c.len >= 1) authVer = c.copyValue()[0].toInt() and 0xFF
            }
        }
        if (!c.valid || proto != 2 || maxFrame == null || maxFrame !in 64..2048 ||
            mtu == null || mtu !in 23..2048) return null
        val status = TlvCodec.readStatus7F(body)
        if (status >= 0 && status != STATUS_SUCCESS) return null
        return LinkNegotiationResult(proto, maxFrame, mtu, authVer)
    }

    fun buildBatteryRequest(): ByteArray = TlvCodec.buildMessage(SVC_SETTING, CMD_BATTERY_INFO) {
        putEmpty(0x01)
        putEmpty(0x03)
    }

    fun parseBatteryReply(body: ByteArray): BatteryInfo? {
        val c = TlvCursor(body)
        var percent = -1
        var chargeState = 0
        while (c.next()) {
            when (c.tag) {
                0x01 -> if (c.len in 1..2) percent = c.asInt().coerceIn(0, 100)
                0x03 -> if (c.len >= 1) chargeState = c.asInt()
                0x83 -> {
                    val inner = c.children()
                    while (inner.next()) {
                        if (inner.tag == 0x03 || inner.tag == 0x04) {
                            chargeState = inner.asInt()
                        }
                    }
                }
            }
        }
        return if (c.valid && percent >= 0) BatteryInfo(percent, chargeState) else null
    }

    /**
     * Queries ONLY safe metadata (model, firmware/protocol versions). Never queries MAC/IMEI/SN/UDID.
     */
    fun buildSafeDeviceInfoRequest(): ByteArray = TlvCodec.buildMessage(SVC_SETTING, CMD_DEVICE_INFO) {
        putEmpty(0x01)
        putEmpty(0x02)
        putEmpty(0x03)
        putEmpty(0x07)
        putEmpty(0x0A)
        putEmpty(0x16)
    }

    fun parseSafeDeviceInfo(body: ByteArray): SafeDeviceInfo? {
        val c = TlvCursor(body)
        var proto = ""
        var devType = 0
        var fw = ""
        var sysVer = ""
        var model = ""
        var btModel = ""
        while (c.next()) {
            when (c.tag) {
                0x01 -> {
                    val raw = c.copyValue()
                    proto = if (raw.size == 2 && ((raw[0].toInt() and 0xF0) == 0 && (raw[1].toInt() and 0xF0) == 0)) {
                        "${raw[0].toInt() and 0xFF}.${raw[1].toInt() and 0xFF}"
                    } else {
                        c.asUtf8().trim()
                    }
                }
                0x02 -> if (c.len in 1..4) devType = c.asInt()
                0x03 -> fw = c.asUtf8().trim()
                0x07 -> sysVer = c.asUtf8().trim()
                0x0A -> model = c.asUtf8().trim()
                0x16 -> btModel = c.asUtf8().trim()
            }
        }
        return if (c.valid && (sysVer.isNotEmpty() || fw.isNotEmpty() || model.isNotEmpty())) {
            SafeDeviceInfo(proto, devType, fw, sysVer, model, btModel)
        } else null
    }

    fun buildGetTimeClockRequest(): ByteArray = TlvCodec.buildMessage(SVC_SETTING, CMD_GET_TIME) {
        putEmpty(0x01)
        putEmpty(0x02)
    }

    fun parseGetTimeClock(body: ByteArray): BandClockInfo? {
        val c = TlvCursor(body)
        var epoch = -1L
        var tz0 = 0x08
        var tz1 = 0x00
        while (c.next()) {
            when (c.tag) {
                0x01 -> if (c.len in 1..4) epoch = c.asUInt()
                0x02 -> if (c.len >= 2) {
                    val v = c.copyValue()
                    tz0 = v[0].toInt() and 0xFF
                    tz1 = v[1].toInt() and 0xFF
                }
            }
        }
        return if (c.valid && epoch >= 0L) BandClockInfo(epoch, tz0, tz1) else null
    }

    fun encodeTimezoneBytes(epochMillis: Long = System.currentTimeMillis(), tz: TimeZone = TimeZone.getDefault()): Pair<Int, Int> {
        val offsetMinutes = tz.getOffset(epochMillis) / 60_000
        val signBit = if (offsetMinutes < 0) 0x80 else 0x00
        val absMinutes = abs(offsetMinutes)
        val hours = (absMinutes / 60) and 0x7F
        val mins = absMinutes % 60
        return (signBit or hours) to mins
    }

    fun buildSetTimeClockRequest(
        epochSec: Long = System.currentTimeMillis() / 1000L,
        tzBytes: Pair<Int, Int> = encodeTimezoneBytes()
    ): ByteArray = TlvCodec.buildMessage(SVC_SETTING, CMD_SET_TIME) {
        putU32BE(0x01, epochSec)
        putBytes(0x02, byteArrayOf((tzBytes.first and 0xFF).toByte(), (tzBytes.second and 0xFF).toByte()))
    }

    fun buildGetScreenAutoLightRequest(): ByteArray = TlvCodec.buildMessage(SVC_SETTING, CMD_SCREEN_AUTO_LIGHT_GET) {
        putByte(0x01, 0x00)
    }

    fun buildFindBandRequest(ring: Boolean): ByteArray = TlvCodec.buildMessage(SVC_SETTING, CMD_FIND_BAND) {
        putByte(0x01, if (ring) 0x01 else 0x00)
    }

    fun buildSetTimeDisplayRequest(dateFormat: Int = 1, timeFormat: Int = 2): ByteArray =
        TlvCodec.buildMessage(SVC_SETTING, 0x04) {
            putContainer(0x81) {
                putByte(0x02, dateFormat)
                putByte(0x03, timeFormat)
            }
        }

    fun parseScreenAutoLightState(body: ByteArray): Boolean? {
        val fields = readByteFields(body, 2) ?: return null
        return fields[1].takeIf { it in 0..1 }?.let { it == 1 }
    }

    fun buildSetScreenAutoLightRequest(enabled: Boolean): ByteArray =
        TlvCodec.buildMessage(SVC_SETTING, 0x09) { putByte(0x01, if (enabled) 1 else 0) }

    fun buildGetFindWearStateRequest(): ByteArray =
        TlvCodec.buildMessage(SVC_SETTING, 0x45) { putEmpty(0x01) }

    fun parseFindWearState(body: ByteArray): Int = readByteFields(body, 1)?.get(0) ?: -1

    fun buildQueryDeviceSwitchStatusRequest(mask: Int = 0x1F): ByteArray =
        TlvCodec.buildMessage(SVC_SETTING, 0x9A) {
            putByte(0x01, mask)
            putByte(0x02, mask)
            putEmpty(0x03)
        }

    fun parseDeviceSwitchStatus(body: ByteArray): DeviceSwitchStatusParsed? {
        val fields = readByteFields(body, 3) ?: return null
        return DeviceSwitchStatusParsed(fields[0], fields[1], fields[2])
    }

    fun buildSetDeviceSwitchInfoRequest(capMask: Int, cfgMask: Int, valMask: Int): ByteArray =
        TlvCodec.buildMessage(SVC_SETTING, 0xA0) {
            putByte(0x01, capMask)
            putByte(0x02, cfgMask)
            putByte(0x03, valMask)
        }

    fun buildSetDoNotDisturbRequest(enabled: Boolean): ByteArray =
        TlvCodec.buildMessage(SVC_SETTING, 0xA3) { putByte(0x01, if (enabled) 1 else 0) }

    fun parseFindPhoneEvent(body: ByteArray): Boolean? =
        readByteFields(body, 1)?.let { it[0] == 1 }

    fun buildFindPhoneActionRequest(stop: Boolean = true): ByteArray =
        TlvCodec.buildMessage(SVC_LOST, 0x02) { putByte(0x01, if (stop) 2 else 1) }

    fun buildFindPhoneStopRequest(): ByteArray = buildFindPhoneActionRequest()

    fun buildSetDisconnectReminderRequest(enabled: Boolean): ByteArray =
        TlvCodec.buildMessage(SVC_LOST, 0x03) { putByte(0x01, if (enabled) 1 else 0) }

    private fun readByteFields(body: ByteArray, count: Int): IntArray? {
        val cursor = TlvCursor(body)
        val fields = IntArray(count) { -1 }
        while (cursor.next()) {
            if (cursor.tag in 1..count && cursor.len == 1) fields[cursor.tag - 1] = cursor.asInt()
        }
        return fields.takeIf { cursor.valid && it.all { value -> value >= 0 } }
    }
}
