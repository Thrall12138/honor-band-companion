package dev.honorband.companion.watchface

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.ceil
import kotlin.math.roundToInt

data class RenderedProjectFiles(val compiledAssets: MagicWfCompiledAssets, val previewPath: String)

class WatchFaceAssetStore(private val context: Context) {
    private val root = File(context.filesDir, "watchface_projects")

    fun projectDir(projectId: String): File =
        File(root, projectId.replace(Regex("[^A-Za-z0-9_-]"), "_").ifEmpty { "_" })

    fun importImageFromUri(
        projectId: String,
        uri: Uri,
        fileName: String,
        maxWidth: Int,
        maxHeight: Int,
        preserveAlpha: Boolean
    ): String? {
        if (maxWidth <= 0 || maxHeight <= 0 || fileName.isBlank() || fileName == "." || fileName == ".." ||
            fileName.any { it == '/' || it == '\\' || it == '\u0000' }
        ) {
            return null
        }
        return importOrNull {
            val image = decodeCropped(maxWidth, maxHeight, preserveAlpha) {
                context.contentResolver.openInputStream(uri)
            } ?: return@importOrNull null
            try {
                writeAsset(File(projectDir(projectId), fileName)) { stage ->
                    stage.outputStream().use { image.writePng(it) }
                }
            } finally {
                image.recycle()
            }
        }
    }

    fun importFontFromUri(projectId: String, uri: Uri): String? = importOrNull {
        writeAsset(File(projectDir(projectId), "font.ttf")) { stage ->
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Missing font stream")
            input.use { source ->
                stage.outputStream().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var remaining = 20 * 1024 * 1024
                    while (true) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        if (count > remaining) throw IOException("Font exceeds 20 MB")
                        output.write(buffer, 0, count)
                        remaining -= count
                    }
                }
            }
            if (loadTypeface(stage) == null) throw IOException("Invalid font")
        }
    }

    fun savePreviewPng(projectId: String, pngBytes: ByteArray): String =
        writeAsset(File(projectDir(projectId), "preview.png")) { it.writeBytes(pngBytes) }

    fun deleteProjectFiles(projectId: String) {
        projectDir(projectId).deleteRecursively()
    }

    private fun writeAsset(target: File, write: (File) -> Unit): String {
        val dir = checkNotNull(target.parentFile)
        if (!dir.mkdirs() && !dir.isDirectory) throw IOException("Could not open project directory")
        val stage = File.createTempFile("asset-", ".tmp", dir)
        try {
            write(stage)
            Files.move(
                stage.toPath(), target.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING
            )
            return target.absolutePath
        } finally {
            stage.delete()
        }
    }
}

