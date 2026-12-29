package dev.errnolink.tsuzuki.ui.reader.overview

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import coil3.size.Size
import coil3.transform.Transformation
import dev.errnolink.tsuzuki.reader.engine.decode.CropBordersTransformation
import dev.errnolink.tsuzuki.ui.reader.WebtoonProgressState
import dev.errnolink.tsuzuki.ui.reader.computeThumbSampleSize
import dev.errnolink.tsuzuki.ui.reader.decodePageSoftwareBitmap
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import tachiyomi.decoder.ImageDecoder
import kotlin.math.roundToInt

/** How the reader lays out a strip on its screen, in pixels. */
data class StripMeasure(val width: Float, val height: Float, val left: Float, val inner: Float, val gap: Float, val canvas: Color)

/** What the overview has to know from the reader behind it to show the same strip, and to land on a place in it. */
interface StripReader {
    /** Null until the strip was laid out once. */
    val measure: StripMeasure?
    val progress: StateFlow<WebtoonProgressState>

    /** Whether the reader trims the sides of its pages. It leaves pages alone that it cuts into slices. */
    val crops: Boolean

    /** What the reader does to a wide page before it shows it. */
    val turns: List<Transformation>

    /** The heights of the list items that make up a page, in widths of the page. Empty while the reader does not know the page. */
    fun parts(page: Int): FloatArray

    /** Whether a picture of this size is cut into slices. */
    fun slices(width: Int, height: Int): Boolean

    /** Tells the reader the size of a picture it has not looked at, so that a jump there finds the exact place at once. */
    fun learn(page: Int, width: Int, height: Int, shape: StripShape)
}

/** The picture of a page as the strip shows it: [height] in widths of what is left between [left] and [right], both shares of the file's width. */
data class StripShape(val height: Float, val left: Float = 0f, val right: Float = 1f, val turned: Boolean = false)

/** A page's file, looked at once. */
internal class StripFile(val width: Int, val height: Int, val shape: StripShape)

/** Reads the shape of a page that is on the device. Null when the file cannot be read. */
internal suspend fun readStripFile(page: ReaderPage, reader: StripReader): StripFile? = withContext(Dispatchers.IO) {
    val size = reading { page.size() } ?: return@withContext null
    val (width, height) = size
    val plain = StripShape(height / width.toFloat())
    if (reader.slices(width, height)) return@withContext StripFile(width, height, plain)
    if (width > height && reader.turns.isNotEmpty()) {
        val turned = wholeTurned(page, reader, StripScanWidth) ?: return@withContext StripFile(width, height, plain)
        return@withContext StripFile(width, height, StripShape(turned.height / turned.width.toFloat(), turned = true)).also { turned.recycle() }
    }
    if (!reader.crops) return@withContext StripFile(width, height, plain)
    val small = decodePageSoftwareBitmap(page, StripScanWidth, maxHeightPx = 8000) ?: return@withContext StripFile(width, height, plain)
    val kept = CropBordersTransformation.calculateCropBounds(small, cropTopBottom = false)
    val left = (kept?.left ?: 0) / small.width.toFloat()
    val right = (kept?.right ?: small.width) / small.width.toFloat()
    small.recycle()
    StripFile(width, height, StripShape(plain.height / (right - left), left, right))
}

/** Stretch [band] of a page, [target] pixels wide. Only that part of the file is decoded. */
internal suspend fun decodeStripBand(page: ReaderPage, file: StripFile, reader: StripReader, band: Int, target: Int): ImageBitmap? =
    withContext(Dispatchers.IO) {
        val shape = file.shape
        val picture = if (shape.turned) {
            val whole = wholeTurned(page, reader, target) ?: return@withContext null
            val from = (band * StripBand.SHAPE * whole.width).roundToInt()
            val until = ((band + 1) * StripBand.SHAPE * whole.width).roundToInt().coerceAtMost(whole.height)
            whole.takeRegion(0, from, whole.width, until - from)
        } else {
            val left = (shape.left * file.width).roundToInt()
            val right = (shape.right * file.width).roundToInt()
            val from = (band * StripBand.SHAPE * (right - left)).roundToInt()
            val until = ((band + 1) * StripBand.SHAPE * (right - left)).roundToInt().coerceAtMost(file.height)
            if (until <= from) null else reading { page.region(Rect(left, from, right, until), target) }
        } ?: return@withContext null
        if (picture.width <= target) return@withContext picture.asImageBitmap()
        val height = (picture.height * target / picture.width.toFloat()).roundToInt().coerceAtLeast(1)
        Bitmap.createScaledBitmap(picture, target, height, true).also { if (it !== picture) picture.recycle() }.asImageBitmap()
    }

private inline fun <T> reading(block: () -> T?): T? =
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }

private suspend fun wholeTurned(page: ReaderPage, reader: StripReader, target: Int): Bitmap? {
    var picture = decodePageSoftwareBitmap(page, target * 2) ?: return null
    for (turn in reader.turns) {
        val next = turn.transform(picture, Size.ORIGINAL)
        if (next !== picture) picture.recycle()
        picture = next
    }
    return picture
}

private fun ReaderPage.size(): Pair<Int, Int>? {
    val open = stream ?: return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    open().use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth > 0 && bounds.outHeight > 0) return bounds.outWidth to bounds.outHeight
    // Formats the system does not know, such as JPEG XL.
    val decoder = open().use { ImageDecoder.newInstance(it) } ?: return null
    return try { (decoder.width to decoder.height).takeIf { it.first > 0 && it.second > 0 } } finally { decoder.recycle() }
}

private fun ReaderPage.region(part: Rect, target: Int): Bitmap? {
    val open = stream ?: return null
    val sample = computeThumbSampleSize(part.width(), part.height(), target, maxHeightPx = 0)
    val system = runCatching {
        open().use { source ->
            if (Build.VERSION.SDK_INT >= 31) {
                BitmapRegionDecoder.newInstance(source)
            } else {
                @Suppress("DEPRECATION")
                BitmapRegionDecoder.newInstance(source, false)
            }
        }
    }.getOrNull()
    if (system != null) {
        try {
            val options = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
            system.decodeRegion(part, options)?.let { return it }
        } finally {
            system.recycle()
        }
    }
    val decoder = open().use { ImageDecoder.newInstance(it) }
    if (decoder != null) {
        try {
            decoder.decode(region = part, sampleSize = sample)?.let { return it }
        } finally {
            decoder.recycle()
        }
    }
    // Neither can read a part of this format, a GIF for one. Such a page is small.
    val whole = open().use { BitmapFactory.decodeStream(it) } ?: return null
    return whole.takeRegion(part.left, part.top, part.width(), part.height())
}

private fun Bitmap.takeRegion(x: Int, y: Int, width: Int, height: Int): Bitmap? {
    if (x == 0 && y == 0 && width == this.width && height == this.height) return this
    return try {
        if (height <= 0) null else Bitmap.createBitmap(this, x, y, width, height)
    } finally {
        recycle()
    }
}

/** Wide enough to find the edge of a margin. */
private const val StripScanWidth = 480
