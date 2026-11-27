package dev.honorband.companion.watchface

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class RectSpec(val x: Int, val y: Int, val width: Int, val height: Int)

enum class WatchFaceFontStyle { ROUND_SANS, SERIF_EDITORIAL, MONO_TECH, CONDENSED_BOLD }

enum class BackdropPreset { OCEAN_NIGHT, SUNSET_GLOW, FOREST_MIST, CARBON_MINIMAL }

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
    val showShadow: Boolean = true
)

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
                "fontColorArgb" to spec.fontColorArgb,
                "backdropPreset" to spec.backdropPreset.name,
                "bgImagePath" to spec.bgImagePath,
                "foregroundImagePath" to spec.foregroundImagePath,
                "depthEnabled" to spec.depthEnabled,
                "useSyntheticDepthMask" to spec.useSyntheticDepthMask,
                "blurRadius" to spec.blurRadius,
                "showShadow" to spec.showShadow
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
        base.copy(
            widthPx = fields.int("widthPx", base.widthPx),
            heightPx = fields.int("heightPx", base.heightPx),
            timeRect = rect,
            timeAlign = fields.int("timeAlign", base.timeAlign),
            fontStyle = fields.read("fontStyle", base.fontStyle) {
                enumValueOf<WatchFaceFontStyle>(it as? String ?: invalidJson())
            },
            customFontPath = fields.path("customFontPath"),
            fontScaleSp = fields.read("fontScaleSp", base.fontScaleSp) {
                (it as? JsonNumber)?.text?.toFloatOrNull()?.takeIf(Float::isFinite) ?: invalidJson()
            },
            fontColorArgb = fields.int("fontColorArgb", base.fontColorArgb),
            backdropPreset = fields.read("backdropPreset", base.backdropPreset) {
                enumValueOf<BackdropPreset>(it as? String ?: invalidJson())
            },
            bgImagePath = fields.path("bgImagePath"),
            foregroundImagePath = fields.path("foregroundImagePath"),
            depthEnabled = fields.bool("depthEnabled", base.depthEnabled),
            useSyntheticDepthMask = fields.bool("useSyntheticDepthMask", base.useSyntheticDepthMask),
            blurRadius = fields.int("blurRadius", base.blurRadius),
            showShadow = fields.bool("showShadow", base.showShadow)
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
