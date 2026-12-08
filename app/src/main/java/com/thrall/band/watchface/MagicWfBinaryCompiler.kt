package com.thrall.band.watchface

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class MagicWfCompiledAssets(
    val spec: MagicWfProjectSpec,
    val preview: MagicWfBitmap,
    val background: MagicWfBitmap,
    val foreground: MagicWfBitmap?,
    val digits: List<MagicWfBitmap>,
    val colon: MagicWfBitmap,
    val editorScreenWidthPx: Int = spec.widthPx,
    val widgets: MagicWfWidgetAssets? = null
) {
    init { require(digits.size == 10) { "Expected 10 digit bitmaps" } }
}

data class MagicWfVerifyResult(
    val ok: Boolean,
    val bitmapCount: Int = 0,
    val jsonLength: Int = 0,
    val protoLength: Int = 0,
    val totalBitmapBytes: Int = 0,
    val reason: String? = null
)

object MagicWfBinaryCompiler {
    const val CONTAINER_VERSION = 2
    private const val HEADER_SIZE = 12
    private const val BITMAP_ENTRY_SIZE = 8
    private const val MAX_METADATA_SIZE = 32767
    private const val MAX_TITLE_BYTES = 19
    private const val MAX_BITMAP_COUNT = 999

    fun compile(assets: MagicWfCompiledAssets): ByteArray {
        val foreground = assets.foreground
        val hasForeground = foreground != null
        val bitmaps = mutableListOf<MagicWfBitmap>().apply {
            add(assets.preview)
            add(assets.background)
            if (foreground != null) add(foreground)
            addAll(assets.digits)
            add(assets.colon)
        }
        val spec = assets.spec
        val widgetResources = addWidgetResources(spec, assets.widgets, bitmaps)
        require(bitmaps.size <= MAX_BITMAP_COUNT) { "Too many MagicWF bitmaps" }
        val encodedBitmaps = bitmaps.map(MagicWfPixelCodec::encode)
        val timeCenterY = spec.timeRect.y.toLong() + spec.timeRect.height / 2
        val location = if (timeCenterY <= spec.heightPx / 2) "TOP" else "BOTTOM"
        val json = buildString {
            append("""{"blur":${spec.blurRadius.coerceIn(0, 25)},"dataType":0,"depth":${hasForeground && spec.depthEnabled},""")
            append(""""fontColor":"color_white","isAutoChecked":false,"isCrop":$hasForeground,""")
            append(""""screenWidth":${assets.editorScreenWidthPx},"timeFont":"HonorDigits_Round","timeLocation":"$location"}""")
        }.encodeToByteArray()
        val proto = buildTemplateWatch2(spec, hasForeground, widgetResources)
        require(json.size <= MAX_METADATA_SIZE && proto.size <= MAX_METADATA_SIZE) { "Metadata is too large" }
        val bitmapBytes = encodedBitmaps.sumOf { it.size.toLong() }
        val totalSize = HEADER_SIZE + json.size + proto.size + bitmaps.size * BITMAP_ENTRY_SIZE + bitmapBytes
        require(totalSize <= Int.MAX_VALUE) { "MagicWF container is too large" }

        return ByteBuffer.allocate(totalSize.toInt()).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(CONTAINER_VERSION.toShort())
            putShort(json.size.toShort())
            putShort(proto.size.toShort())
            putShort(bitmaps.size.toShort())
            putInt(bitmapBytes.toInt())
            put(json)
            put(proto)
            var offset = 0
            for (bitmap in encodedBitmaps) {
                putInt(offset)
                putInt(bitmap.size)
                offset += bitmap.size
            }
            for (bitmap in encodedBitmaps) put(bitmap)
        }.array()
    }

    fun buildTemplateWatch2(spec: MagicWfProjectSpec, hasForeground: Boolean): ByteArray =
        buildTemplateWatch2(spec, hasForeground, emptyList())

    private fun buildTemplateWatch2(
        spec: MagicWfProjectSpec,
        hasForeground: Boolean,
        widgetResources: List<WidgetResources>
    ): ByteArray = protobuf {
        message(1) { writeImageElement("002") }
        if (hasForeground && !spec.depthEnabled) message(1) { writeImageElement("003") }
        message(1) { writeTimeElement(spec, if (hasForeground) 4 else 3) }
        if (widgetResources.isNotEmpty()) message(1) {
            int(1, 3) // Widget element with independent containers.
            int(2, 0)
            widgetResources.forEachIndexed { index, widget -> message(8) { writeWidget(index, widget) } }
        }
        if (hasForeground && spec.depthEnabled) message(1) { writeImageElement("003") }
        title(2, spec.title.ifBlank { "Magic Watch Face" })
        title(3, spec.title.ifBlank { "魔法表盘" })
    }

    fun parseAndVerify(container: ByteArray): MagicWfVerifyResult {
        if (container.size < HEADER_SIZE) return MagicWfVerifyResult(false, reason = "too_short")
        val buffer = ByteBuffer.wrap(container).order(ByteOrder.LITTLE_ENDIAN)
        val version = buffer.short.toInt() and 0xffff
        val jsonLength = buffer.short.toInt() and 0xffff
        val protoLength = buffer.short.toInt() and 0xffff
        val count = buffer.short.toInt() and 0xffff
        val bitmapBytes = buffer.int
        val result = MagicWfVerifyResult(false, count, jsonLength, protoLength, bitmapBytes)
        if (version != CONTAINER_VERSION) return result.copy(reason = "bad_version")
        if (count !in 13..MAX_BITMAP_COUNT || jsonLength > MAX_METADATA_SIZE || protoLength !in 1..MAX_METADATA_SIZE) {
            return result.copy(reason = "bad_metadata_lengths")
        }
        val tableStart = HEADER_SIZE + jsonLength + protoLength
        val bitmapStart = tableStart + count * BITMAP_ENTRY_SIZE
        if (bitmapBytes < 0 || bitmapStart.toLong() + bitmapBytes != container.size.toLong()) {
            return result.copy(reason = "header_mismatch")
        }
        if (jsonLength < 2 || container[HEADER_SIZE] != '{'.code.toByte() ||
            container[HEADER_SIZE + jsonLength - 1] != '}'.code.toByte()
        ) {
            return result.copy(reason = "bad_json")
        }

        buffer.position(tableStart)
        var cursor = 0
        repeat(count) { index ->
            val offset = buffer.int
            val length = buffer.int
            if (offset != cursor || length <= 0 || length > bitmapBytes - cursor) {
                return result.copy(reason = "bad_table_$index")
            }
            if (!MagicWfPixelCodec.isValid(container, bitmapStart + offset, length)) {
                return result.copy(reason = "bad_bitmap_$index")
            }
            cursor += length
        }
        if (cursor != bitmapBytes) return result.copy(reason = "bitmap_len_mismatch")
        return result.copy(ok = true)
    }

    private fun ProtoWriter.writeImageElement(name: String) {
        int(1, 0) // Background label, also used for the foreground.
        int(2, 0)
        message(5) { writeSingleResLayer(0, name) }
    }

    private data class WidgetResources(
        val rect: RectSpec,
        val binding: WidgetBinding,
        val icons: List<String>,
        val textOptions: List<String>,
        val digits: List<String>,
        val suffix: String?,
        val placeholder: String?,
        val minus: String?
    )

    private fun addWidgetResources(
        spec: MagicWfProjectSpec,
        assets: MagicWfWidgetAssets?,
        bitmaps: MutableList<MagicWfBitmap>
    ): List<WidgetResources> {
        val enabled = WatchFaceMetric.entries.filter { spec.widget(it).enabled }
        if (enabled.isEmpty()) return emptyList()
        requireNotNull(assets) { "Enabled widgets require bitmap resources" }
        val needsLegacyDigits = enabled.any { it.binding.numberValue != null && it !in assets.styledNumbers }
        require(!needsLegacyDigits || assets.digits.size == 10)
        fun add(bitmap: MagicWfBitmap): String {
            bitmaps.add(bitmap)
            return resourceName(bitmaps.size)
        }
        val legacyDigits = if (needsLegacyDigits) assets.digits.map(::add) else emptyList()
        val legacyPlaceholder = if (needsLegacyDigits) assets.placeholder?.let(::add) else null
        val legacyMinus = if (needsLegacyDigits) assets.minus?.let(::add) else null
        val styledCache = mutableMapOf<MagicWfStyledNumberAssets, Triple<List<String>, String?, String?>>()
        fun numberResources(metric: WatchFaceMetric): Triple<List<String>, String?, String?> {
            val styled = assets.styledNumbers[metric]
                ?: return Triple(legacyDigits, legacyPlaceholder, legacyMinus)
            return styledCache.getOrPut(styled) {
                Triple(styled.digits.map(::add), styled.placeholder?.let(::add), styled.minus?.let(::add))
            }
        }

        return enabled.map { metric ->
            val binding = metric.binding
            val icons = if (binding.iconCount > 0) {
                val metricIcons = assets.icons.getValue(metric)
                require(metricIcons.size == binding.iconCount) { "Wrong number of icon states for $metric" }
                metricIcons.map(::add)
            } else {
                emptyList()
            }
            val optionRes = if (binding.selectedTextValue != null) {
                val options = assets.textOptions.getValue(metric)
                require(options.size == binding.textOptions.size) { "Wrong number of text options for $metric" }
                options.map(::add)
            } else {
                emptyList()
            }
            val (digits, placeholder, minus) = if (binding.numberValue != null) {
                numberResources(metric)
            } else {
                Triple(emptyList(), null, null)
            }
            WidgetResources(
                spec.widget(metric).rect, binding, icons, optionRes, digits,
                suffix = binding.suffix?.let { add(assets.suffixes.getValue(metric)) },
                placeholder = if (binding.placeholder) requireNotNull(placeholder) else null,
                minus = if (metric == WatchFaceMetric.WEATHER) requireNotNull(minus) else null
            )
        }
    }

    private fun ProtoWriter.writeWidget(index: Int, widget: WidgetResources) {
        val (rect, binding, icons, textOptions, digits, suffix, placeholder, minus) = widget
        int(1, index)
        int(2, 0)
        rect(5, rect)
        message(6) {
            int(1, 0)
            int(2, 16) // LINE_LAYER
            int(13, 0)
            rect(14, rect)
            var childIndex = 0
            if (icons.isNotEmpty()) {
                message(15) {
                    val valueType = binding.iconValue
                    if (valueType != null) writeDigitLayer(childIndex++, icons, valueType, relativeY = 3)
                    else writeSingleResLayer(childIndex++, icons.single(), lineChild = true, relativeY = 3)
                }
            }
            binding.selectedTextValue?.let { valueType ->
                message(15) {
                    writeDigitLayer(childIndex++, textOptions, valueType, relativeY = 0)
                }
            }
            binding.numberValue?.let { valueType ->
                val relativeX = if (icons.isNotEmpty()) 2 else 0
                message(15) {
                    int(1, childIndex++)
                    int(2, 3) // COMBINED_RES
                    message(6) {
                        digits.forEach { string(1, it) }
                        placeholder?.let { string(2, it) }
                        origin(3)
                        int(4, 0)
                        int(5, valueType)
                        minus?.let { string(6, it) }
                        point(10, relativeX, 0)
                    }
                }
            }
            suffix?.let { message(15) { writeSingleResLayer(childIndex++, it, lineChild = true, relativeX = 2) } }
        }
        binding.containerType?.let { int(8, it) }
    }

    private fun ProtoWriter.writeTimeElement(spec: MagicWfProjectSpec, digitStart: Int) {
        val rect = spec.timeRect
        val clockResources = List(11) { resourceName(digitStart + it) } // 0–9 and the colon
        int(1, 1) // Time label.
        int(2, 0)
        message(5) {
            int(1, 0)
            int(2, 16) // LINE_LAYER
            int(13, spec.timeAlign.coerceIn(0, 2))
            rect(14, rect)
            message(15) { writeDigitLayer(0, clockResources, 59) } // Hour tens
            message(15) { writeDigitLayer(1, clockResources, 60) } // Hour ones
            message(15) { writeSingleResLayer(2, clockResources.last(), lineChild = true) }
            message(15) { writeDigitLayer(3, clockResources, 61) } // Minute tens
            message(15) { writeDigitLayer(4, clockResources, 62) } // Minute ones
        }
    }

    private fun ProtoWriter.writeSingleResLayer(
        index: Int, name: String, lineChild: Boolean = false, relativeX: Int = 0, relativeY: Int = 0
    ) {
        int(1, index)
        int(2, 1) // SINGLE_RES
        message(4) {
            string(1, name)
            origin(2)
            if (lineChild) point(4, relativeX, relativeY)
        }
    }

    private fun ProtoWriter.writeDigitLayer(index: Int, resources: List<String>, valueType: Int, relativeY: Int = 0) {
        int(1, index)
        int(2, 2) // SELECTED_RES
        message(5) {
            for (name in resources) string(1, name)
            origin(2)
            int(3, valueType)
            point(5, 0, relativeY)
        }
    }

    private fun resourceName(index: Int): String = index.toString().padStart(3, '0')

    private fun protobuf(write: ProtoWriter.() -> Unit): ByteArray =
        ProtoWriter().apply(write).toByteArray()

    private class ProtoWriter {
        private val out = ByteArrayOutputStream()

        fun int(field: Int, value: Int) {
            varint((field shl 3).toLong())
            varint(value.toLong()) // Signed int32 uses a sign-extended varint for negative values.
        }

        fun string(field: Int, value: String) = bytes(field, value.encodeToByteArray())

        fun title(field: Int, value: String) {
            val utf8 = value.encodeToByteArray()
            var end = minOf(utf8.size, MAX_TITLE_BYTES)
            if (end < utf8.size) {
                // A continuation byte at the cut means that character would be incomplete.
                while ((utf8[end].toInt() and 0xc0) == 0x80) end--
            }
            bytes(field, utf8, end)
        }

        fun message(field: Int, write: ProtoWriter.() -> Unit) = bytes(field, protobuf(write))

        fun origin(field: Int) = point(field, 0, 0)

        fun point(field: Int, x: Int, y: Int) = message(field) {
            int(1, x)
            int(2, y)
        }

        fun rect(field: Int, rect: RectSpec) = message(field) {
            int(1, rect.x)
            int(2, rect.y)
            int(3, rect.width)
            int(4, rect.height)
        }

        fun toByteArray(): ByteArray = out.toByteArray()

        private fun bytes(field: Int, value: ByteArray, length: Int = value.size) {
            varint(((field shl 3) or 2).toLong())
            varint(length.toLong())
            out.write(value, 0, length)
        }

        private fun varint(value: Long) {
            var remaining = value
            while (remaining ushr 7 != 0L) {
                out.write((remaining.toInt() and 0x7f) or 0x80)
                remaining = remaining ushr 7
            }
            out.write(remaining.toInt())
        }
    }
}

internal fun previewClockX(spec: MagicWfProjectSpec, glyphWidth: Int): Float {
    val available = spec.timeRect.width.toFloat() - glyphWidth
    return spec.timeRect.x + when (spec.timeAlign.coerceIn(0, 2)) {
        0 -> 0f
        1 -> available / 2f
        else -> available
    }
}

internal fun previewClockY(spec: MagicWfProjectSpec, glyphHeight: Int): Float =
    spec.timeRect.y + (spec.timeRect.height.toFloat() - glyphHeight) / 2f
