package dev.honorband.companion

import dev.honorband.companion.watchface.BackdropPreset
import dev.honorband.companion.watchface.MagicWfBinaryCompiler
import dev.honorband.companion.watchface.MagicWfProjectSpec
import dev.honorband.companion.watchface.RectSpec
import dev.honorband.companion.watchface.SyntheticWatchFaceAssets
import dev.honorband.companion.watchface.WatchFaceFontStyle
import dev.honorband.companion.watchface.WatchFaceProjectConfigCodec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Inflater

class Phase2MagicWfCompilerTest {
    private val defaultSpec = MagicWfProjectSpec("phase2", "Test Face", "20261127091533012")

    @Test
    fun syntheticContainerVerifiesAndPreservesBitmapOrder() {
        for (hasForeground in listOf(false, true)) {
            val spec = if (hasForeground) {
                defaultSpec.copy(depthEnabled = true, timeRect = RectSpec(0, 358, 286, 70), blurRadius = 35)
            } else {
                defaultSpec
            }
            val assets = SyntheticWatchFaceAssets.buildAssets(spec)
            val container = MagicWfBinaryCompiler.compile(assets)
            val verified = MagicWfBinaryCompiler.parseAndVerify(container)
            assertTrue(verified.reason, verified.ok)
            assertEquals(if (hasForeground) 14 else 13, verified.bitmapCount)
            assertTrue(verified.protoLength > 0)
            val json = container.decodeToString(12, 12 + verified.jsonLength, throwOnInvalidSequence = true)
            val blur = if (hasForeground) 25 else 0
            val location = if (hasForeground) "BOTTOM" else "TOP"
            assertEquals(
                """{"blur":$blur,"dataType":0,"depth":$hasForeground,"fontColor":"color_white","isAutoChecked":false,"isCrop":$hasForeground,"screenWidth":286,"timeFont":"HonorDigits_Round","timeLocation":"$location"}""",
                json
            )
            val expected = listOf(assets.previewPng, assets.bgPng) + listOfNotNull(assets.foregroundPng) +
                assets.digitPngs + listOf(assets.colonPng)
            assertEquals(expected.sumOf { it.size }, verified.totalBitmapBytes)
            val tableStart = 12 + verified.jsonLength + verified.protoLength
            val pngStart = tableStart + verified.bitmapCount * 8
            val buffer = ByteBuffer.wrap(container).order(ByteOrder.LITTLE_ENDIAN)
            for ((index, png) in expected.withIndex()) {
                val offset = buffer.getInt(tableStart + index * 8)
                val length = buffer.getInt(tableStart + index * 8 + 4)
                assertArrayEquals(png, container.copyOfRange(pngStart + offset, pngStart + offset + length))
            }
        }
    }

    @Test
    fun verifierRejectsInvalidBitmapBoundsAndSignatures() {
        val assets = SyntheticWatchFaceAssets.buildAssets(defaultSpec)
        val container = MagicWfBinaryCompiler.compile(assets)
        val verified = MagicWfBinaryCompiler.parseAndVerify(container)
        val tableStart = 12 + verified.jsonLength + verified.protoLength

        fun withInt(offset: Int, value: Int): ByteArray = container.copyOf().also {
            ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(offset, value)
        }

        assertFalse(MagicWfBinaryCompiler.parseAndVerify(container.copyOf(container.size - 1)).ok)
        assertFalse(MagicWfBinaryCompiler.parseAndVerify(withInt(8, -1)).ok)
        assertFalse(MagicWfBinaryCompiler.parseAndVerify(withInt(tableStart, 1)).ok)
        assertFalse(MagicWfBinaryCompiler.parseAndVerify(withInt(tableStart + 4, Int.MAX_VALUE)).ok)
        val badPng = container.copyOf().apply { this[tableStart + verified.bitmapCount * 8] = 0 }
        assertFalse(MagicWfBinaryCompiler.parseAndVerify(badPng).ok)
    }

