package com.thrall.band.watchface

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

data class RectSpec(val x: Int, val y: Int, val width: Int, val height: Int)

enum class WatchFaceFontStyle(val label: String) {
    NORMAL("正常"),
    ROUND_SANS("圆体"),
    SERIF_EDITORIAL("衬线"),
    MONO_TECH("等宽"),
    CONDENSED_BOLD("紧凑"),
    ITALIC("斜体"),
    HEAVY("粗黑"),
    LIGHT("细线"),
    HANDWRITTEN("手写"),
    OUTLINE("描边")
}

enum class BackdropPreset { OCEAN_NIGHT, SUNSET_GLOW, FOREST_MIST, CARBON_MINIMAL }

internal val defaultWatchFaceGradient = 0xff10213d.toInt() to 0xff206880.toInt()
internal val clockWeightRange = -3..3
private val legacyWidgetSizePercentRange = 50..200

internal fun defaultWidgetHeightPx(widthPx: Int, heightPx: Int): Int =
    minOf(WatchFaceMetric.STEPS.defaultRect(widthPx, heightPx).height, widthPx / 8).coerceAtLeast(1)

internal fun widgetHeightRangePx(widthPx: Int, heightPx: Int): IntRange {
    val defaultHeight = defaultWidgetHeightPx(widthPx, heightPx)
    val minHeight = (defaultHeight + 1) / 2
    return minHeight..minOf(2 * defaultHeight, heightPx.coerceAtLeast(minHeight))
}

enum class WatchFaceMetric(val label: String) {
    STEPS("步数"),
    BATTERY("电量"),
    HEART_RATE("心率"),
    WEATHER("天气"),
    CALORIES("热量"),
    MOON_PHASE("月相"),
    DATE("日期"),
    MONTH("月份"),
    WEEKDAY_CN("中文星期"),
    WEEKDAY_EN("英文星期");

    fun defaultRect(canvasWidth: Int, canvasHeight: Int): RectSpec {
        val width = (canvasWidth * 42 / 100).coerceAtLeast(1)
        val height = (canvasHeight * 7 / 100).coerceAtLeast(1)
        val x = (canvasWidth * (8 + (ordinal % 2) * 48) / 100).coerceIn(0, (canvasWidth - width).coerceAtLeast(0))
        val y = (canvasHeight * (40 + (ordinal / 2) * 12) / 100).coerceIn(0, (canvasHeight - height).coerceAtLeast(0))
        return RectSpec(x, y, width, height)
    }
}

data class WatchFaceWidgetSpec(
    val enabled: Boolean,
    val rect: RectSpec,
    val fontStyle: WatchFaceFontStyle = WatchFaceFontStyle.NORMAL,
    val colorArgb: Int? = null,
    val customFontPath: String? = null,
    val sizePx: Int? = null
) {
    fun resolvedColor(clockColorArgb: Int): Int = colorArgb ?: clockColorArgb
}

internal fun clampControlOrigin(
    x: Int,
    y: Int,
    controlWidth: Int,
    controlHeight: Int,
    canvasWidth: Int,
    canvasHeight: Int
): Pair<Int, Int> {
    val maxX = (canvasWidth - controlWidth).coerceAtLeast(0)
    val maxY = (canvasHeight - controlHeight).coerceAtLeast(0)
    return x.coerceIn(0, maxX) to y.coerceIn(0, maxY)
}

private val rgbHex = Regex("[0-9a-fA-F]{6}")

internal fun parseWatchFaceColor(input: String): Int? =
    input.trim().removePrefix("#").takeIf(rgbHex::matches)?.toInt(16)?.or(0xff000000.toInt())

internal fun watchFaceColorHex(color: Int): String =
    "#" + (color and 0xffffff).toString(16).uppercase(Locale.ROOT).padStart(6, '0')

