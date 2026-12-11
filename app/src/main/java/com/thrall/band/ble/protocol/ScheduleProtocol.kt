package com.thrall.band.ble.protocol

import com.thrall.band.ble.MbbPacket
import com.thrall.band.ble.TlvCodec
import com.thrall.band.ble.TlvCursor

internal data class DailyScheduleSummary(
    val date: String,
    val eventCount: Int,
    val icsBytes: ByteArray = ByteArray(0),
    val sha256: ByteArray = ByteArray(0)
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DailyScheduleSummary) return false
        return date == other.date &&
            eventCount == other.eventCount &&
            icsBytes.contentEquals(other.icsBytes) &&
            sha256.contentEquals(other.sha256)
    }

    override fun hashCode(): Int {
        var result = date.hashCode()
        result = 31 * result + eventCount
        result = 31 * result + icsBytes.contentHashCode()
        result = 31 * result + sha256.contentHashCode()
        return result
    }
}

internal object ScheduleProtocol {
    const val SVC_SETTING = SettingProtocol.SVC_SETTING
    const val SVC_UPLOAD = 0x28
    const val CMD_APP_PERMISSION_QUERY = 0x38
    const val CMD_SCHEDULE_QUERY = 0xA6
    const val CMD_SCHEDULE_INDEX_UPDATE = 0xA7
    const val CMD_SINGLE_FILE_REQUEST = 0x01
    const val PERMISSION_SEND_SMS = 0x0001
    const val PERMISSION_CALENDAR = 0x0008

    /** Builds the 7-day schedule summary push (`01 A7`). */
    fun buildScheduleIndexUpdate(days: List<DailyScheduleSummary>): ByteArray =
        TlvCodec.buildMessage(SVC_SETTING, CMD_SCHEDULE_INDEX_UPDATE) {
            putContainer(0x81) {
                for (day in days) {
                    putContainer(0x82) {
                        putUtf8(0x03, day.date)
                        putU32BE(0x04, day.eventCount.coerceAtLeast(0).toLong())
                        if (day.eventCount > 0 && day.sha256.size == 32) {
                            putBytes(0x05, day.sha256)
                        } else {
                            putEmpty(0x05)
                        }
                    }
                }
            }
        }

    /** Parses an incoming single-day schedule query (`01 A6`) for `yyyyMMdd`. */
    fun parseScheduleQuery(packet: MbbPacket): String? {
        if (packet.isEncrypted || packet.errorCode >= 0 ||
            packet.serviceId != SVC_SETTING || packet.commandId != CMD_SCHEDULE_QUERY
        ) return null
        val c = TlvCursor(packet.body)
        var date: String? = null
        while (c.next()) {
            if (c.tag == 0x01) {
                date = c.asUtf8().trim()
            }
        }
        return if (c.valid && date != null && date.length == 8 && date.all(Char::isDigit)) date else null
    }

    /** Builds a one-way response (`01 A6`) with event count and optional `.ics` SHA-256. */
    fun buildScheduleQueryResponse(day: DailyScheduleSummary): ByteArray =
        TlvCodec.buildMessage(SVC_SETTING, CMD_SCHEDULE_QUERY) {
            putUtf8(0x01, day.date)
            putU32BE(0x02, day.eventCount.coerceAtLeast(0).toLong())
            if (day.eventCount > 0 && day.sha256.size == 32) {
                putBytes(0x03, day.sha256)
            } else {
                putEmpty(0x03)
            }
        }

    /** Parses an incoming permission query (`01 38`) returning requested `u16BE` permission IDs. */
    fun parseAppPermissionQuery(packet: MbbPacket): List<Int>? {
        if (packet.isEncrypted || packet.errorCode >= 0 ||
            packet.serviceId != SVC_SETTING || packet.commandId != CMD_APP_PERMISSION_QUERY
        ) return null
        val c = TlvCursor(packet.body)
        val perms = mutableListOf<Int>()
        while (c.next()) {
            if (c.tag == 0x01) {
                val raw = c.copyValue()
                when {
                    raw.size >= 2 && raw.size % 2 == 0 -> {
                        for (i in raw.indices step 2) {
                            perms += ((raw[i].toInt() and 0xFF) shl 8) or (raw[i + 1].toInt() and 0xFF)
                        }
                    }
                    raw.size == 1 -> perms += raw[0].toInt() and 0xFF
                }
            }
        }
        return if (c.valid && perms.isNotEmpty()) perms else null
    }

    /** Builds a one-way response (`01 38`) packing queried and granted `u16BE` permission IDs. */
    fun buildAppPermissionResponse(queriedIds: List<Int>, grantedIds: List<Int>): ByteArray =
        TlvCodec.buildMessage(SVC_SETTING, CMD_APP_PERMISSION_QUERY) {
            putBytes(0x01, packU16List(queriedIds))
            if (grantedIds.isNotEmpty()) {
                putBytes(0x02, packU16List(grantedIds))
            } else {
                putEmpty(0x02)
            }
        }

    /** Builds a one-way response (`01 38`) reporting calendar permission state. */
    fun buildSchedulePermissionResponse(granted: Boolean): ByteArray =
        buildAppPermissionResponse(
            queriedIds = listOf(PERMISSION_CALENDAR),
            grantedIds = if (granted) listOf(PERMISSION_CALENDAR) else emptyList()
        )

    private fun packU16List(ids: List<Int>): ByteArray {
        val out = ByteArray(ids.size * 2)
        ids.forEachIndexed { idx, id ->
            out[idx * 2] = ((id ushr 8) and 0xFF).toByte()
            out[idx * 2 + 1] = (id and 0xFF).toByte()
        }
        return out
    }

    /** Parses an incoming `28 01` single-file request when `fileType == 0x0F`. */
    fun parseScheduleFileRequest(packet: MbbPacket): String? {
        if (packet.isEncrypted || packet.errorCode >= 0 ||
            packet.serviceId != SVC_UPLOAD || packet.commandId != CMD_SINGLE_FILE_REQUEST
        ) return null
        val c = TlvCursor(packet.body)
        var fileName: String? = null
        var fileType: Int? = null
        while (c.next()) {
            when (c.tag) {
                0x01 -> fileName = c.asUtf8().trim()
                0x02 -> if (c.len == 1) fileType = c.asInt()
            }
        }
        return if (c.valid && fileType == CommonUploadEngine.FILE_TYPE_SCHEDULE && !fileName.isNullOrBlank()) {
            fileName
        } else null
    }
}