    @Test
    fun syntheticAssetsDecodeAsPngAndPreviewShowsDepthOcclusion() {
        val spec = defaultSpec.copy(useSyntheticDepthMask = true, timeRect = RectSpec(0, 358, 286, 70))
        val behind = SyntheticWatchFaceAssets.buildAssets(spec)
        val inFront = SyntheticWatchFaceAssets.buildAssets(spec.copy(depthEnabled = true))
        val foregroundPng = requireNotNull(behind.foregroundPng)
        assertArrayEquals(foregroundPng, inFront.foregroundPng)
        val foreground = readPng(foregroundPng)
        assertEquals(spec.widthPx, foreground.width)
        assertEquals(spec.heightPx, foreground.height)
        assertEquals(0, foreground.getRGB(0, 0) ushr 24)
        assertTrue(foreground.getRGB(spec.widthPx / 2, spec.heightPx - 1) ushr 24 in 1..254)

        val digits = behind.digitPngs.map(::readPng)
        assertEquals(1, digits.map { it.width to it.height }.distinct().size)
        assertEquals(digits.first().height, readPng(behind.colonPng).height)
        assertFalse(behind.previewPng.contentEquals(inFront.previewPng))
    }

    @Test
    fun templateEncodesD2FreeRectangleAndSignedCoordinates() {
        fun assertRectangle(rect: RectSpec) {
            val spec = defaultSpec.copy(timeRect = rect, timeAlign = 9)
            val template = template(spec, hasForeground = false)
            val line = template.messages(1).last().message(5)
            val encodedRect = line.message(14)
            assertEquals(16, line.int(2))
            assertEquals(2, line.int(13))
            assertEquals(rect, RectSpec(encodedRect.int(1), encodedRect.int(2), encodedRect.int(3), encodedRect.int(4)))
        }

        assertRectangle(RectSpec(16, 92, 254, 70))
        assertRectangle(RectSpec(-16, -92, 254, 70))
    }

    @Test
    fun templateKeepsBatchDElementOrderAndGlyphReferences() {
        assertTemplateLayers(false, false, listOf("002", "time"))
        assertTemplateLayers(false, true, listOf("002", "time"))
        assertTemplateLayers(true, false, listOf("002", "003", "time"))
        assertTemplateLayers(true, true, listOf("002", "time", "003"))
    }

    @Test
    fun titlesTruncateAtUtf8BoundariesAndBlankTitlesUseDefaults() {
        val title = "荣耀表盘测试甲乙丙"
        val template = template(defaultSpec.copy(title = title), hasForeground = false)
        for (field in 2..3) {
            val bytes = template.bytes(field).single()
            assertTrue(bytes.size <= 19)
            assertEquals("荣耀表盘测试", bytes.decodeToString(throwOnInvalidSequence = true))
        }
        val fullBudget = template(defaultSpec.copy(title = "A$title"), hasForeground = false)
        assertEquals(19, fullBudget.bytes(2).single().size)
        assertEquals("A荣耀表盘测试", fullBudget.strings(2).single())

        val blank = template(defaultSpec.copy(title = " \n "), hasForeground = false)
        assertEquals("Magic Watch Face", blank.strings(2).single())
        assertEquals("魔法表盘", blank.strings(3).single())
    }

    @Test
    fun projectConfigRoundTripsEveryFieldAndGeneratesSlotName() {
        val spec = defaultSpec.copy(
            projectId = "a-123_中文",
            title = "Test \"face\"\n\r\t\u0000 😀",
            widthPx = 200,
            heightPx = 320,
            timeRect = RectSpec(-1, 200, 199, 33),
            timeAlign = 2,
            fontStyle = WatchFaceFontStyle.CONDENSED_BOLD,
            customFontPath = "C:\\Faces\\font.ttf",
            fontScaleSp = 41.25f,
            fontColorArgb = 0xcf102030.toInt(),
            backdropPreset = BackdropPreset.FOREST_MIST,
            bgImagePath = "/photos/bg.png",
            foregroundImagePath = "/photos/fg.png",
            depthEnabled = true,
            useSyntheticDepthMask = true,
            blurRadius = 8,
            showShadow = false
        )
        val encoded = WatchFaceProjectConfigCodec.encode(spec)
        assertEquals(spec, WatchFaceProjectConfigCodec.decode(encoded))
        assertEquals(encoded, WatchFaceProjectConfigCodec.encode(spec.copy()))
        assertEquals(defaultSpec, WatchFaceProjectConfigCodec.decode(WatchFaceProjectConfigCodec.encode(defaultSpec)))
        val slot = WatchFaceProjectConfigCodec.generateSlotName(1_795_747_200_123L)
        assertTrue(slot.matches(Regex("[0-9]{17}")))
        assertTrue(slot.endsWith("123"))
    }

