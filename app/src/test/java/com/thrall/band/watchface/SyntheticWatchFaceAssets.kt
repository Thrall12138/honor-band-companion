package com.thrall.band.watchface

import kotlin.math.abs
import kotlin.math.roundToInt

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
            spec, preview.asBitmap(), background.asBitmap(), foreground?.asBitmap(),
            digits.map { it.asBitmap() }, colon.asBitmap()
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

        fun asBitmap(): MagicWfBitmap = MagicWfBitmap(width, height, pixels)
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

private fun BackdropPreset.gradientColors(): Pair<Int, Int> = when (this) {
    BackdropPreset.OCEAN_NIGHT -> 0xff10213d.toInt() to 0xff206880.toInt()
    BackdropPreset.SUNSET_GLOW -> 0xff331d4b.toInt() to 0xffc66044.toInt()
    BackdropPreset.FOREST_MIST -> 0xff122c2a.toInt() to 0xff547b65.toInt()
    BackdropPreset.CARBON_MINIMAL -> 0xff14171c.toInt() to 0xff373e4a.toInt()
}