class MagicWfAssetRenderer(private val context: Context, private val assetStore: WatchFaceAssetStore) {
    suspend fun render(spec: MagicWfProjectSpec): RenderedProjectFiles = withContext(Dispatchers.Default) {
        val w = spec.widthPx.coerceAtLeast(1)
        val h = spec.heightPx.coerceAtLeast(1)
        val bitmaps = mutableListOf<Bitmap>()
        try {
            val bg = (readProjectImage(spec.bgImagePath, w, h, false)
                ?: renderBackdrop(w, h, spec.backdropPreset)).also(bitmaps::add)
            val radius = spec.blurRadius.coerceIn(0, 25)
            if (radius > 0) blurBackground(bg, radius)

            val glyphPaint = buildGlyphPaint(spec)
            val glyphs = "0123456789:".map { char ->
                val text = char.toString()
                val advance = glyphPaint.measureText(text)
                val bounds = Rect().also { glyphPaint.getTextBounds(text, 0, text.length, it) }
                Glyph(text, advance, bounds)
            }
            val padding = if (spec.showShadow) 6 else 1
            val digitWidth = ceil(glyphs.take(10).maxOf { it.requiredWidth }).toInt() + padding * 2
            val colonWidth = ceil(glyphs.last().requiredWidth).toInt() + padding * 2
            val top = glyphs.minOf { it.bounds.top }
            val height = (glyphs.maxOf { it.bounds.bottom } - top).coerceAtLeast(1) + padding * 2
            val baseline = (padding - top).toFloat()
            val glyphBitmaps = glyphs.mapIndexed { index, glyph ->
                val width = if (index == 10) colonWidth else digitWidth
                Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                    bitmaps.add(it)
                    Canvas(it).drawText(glyph.text, (width - glyph.advance) / 2f, baseline, glyphPaint)
                }
            }

            val clockX = previewClockX(spec, digitWidth * 4 + colonWidth).roundToInt().toFloat()
            val clockY = previewClockY(spec, height).roundToInt().toFloat()
            val importedForeground = spec.foregroundImagePath?.let(::File)?.isFile == true
            val fg = readProjectImage(spec.foregroundImagePath, w, h, true)?.let { bitmap ->
                bitmaps.add(bitmap)
                bitmap.takeIf { it.hasVisiblePixels() }
            } ?: if (spec.useSyntheticDepthMask || (spec.depthEnabled && !importedForeground)) {
                renderForegroundArch(w, h, clockX + digitWidth * 2.5f + colonWidth, clockY + height * 0.64f)
                    .also(bitmaps::add)
            } else {
                null
            }

            val preview = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also(bitmaps::add)
            val canvas = Canvas(preview)
            canvas.drawBitmap(bg, 0f, 0f, null)
            if (fg != null && !spec.depthEnabled) canvas.drawBitmap(fg, 0f, 0f, null)
            var x = clockX
            for (char in "10:08") {
                val bitmap = glyphBitmaps[if (char == ':') 10 else char - '0']
                canvas.drawBitmap(bitmap, x, clockY, null)
                x += bitmap.width
            }
            if (fg != null && spec.depthEnabled) canvas.drawBitmap(fg, 0f, 0f, null)

            val previewPng = preview.pngBytes()
            val assets = MagicWfCompiledAssets(
                spec, previewPng, bg.pngBytes(), fg?.pngBytes(),
                glyphBitmaps.take(10).map { it.pngBytes() }, glyphBitmaps.last().pngBytes()
            )
            val previewPath = withContext(Dispatchers.IO) { assetStore.savePreviewPng(spec.projectId, previewPng) }
            RenderedProjectFiles(assets, previewPath)
        } finally {
            bitmaps.forEach { it.recycle() }
        }
    }

    private fun buildGlyphPaint(spec: MagicWfProjectSpec): Paint {
        val custom = spec.customFontPath?.let(::File)?.let(::loadTypeface)
        val font = custom ?: when (spec.fontStyle) {
            WatchFaceFontStyle.ROUND_SANS -> Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            WatchFaceFontStyle.SERIF_EDITORIAL -> Typeface.create(Typeface.SERIF, Typeface.BOLD)
            WatchFaceFontStyle.MONO_TECH -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            WatchFaceFontStyle.CONDENSED_BOLD -> Typeface.create("sans-serif-condensed", Typeface.BOLD)
        }
        val maxSize = (spec.timeRect.height * 0.92f).coerceAtLeast(28f)
        return Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = font
            textSize = spec.fontScaleSp.coerceIn(22f, maxSize)
            color = spec.fontColorArgb
            if (spec.showShadow) setShadowLayer(3f, 0f, 2f, 0xb3000000.toInt())
        }
    }

    private data class Glyph(val text: String, val advance: Float, val bounds: Rect) {
        val requiredWidth: Float
            get() = maxOf(advance, advance - bounds.left * 2f, bounds.right * 2f - advance)
    }

    private fun readProjectImage(path: String?, w: Int, h: Int, preserveAlpha: Boolean): Bitmap? =
        importOrNull {
            val file = path?.let(::File)?.takeIf { it.isFile } ?: return@importOrNull null
            decodeCropped(w, h, preserveAlpha) { file.inputStream() }
        }

    private fun renderBackdrop(w: Int, h: Int, preset: BackdropPreset): Bitmap {
        val (top, bottom) = preset.gradientColors()
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setHasAlpha(false)
            val canvas = Canvas(this)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(0f, 0f, w * 0.64f, h.toFloat(), top, bottom, Shader.TileMode.CLAMP)
            }
            canvas.drawPaint(paint)
            paint.shader = null
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1f
            paint.color = 0x22ffffff
            for (ring in 1..4) {
                canvas.drawCircle(w * 0.82f, h * 0.64f, w * (0.2f + ring * 0.15f), paint)
            }
        }
    }

    private fun renderForegroundArch(w: Int, h: Int, peakX: Float, peakY: Float): Bitmap =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            val canvas = Canvas(this)
            val center = peakX.coerceIn(0f, (w - 1).toFloat())
            val crest = peakY.coerceIn(0f, (h - 1).toFloat())
            val halfWidth = (w * 0.42f).coerceAtLeast(1f)
            val edge = Path().apply {
                moveTo(center - halfWidth, h.toFloat())
                quadTo(center - halfWidth * 0.45f, crest, center, crest)
                quadTo(center + halfWidth * 0.45f, crest, center + halfWidth, h.toFloat())
            }
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(0f, crest, 0f, h.toFloat(), 0xeb1e776e.toInt(), 0xf0182634.toInt(), Shader.TileMode.CLAMP)
            }
            canvas.drawPath(Path(edge).apply { close() }, paint)
            paint.shader = null
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f
            paint.color = 0xf583e6c6.toInt()
            canvas.drawPath(edge, paint)
        }
}

