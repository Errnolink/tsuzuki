package dev.errnolink.tsuzuki.reader.engine.decode

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Picture
import android.graphics.Rect
import android.os.Build
import androidx.compose.ui.graphics.Color
import androidx.core.graphics.createBitmap
import coil3.size.Size
import coil3.transform.Transformation

class SplitDoublePageVerticalTransformation(
    private val invert: Boolean = false,
) : Transformation() {

    override val cacheKey: String = "${this::class.java.name}-$invert"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        if (input.width <= input.height || input.width < 2 || input.isRecycled) return input
        val src = input.toSoftwareCopyIfNeeded() ?: return input
        return try {
            val halfWidth = src.width / 2
            val height = src.height
            val upperLeft = invert
            val firstSrc = if (upperLeft) Rect(0, 0, halfWidth, height) else Rect(halfWidth, 0, src.width, height)
            val secondSrc = if (upperLeft) Rect(halfWidth, 0, src.width, height) else Rect(0, 0, halfWidth, height)
            val outWidth = maxOf(firstSrc.width(), secondSrc.width())
            val config = src.config?.takeIf { it != Bitmap.Config.HARDWARE } ?: Bitmap.Config.ARGB_8888
            val out = createBitmap(outWidth, height * 2, config)
            val canvas = Canvas(out)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(src, firstSrc, Rect(0, 0, firstSrc.width(), height), paint)
            canvas.drawBitmap(src, secondSrc, Rect(0, height, secondSrc.width(), height * 2), paint)
            out
        } finally {
            if (src !== input && !src.isRecycled) src.recycle()
        }
    }
}

class WidePageCenterMarginTransformation(
    private val marginPx: Int,
    private val gutterColor: Int,
) : Transformation() {

    override val cacheKey: String = "${this::class.java.name}-$marginPx-$gutterColor"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        if (marginPx <= 0 || input.width <= input.height || input.width < 2 || input.isRecycled) return input
        val src = input.toSoftwareCopyIfNeeded() ?: return input
        return try {
            val halfWidth = src.width / 2
            val height = src.height
            val config = src.config?.takeIf { it != Bitmap.Config.HARDWARE } ?: Bitmap.Config.ARGB_8888
            val out = createBitmap(src.width + marginPx, height, config)
            val canvas = Canvas(out)
            canvas.drawColor(gutterColor)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(src, Rect(0, 0, halfWidth, height), Rect(0, 0, halfWidth, height), paint)
            canvas.drawBitmap(
                src,
                Rect(halfWidth, 0, src.width, height),
                Rect(halfWidth + marginPx, 0, src.width + marginPx, height),
                paint,
            )
            out
        } finally {
            if (src !== input && !src.isRecycled) src.recycle()
        }
    }
}

private fun Bitmap.toSoftwareCopyIfNeeded(): Bitmap? {
    if (isRecycled) return null
    return if (config == Bitmap.Config.HARDWARE) {
        copy(Bitmap.Config.ARGB_8888, false)
    } else {
        this
    }
}

/** What the edges of a picture look like, which is what the automatic background follows. */
enum class EdgeShade {
    Dark,
    Light,
    Mixed;

    fun color(fallback: Color): Color =
        when (this) {
            Dark -> Color.Black
            Light -> Color.White
            Mixed -> fallback
        }
}

/**
 * The shade found for a picture, kept so a page that comes back starts on its own background. The
 * shade depends on what was drawn, so it only counts for the same [variant] (the transformations).
 * The fallback colour is not kept: it follows the reader theme, which can change.
 */
data class SmartBackground(val variant: String, val shade: EdgeShade)

fun chooseSmartBackgroundColor(bitmap: Bitmap, fallback: Color): Color =
    edgeShade(bitmap)?.color(fallback) ?: fallback

