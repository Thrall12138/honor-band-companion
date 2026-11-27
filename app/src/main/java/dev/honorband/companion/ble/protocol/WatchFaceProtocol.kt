package dev.honorband.companion.ble.protocol

import dev.honorband.companion.ble.TlvCodec
import dev.honorband.companion.ble.TlvCursor

data class WatchFaceItemParsed(
    val id: String,
    val version: String,
    val typeBits: Int
) {
    val type: Int get() = typeBits
    val isCurrent: Boolean get() = (typeBits and 0x01) != 0
    val isPreset: Boolean get() = (typeBits and 0x02) != 0
    val isDeletable: Boolean get() = (typeBits and 0x04) != 0
    val isCustomizable: Boolean get() = (typeBits and 0x08) != 0
    val isPhotoHost: Boolean get() = (typeBits and 0x20) != 0
}

data class BgEntry(val index: Int, val name: String)

data class MagicWfInfoParsed(val maxBg: Int, val entries: List<BgEntry>)

data class WatchFaceNotifyParsed(val id: String, val version: String, val reportType: Int, val wfType: Int)

data class WatchFaceHardwareParams(
    val maxVersion: String,
    val widthPx: Int,
    val heightPx: Int,
    val supportFileType: Int,
    val isSupportSort: Int,
    val productShape: Int,
    val albumSlots: Int,
    val featureByteCount: Int
)

object WatchFaceProtocol {
    const val SVC_WATCHFACE = 0x27

    const val CMD_WATCHFACE_PARAMS = 0x01
    const val CMD_WATCHFACE_LIST = 0x02

    fun buildWatchFaceParamsRequest(): ByteArray =
        TlvCodec.buildMessage(SVC_WATCHFACE, CMD_WATCHFACE_PARAMS) {
            putEmpty(0x01)
            putEmpty(0x02)
            putEmpty(0x03)
            putEmpty(0x04)
            putEmpty(0x05)
            putEmpty(0x12)
            putEmpty(0x13)
            putEmpty(0x14)
            putEmpty(0x95)
            putEmpty(0x96)
        }

    fun parseWatchFaceParams(body: ByteArray): WatchFaceHardwareParams? {
        var maxVer = ""
        var width = 0
        var height = 0
        var supportType = 0
        var supportSort = 0
        var shape = 0
        var albumSlots = 0
        var featureBytesLen = 0
        val valid = readFields(body) { field ->
            when (field.tag) {
                0x01 -> maxVer = field.asUtf8()
                0x02 -> if (field.len == 2) width = field.asInt()
                0x03 -> if (field.len == 2) height = field.asInt()
                0x04 -> if (field.len == 1) supportType = field.asInt()
                0x05 -> if (field.len == 1) supportSort = field.asInt()
                0x12 -> if (field.len == 1) shape = field.asInt()
                0x13 -> featureBytesLen = field.len
                0x14 -> albumSlots = field.copyValue().sumOf { it.toInt() and 0xFF }
            }
        }
        return if (valid && (width > 0 || height > 0)) {
            WatchFaceHardwareParams(maxVer, width, height, supportType, supportSort, shape, albumSlots, featureBytesLen)
        } else null
    }

    fun buildWatchFaceListRequest(): ByteArray =
        TlvCodec.buildMessage(SVC_WATCHFACE, CMD_WATCHFACE_LIST) {
            putEmpty(0x81)
            putByte(0x06, 0x01)
        }

    fun parseWatchFaceList(body: ByteArray): List<WatchFaceItemParsed> {
        val out = ArrayList<WatchFaceItemParsed>()
        val valid = readFields(body) { field ->
            if (field.tag != 0x82) return@readFields
            var id = ""
            var version = ""
            var typeBits = 0
            val item = field.children()
            while (item.next()) {
                when (item.tag) {
                    0x03 -> id = item.asUtf8()
                    0x04 -> version = item.asUtf8()
                    0x05 -> if (item.len == 1) typeBits = item.asInt()
                }
            }
            if (!item.valid) return emptyList()
            if (id.isNotEmpty()) out.add(WatchFaceItemParsed(id, version, typeBits))
        }
        return if (valid) out else emptyList()
    }