    @Test
    fun projectConfigRejectsMalformedOrWronglyTypedInput() {
        val required = """"projectId":"phase2","title":"Test Face","slotName":"20261127091533012""""
        assertEquals(defaultSpec, WatchFaceProjectConfigCodec.decode("{$required}"))
        for (json in listOf(
            "",
            "{}",
            "{$required,}",
            "{$required} unparsed",
            """{$required,"widthPx":0286}""",
            """{$required,"timeRect":{"x":1,"y":2,"width":3}}""",
            """{$required,"fg": "\u000X"}""",
            """{$required,"depthEnabled":"true"}""",
            """{$required,"fontStyle":"UNKNOWN"}""",
            """{$required,"fontScaleSp":9e999}""",
            """{$required,"blurRadius":null}"""
        )) {
            assertNull(json, WatchFaceProjectConfigCodec.decode(json))
        }
    }

    private fun assertTemplateLayers(hasForeground: Boolean, depth: Boolean, order: List<String>) {
        val elements = template(defaultSpec.copy(depthEnabled = depth), hasForeground).messages(1)
        val actualOrder = elements.map { element ->
            assertEquals(0, element.int(2))
            if (element.int(1) == 1) {
                "time"
            } else {
                assertEquals(0, element.int(1))
                val layer = element.message(5)
                assertEquals(0, layer.int(1))
                assertSingleRes(layer)
            }
        }
        assertEquals(order, actualOrder)

        val line = elements.single { it.int(1) == 1 }.message(5)
        assertEquals(1, line.int(13))
        val layers = line.messages(15)
        assertEquals((0..4).toList(), layers.map { it.int(1) })
        val start = if (hasForeground) 4 else 3
        val digits = (start until start + 10).map { it.toString().padStart(3, '0') }
        assertEquals(if (hasForeground) "014" else "013", assertSingleRes(layers[2]))
        for ((index, valueType) in mapOf(0 to 59, 1 to 60, 3 to 61, 4 to 62)) {
            assertEquals(2, layers[index].int(2))
            val selected = layers[index].message(5)
            assertEquals(digits, selected.strings(1))
            assertEquals(valueType, selected.int(3))
            assertOrigin(selected.message(2))
        }
    }

    private fun assertSingleRes(layer: ProtoMessage): String {
        assertEquals(1, layer.int(2))
        val single = layer.message(4)
        assertOrigin(single.message(2))
        return single.strings(1).single()
    }

    private fun assertOrigin(point: ProtoMessage) {
        assertEquals(0, point.int(1))
        assertEquals(0, point.int(2))
    }

    private fun template(spec: MagicWfProjectSpec, hasForeground: Boolean): ProtoMessage =
        ProtoMessage(MagicWfBinaryCompiler.buildTemplateWatch2(spec, hasForeground))