private inline fun <T> importOrNull(block: () -> T?): T? = try {
    block()
} catch (_: IOException) {
    null
} catch (_: IllegalArgumentException) {
    null
} catch (_: SecurityException) {
    null
}

private fun loadTypeface(file: File): Typeface? = try {
    if (!file.isFile) null else Typeface.createFromFile(file).takeIf { typeface ->
        Paint().apply { this.typeface = typeface }.measureText("0123456789:") > 0f
    }
} catch (_: RuntimeException) {
    null
}

private fun decodeCropped(w: Int, h: Int, preserveAlpha: Boolean, open: () -> InputStream?): Bitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    val bounds = open() ?: return null
    bounds.use { BitmapFactory.decodeStream(it, null, options) }
    if (options.outWidth <= 0 || options.outHeight <= 0) return null

    val sourceWidth = options.outWidth
    val sourceHeight = options.outHeight
    var sample = 1
    while (sourceWidth / sample / 2 >= w && sourceHeight / sample / 2 >= h) sample *= 2
    // Bound the decode size even for panoramas that would otherwise retain an oversized crop margin.
    while ((sourceWidth.toLong() / sample) * (sourceHeight.toLong() / sample) > 16_000_000L) sample *= 2
    options.inJustDecodeBounds = false
    options.inSampleSize = sample
    options.inPreferredConfig = Bitmap.Config.ARGB_8888
    val source = open()?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
    try {
        val scale = maxOf(w.toFloat() / source.width, h.toFloat() / source.height)
        val left = (w - source.width * scale) / 2f
        val top = (h - source.height * scale) / 2f
        val target = RectF(left, top, w - left, h - top)
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setHasAlpha(preserveAlpha)
            if (!preserveAlpha) eraseColor(Color.BLACK)
            Canvas(this).drawBitmap(source, null, target, Paint(Paint.FILTER_BITMAP_FLAG))
        }
    } finally {
        source.recycle()
    }
}

private fun Bitmap.hasVisiblePixels(): Boolean {
    val row = IntArray(width)
    for (y in 0 until height) {
        getPixels(row, 0, width, 0, y, width, 1)
        if (row.any { it ushr 24 != 0 }) return true
    }
    return false
}

private fun Bitmap.writePng(output: OutputStream) {
    if (!compress(Bitmap.CompressFormat.PNG, 100, output)) throw IOException("Could not encode watch face PNG")
}

private fun Bitmap.pngBytes(): ByteArray = ByteArrayOutputStream().use {
    writePng(it)
    it.toByteArray()
}

private fun blurBackground(bitmap: Bitmap, radius: Int) {
    val w = bitmap.width
    val h = bitmap.height
    val pixels = IntArray(w * h)
    val horizontal = IntArray(pixels.size)
    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
    for (y in 0 until h) blurLine(pixels, horizontal, y * w, 1, w, radius)
    for (x in 0 until w) blurLine(horizontal, pixels, x, w, h, radius)
    bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
}

private fun blurLine(source: IntArray, target: IntArray, start: Int, step: Int, length: Int, radius: Int) {
    val last = length - 1
    val window = radius * 2 + 1
    var red = 0
    var green = 0
    var blue = 0
    for (offset in -radius..radius) {
        val color = source[start + offset.coerceIn(0, last) * step]
        red += Color.red(color)
        green += Color.green(color)
        blue += Color.blue(color)
    }
    for (index in 0 until length) {
        target[start + index * step] = Color.rgb(red / window, green / window, blue / window)
        val leaving = source[start + (index - radius).coerceAtLeast(0) * step]
        val entering = source[start + (index + radius + 1).coerceAtMost(last) * step]
        red += Color.red(entering) - Color.red(leaving)
        green += Color.green(entering) - Color.green(leaving)
        blue += Color.blue(entering) - Color.blue(leaving)
    }
}
