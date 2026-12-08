package com.thrall.band.watchface

import android.content.res.AssetManager
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import java.io.File
import kotlin.math.ceil
import kotlin.math.roundToInt

internal fun roundedWatchFaceTypeface(assets: AssetManager): Typeface =
    Typeface.Builder(assets, "fonts/nunito.ttf")
        .setFontVariationSettings("'wght' 800")
        .build() ?: Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)

internal fun resolveWatchFaceTypeface(style: WatchFaceFontStyle, assets: AssetManager): Typeface = when (style) {
    WatchFaceFontStyle.NORMAL -> Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    WatchFaceFontStyle.ROUND_SANS -> roundedWatchFaceTypeface(assets)
    WatchFaceFontStyle.SERIF_EDITORIAL -> Typeface.create(Typeface.SERIF, Typeface.BOLD)
    WatchFaceFontStyle.MONO_TECH -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    WatchFaceFontStyle.CONDENSED_BOLD -> Typeface.create("sans-serif-condensed", Typeface.BOLD)
    WatchFaceFontStyle.ITALIC -> Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD_ITALIC)
    WatchFaceFontStyle.HEAVY -> Typeface.create(Typeface.SANS_SERIF, 900, false)
    WatchFaceFontStyle.LIGHT -> Typeface.create(Typeface.SANS_SERIF, 300, false)
    WatchFaceFontStyle.HANDWRITTEN -> Typeface.create("casual", Typeface.NORMAL)
    WatchFaceFontStyle.OUTLINE -> Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
}

internal class WatchFaceClockRenderer(spec: MagicWfProjectSpec, assets: AssetManager) {
    private val customFont = spec.customFontPath?.let(::File)?.let(::loadWatchFaceTypeface)
    private val weight = spec.fontWeightOffset.coerceIn(clockWeightRange)
    private val outlined = customFont == null && spec.fontStyle == WatchFaceFontStyle.OUTLINE
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = customFont ?: resolveWatchFaceTypeface(spec.fontStyle, assets)
        textSize = spec.fontScaleSp.coerceIn(22f, (spec.timeRect.height * 0.92f).coerceAtLeast(28f))
        color = spec.fontColorArgb
        if (outlined) {
            style = Paint.Style.STROKE
            strokeWidth = (textSize * 0.035f).coerceAtLeast(1f) * (1f + weight * 0.18f)
            strokeJoin = Paint.Join.ROUND
        } else if (weight > 0) {
            style = Paint.Style.FILL_AND_STROKE
            strokeWidth = textSize * 0.021f * weight
            strokeJoin = Paint.Join.ROUND
        }
        if (spec.showShadow) setShadowLayer(3f, 0f, 2f, 0xb3000000.toInt())
    }
    // Erase a narrow contour on its own layer so static and imported fonts can also be thinned.
    private val thinningPaint = if (!outlined && weight < 0) {
        Paint(paint).apply {
            clearShadowLayer()
            alpha = 255
            style = Paint.Style.STROKE
            strokeWidth = textSize * 0.010f * -weight
            strokeJoin = Paint.Join.ROUND
            blendMode = BlendMode.DST_OUT
        }
    } else null
    private val glyphs = "0123456789:".map { char ->
        val value = char.toString()
        val advance = paint.measureText(value)
        val bounds = Rect().also { paint.getTextBounds(value, 0, value.length, it) }
        Glyph(value, advance, bounds)
    }
    private val padding = (if (spec.showShadow) 6 else 1) + ceil(paint.strokeWidth / 2).toInt()
    private val digitWidth = ceil(glyphs.take(10).maxOf { it.requiredWidth }).toInt() + padding * 2
    private val colonWidth = ceil(glyphs.last().requiredWidth).toInt() + padding * 2
    private val top = glyphs.minOf { it.bounds.top }
    val height = (glyphs.maxOf { it.bounds.bottom } - top).coerceAtLeast(1) + padding * 2
    private val baseline = (padding - top).toFloat()

    fun glyphWidth(index: Int): Int = if (index == 10) colonWidth else digitWidth

    fun drawGlyph(canvas: Canvas, index: Int, x: Float = 0f, y: Float = 0f) {
        val glyph = glyphs[index]
        val left = x + (glyphWidth(index) - glyph.advance) / 2f
        val eraser = thinningPaint
        if (eraser == null) {
            canvas.drawText(glyph.value, left, y + baseline, paint)
        } else {
            val layer = canvas.saveLayer(x, y, x + glyphWidth(index), y + height, null)
            canvas.drawText(glyph.value, left, y + baseline, paint)
            canvas.drawText(glyph.value, left, y + baseline, eraser)
            canvas.restoreToCount(layer)
        }
    }

    fun drawPreview(canvas: Canvas, spec: MagicWfProjectSpec) {
        var x = previewClockX(spec, digitWidth * 4 + colonWidth).roundToInt().toFloat()
        val y = previewClockY(spec, height).roundToInt().toFloat()
        for (char in "10:08") {
            val index = if (char == ':') 10 else char - '0'
            drawGlyph(canvas, index, x, y)
            x += glyphWidth(index)
        }
    }

    private data class Glyph(val value: String, val advance: Float, val bounds: Rect) {
        val requiredWidth: Float
            get() = maxOf(advance, advance - bounds.left * 2f, bounds.right * 2f - advance)
    }
}