    private fun readPng(bytes: ByteArray): DecodedPng {
        val signature = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
        require(bytes.size >= signature.size && bytes.copyOfRange(0, signature.size).contentEquals(signature)) {
            "Invalid PNG signature"
        }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        buffer.position(signature.size)
        val compressed = ByteArrayOutputStream()
        var width = 0
        var height = 0
        while (true) {
            require(buffer.remaining() >= 12) { "Missing or truncated PNG chunk" }
            val length = buffer.getInt()
            require(length in 0..(buffer.remaining() - 8)) { "Invalid PNG chunk length" }
            val typeBytes = ByteArray(4).also { buffer.get(it) }
            val data = ByteArray(length).also { buffer.get(it) }
            val type = typeBytes.decodeToString()
            val crc = CRC32().apply {
                update(typeBytes)
                update(data)
            }
            require(crc.value.toInt() == buffer.getInt()) { "Invalid $type CRC" }
            require(width != 0 || type == "IHDR") { "PNG must start with IHDR" }
            when (type) {
                "IHDR" -> {
                    require(width == 0 && length == 13) { "Invalid IHDR" }
                    val header = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
                    width = header.getInt()
                    height = header.getInt()
                    require(width > 0 && height > 0) { "Invalid PNG dimensions" }
                    require(header.get().toInt() == 8 && header.get().toInt() == 6) { "Expected 8-bit RGBA PNG" }
                    repeat(3) {
                        require(header.get().toInt() == 0) { "Unsupported PNG compression, filter, or interlace method" }
                    }
                }
                "IDAT" -> compressed.write(data)
                "IEND" -> {
                    require(length == 0 && !buffer.hasRemaining()) { "Invalid IEND" }
                    break
                }
            }
        }

        val rowSize = width * 4L + 1
        require(rowSize <= Int.MAX_VALUE / height) { "PNG scanlines are too large" }
        val stride = rowSize.toInt()
        val scanlines = ByteArray(stride * height)
        val inflater = Inflater()
        try {
            inflater.setInput(compressed.toByteArray())
            var offset = 0
            while (offset < scanlines.size && !inflater.finished()) {
                val count = inflater.inflate(scanlines, offset, scanlines.size - offset)
                require(count > 0) { "Incomplete PNG image data" }
                offset += count
            }
            require(offset == scanlines.size && inflater.inflate(ByteArray(1)) == 0 &&
                inflater.finished() && inflater.remaining == 0) { "Invalid PNG image data length" }
        } finally {
            inflater.end()
        }

        val rgba = ByteArray((stride - 1) * height)
        for (y in 0 until height) {
            val start = y * stride
            require(scanlines[start].toInt() == 0) { "Unsupported PNG scanline filter" }
            scanlines.copyInto(rgba, y * (stride - 1), start + 1, start + stride)
        }
        return DecodedPng(width, height, rgba)
    }

    private class DecodedPng(val width: Int, val height: Int, val rgba: ByteArray) {
        fun getRGB(x: Int, y: Int): Int {
            val offset = (y * width + x) * 4
            val r = rgba[offset].toInt() and 0xff
            val g = rgba[offset + 1].toInt() and 0xff
            val b = rgba[offset + 2].toInt() and 0xff
            val a = rgba[offset + 3].toInt() and 0xff
            return (a shl 24) or (r shl 16) or (g shl 8) or b
        }
    }

    private class ProtoMessage(input: ByteArray) {
        private val integers = mutableMapOf<Int, MutableList<Long>>()
        private val payloads = mutableMapOf<Int, MutableList<ByteArray>>()

        init {
            val buffer = ByteBuffer.wrap(input)
            while (buffer.hasRemaining()) {
                val tag = buffer.varint().toInt()
                val field = tag ushr 3
                when (tag and 7) {
                    0 -> integers.getOrPut(field, ::mutableListOf).add(buffer.varint())
                    2 -> {
                        val size = buffer.varint().toInt()
                        require(size in 0..buffer.remaining())
                        val data = ByteArray(size).also { buffer.get(it) }
                        payloads.getOrPut(field, ::mutableListOf).add(data)
                    }
                    else -> error("Unexpected protobuf wire type")
                }
            }
        }

        fun int(field: Int): Int = integers.getValue(field).single().toInt()
        fun bytes(field: Int): List<ByteArray> = payloads.getValue(field)
        fun message(field: Int): ProtoMessage = messages(field).single()
        fun messages(field: Int): List<ProtoMessage> = bytes(field).map(::ProtoMessage)
        fun strings(field: Int): List<String> = bytes(field).map { it.decodeToString(throwOnInvalidSequence = true) }

        private fun ByteBuffer.varint(): Long {
            var value = 0L
            for (shift in 0..63 step 7) {
                val byte = get().toInt() and 0xff
                value = value or ((byte and 0x7f).toLong() shl shift)
                if (byte and 0x80 == 0) return value
            }
            error("Invalid protobuf varint")
        }
    }
}