/** Shade of the outer rows and columns of [bitmap], or null when it cannot be read. */
fun edgeShade(bitmap: Bitmap): EdgeShade? {
    if (bitmap.isRecycled) return null
    val width = bitmap.width
    val height = bitmap.height
    if (width < 4 || height < 4) return null
    val columns = 0 until width step maxOf(1, width / 16)
    val rows = 0 until height step maxOf(1, height / 16)
    val pixels =
        try {
            hardwareEdgePixels(bitmap, columns, rows) ?: copiedEdgePixels(bitmap, columns, rows)
        } catch (_: Exception) {
            null
        } ?: return null

    var darkCount = 0
    var lightCount = 0
    var samples = 0
    for (c in pixels) {
        if ((c ushr 24) and 0xFF < 200) continue
        val luma = 0.299 * ((c ushr 16) and 0xFF) + 0.587 * ((c ushr 8) and 0xFF) + 0.114 * (c and 0xFF)
        if (luma < 64.0) darkCount++ else if (luma > 192.0) lightCount++
        samples++
    }
    return when {
        samples == 0 -> null
        darkCount * 2 >= samples -> EdgeShade.Dark
        lightCount * 2 >= samples -> EdgeShade.Light
        else -> EdgeShade.Mixed
    }
}

/** Reads the edge pixels one by one. A HARDWARE bitmap has to be copied whole for that. */
private fun copiedEdgePixels(bitmap: Bitmap, columns: IntProgression, rows: IntProgression): IntArray? {
    val readable = bitmap.toSoftwareCopyIfNeeded() ?: return null
    return try {
        val lastRow = bitmap.height - 1
        val lastColumn = bitmap.width - 1
        val top = columns.map { readable.getPixel(it, 0) }
        val bottom = columns.map { readable.getPixel(it, lastRow) }
        val left = rows.map { readable.getPixel(0, it) }
        val right = rows.map { readable.getPixel(lastColumn, it) }
        (top + bottom + left + right).toIntArray()
    } finally {
        if (readable !== bitmap && !readable.isRecycled) readable.recycle()
    }
}

/**
 * The same pixels as [copiedEdgePixels] from a HARDWARE bitmap, without bringing the whole texture
 * back from the GPU: they are drawn unscaled into a bitmap a few pixels high, and only that one is
 * copied. Null when the bitmap is not a HARDWARE one, the system did not draw it, or Android is older than 9, which
 * cannot make a bitmap from a picture.
 */
private fun hardwareEdgePixels(bitmap: Bitmap, columns: IntProgression, rows: IntProgression): IntArray? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || bitmap.config != Bitmap.Config.HARDWARE) return null
    return try {
        val picture = Picture()
        drawEdgePixels(picture.beginRecording(maxOf(columns.count(), rows.count()), 4), bitmap, columns, rows)
        picture.endRecording()
        val small = Bitmap.createBitmap(picture)
        val readable = small.copy(Bitmap.Config.ARGB_8888, false)
        small.recycle()
        val pixels = readable?.let { readEdgePixels(it, columns.count(), rows.count()) }
        readable?.recycle()
        // Nothing at all drawn means that it did not work, not that the page is transparent.
        pixels?.takeIf { drawn -> drawn.any { it != 0 } }
    } catch (_: Exception) {
        null
    }
}

/** Top, bottom, left and right edge of [bitmap] as the four rows of a small picture. */
internal fun drawEdgePixels(canvas: Canvas, bitmap: Bitmap, columns: IntProgression, rows: IntProgression) {
    val lastRow = bitmap.height - 1
    val lastColumn = bitmap.width - 1
    val paint = Paint().apply { isFilterBitmap = false }
    fun pick(x: Int, y: Int, toX: Int, toY: Int) =
        canvas.drawBitmap(bitmap, Rect(x, y, x + 1, y + 1), Rect(toX, toY, toX + 1, toY + 1), paint)
    columns.forEachIndexed { i, x ->
        pick(x, 0, i, 0)
        pick(x, lastRow, i, 1)
    }
    rows.forEachIndexed { i, y ->
        pick(0, y, i, 2)
        pick(lastColumn, y, i, 3)
    }
}

/** Reads back what [drawEdgePixels] drew, in the order of [copiedEdgePixels]. */
internal fun readEdgePixels(small: Bitmap, columnCount: Int, rowCount: Int): IntArray {
    val pixels = IntArray((columnCount + rowCount) * 2)
    small.getPixels(pixels, 0, columnCount, 0, 0, columnCount, 2)
    small.getPixels(pixels, columnCount * 2, rowCount, 0, 2, rowCount, 2)
    return pixels
}
