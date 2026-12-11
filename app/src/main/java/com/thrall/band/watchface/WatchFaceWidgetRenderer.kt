package com.thrall.band.watchface

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import java.io.File
import java.time.LocalDate
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal class WatchFaceWidgetRenderer(
    private val spec: MagicWfProjectSpec,
    private val assets: AssetManager
) {
    private val metrics = WatchFaceMetric.entries.filter { spec.widget(it).enabled }
    private val canvasWidth = spec.widthPx
    private val baseHeight = defaultWidgetHeightPx(spec.widthPx, spec.heightPx)
    private val heightRange = widgetHeightRangePx(spec.widthPx, spec.heightPx)
    private val previewMonth = LocalDate.now().monthValue
    private data class WidgetStyleKey(
        val fontStyle: WatchFaceFontStyle,
        val customFontPath: String?,
        val colorArgb: Int,
        val height: Int
    )

    private val painters = mutableMapOf<WidgetStyleKey, StylePainter>()
    private val widgetPainters = mutableMapOf<WatchFaceMetric, StylePainter>()

    private inner class StylePainter(val key: WidgetStyleKey) {
        val colorArgb: Int get() = key.colorArgb
        val height: Int get() = key.height
        val iconSize = ((baseHeight - 6).coerceAtLeast(1) * height.toFloat() / baseHeight)
            .roundToInt().coerceAtLeast(1)
        private val customTypeface = key.customFontPath?.let(::File)?.let(::loadWatchFaceTypeface)
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorArgb
            strokeWidth = 1.6f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = colorArgb
            typeface = customTypeface ?: resolveWatchFaceTypeface(key.fontStyle, assets)
            textSize = height * 0.68f
            if (customTypeface == null && key.fontStyle == WatchFaceFontStyle.OUTLINE) {
                style = Paint.Style.STROKE
                strokeWidth = (textSize * 0.055f).coerceAtLeast(1f)
                strokeJoin = Paint.Join.ROUND
            }
            if (spec.showShadow) setShadowLayer(1.5f, 0f, 1f, 0x99000000.toInt())
        }
        val baseline = Rect().let { bounds ->
            text.getTextBounds("0123456789", 0, 10, bounds)
            (height - bounds.height()) / 2f - bounds.top
        }
        val extraPad = if (customTypeface == null && key.fontStyle == WatchFaceFontStyle.OUTLINE) 3 else 1
        val digitWidth = ceil(('0'..'9').maxOf { text.measureText(it.toString()) }).toInt() + extraPad

        fun textWidth(value: String): Int =
            ceil(text.measureText(value)).toInt().coerceAtLeast(1) + extraPad

        fun drawText(canvas: Canvas, value: String, x: Float, width: Int) {
            canvas.drawText(value, x + (width - text.measureText(value)) / 2f, baseline, text)
        }

        fun textBitmap(value: String, width: Int = textWidth(value)): MagicWfBitmap =
            renderBitmap(width, height) { drawText(it, value, 0f, width) }
    }

    fun widgetHeightPx(metric: WatchFaceMetric): Int = painterFor(metric).height

    fun widgetHeightRangePx(metric: WatchFaceMetric): IntRange {
        val maxHeight = fittingPainter(metric, heightRange.last).height
        return minOf(heightRange.first, maxHeight)..maxHeight
    }

    private fun painterFor(metric: WatchFaceMetric): StylePainter = widgetPainters.getOrPut(metric) {
        fittingPainter(metric, (spec.widget(metric).sizePx ?: baseHeight).coerceIn(heightRange))
    }

    private fun fittingPainter(metric: WatchFaceMetric, height: Int): StylePainter {
        val widget = spec.widget(metric)
        val key = WidgetStyleKey(
            fontStyle = widget.fontStyle,
            customFontPath = widget.customFontPath,
            colorArgb = widget.resolvedColor(spec.fontColorArgb),
            height = height
        )
        fun atHeight(height: Int): StylePainter {
            val sized = key.copy(height = height)
            return painters.getOrPut(sized) { StylePainter(sized) }
        }
        val requested = atHeight(height)
        if (componentWidth(metric, requested) <= canvasWidth) return requested
        // Fit large glyphs or long numbers while keeping the icon and text at the same scale.
        var low = 1
        var high = height - 1
        while (low < high) {
            val middle = (low + high + 1) / 2
            if (componentWidth(metric, atHeight(middle)) <= canvasWidth) low = middle else high = middle - 1
        }
        return atHeight(low)
    }

    fun componentBounds(metric: WatchFaceMetric, rect: RectSpec): RectSpec {
        val painter = painterFor(metric)
        val width = componentWidth(metric, painter).coerceAtMost(canvasWidth)
        val iconHeight = if (metric.binding.iconCount > 0) painter.iconSize + 3 else 0
        val height = maxOf(painter.height, iconHeight).coerceAtMost(spec.heightPx)
        val (x, y) = clampControlOrigin(rect.x, rect.y, width, height, canvasWidth, spec.heightPx)
        return RectSpec(x, y, width, height)
    }

    private fun componentWidth(metric: WatchFaceMetric, painter: StylePainter): Int {
        val binding = metric.binding
        if (binding.textOptions.isNotEmpty()) return binding.textOptions.maxOf(painter::textWidth)
        val number = if (binding.numberValue != null) {
            binding.maximumDigits * painter.digitWidth + if (metric == WatchFaceMetric.WEATHER) painter.textWidth("-") else 0
        } else 0
        val placeholder = if (binding.placeholder) painter.textWidth("--") else 0
        return widgetWidth(binding, maxOf(number, placeholder), painter)
    }

    private fun sampleOption(metric: WatchFaceMetric, binding: WidgetBinding): String =
        binding.textOptions[if (metric == WatchFaceMetric.MONTH) previewMonth else binding.sampleOptionIndex]

    fun previewBounds(metric: WatchFaceMetric, rect: RectSpec): RectSpec {
        val binding = metric.binding
        if (binding.textOptions.isNotEmpty()) return rect
        val painter = painterFor(metric)
        val width = widgetWidth(binding, binding.sampleNumber.sumOf { characterWidth(it, painter) }, painter)
        return rect.copy(width = minOf(rect.width, width))
    }

    private fun characterWidth(character: Char, painter: StylePainter) =
        if (character == '-') painter.textWidth("-") else painter.digitWidth

    private fun widgetWidth(binding: WidgetBinding, numberWidth: Int, painter: StylePainter): Int {
        val iconWidth = if (binding.iconCount > 0) painter.iconSize else 0
        val gap = if (iconWidth > 0 && numberWidth > 0) 2 else 0
        return iconWidth + gap + numberWidth + (binding.suffix?.let { 2 + painter.textWidth(it) } ?: 0)
    }

    fun drawPreview(canvas: Canvas, spec: MagicWfProjectSpec) {
        for (metric in metrics) {
            val rect = componentBounds(metric, spec.widget(metric).rect)
            val binding = metric.binding
            val painter = painterFor(metric)
            canvas.save()
            canvas.translate(rect.x.toFloat(), rect.y.toFloat())
            canvas.clipRect(0, 0, rect.width, rect.height)
            if (binding.textOptions.isNotEmpty()) {
                val sampleText = sampleOption(metric, binding)
                painter.drawText(canvas, sampleText, 0f, rect.width)
            } else {
                var x = 0f
                if (binding.iconCount > 0) {
                    canvas.save()
                    canvas.translate(0f, 3f)
                    drawIcon(canvas, metric, binding.sampleIcon, painter)
                    canvas.restore()
                    x = painter.iconSize + 2f
                }
                for (digit in binding.sampleNumber) {
                    val width = characterWidth(digit, painter)
                    painter.drawText(canvas, digit.toString(), x, width)
                    x += width
                }
                binding.suffix?.let {
                    val gap = if (x > 0f) 2 else 0
                    painter.drawText(canvas, it, x + gap, painter.textWidth(it))
                }
            }
            canvas.restore()
        }
    }

    fun renderAssets(): MagicWfWidgetAssets? {
        if (metrics.isEmpty()) return null
        val numberAssetsByStyle = mutableMapOf<WidgetStyleKey, MagicWfStyledNumberAssets>()
        val styledNumbers = mutableMapOf<WatchFaceMetric, MagicWfStyledNumberAssets>()
        for (metric in metrics) {
            if (metric.binding.numberValue == null) continue
            val painter = painterFor(metric)
            val key = painter.key
            val needsPlaceholder = metrics.any {
                it.binding.placeholder && painterFor(it).key == key
            }
            val needsMinus = metrics.any {
                it == WatchFaceMetric.WEATHER && painterFor(it).key == key
            }
            val bundle = numberAssetsByStyle.getOrPut(key) {
                MagicWfStyledNumberAssets(
                    digits = ('0'..'9').map { painter.textBitmap(it.toString(), painter.digitWidth) },
                    placeholder = if (needsPlaceholder) painter.textBitmap("--") else null,
                    minus = if (needsMinus) painter.textBitmap("-") else null
                )
            }
            styledNumbers[metric] = bundle
        }

        val icons = metrics.filter { it.binding.iconCount > 0 }.associateWith { metric ->
            val painter = painterFor(metric)
            List(metric.binding.iconCount) { state ->
                renderBitmap(painter.iconSize, painter.iconSize) { drawIcon(it, metric, state, painter) }
            }
        }
        val textOptions = metrics.filter { it.binding.selectedTextValue != null }.associateWith { metric ->
            val painter = painterFor(metric)
            val optionWidth = metric.binding.textOptions.maxOf(painter::textWidth)
            metric.binding.textOptions.map { option -> painter.textBitmap(option, optionWidth) }
        }
        val suffixes = metrics.mapNotNull { metric ->
            metric.binding.suffix?.let { suffix -> metric to painterFor(metric).textBitmap(suffix) }
        }.toMap()
        val firstBundle = styledNumbers.values.firstOrNull()
        return MagicWfWidgetAssets(
            digits = firstBundle?.digits.orEmpty(),
            icons = icons,
            suffixes = suffixes,
            placeholder = firstBundle?.placeholder,
            minus = firstBundle?.minus,
            styledNumbers = styledNumbers,
            textOptions = textOptions
        )
    }

    private fun renderBitmap(width: Int, height: Int, draw: (Canvas) -> Unit): MagicWfBitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            draw(Canvas(bitmap))
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            return MagicWfBitmap(width, height, pixels)
        } finally {
            bitmap.recycle()
        }
    }

    private fun drawIcon(canvas: Canvas, metric: WatchFaceMetric, state: Int, painter: StylePainter) {
        canvas.save()
        canvas.scale(painter.iconSize / 24f, painter.iconSize / 24f)
        val ink = painter.ink
        ink.style = Paint.Style.FILL
        when (metric) {
            WatchFaceMetric.STEPS -> {
                canvas.save()
                canvas.rotate(-19f, 12f, 12f)
                canvas.drawOval(5f, 4f, 10f, 13f, ink)
                canvas.drawOval(6f, 14f, 10f, 17f, ink)
                canvas.drawOval(13f, 8f, 18f, 17f, ink)
                canvas.drawOval(13f, 18f, 17f, 21f, ink)
                canvas.restore()
            }
            WatchFaceMetric.BATTERY -> {
                ink.style = Paint.Style.STROKE
                canvas.drawRoundRect(3f, 7f, 19f, 17f, 2f, 2f, ink)
                ink.style = Paint.Style.FILL
                canvas.drawRoundRect(20f, 10f, 22f, 14f, 0.5f, 0.5f, ink)
                val fill = (state % 11) * 1.2f
                canvas.drawRect(5f, 9f, 5f + fill, 15f, ink)
                if (state >= 11) canvas.drawPath(Path().apply {
                    moveTo(12f, 2f)
                    lineTo(7f, 12f)
                    lineTo(11f, 12f)
                    lineTo(9f, 22f)
                    lineTo(16f, 10f)
                    lineTo(12f, 10f)
                    close()
                }, ink)
            }
            WatchFaceMetric.HEART_RATE -> canvas.drawPath(Path().apply {
                moveTo(12f, 21f)
                cubicTo(8f, 18f, 2f, 13f, 2f, 8.5f)
                cubicTo(2f, 3f, 9f, 2f, 12f, 7f)
                cubicTo(15f, 2f, 22f, 3f, 22f, 8.5f)
                cubicTo(22f, 13f, 16f, 18f, 12f, 21f)
                close()
            }, ink)
            WatchFaceMetric.WEATHER -> drawWeather(canvas, state, ink)
            WatchFaceMetric.CALORIES -> canvas.drawPath(Path().apply {
                moveTo(13f, 2f)
                cubicTo(18f, 10f, 22f, 12f, 21f, 17f)
                cubicTo(20f, 24f, 4f, 24f, 4f, 16f)
                cubicTo(4f, 12f, 8f, 8f, 8f, 9f)
                quadTo(9f, 15f, 11f, 13f)
                quadTo(14f, 8f, 13f, 2f)
                close()
            }, ink)
            WatchFaceMetric.MOON_PHASE -> drawMoon(canvas, state, ink)
            WatchFaceMetric.DATE,
            WatchFaceMetric.MONTH,
            WatchFaceMetric.WEEKDAY_CN,
            WatchFaceMetric.WEEKDAY_EN -> Unit
        }
        canvas.restore()
    }

    private fun drawMoon(canvas: Canvas, state: Int, ink: Paint) {
        ink.style = Paint.Style.STROKE
        canvas.drawCircle(12f, 12f, 8f, ink)
        if (state == 0) return
        ink.style = Paint.Style.FILL
        if (state == 4) {
            canvas.drawCircle(12f, 12f, 8f, ink)
            return
        }
        val waxing = state < 4
        val phase = if (waxing) state else 8 - state
        canvas.drawPath(Path().apply {
            moveTo(12f, 4f)
            arcTo(RectF(4f, 4f, 20f, 20f), -90f, if (waxing) 180f else -180f, false)
            val edge = 12f + (if (waxing) 1f else -1f) * (2 - phase) * 9f
            cubicTo(edge, 20f, edge, 4f, 12f, 4f)
            close()
        }, ink)
    }

    private fun drawWeather(canvas: Canvas, state: Int, ink: Paint) {
        ink.style = Paint.Style.STROKE
        when (state) {
            0 -> {
                canvas.drawArc(8f, 4f, 16f, 12f, 185f, 247f, false, ink)
                canvas.drawLine(12f, 12f, 12f, 15f, ink)
                canvas.drawPoint(12f, 19f, ink)
            }
            1, 7 -> {
                canvas.drawCircle(12f, 12f, 4f, ink)
                repeat(8) { ray ->
                    val angle = ray * Math.PI / 4
                    val dx = cos(angle).toFloat()
                    val dy = sin(angle).toFloat()
                    canvas.drawLine(12 + 7 * dx, 12 + 7 * dy, 12 + 10 * dx, 12 + 10 * dy, ink)
                }
            }
            2 -> drawMoon(canvas, 1, ink)
            6 -> {
                canvas.drawLine(5f, 12f, 19f, 12f, ink)
                canvas.drawLine(8f, 6f, 16f, 18f, ink)
                canvas.drawLine(16f, 6f, 8f, 18f, ink)
            }
            in 23..27 -> {
                for (line in 0..2) {
                    val y = 7f + 5 * line
                    canvas.drawLine(4f + line * 2, y, 21f - line * 2, y, ink)
                }
            }
            else -> {
                canvas.drawPath(Path().apply {
                    moveTo(7f, 15f)
                    cubicTo(1f, 15f, 2f, 7f, 8f, 8f)
                    cubicTo(10f, 2f, 17f, 3f, 18f, 8f)
                    cubicTo(23f, 8f, 23f, 15f, 18f, 15f)
                    close()
                }, ink)
                if (state in 8..16) {
                    for (x in 8..18 step 5) canvas.drawLine(x.toFloat(), 18f, x - 1f, 21f, ink)
                } else if (state in 17..22) {
                    for (x in 7..17 step 5) canvas.drawPoint(x.toFloat(), 20f, ink)
                }
            }
        }
    }
}
