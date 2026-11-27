package dev.honorband.companion.watchface

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlin.math.abs
import kotlin.math.roundToInt

data class MagicWfCompiledAssets(
    val spec: MagicWfProjectSpec,
    val previewPng: ByteArray,
    val bgPng: ByteArray,
    val foregroundPng: ByteArray?,
    val digitPngs: List<ByteArray>,
    val colonPng: ByteArray
) {
    init { require(digitPngs.size == 10) { "Expected 10 digit PNGs" } }
}

data class MagicWfVerifyResult(
    val ok: Boolean,
    val bitmapCount: Int = 0,
    val jsonLength: Int = 0,
    val protoLength: Int = 0,
    val totalBitmapBytes: Int = 0,
    val reason: String? = null
)

private val pngSignature = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

object MagicWfBinaryCompiler {
    const val CONTAINER_VERSION = 2
    private const val HEADER_SIZE = 12
    private const val BITMAP_ENTRY_SIZE = 8
    private const val MAX_METADATA_SIZE = 32767
    private const val MAX_TITLE_BYTES = 19

    fun compile(assets: MagicWfCompiledAssets): ByteArray {
        val foreground = assets.foregroundPng
        val hasForeground = foreground != null
        val pngs = buildList {
            add(assets.previewPng)
            add(assets.bgPng)
            if (foreground != null) add(foreground)
            addAll(assets.digitPngs)
            add(assets.colonPng)
        }
        val spec = assets.spec
        val timeCenterY = spec.timeRect.y.toLong() + spec.timeRect.height / 2
        val location = if (timeCenterY <= spec.heightPx / 2) "TOP" else "BOTTOM"
        val json = buildString {
            append("""{"blur":${spec.blurRadius.coerceIn(0, 25)},"dataType":0,"depth":${hasForeground && spec.depthEnabled},""")
            append(""""fontColor":"color_white","isAutoChecked":false,"isCrop":$hasForeground,""")
            append(""""screenWidth":${spec.widthPx},"timeFont":"HonorDigits_Round","timeLocation":"$location"}""")
        }.encodeToByteArray()
        val proto = buildTemplateWatch2(spec, hasForeground)
        require(json.size <= MAX_METADATA_SIZE && proto.size <= MAX_METADATA_SIZE) { "Metadata is too large" }
        val bitmapBytes = pngs.sumOf { it.size.toLong() }
        val totalSize = HEADER_SIZE + json.size + proto.size + pngs.size * BITMAP_ENTRY_SIZE + bitmapBytes
        require(totalSize <= Int.MAX_VALUE) { "MagicWF container is too large" }

        return ByteBuffer.allocate(totalSize.toInt()).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(CONTAINER_VERSION.toShort())
            putShort(json.size.toShort())
            putShort(proto.size.toShort())
            putShort(pngs.size.toShort())
            putInt(bitmapBytes.toInt())
            put(json)
            put(proto)
            var offset = 0
            for (png in pngs) {
                putInt(offset)
                putInt(png.size)
                offset += png.size
            }
            for (png in pngs) put(png)
        }.array()
    }

    fun buildTemplateWatch2(spec: MagicWfProjectSpec, hasForeground: Boolean): ByteArray = protobuf {
        message(1) { writeImageElement("002") }
        if (hasForeground && !spec.depthEnabled) message(1) { writeImageElement("003") }
        message(1) { writeTimeElement(spec, if (hasForeground) 4 else 3) }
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
        if (count !in 13..14 || jsonLength > MAX_METADATA_SIZE || protoLength !in 1..MAX_METADATA_SIZE) {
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
            if (offset != cursor || length < pngSignature.size || length > bitmapBytes - cursor) {
                return result.copy(reason = "bad_table_$index")
            }
            if (pngSignature.indices.any { container[bitmapStart + offset + it] != pngSignature[it] }) {
                return result.copy(reason = "bad_png_sig_$index")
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

    private fun ProtoWriter.writeTimeElement(spec: MagicWfProjectSpec, digitStart: Int) {
        val rect = spec.timeRect
        val digits = List(10) { resourceName(digitStart + it) }
        int(1, 1) // Time label.
        int(2, 0)
        message(5) {
            int(1, 0)
            int(2, 16) // LINE_LAYER
            int(13, spec.timeAlign.coerceIn(0, 2))
            message(14) {
                int(1, rect.x)
                int(2, rect.y)
                int(3, rect.width)
                int(4, rect.height)
            }
            message(15) { writeDigitLayer(0, digits, 59) }
            message(15) { writeDigitLayer(1, digits, 60) }
            message(15) { writeSingleResLayer(2, resourceName(digitStart + digits.size)) }
            message(15) { writeDigitLayer(3, digits, 61) }
            message(15) { writeDigitLayer(4, digits, 62) }
        }
    }

    private fun ProtoWriter.writeSingleResLayer(index: Int, name: String) {
        int(1, index)
        int(2, 1) // SINGLE_RES
        message(4) {
            string(1, name)
            origin(2)
        }
    }

    private fun ProtoWriter.writeDigitLayer(index: Int, digits: List<String>, valueType: Int) {
        int(1, index)
        int(2, 2) // SELECTED_RES
        message(5) {
            for (name in digits) string(1, name)
            origin(2)
            int(3, valueType)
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

        fun origin(field: Int) = message(field) {
            int(1, 0)
            int(2, 0)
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

object SyntheticWatchFaceAssets {
    private val digitSegments = intArrayOf(0x3f, 0x06, 0x5b, 0x4f, 0x66, 0x6d, 0x7d, 0x07, 0x7f, 0x6f)
    private const val SAMPLE_TIME = "10:08"

    fun buildAssets(
        spec: MagicWfProjectSpec,
        includeSyntheticForeground: Boolean = spec.depthEnabled || spec.useSyntheticDepthMask || spec.foregroundImagePath != null
    ): MagicWfCompiledAssets {
        val w = spec.widthPx.coerceAtLeast(1)
        val h = spec.heightPx.coerceAtLeast(1)
        val glyphHeight = spec.timeRect.height.coerceIn(1, 64)
        val digitWidth = (glyphHeight * 9 / 16).coerceAtLeast(1)
        val colonWidth = (digitWidth / 2).coerceAtLeast(1)
        val digits = List(10) { buildDigit(it, digitWidth, glyphHeight, spec.fontColorArgb) }
        val colon = buildColon(colonWidth, glyphHeight, spec.fontColorArgb)
        val background = buildBackground(w, h, spec.backdropPreset)
        val clockWidth = digitWidth * 4 + colonWidth
        val clockX = previewClockX(spec, clockWidth).roundToInt()
        val clockY = previewClockY(spec, glyphHeight).roundToInt()
        val foreground = if (includeSyntheticForeground) {
            buildForeground(w, h, clockX + 2.5f * digitWidth + colonWidth, clockY + glyphHeight * 0.64f)
        } else {
            null
        }
        val preview = Raster(w, h, background.pixels.copyOf())
        if (foreground != null && !spec.depthEnabled) preview.composite(foreground)
        var x = clockX
        for (char in SAMPLE_TIME) {
            val glyph = if (char == ':') colon else digits[char - '0']
            preview.composite(glyph, x, clockY)
            x += glyph.width
        }
        if (foreground != null && spec.depthEnabled) preview.composite(foreground)
        return MagicWfCompiledAssets(
            spec, preview.png(), background.png(), foreground?.png(), digits.map { it.png() }, colon.png()
        )
    }

    private fun buildBackground(w: Int, h: Int, preset: BackdropPreset): Raster {
        val (top, bottom) = preset.gradientColors()
        return Raster(w, h).apply {
            for (y in 0 until h) {
                val row = mixColors(top, bottom, y.toFloat() / (h - 1).coerceAtLeast(1))
                for (x in 0 until w) {
                    pixels[y * w + x] = if (x % 24 == 0 || y % 24 == 0) mixColors(row, -1, 0.09f) else row
                }
            }
        }
    }

    private fun buildForeground(w: Int, h: Int, peakX: Float, peakY: Float): Raster =
        Raster(w, h).apply {
            val center = peakX.coerceIn(0f, (w - 1).toFloat())
            val crest = peakY.coerceIn(0f, (h - 1).toFloat())
            val halfWidth = (w * 0.42f).coerceAtLeast(1f)
            for (x in 0 until w) {
                val slope = abs(x - center) / halfWidth
                if (slope > 1f) continue
                val top = (crest + slope * slope * (h - crest)).roundToInt()
                for (y in top until h) {
                    pixels[y * w + x] = if (y - top < 2) 0xf038bda9.toInt() else 0xdc123d48.toInt()
                }
            }
        }

    private fun buildDigit(digit: Int, w: Int, h: Int, color: Int): Raster = Raster(w, h).apply {
        val inset = minOf(w / 4, h / 12)
        val thickness = (w / 7).coerceAtLeast(1)
        val right = w - inset
        val bottom = h - inset
        val middle = h / 2
        val mask = digitSegments[digit]
        if (mask and 0x01 != 0) fill(inset, inset, right, inset + thickness, color)
        if (mask and 0x02 != 0) fill(right - thickness, inset, right, middle + 1, color)
        if (mask and 0x04 != 0) fill(right - thickness, middle, right, bottom, color)
        if (mask and 0x08 != 0) fill(inset, bottom - thickness, right, bottom, color)
        if (mask and 0x10 != 0) fill(inset, middle, inset + thickness, bottom, color)
        if (mask and 0x20 != 0) fill(inset, inset, inset + thickness, middle + 1, color)
        if (mask and 0x40 != 0) {
            val y = middle - thickness / 2
            fill(inset, y, right, y + thickness, color)
        }
    }

    private fun buildColon(w: Int, h: Int, color: Int): Raster = Raster(w, h).apply {
        val size = (w / 3).coerceAtLeast(1)
        val x = (w - size) / 2
        for (centerY in listOf(h / 3, h * 2 / 3)) {
            val y = centerY - size / 2
            fill(x, y, x + size, y + size, color)
        }
    }

    private class Raster(val width: Int, val height: Int, val pixels: IntArray = IntArray(width * height)) {
        fun fill(left: Int, top: Int, right: Int, bottom: Int, color: Int) {
            for (y in top.coerceAtLeast(0) until bottom.coerceAtMost(height)) {
                for (x in left.coerceAtLeast(0) until right.coerceAtMost(width)) pixels[y * width + x] = color
            }
        }

        fun composite(source: Raster, left: Int = 0, top: Int = 0) {
            for (y in 0 until source.height) {
                val targetY = top.toLong() + y
                if (targetY !in 0L until height.toLong()) continue
                for (x in 0 until source.width) {
                    val targetX = left.toLong() + x
                    if (targetX !in 0L until width.toLong()) continue
                    val color = source.pixels[y * source.width + x]
                    val alpha = (color ushr 24) / 255f
                    if (alpha > 0f) {
                        val index = targetY.toInt() * width + targetX.toInt()
                        pixels[index] = mixColors(pixels[index], color, alpha)
                    }
                }
            }
        }

        fun png(): ByteArray {
            val compressed = ByteArrayOutputStream()
            val deflater = Deflater(Deflater.BEST_COMPRESSION)
            try {
                DeflaterOutputStream(compressed, deflater).use { output ->
                    val row = ByteArray(1 + width * 4) // Filter 0, then RGBA samples.
                    for (y in 0 until height) {
                        var index = 1
                        for (x in 0 until width) {
                            val argb = pixels[y * width + x]
                            row[index++] = (argb ushr 16).toByte()
                            row[index++] = (argb ushr 8).toByte()
                            row[index++] = argb.toByte()
                            row[index++] = (argb ushr 24).toByte()
                        }
                        output.write(row)
                    }
                }
            } finally {
                deflater.end()
            }

            val header = ByteBuffer.allocate(13).putInt(width).putInt(height)
                .put(8).put(6).put(0).put(0).put(0).array() // 8-bit RGBA, noninterlaced.
            return ByteArrayOutputStream().apply {
                write(pngSignature)
                writeChunk("IHDR", header)
                writeChunk("IDAT", compressed.toByteArray())
                writeChunk("IEND", byteArrayOf())
            }.toByteArray()
        }
    }

    private fun ByteArrayOutputStream.writeChunk(type: String, data: ByteArray) {
        val name = type.encodeToByteArray()
        val crc = CRC32().apply {
            update(name)
            update(data)
        }
        write(ByteBuffer.allocate(4).putInt(data.size).array())
        write(name)
        write(data)
        write(ByteBuffer.allocate(4).putInt(crc.value.toInt()).array())
    }

    private fun mixColors(from: Int, to: Int, amount: Float): Int {
        fun channel(shift: Int): Int {
            val a = from ushr shift and 0xff
            val b = to ushr shift and 0xff
            return (a + (b - a) * amount).roundToInt()
        }
        return 0xff000000.toInt() or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }
}

internal fun BackdropPreset.gradientColors(): Pair<Int, Int> = when (this) {
    BackdropPreset.OCEAN_NIGHT -> 0xff10213d.toInt() to 0xff206880.toInt()
    BackdropPreset.SUNSET_GLOW -> 0xff331d4b.toInt() to 0xffc66044.toInt()
    BackdropPreset.FOREST_MIST -> 0xff122c2a.toInt() to 0xff547b65.toInt()
    BackdropPreset.CARBON_MINIMAL -> 0xff14171c.toInt() to 0xff373e4a.toInt()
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