data class MagicWfProjectSpec(
    val projectId: String,
    val title: String,
    val slotName: String,
    val widthPx: Int = 286,
    val heightPx: Int = 482,
    val timeRect: RectSpec = RectSpec(0, 54, 286, 70),
    val timeAlign: Int = 1,
    val fontStyle: WatchFaceFontStyle = WatchFaceFontStyle.ROUND_SANS,
    val customFontPath: String? = null,
    val fontScaleSp: Float = 52f,
    val fontColorArgb: Int = 0xFFFFFFFF.toInt(),
    val backdropPreset: BackdropPreset = BackdropPreset.OCEAN_NIGHT,
    val bgImagePath: String? = null,
    val foregroundImagePath: String? = null,
    val depthEnabled: Boolean = false,
    val useSyntheticDepthMask: Boolean = false,
    val blurRadius: Int = 0,
    val showShadow: Boolean = true,
    val widgets: Map<WatchFaceMetric, WatchFaceWidgetSpec> = emptyMap(),
    val fontWeightOffset: Int = 0
) {
    fun widget(metric: WatchFaceMetric): WatchFaceWidgetSpec =
        widgets[metric] ?: WatchFaceWidgetSpec(false, metric.defaultRect(widthPx, heightPx))

    fun withWidget(metric: WatchFaceMetric, widget: WatchFaceWidgetSpec): MagicWfProjectSpec =
        copy(widgets = widgets + (metric to widget))
}

object WatchFaceProjectConfigCodec {
    fun encode(spec: MagicWfProjectSpec): String {
        require(spec.fontScaleSp.isFinite()) { "Font scale must be finite" }
        return buildString {
            appendObject(
                "projectId" to spec.projectId,
                "title" to spec.title,
                "slotName" to spec.slotName,
                "widthPx" to spec.widthPx,
                "heightPx" to spec.heightPx,
                "timeRect" to spec.timeRect,
                "timeAlign" to spec.timeAlign,
                "fontStyle" to spec.fontStyle.name,
                "customFontPath" to spec.customFontPath,
                "fontScaleSp" to spec.fontScaleSp,
                "fontWeightOffset" to spec.fontWeightOffset.coerceIn(clockWeightRange),
                "fontColorArgb" to spec.fontColorArgb,
                "backdropPreset" to spec.backdropPreset.name,
                "bgImagePath" to spec.bgImagePath,
                "foregroundImagePath" to spec.foregroundImagePath,
                "depthEnabled" to spec.depthEnabled,
                "useSyntheticDepthMask" to spec.useSyntheticDepthMask,
                "blurRadius" to spec.blurRadius,
                "showShadow" to spec.showShadow,
                "widgets" to spec.widgets
            )
        }
    }

