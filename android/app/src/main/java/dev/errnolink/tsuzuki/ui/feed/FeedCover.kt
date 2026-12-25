package dev.errnolink.tsuzuki.ui.feed

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.ScaleFactor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.core.graphics.createBitmap
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.transformations
import coil3.size.Precision
import coil3.size.Scale
import coil3.transform.Transformation
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.ui.shell.LocalCoverGround
import dev.errnolink.tsuzuki.ui.shell.coverMark
import tachiyomi.domain.manga.model.MangaCover

private const val SlotWidth = 2
private const val SlotHeight = 3

/** The whole cover, always. What rounding leaves open, under two pixels, is closed by stretching and not by a hairline. */
internal object FeedCoverScale : ContentScale {
    override fun computeScaleFactor(srcSize: Size, dstSize: Size): ScaleFactor {
        val fit = ContentScale.Fit.computeScaleFactor(srcSize, dstSize)
        val open = maxOf(dstSize.width - srcSize.width * fit.scaleX, dstSize.height - srcSize.height * fit.scaleY)
        return if (open < 2f) ContentScale.FillBounds.computeScaleFactor(srcSize, dstSize) else fit
    }
}

/** A cover in a slot that keeps its size, whatever the shape of the cover and before it is there. */
@Composable
internal fun FeedCover(cover: MangaCover, corner: Dp, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var ground by remember(cover) { mutableStateOf<FeedGround?>(null) }
    // Decoded to fit: the scale above is unknown to Coil, which would decode a wide cover to the slot's height.
    val picture = remember(cover, context) { ImageRequest.Builder(context).data(cover).scale(Scale.FIT).build() }
    Box(
        modifier.coverMark(LocalCoverGround.current).aspectRatio(SlotWidth / SlotHeight.toFloat()).clip(RoundedCornerShape(corner))
            .background(TsuzukiTheme.colors.elevated),
    ) {
        ground?.let { ground ->
            val behind = remember(cover, context, ground) {
                ImageRequest.Builder(context).data(cover)
                    .size(FeedGround.WIDTH, FeedGround.HEIGHT).scale(Scale.FILL).precision(Precision.EXACT)
                    .allowHardware(false).transformations(ground.transformation).build()
            }
            AsyncImage(behind, contentDescription = null, Modifier.matchParentSize(), contentScale = ContentScale.FillBounds)
        }
        AsyncImage(
            picture, contentDescription = null, Modifier.matchParentSize(), contentScale = FeedCoverScale,
            onSuccess = { ground = FeedGround.behind(it.result.image.width, it.result.image.height) },
        )
    }
}

/**
 * What fills the slot around a whole cover. The cover is decoded at a few hundred pixels, softened once and
 * stretched over the slot; it needs no blur effect, so every Android version draws the same. Coil keeps the
 * result apart from the cover itself, because the transformation is part of its key.
 */
internal enum class FeedGround {
    /** For the thin strips beside a common cover: its own edge colours carry on, so it seems to reach the end of the slot. */
    Edges,

    /** For a cover of another shape: a dark, quiet copy that is clearly not part of it. */
    Backdrop,
    ;

    val transformation: Transformation = object : Transformation() {
        override val cacheKey = "feed-ground-$name"
        override suspend fun transform(input: Bitmap, size: coil3.size.Size): Bitmap = drawn(input)
    }

    private fun drawn(input: Bitmap): Bitmap {
        val out = createBitmap(WIDTH, HEIGHT)
        // The edges have to lie beside their own place on the cover, so there the picture takes the shape of the slot.
        val scale = maxOf(WIDTH / input.width.toFloat(), HEIGHT / input.height.toFloat())
        val left = if (this == Edges) 0f else (WIDTH - input.width * scale) / 2
        val top = if (this == Edges) 0f else (HEIGHT - input.height * scale) / 2
        Canvas(out).drawBitmap(input, null, RectF(left, top, WIDTH - left, HEIGHT - top), Paint(Paint.FILTER_BITMAP_FLAG))
        val pixels = IntArray(WIDTH * HEIGHT)
        out.getPixels(pixels, 0, WIDTH, 0, 0, WIDTH, HEIGHT)
        val soft = when (this) {
            Edges -> edges(pixels, sides = input.width * SlotHeight < input.height * SlotWidth)
            Backdrop -> average(average(pixels, 100), BACKDROP_BRIGHTNESS_PERCENT)
        }
        out.setPixels(soft, 0, WIDTH, 0, 0, WIDTH, HEIGHT)
        return out
    }

    /** The outermost line on either side runs on to the middle, softened along its length; nothing from deeper in the cover mixes in. */
    private fun edges(pixels: IntArray, sides: Boolean) = IntArray(pixels.size) { index ->
        val x = index % WIDTH
        val y = index / WIDTH
        if (sides) {
            val edge = if (x < WIDTH / 2) 0 else WIDTH - 1
            mean(pixels, edge..edge, y - 1..y + 1, 100)
        } else {
            val edge = if (y < HEIGHT / 2) 0 else HEIGHT - 1
            mean(pixels, x - 1..x + 1, edge..edge, 100)
        }
    }

    /** Each pixel becomes the mean of itself and its neighbours, at [brightness] percent. */
    private fun average(pixels: IntArray, brightness: Int) = IntArray(pixels.size) { index ->
        val x = index % WIDTH
        val y = index / WIDTH
        mean(pixels, x - 1..x + 1, y - 1..y + 1, brightness)
    }

    private fun mean(pixels: IntArray, columns: IntRange, rows: IntRange, brightness: Int): Int {
        var red = 0
        var green = 0
        var blue = 0
        for (row in rows) for (column in columns) {
            val pixel = pixels[row.coerceIn(0, HEIGHT - 1) * WIDTH + column.coerceIn(0, WIDTH - 1)]
            red += pixel shr 16 and 0xFF
            green += pixel shr 8 and 0xFF
            blue += pixel and 0xFF
        }
        val share = (columns.last - columns.first + 1) * (rows.last - rows.first + 1) * 100
        return (0xFF shl 24) or (red * brightness / share shl 16) or (green * brightness / share shl 8) or (blue * brightness / share)
    }

    companion object {
        const val WIDTH = 20
        const val HEIGHT = 30
        private const val BACKDROP_BRIGHTNESS_PERCENT = 38

        /** Up to this much of the slot, in percent, may lie open as strips. Covers from about 0.57 to 0.78 wide for 1 high stay under it. */
        private const val STRIP_LIMIT_PERCENT = 15

        /** Null while the size is not known, and for a cover of exactly the slot's shape. */
        fun behind(width: Int, height: Int): FeedGround? {
            if (width <= 0 || height <= 0) return null
            val across = width.toLong() * SlotHeight
            val down = height.toLong() * SlotWidth
            return when {
                across == down -> null
                minOf(across, down) * 100 >= maxOf(across, down) * (100 - STRIP_LIMIT_PERCENT) -> Edges
                else -> Backdrop
            }
        }
    }
}
