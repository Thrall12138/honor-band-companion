package com.thrall.band.watchface

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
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

    fun importFontFromUri(projectId: String, uri: Uri, fileName: String = "font.ttf"): String? {
        if (fileName.isBlank() || fileName == "." || fileName == ".." ||
            fileName.any { it == '/' || it == '\\' || it == '\u0000' }
        ) {
            return null
        }
        return importOrNull {
            writeAsset(File(projectDir(projectId), fileName)) { stage ->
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
                if (loadWatchFaceTypeface(stage) == null) throw IOException("Invalid font")
            }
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
                ?: renderBackdrop(w, h)).also(bitmaps::add)
            val radius = spec.blurRadius.coerceIn(0, 25)
            if (radius > 0) blurBackground(bg, radius)

            val clock = WatchFaceClockRenderer(spec, context.assets)
            val glyphBitmaps = List(11) { index ->
                Bitmap.createBitmap(clock.glyphWidth(index), clock.height, Bitmap.Config.ARGB_8888).also {
                    bitmaps.add(it)
                    clock.drawGlyph(Canvas(it), index)
                }
            }

            val fg = readProjectImage(spec.foregroundImagePath, w, h, true)?.let { bitmap ->
                bitmaps.add(bitmap)
                bitmap.takeIf { it.hasVisiblePixels() }
            }
            val widgets = WatchFaceWidgetRenderer(spec, context.assets)

            val preview = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also(bitmaps::add)
            val canvas = Canvas(preview)
            canvas.drawBitmap(bg, 0f, 0f, null)
            if (fg != null && !spec.depthEnabled) canvas.drawBitmap(fg, 0f, 0f, null)
            clock.drawPreview(canvas, spec)
            widgets.drawPreview(canvas, spec)
            if (fg != null && spec.depthEnabled) canvas.drawBitmap(fg, 0f, 0f, null)

            val previewPng = preview.pngBytes()
            val previewScale = minOf(1f, 152f / w, 256f / h)
            val thumbnail = Bitmap.createScaledBitmap(
                preview, (w * previewScale).roundToInt().coerceAtLeast(1),
                (h * previewScale).roundToInt().coerceAtLeast(1), true
            )
            if (thumbnail !== preview) bitmaps.add(thumbnail)
            val widgetLayout = spec.copy(widgets = spec.widgets.mapValues { (metric, widget) ->
                if (widget.enabled) widget.copy(rect = widgets.componentBounds(metric, widget.rect)) else widget
            })
            val assets = MagicWfCompiledAssets(
                widgetLayout, thumbnail.asMagicWfBitmap(), bg.asMagicWfBitmap(), fg?.asMagicWfBitmap(),
                glyphBitmaps.take(10).map { it.asMagicWfBitmap() }, glyphBitmaps.last().asMagicWfBitmap(),
                editorScreenWidthPx = context.resources.displayMetrics.widthPixels,
                widgets = widgets.renderAssets()
            )
            val previewPath = withContext(Dispatchers.IO) { assetStore.savePreviewPng(spec.projectId, previewPng) }
            RenderedProjectFiles(assets, previewPath)
        } finally {
            bitmaps.forEach { it.recycle() }
        }
    }

    private fun readProjectImage(path: String?, w: Int, h: Int, preserveAlpha: Boolean): Bitmap? =
        importOrNull {
            val file = path?.let(::File)?.takeIf { it.isFile } ?: return@importOrNull null
            decodeCropped(w, h, preserveAlpha) { file.inputStream() }
        }

    private fun renderBackdrop(w: Int, h: Int): Bitmap {
        val (top, bottom) = defaultWatchFaceGradient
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

internal fun loadWatchFaceTypeface(file: File): Typeface? = try {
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

private fun Bitmap.asMagicWfBitmap(): MagicWfBitmap {
    val argb = IntArray(width * height)
    getPixels(argb, 0, width, 0, 0, width, height)
    return MagicWfBitmap(width, height, argb)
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