    fun decode(json: String): MagicWfProjectSpec? = try {
        val fields = JsonReader(json).readProject()
        val base = MagicWfProjectSpec(
            projectId = fields.text("projectId"),
            title = fields.text("title"),
            slotName = fields.text("slotName")
        )
        val rect = fields.read("timeRect", base.timeRect) {
            val coordinates = it as? JsonFields ?: invalidJson()
            RectSpec(
                coordinates.int("x"), coordinates.int("y"),
                coordinates.int("width"), coordinates.int("height")
            )
        }
        val width = fields.int("widthPx", base.widthPx)
        val height = fields.int("heightPx", base.heightPx)
        val widgetHeights = widgetHeightRangePx(width, height)
        base.copy(
            widthPx = width,
            heightPx = height,
            timeRect = rect,
            timeAlign = fields.int("timeAlign", base.timeAlign),
            fontStyle = fields.read("fontStyle", base.fontStyle) {
                enumValueOf<WatchFaceFontStyle>(it as? String ?: invalidJson())
            },
            customFontPath = fields.path("customFontPath"),
            fontScaleSp = fields.read("fontScaleSp", base.fontScaleSp) {
                (it as? JsonNumber)?.text?.toFloatOrNull()?.takeIf(Float::isFinite) ?: invalidJson()
            },
            fontWeightOffset = fields.int("fontWeightOffset", base.fontWeightOffset).coerceIn(clockWeightRange),
            fontColorArgb = fields.int("fontColorArgb", base.fontColorArgb),
            backdropPreset = fields.read("backdropPreset", base.backdropPreset) {
                enumValueOf<BackdropPreset>(it as? String ?: invalidJson())
            },
            bgImagePath = fields.path("bgImagePath"),
            foregroundImagePath = fields.path("foregroundImagePath"),
            depthEnabled = fields.bool("depthEnabled", base.depthEnabled),
            useSyntheticDepthMask = fields.bool("useSyntheticDepthMask", base.useSyntheticDepthMask),
            blurRadius = fields.int("blurRadius", base.blurRadius),
            showShadow = fields.bool("showShadow", base.showShadow),
            widgets = fields.read("widgets", base.widgets) {
                val widgets = it as? JsonFields ?: invalidJson()
                buildMap {
                    for (metric in WatchFaceMetric.entries) {
                        widgets.read<JsonFields?>(metric.name, null) { value ->
                            value as? JsonFields ?: invalidJson()
                        }?.let { widget ->
                            val bounds = widget.read("rect", base.timeRect) { value ->
                                val coordinates = value as? JsonFields ?: invalidJson()
                                RectSpec(
                                    coordinates.int("x"), coordinates.int("y"),
                                    coordinates.int("width"), coordinates.int("height")
                                )
                            }
                            val fontStyle = widget.read("fontStyle", WatchFaceFontStyle.NORMAL) { value ->
                                if (value == null) WatchFaceFontStyle.NORMAL
                                else enumValueOf<WatchFaceFontStyle>(value as? String ?: invalidJson())
                            }
                            val colorArgb = widget.read<Int?>("colorArgb", null) { value ->
                                if (value == null) null
                                else (value as? JsonNumber)?.text?.toIntOrNull() ?: invalidJson()
                            }
                            put(
                                metric,
                                WatchFaceWidgetSpec(
                                    enabled = widget.bool("enabled", false),
                                    rect = bounds,
                                    fontStyle = fontStyle,
                                    colorArgb = colorArgb,
                                    customFontPath = widget.path("customFontPath"),
                                    sizePx = widget.read<Int?>("sizePx", null) { value ->
                                        if (value == null) null
                                        else (value as? JsonNumber)?.text?.toIntOrNull() ?: invalidJson()
                                    }?.coerceIn(widgetHeights) ?: widget.read<Int?>("sizePercent", null) { value ->
                                        val percent = (value as? JsonNumber)?.text?.toIntOrNull() ?: invalidJson()
                                        (defaultWidgetHeightPx(width, height) *
                                            percent.coerceIn(legacyWidgetSizePercentRange) / 100f)
                                            .roundToInt().coerceIn(widgetHeights)
                                    }
                                )
                            )
                        }
                    }
                }
            }
        )
    } catch (_: IllegalArgumentException) {
        null
    }

    fun generateSlotName(nowMillis: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("yyyyMMddHHmmssSSS", Locale.ROOT).format(Date(nowMillis))

    private fun StringBuilder.appendObject(vararg fields: Pair<String, Any?>) {
        append('{')
        fields.forEachIndexed { index, (key, value) ->
            if (index > 0) append(',')
            appendQuoted(key)
            append(':')
            when (value) {
                is String -> appendQuoted(value)
                is RectSpec -> appendObject("x" to value.x, "y" to value.y, "width" to value.width, "height" to value.height)
                is WatchFaceWidgetSpec -> appendObject(
                    "enabled" to value.enabled,
                    "rect" to value.rect,
                    "fontStyle" to value.fontStyle.name,
                    "colorArgb" to value.colorArgb,
                    "customFontPath" to value.customFontPath,
                    "sizePx" to value.sizePx
                )
                is Map<*, *> -> appendObject(*value.entries.map { it.key.toString() to it.value }.toTypedArray())
                else -> append(value)
            }
        }
        append('}')
    }

    private fun StringBuilder.appendQuoted(value: String) {
        append('"')
        for (char in value) {
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                else -> if (char < ' ' || char.isSurrogate()) {
                    append("\\u").append(char.code.toString(16).padStart(4, '0'))
                } else {
                    append(char)
                }
            }
        }
        append('"')
    }

    private fun invalidJson(): Nothing = throw IllegalArgumentException("Invalid project JSON")

    private data class JsonNumber(val text: String)

    private class JsonFields(private val values: Map<String, Any?>) {
        fun text(key: String): String = values[key] as? String ?: invalidJson()

