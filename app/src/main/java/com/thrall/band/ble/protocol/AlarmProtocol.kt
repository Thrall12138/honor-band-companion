package com.thrall.band.ble.protocol

import com.thrall.band.ble.MbbPacket
import com.thrall.band.ble.TlvCodec
import com.thrall.band.ble.TlvCursor

internal data class BandAlarm(
    val id: Int,
    val hour: Int,
    val minute: Int,
    val enabled: Boolean,
    val repeatMask: Int,
    val name: String
)

internal sealed interface AlarmListRead {
    data class Entries(val alarms: List<BandAlarm>) : AlarmListRead
    data object EmptyUnconfirmed : AlarmListRead
    data object Unavailable : AlarmListRead
}

internal object AlarmProtocol {
    const val LIMIT = 14
    private const val STATUS_EMPTY_UNCONFIRMED = 108001L

    fun readRequest(): ByteArray = TlvCodec.buildMessage(0x08, 0x03) { putEmpty(0x01) }

    fun readResult(packet: MbbPacket?): AlarmListRead {
        if (packet == null || packet.isEncrypted) return AlarmListRead.Unavailable
        if (packet.errorCode == STATUS_EMPTY_UNCONFIRMED) return AlarmListRead.EmptyUnconfirmed
        if (packet.errorCode >= 0 && packet.errorCode != SettingProtocol.STATUS_SUCCESS) return AlarmListRead.Unavailable
        return parseList(packet.body)?.let { AlarmListRead.Entries(it) } ?: AlarmListRead.Unavailable
    }

    fun nextId(alarms: List<BandAlarm>): Int =
        ((alarms.maxOfOrNull(BandAlarm::id) ?: 0) + 1).takeIf { it <= 255 }
            ?: (1..255).first { candidate -> alarms.none { it.id == candidate } }

    fun writeRequest(alarms: List<BandAlarm>): ByteArray = TlvCodec.buildMessage(0x08, 0x01) {
        require(alarms.size <= LIMIT && alarms.map { it.id }.distinct().size == alarms.size)
        putContainer(0x81) {
            if (alarms.isEmpty()) putEmpty(0x82)
            for (alarm in alarms) {
                require(alarm.id in 0..255 && alarm.hour in 0..23 && alarm.minute in 0..59 && alarm.repeatMask in 0..255)
                putContainer(0x82) {
                    putByte(0x03, alarm.id)
                    putByte(0x04, if (alarm.enabled) 1 else 0)
                    putBytes(0x05, byteArrayOf(alarm.hour.toByte(), alarm.minute.toByte()))
                    putByte(0x06, alarm.repeatMask)
                    if (alarm.name.isNotEmpty()) putUtf8(0x07, alarm.name)
                }
            }
        }
    }

    fun parseList(body: ByteArray): List<BandAlarm>? {
        val root = TlvCursor(body)
        var result: List<BandAlarm>? = null
        while (root.next()) {
            if (root.tag != 0x81) continue
            if (result != null) return null
            val list = root.children()
            val alarms = mutableListOf<BandAlarm>()
            while (list.next()) {
                if (list.tag != 0x82) return null
                if (list.len == 0) continue
                alarms.add(parseEntry(list.children()) ?: return null)
            }
            if (!list.valid || alarms.size > LIMIT || alarms.map { it.id }.distinct().size != alarms.size) return null
            result = alarms
        }
        return result.takeIf { root.valid }
    }

    private fun parseEntry(item: TlvCursor): BandAlarm? {
        var id = -1
        var enabled = false
        var hour = -1
        var minute = -1
        var repeat = 0
        var name = ""
        while (item.next()) {
            when (item.tag) {
                0x03 -> if (item.len == 1) id = item.asInt()
                0x04 -> if (item.len == 1) enabled = item.asInt() == 1
                0x05 -> if (item.len == 2) {
                    val time = item.asInt()
                    hour = time ushr 8
                    minute = time and 255
                }
                0x06 -> if (item.len == 1) repeat = item.asInt()
                0x07 -> name = item.asUtf8()
                else -> return null
            }
        }
        return if (item.valid && id >= 0 && hour in 0..23 && minute in 0..59) {
            BandAlarm(id, hour, minute, enabled, repeat, name)
        } else null
    }
}
