package com.thrall.band.watchface

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

internal class WatchFaceWidgetRenderer(spec: MagicWfProjectSpec, roundedTypeface: Typeface) {
    private val metrics = WatchFaceMetric.entries.filter { spec.widget(it).enabled }
    private val canvasWidth = spec.widthPx
    private val height = min(WatchFaceMetric.STEPS.defaultRect(spec.widthPx, spec.heightPx).height, spec.widthPx / 8)
        .coerceAtLeast(1)
    private val iconSize = (height - 6).coerceAtLeast(1)
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = spec.fontColorArgb
        strokeWidth = 1.6f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = spec.fontColorArgb
        typeface = roundedTypeface
        textSize = height * 0.68f
        if (spec.showShadow) setShadowLayer(1.5f, 0f, 1f, 0x99000000.toInt())
    }
    private val baseline = Rect().let { bounds ->
        text.getTextBounds("0123456789", 0, 10, bounds)
        (height - bounds.height()) / 2f - bounds.top
    }
    private val digitWidth = ceil(('0'..'9').maxOf { text.measureText(it.toString()) }).toInt() + 1

    fun componentBounds(metric: WatchFaceMetric, rect: RectSpec): RectSpec {
        val binding = metric.binding
        val number = binding.maximumDigits * digitWidth + if (metric == WatchFaceMetric.WEATHER) textWidth("-") else 0
        val placeholder = if (binding.placeholder) textWidth("--") else 0
        val width = widgetWidth(binding, maxOf(number, placeholder)).coerceAtMost(canvasWidth)
        return rect.copy(x = rect.x.coerceIn(0, canvasWidth - width), width = width)
    }

    fun previewBounds(metric: WatchFaceMetric, rect: RectSpec): RectSpec {
        val binding = metric.binding
        val width = widgetWidth(binding, binding.sampleNumber.sumOf(::characterWidth))
        return rect.copy(width = minOf(rect.width, width))
    }

    private fun characterWidth(character: Char) = if (character == '-') textWidth("-") else digitWidth

    private fun widgetWidth(binding: WidgetBinding, numberWidth: Int): Int =
        iconSize + (if (numberWidth > 0) 2 + numberWidth else 0) +
            (binding.suffix?.let { 2 + textWidth(it) } ?: 0)

    fun drawPreview(canvas: Canvas, spec: MagicWfProjectSpec) {
        for (metric in metrics) {
            val rect = componentBounds(metric, spec.widget(metric).rect)
            val binding = metric.binding
            canvas.save()
            canvas.translate(rect.x.toFloat(), rect.y.toFloat())
            canvas.clipRect(0, 0, rect.width, rect.height)
            canvas.save()
            canvas.translate(0f, 3f)
            drawIcon(canvas, metric, binding.sampleIcon)
            canvas.restore()
            var x = iconSize + 2f
            for (digit in binding.sampleNumber) {
                val width = characterWidth(digit)
                drawText(canvas, digit.toString(), x, width)
                x += width
            }
            binding.suffix?.let { drawText(canvas, it, x + 2, textWidth(it)) }
            canvas.restore()
        }
    }

    fun renderAssets(): MagicWfWidgetAssets? = if (metrics.isEmpty()) null else MagicWfWidgetAssets(
        digits = if (metrics.any { it.binding.numberValue != null }) ('0'..'9').map {
            textBitmap(it.toString(), digitWidth)
        } else emptyList(),
        icons = metrics.associateWith { metric ->
            List(metric.binding.iconCount) { state ->
                renderBitmap(iconSize, iconSize) { drawIcon(it, metric, state) }
            }
        },
        suffixes = metrics.mapNotNull { metric ->
            metric.binding.suffix?.let { metric to textBitmap(it) }
        }.toMap(),
        placeholder = if (metrics.any { it.binding.placeholder }) textBitmap("--") else null,
        minus = if (WatchFaceMetric.WEATHER in metrics) textBitmap("-") else null
    )

    private fun textWidth(value: String): Int = ceil(text.measureText(value)).toInt().coerceAtLeast(1) + 1

    private fun drawText(canvas: Canvas, value: String, x: Float, width: Int) {
        canvas.drawText(value, x + (width - text.measureText(value)) / 2f, baseline, text)
    }

    private fun textBitmap(value: String, width: Int = textWidth(value)): MagicWfBitmap =
        renderBitmap(width, height) { drawText(it, value, 0f, width) }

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

    private fun drawIcon(canvas: Canvas, metric: WatchFaceMetric, state: Int) {
        canvas.save()
        canvas.scale(iconSize / 24f, iconSize / 24f)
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
            WatchFaceMetric.WEATHER -> drawWeather(canvas, state)
            WatchFaceMetric.CALORIES -> canvas.drawPath(Path().apply {
                moveTo(13f, 2f)
                cubicTo(18f, 10f, 22f, 12f, 21f, 17f)
                cubicTo(20f, 24f, 4f, 24f, 4f, 16f)
                cubicTo(4f, 12f, 8f, 8f, 8f, 9f)
                quadTo(9f, 15f, 11f, 13f)
                quadTo(14f, 8f, 13f, 2f)
                close()
            }, ink)
            WatchFaceMetric.MOON_PHASE -> drawMoon(canvas, state)
        }
        canvas.restore()
    }

    private fun drawMoon(canvas: Canvas, state: Int) {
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

    private fun drawWeather(canvas: Canvas, state: Int) {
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
            2 -> drawMoon(canvas, 1)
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