    fun buildApplyWatchFaceRequest(id: String, version: String, operate: Int = 1): ByteArray =
        TlvCodec.buildMessage(SVC_WATCHFACE, 0x03) {
            putUtf8(0x01, id)
            putUtf8(0x02, version)
            putByte(0x03, operate)
            putEmpty(0x04)
        }

    fun parseNeedReceiveFile(body: ByteArray): Int = readByteField(body, 0x04)

    fun buildSortWatchFaceRequest(ids: List<String>): ByteArray =
        TlvCodec.buildMessage(SVC_WATCHFACE, 0x04) { putUtf8(0x01, ids.joinToString(";")) }

    fun parseWatchFaceNotify(body: ByteArray): WatchFaceNotifyParsed? {
        var id = ""
        var version = ""
        var reportType = -1
        var wfType = -1
        val valid = readFields(body) { field ->
            when (field.tag) {
                0x01 -> id = field.asUtf8()
                0x02 -> version = field.asUtf8()
                0x03 -> if (field.len == 1) reportType = field.asInt()
                0x05 -> if (field.len == 1) wfType = field.asInt()
            }
        }
        return if (valid && id.isNotEmpty() && reportType >= 0) {
            WatchFaceNotifyParsed(id, version, reportType, wfType)
        } else null
    }

    fun buildQueryWatchModeRequest(): ByteArray =
        TlvCodec.buildMessage(SVC_WATCHFACE, 0x0F) { putEmpty(0x01) }

    fun parseWatchMode(body: ByteArray): Int = readByteField(body, 0x01)

    fun buildSetWatchModeRequest(mode: Int): ByteArray =
        TlvCodec.buildMessage(SVC_WATCHFACE, 0x10) { putByte(0x01, mode) }

    fun buildMagicCapabilityRequest(): ByteArray =
        TlvCodec.buildMessage(SVC_WATCHFACE, 0x11) { putEmpty(0x01) }

    fun buildMagicWfInfoRequest(): ByteArray =
        TlvCodec.buildMessage(SVC_WATCHFACE, 0x12) { putEmpty(0x01) }

    fun parseMagicWfInfo(body: ByteArray): MagicWfInfoParsed? {
        var maxBg = -1
        val entries = mutableListOf<BgEntry>()
        val valid = readFields(body) { field ->
            when (field.tag) {
                0x01 -> if (field.len == 1) maxBg = field.asInt()
                0x82 -> if (!readBackgrounds(field.children(), entries)) return null
            }
        }
        return if (valid && maxBg >= 0) MagicWfInfoParsed(maxBg, entries) else null
    }

    private fun readBackgrounds(list: TlvCursor, entries: MutableList<BgEntry>): Boolean {
        while (list.next()) {
            if (list.tag != 0x83) continue
            val entry = list.children()
            var index = -1
            var name = ""
            while (entry.next()) {
                when (entry.tag) {
                    0x04 -> if (entry.len == 1) index = entry.asInt()
                    0x05 -> name = entry.asUtf8()
                }
            }
            if (!entry.valid) return false
            if (index >= 0) entries.add(BgEntry(index, name))
        }
        return list.valid
    }

    fun buildSetMagicWfInfoRequest(entries: List<BgEntry>): ByteArray =
        TlvCodec.buildMessage(SVC_WATCHFACE, 0x13) {
            require(entries.size <= 0xFF) { "Too many backgrounds" }
            putByte(0x01, entries.size)
            putContainer(0x83) {
                if (entries.isEmpty()) putEmpty(0x84)
                for (entry in entries) {
                    putContainer(0x84) {
                        putByte(0x05, entry.index)
                        putUtf8(0x06, entry.name)
                    }
                }
            }
        }

    fun parseSetMagicTransferNum(body: ByteArray): Int = readByteField(body, 0x02)

    private fun readByteField(body: ByteArray, tag: Int): Int {
        var value = -1
        val valid = readFields(body) { field ->
            if (field.tag == tag && field.len == 1) value = field.asInt()
        }
        return if (valid) value else -1
    }

    private inline fun readFields(body: ByteArray, read: (TlvCursor) -> Unit): Boolean {
        val root = TlvCursor(body)
        while (root.next()) {
            if (root.tag == 0x81) {
                val fields = root.children()
                while (fields.next()) read(fields)
                if (!fields.valid) return false
            } else {
                read(root)
            }
        }
        return root.valid
    }
}
