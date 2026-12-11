package com.thrall.band

import com.thrall.band.watchface.BackdropPreset
import com.thrall.band.watchface.MagicWfBinaryCompiler
import com.thrall.band.watchface.MagicWfBitmap
import com.thrall.band.watchface.MagicWfPixelCodec
import com.thrall.band.watchface.MagicWfProjectSpec
import com.thrall.band.watchface.MagicWfStyledNumberAssets
import com.thrall.band.watchface.MagicWfWidgetAssets
import com.thrall.band.watchface.RectSpec
import com.thrall.band.watchface.SyntheticWatchFaceAssets
import com.thrall.band.watchface.WatchFaceFontStyle
import com.thrall.band.watchface.WatchFaceMetric
import com.thrall.band.watchface.WatchFaceProjectConfigCodec
import com.thrall.band.watchface.WatchFaceWidgetSpec
import com.thrall.band.watchface.binding
import com.thrall.band.watchface.clampControlOrigin
import com.thrall.band.watchface.parseWatchFaceColor
import com.thrall.band.watchface.watchFaceColorHex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Phase2MagicWfCompilerTest {
    private val defaultSpec = MagicWfProjectSpec("phase2", "Test Face", "20261127091533012")

    @Test
    fun clockWeightDefaultsForOldProjectsAndPersistsWithinSupportedBounds() {
        val legacy = """{"projectId":"phase2","title":"Test Face","slotName":"slot"}"""
        assertEquals(0, WatchFaceProjectConfigCodec.decode(legacy)?.fontWeightOffset)
        for (offset in -3..3) {
            val spec = defaultSpec.copy(fontWeightOffset = offset)
            assertEquals(spec, WatchFaceProjectConfigCodec.decode(WatchFaceProjectConfigCodec.encode(spec)))
        }
        val encoded = WatchFaceProjectConfigCodec.encode(defaultSpec).replace("\"fontWeightOffset\":0", "\"fontWeightOffset\":100")
        assertEquals(3, WatchFaceProjectConfigCodec.decode(encoded)?.fontWeightOffset)
    }

    @Test
    fun widgetCustomFontRoundTripsAndControlCoordinatesClampWithinCanvas() {
        val withCustomWidgetFont = defaultSpec.withWidget(
            WatchFaceMetric.STEPS,
            WatchFaceWidgetSpec(
                enabled = true,
                rect = RectSpec(24, 300, 120, 32),
                fontStyle = WatchFaceFontStyle.MONO_TECH,
                colorArgb = 0xFF65E0C0.toInt(),
                customFontPath = "/tmp/watchface/widget_steps.ttf",
                sizePx = 50
            )
        )
        val decoded = WatchFaceProjectConfigCodec.decode(WatchFaceProjectConfigCodec.encode(withCustomWidgetFont))
        assertEquals(withCustomWidgetFont, decoded)
        assertEquals("/tmp/watchface/widget_steps.ttf", decoded?.widget(WatchFaceMetric.STEPS)?.customFontPath)
        assertEquals(50, decoded?.widget(WatchFaceMetric.STEPS)?.sizePx)
        val percentProject = WatchFaceProjectConfigCodec.encode(withCustomWidgetFont)
            .replace(""""sizePx":50""", """"sizePercent":150""")
        assertEquals(withCustomWidgetFont, WatchFaceProjectConfigCodec.decode(percentProject))

        // Legacy JSON without customFontPath decodes with null customFontPath.
        val legacyWidgetJson = WatchFaceProjectConfigCodec.encode(withCustomWidgetFont)
            .replace(""","customFontPath":"/tmp/watchface/widget_steps.ttf"""", "")
        assertNull(WatchFaceProjectConfigCodec.decode(legacyWidgetJson)?.widget(WatchFaceMetric.STEPS)?.customFontPath)

        assertEquals(0 to 0, clampControlOrigin(-10, -25, 100, 40, 286, 482))
        assertEquals(186 to 442, clampControlOrigin(400, 999, 100, 40, 286, 482))
        assertEquals(42 to 180, clampControlOrigin(42, 180, 100, 40, 286, 482))
    }

    @Test
    fun builtInClockStylesRoundTripWithTheSameWidgetSettings() {
        val styles = WatchFaceFontStyle.entries
        assertEquals(10, styles.size)
        assertEquals(10, styles.map { it.label }.distinct().size)
        val metric = WatchFaceMetric.HEART_RATE
        val base = defaultSpec.withWidget(metric, WatchFaceWidgetSpec(true, RectSpec(40, 210, 120, 32)))
        for (style in styles) {
            val spec = base.copy(fontStyle = style)
            assertEquals(spec, WatchFaceProjectConfigCodec.decode(WatchFaceProjectConfigCodec.encode(spec)))
        }
    }

    @Test
    fun sixWidgetsCompileAsIndependentContainersWithDynamicResources() {
        val metrics = listOf(
            WatchFaceMetric.STEPS,
            WatchFaceMetric.BATTERY,
            WatchFaceMetric.HEART_RATE,
            WatchFaceMetric.WEATHER,
            WatchFaceMetric.CALORIES,
            WatchFaceMetric.MOON_PHASE
        )
        val iconCounts = listOf(1, 22, 1, 28, 1, 8)
        val icons = metrics.zip(iconCounts).toMap()
        val bitmap = MagicWfBitmap(1, 1, intArrayOf(-1))
        val assets = SyntheticWatchFaceAssets.buildAssets(defaultSpec).copy(
            spec = defaultSpec.copy(widgets = metrics.associateWith {
                WatchFaceWidgetSpec(true, RectSpec(5 + it.ordinal * 13, 190 + it.ordinal * 20, 90, 26))
            }),
            widgets = MagicWfWidgetAssets(
                digits = List(10) { bitmap },
                icons = icons.mapValues { (_, count) -> List(count) { bitmap } },
                suffixes = mapOf(WatchFaceMetric.WEATHER to bitmap, WatchFaceMetric.BATTERY to bitmap),
                placeholder = bitmap,
                minus = bitmap
            )
        )
        val container = MagicWfBinaryCompiler.compile(assets)
        val verified = MagicWfBinaryCompiler.parseAndVerify(container)
        assertTrue(verified.reason, verified.ok)
        assertEquals(13 + 10 + iconCounts.sum() + 4, verified.bitmapCount)
        fun widgetElement(bytes: ByteArray, info: com.thrall.band.watchface.MagicWfVerifyResult): ProtoMessage {
            val start = 12 + info.jsonLength
            return ProtoMessage(bytes.copyOfRange(start, start + info.protoLength))
                .messages(1).single { it.int(1) == 3 }
        }
        val widgets = widgetElement(container, verified).messages(8)
        assertEquals((0..5).toList(), widgets.map { it.int(1) })
        assertEquals(listOf(10, 17, 11, 21, 12, 21), widgets.map { it.int(8) })
        for ((index, widget) in widgets.withIndex()) {
            val line = widget.message(6)
            val rect = line.message(14)
            assertEquals(16, line.int(2))
            assertEquals(
                assets.spec.widget(metrics[index]).rect,
                RectSpec(rect.int(1), rect.int(2), rect.int(3), rect.int(4))
            )
            val layers = line.messages(15)
            val iconId = listOf(null, 243, null, 248, null, 116)[index]
            val resourceNames = if (iconId == null) listOf(assertSingleRes(layers[0])) else {
                val selected = layers[0].message(5)
                assertEquals(iconId, selected.int(3))
                selected.strings(1)
            }
            assertEquals(iconCounts[index], resourceNames.size)
            assertTrue(resourceNames.all { it.toInt() in 14..verified.bitmapCount })
            val numberId = listOf(0, 9, 0, 4, 1, null)[index]
            if (numberId == null) {
                assertEquals(1, layers.size)
            } else {
                val combined = layers[1].message(6)
                assertEquals(3, layers[1].int(2))
                assertEquals(numberId, combined.int(5))
                assertEquals((14..23).map { "0$it" }, combined.strings(1))
                if (metrics[index] == WatchFaceMetric.WEATHER) {
                    assertEquals(listOf("025"), combined.strings(6))
                }
            }
        }
        val original = assets.spec.widget(WatchFaceMetric.HEART_RATE)
        val editedSpec = assets.spec.withWidget(WatchFaceMetric.HEART_RATE, original.copy(enabled = false))
        val second = MagicWfBinaryCompiler.compile(assets.copy(spec = editedSpec))
        assertEquals(listOf(10, 17, 21, 12, 21),
            widgetElement(second, MagicWfBinaryCompiler.parseAndVerify(second)).messages(8).map { it.int(8) })
    }

    @Test
    fun savedProjectsKeepDisabledWidgetLocationsAndAcceptHexColors() {
        val rect = RectSpec(149, 317, 110, 31)
        val project = defaultSpec.withWidget(WatchFaceMetric.WEATHER, WatchFaceWidgetSpec(false, rect))
            .withWidget(
                WatchFaceMetric.STEPS,
                WatchFaceWidgetSpec(true, RectSpec(3, 41, 111, 32), WatchFaceFontStyle.MONO_TECH, 0xFF65E0C0.toInt())
            )
            .withWidget(WatchFaceMetric.DATE, WatchFaceWidgetSpec(true, RectSpec(20, 150, 50, 30)))
        val decoded = WatchFaceProjectConfigCodec.decode(WatchFaceProjectConfigCodec.encode(project))
        assertEquals(project, decoded)
        assertEquals(WatchFaceFontStyle.NORMAL, decoded?.widget(WatchFaceMetric.DATE)?.fontStyle)
        assertNull(decoded?.widget(WatchFaceMetric.DATE)?.colorArgb)
        assertEquals(defaultSpec.fontColorArgb, decoded?.widget(WatchFaceMetric.DATE)?.resolvedColor(defaultSpec.fontColorArgb))
        assertEquals(0xFF65E0C0.toInt(), decoded?.widget(WatchFaceMetric.STEPS)?.resolvedColor(defaultSpec.fontColorArgb))

        val legacyWidgetJson = """{"projectId":"phase2","title":"Test Face","slotName":"slot","widgets":{"DATE":{"enabled":true,"rect":{"x":12,"y":88,"width":48,"height":28}}}}"""
        val upgraded = requireNotNull(WatchFaceProjectConfigCodec.decode(legacyWidgetJson))
        assertEquals(WatchFaceFontStyle.NORMAL, upgraded.widget(WatchFaceMetric.DATE).fontStyle)
        assertNull(upgraded.widget(WatchFaceMetric.DATE).sizePx)
        assertNull(upgraded.widget(WatchFaceMetric.DATE).colorArgb)

        val legacy = WatchFaceProjectConfigCodec.decode("""{"projectId":"phase2","title":"Test Face","slotName":"slot"}""")
        assertEquals(emptyMap<WatchFaceMetric, WatchFaceWidgetSpec>(), legacy?.widgets)
        val color = 0xff42a1de.toInt()
        assertEquals(color, parseWatchFaceColor(" #42a1de "))
        assertEquals(color, parseWatchFaceColor("42A1DE"))
        assertEquals("#42A1DE", watchFaceColorHex(color))
        assertNull(parseWatchFaceColor("#42A1D"))
        assertNull(parseWatchFaceColor("#nothex"))
    }

    @Test
    fun dateMonthWeekdayWidgetsAndDistinctStyledNumbersCompileCorrectly() {
        val bitmap = MagicWfBitmap(1, 1, intArrayOf(-1))
        val sharedStyle = MagicWfStyledNumberAssets(digits = List(10) { bitmap })
        val customDateStyle = MagicWfStyledNumberAssets(digits = List(10) { MagicWfBitmap(1, 1, intArrayOf(-2)) })
        val spec = defaultSpec.copy(
            widgets = mapOf(
                WatchFaceMetric.STEPS to WatchFaceWidgetSpec(true, RectSpec(10, 180, 90, 26)),
                WatchFaceMetric.CALORIES to WatchFaceWidgetSpec(true, RectSpec(10, 210, 90, 26)),
                WatchFaceMetric.DATE to WatchFaceWidgetSpec(
                    true, RectSpec(10, 240, 50, 26), WatchFaceFontStyle.SERIF_EDITORIAL, 0xFF71CAFF.toInt()
                ),
                WatchFaceMetric.MONTH to WatchFaceWidgetSpec(true, RectSpec(70, 240, 50, 26)),
                WatchFaceMetric.WEEKDAY_CN to WatchFaceWidgetSpec(true, RectSpec(10, 270, 70, 26)),
                WatchFaceMetric.WEEKDAY_EN to WatchFaceWidgetSpec(true, RectSpec(90, 270, 70, 26))
            )
        )
        val assets = SyntheticWatchFaceAssets.buildAssets(defaultSpec).copy(
            spec = spec,
            widgets = MagicWfWidgetAssets(
                icons = mapOf(
                    WatchFaceMetric.STEPS to listOf(bitmap),
                    WatchFaceMetric.CALORIES to listOf(bitmap)
                ),
                styledNumbers = mapOf(
                    WatchFaceMetric.STEPS to sharedStyle,
                    WatchFaceMetric.CALORIES to sharedStyle,
                    WatchFaceMetric.DATE to customDateStyle
                ),
                textOptions = mapOf(
                    WatchFaceMetric.MONTH to List(13) { bitmap },
                    WatchFaceMetric.WEEKDAY_CN to List(8) { bitmap },
                    WatchFaceMetric.WEEKDAY_EN to List(8) { bitmap }
                )
            )
        )
        val container = MagicWfBinaryCompiler.compile(assets)
        val verified = MagicWfBinaryCompiler.parseAndVerify(container)
        assertTrue(verified.reason, verified.ok)
        // The month has a fallback bitmap plus twelve individually selectable months.
        assertEquals(64, verified.bitmapCount)

        val protoStart = 12 + verified.jsonLength
        val widgets = ProtoMessage(container.copyOfRange(protoStart, protoStart + verified.protoLength))
            .messages(1).single { it.int(1) == 3 }.messages(8)
        assertEquals(6, widgets.size)

        // Check STEPS & CALORIES share the same 10 digit IDs while DATE gets its own 10 digit IDs.
        val stepsDigits = widgets[0].message(6).messages(15)[1].message(6).strings(1)
        val caloriesDigits = widgets[1].message(6).messages(15)[1].message(6).strings(1)
        assertEquals(stepsDigits, caloriesDigits)

        val dateWidget = widgets[2]
        assertNull(dateWidget.optionalInt(8))
        val dateLayers = dateWidget.message(6).messages(15)
        assertEquals(1, dateLayers.size)
        assertEquals(3, dateLayers[0].int(2))
        val dateCombined = dateLayers[0].message(6)
        assertEquals(17, dateCombined.int(5))
        assertFalse(dateCombined.strings(1) == stepsDigits)

        val monthWidget = widgets[3]
        assertNull(monthWidget.optionalInt(8))
        val monthSelected = monthWidget.message(6).messages(15).single().message(5)
        assertEquals(51, monthSelected.int(3))
        assertEquals(13, monthSelected.strings(1).size)
        assertEquals(listOf("01", "01", "02", "03", "04", "05", "06", "07", "08", "09", "10", "11", "12"),
            WatchFaceMetric.MONTH.binding.textOptions)

        val cnSelected = widgets[4].message(6).messages(15).single().message(5)
        assertEquals(52, cnSelected.int(3))
        assertEquals(8, cnSelected.strings(1).size)

        val enSelected = widgets[5].message(6).messages(15).single().message(5)
        assertEquals(52, enSelected.int(3))
        assertEquals(8, enSelected.strings(1).size)
    }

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
            val expected = (listOf(assets.preview, assets.background) + listOfNotNull(assets.foreground) +
                assets.digits + listOf(assets.colon)).map(MagicWfPixelCodec::encode)
            assertEquals(expected.sumOf { it.size }, verified.totalBitmapBytes)
            val tableStart = 12 + verified.jsonLength + verified.protoLength
            val pngStart = tableStart + verified.bitmapCount * 8
            val buffer = ByteBuffer.wrap(container).order(ByteOrder.LITTLE_ENDIAN)
            for ((index, bitmap) in expected.withIndex()) {
                val offset = buffer.getInt(tableStart + index * 8)
                val length = buffer.getInt(tableStart + index * 8 + 4)
                assertArrayEquals(bitmap, container.copyOfRange(pngStart + offset, pngStart + offset + length))
            }
        }
    }

    @Test
    fun verifierRejectsInvalidBitmapBoundsAndHeaders() {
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
        val badBitmap = container.copyOf().apply { this[tableStart + verified.bitmapCount * 8] = 0 }
        assertFalse(MagicWfBinaryCompiler.parseAndVerify(badBitmap).ok)
    }

    @Test
    fun targetBitmapHasPremultipliedBgraPixelsAndCompressesRuns() {
        val opaque = 0xffff4001.toInt()
        val translucent = 0x80804020.toInt()
        val pixels = MagicWfBitmap(6, 1, intArrayOf(opaque, opaque, translucent, translucent, translucent, 0))
        val encoded = MagicWfPixelCodec.encode(pixels)
        val expected = "45 23 88 88 06 00 01 00 01 40 FF FF 01 40 FF FF 89 67 45 23 10 20 40 80 03 00 00 00 00 00 00 00"
            .split(' ').map { it.toInt(16).toByte() }.toByteArray()
        assertArrayEquals(expected, encoded)
        assertTrue(MagicWfPixelCodec.isValid(encoded, 0, encoded.size))
        encoded[24] = 4 // The declared run would exceed the six-pixel image.
        assertFalse(MagicWfPixelCodec.isValid(encoded, 0, encoded.size))
    }

    @Test
    fun syntheticResourcesPreserveAlphaAndPreviewShowsDepthOcclusion() {
        val spec = defaultSpec.copy(useSyntheticDepthMask = true, timeRect = RectSpec(0, 358, 286, 70))
        val behind = SyntheticWatchFaceAssets.buildAssets(spec)
        val inFront = SyntheticWatchFaceAssets.buildAssets(spec.copy(depthEnabled = true))
        val foreground = requireNotNull(behind.foreground)
        assertArrayEquals(foreground.argb, requireNotNull(inFront.foreground).argb)
        assertEquals(spec.widthPx, foreground.width)
        assertEquals(spec.heightPx, foreground.height)
        assertEquals(0, foreground.argb[0] ushr 24)
        assertTrue(foreground.argb[foreground.argb.size - spec.widthPx / 2] ushr 24 in 1..254)

        val digits = behind.digits
        assertEquals(1, digits.map { it.width to it.height }.distinct().size)
        assertEquals(digits.first().height, behind.colon.height)
        assertFalse(behind.preview.argb.contentEquals(inFront.preview.argb))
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
        val clockResources = (start until start + 11).map { it.toString().padStart(3, '0') }
        assertEquals(if (hasForeground) "014" else "013", assertSingleRes(layers[2]))
        for ((index, valueType) in mapOf(0 to 59, 1 to 60, 3 to 61, 4 to 62)) {
            assertEquals(2, layers[index].int(2))
            val selected = layers[index].message(5)
            assertEquals(clockResources, selected.strings(1))
            assertEquals(valueType, selected.int(3))
            assertOrigin(selected.message(2))
            assertOrigin(selected.message(5))
        }
        assertOrigin(layers[2].message(4).message(4))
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
        fun optionalInt(field: Int): Int? = integers[field]?.singleOrNull()?.toInt()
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