        fun path(key: String): String? = read(key, null) {
            if (it == null) null else it as? String ?: invalidJson()
        }

        fun int(key: String, default: Int? = null): Int = read(key, default) {
            (it as? JsonNumber)?.text?.toIntOrNull() ?: invalidJson()
        } ?: invalidJson()

        fun bool(key: String, default: Boolean): Boolean = read(key, default) {
            it as? Boolean ?: invalidJson()
        }

        fun <T> read(key: String, default: T, convert: (Any?) -> T): T =
            if (key in values) convert(values[key]) else default
    }

    private class JsonReader(private val source: String) {
        private var cursor = 0

        fun readProject(): JsonFields {
            val root = readValue(0) as? JsonFields ?: invalidJson()
            skipWhitespace()
            if (cursor != source.length) invalidJson()
            return root
        }

        private fun readValue(depth: Int): Any? {
            // Limit recursion through unrecognized project fields as well.
            if (depth > 32) invalidJson()
            skipWhitespace()
            return when (peek()) {
                '{' -> readObject(depth)
                '[' -> readArray(depth)
                '"' -> readString()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                '-', in '0'..'9' -> readNumber()
                else -> invalidJson()
            }
        }

        private fun readObject(depth: Int): JsonFields {
            expect('{')
            val fields = mutableMapOf<String, Any?>()
            skipWhitespace()
            if (!take('}')) {
                do {
                    skipWhitespace()
                    val key = readString()
                    skipWhitespace()
                    expect(':')
                    if (key in fields) invalidJson()
                    fields[key] = readValue(depth + 1)
                    skipWhitespace()
                } while (take(','))
                expect('}')
            }
            return JsonFields(fields)
        }

        private fun readArray(depth: Int): List<Any?> {
            expect('[')
            val items = mutableListOf<Any?>()
            skipWhitespace()
            if (!take(']')) {
                do {
                    items.add(readValue(depth + 1))
                    skipWhitespace()
                } while (take(','))
                expect(']')
            }
            return items
        }

        private fun readString(): String = buildString {
            expect('"')
            while (cursor < source.length) {
                when (val char = source[cursor++]) {
                    '"' -> return@buildString
                    '\\' -> append(readEscape())
                    in '\u0000'..'\u001f' -> invalidJson()
                    else -> append(char)
                }
            }
            invalidJson()
        }

        private fun readEscape(): Char = when (val char = source.getOrNull(cursor++) ?: invalidJson()) {
            '"', '\\', '/' -> char
            'b' -> '\b'
            'f' -> '\u000c'
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            'u' -> {
                var code = 0
                repeat(4) {
                    val digit = source.getOrNull(cursor++) ?: invalidJson()
                    val value = when (digit) {
                        in '0'..'9' -> digit - '0'
                        in 'a'..'f' -> digit - 'a' + 10
                        in 'A'..'F' -> digit - 'A' + 10
                        else -> invalidJson()
                    }
                    code = code * 16 + value
                }
                code.toChar()
            }
            else -> invalidJson()
        }

        private fun readNumber(): JsonNumber {
            val start = cursor
            take('-')
            if (!take('0')) readDigits()
            if (take('.')) readDigits()
            if (take('e') || take('E')) {
                if (!take('+')) take('-')
                readDigits()
            }
            return JsonNumber(source.substring(start, cursor))
        }

        private fun readDigits() {
            val start = cursor
            while (peek() in '0'..'9') cursor++
            if (start == cursor) invalidJson()
        }

        private fun <T> literal(text: String, value: T): T {
            if (!source.startsWith(text, cursor)) invalidJson()
            cursor += text.length
            return value
        }

        private fun skipWhitespace() {
            while (peek() == ' ' || peek() == '\n' || peek() == '\r' || peek() == '\t') cursor++
        }

        private fun peek(): Char = source.getOrNull(cursor) ?: '\u0000'

        private fun take(char: Char): Boolean {
            if (peek() != char) return false
            cursor++
            return true
        }

        private fun expect(char: Char) {
            if (!take(char)) invalidJson()
        }
    }
}
