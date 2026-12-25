package dev.errnolink.tsuzuki.widget

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import kotlin.math.ceil
import kotlin.math.roundToInt

// All measures here are dp. Letters are dp too, already grown by the reader's font size.

/** A cover never gets larger than this, however large the widget. */
const val CoverMaxWidth = 104f
internal const val CoverMaxHeight = CoverMaxWidth * 1.5f

/** Glance puts no more than ten things in one row. */
private const val PerShelfMax = 8
private const val ShelvesMax = 4
internal const val CoversMax = PerShelfMax * ShelvesMax

const val BoardHeight = 6f
/** How far the board reaches past the outer covers. */
internal const val Overhang = 6f
const val BookGap = 8f
const val BetweenShelves = 10f
/** Room around a cover for its shadow. */
const val ShadowRoom = 4f
internal const val CounterPadding = 10f
/** Between a cover and words that stand next to it. */
internal const val BesideGap = 8f
private const val Side = 2 * Overhang - BookGap

private const val LetterSize = 12f
private const val LetterSizeWithCount = 10f
private const val LetterSizeLeast = 8f
private const val NameSize = 16f
private const val CounterSize = 14f

/** Below this a cover says nothing. It grows with the font size, because the words under it need the width. */
private const val CoverLeastWidth = 36f
private const val CoverLeastHeight = 40f

fun wordsHeight(fontScale: Float) = 16.5f * fontScale + 3f

/**
 * Where everything stands. [shelves] holds the number of covers on each; [more] titles found no place.
 * A [slot] is the width that one cover and its words have, with the gap to the next one.
 */
data class ShelfPlan(val shelves: List<Int>, val coverWidth: Float, val slot: Float, val more: Int, val counterWidth: Float, val beside: Boolean) {
    val coverHeight get() = coverWidth * 1.5f
    val shown get() = shelves.sum()
}

/**
 * Shows as many titles as it can, and then takes the number of shelves that makes the covers largest.
 * [wordsWidth] is the widest of the words at their full size.
 */
fun planShelves(width: Float, height: Float, titles: Int, fontScale: Float, wordsWidth: Float, counterWidth: (Int) -> Float): ShelfPlan {
    val under = ShadowRoom + BoardHeight + wordsHeight(fontScale)
    if (height - under < CoverLeastHeight) return planLow(width, height, titles, wordsWidth, counterWidth)
    val shelvesFit = ((height + BetweenShelves) / (CoverLeastHeight + under + BetweenShelves)).toInt().coerceIn(1, ShelvesMax)
    val leastSlot = CoverLeastWidth * fontScale + BookGap
    val fit = ((width - Side) / leastSlot).toInt().coerceIn(1, PerShelfMax)

    fun plan(shelves: Int): ShelfPlan {
        val tall = ((height - BetweenShelves * (shelves - 1)) / shelves - under).coerceAtMost(CoverMaxHeight)
        val counts: List<Int>
        val counter: Float
        if (titles <= shelves * fit) {
            val each = ceil(titles / shelves.toFloat()).toInt()
            counts = List(shelves) { (titles - it * each).coerceIn(0, each) }.filter { it > 0 }
            counter = 0f
        } else {
            counter = counterWidth(titles - shelves * fit + fit)
            val last = ((width - Side - counter) / leastSlot).toInt().coerceIn(1, fit)
            counts = List(shelves) { if (it == shelves - 1) last else fit }
        }
        val widest = minOf((width - Side) / counts.max(), (width - Side - counter) / counts.last())
        val cover = minOf(widest - BookGap, tall / 1.5f).coerceAtLeast(1f)
        // Spare width goes to the words, but the covers stay together.
        val slot = minOf(widest, maxOf(cover, minOf(wordsWidth, cover * 1.6f)) + BookGap)
        return ShelfPlan(counts, cover, slot, titles - counts.sum(), counter, beside = false)
    }
    return (1..shelvesFit.coerceAtMost(titles)).map(::plan).reduce { best, next ->
        when {
            next.shown != best.shown -> if (next.shown > best.shown) next else best
            // Another shelf has to be worth it.
            next.coverWidth > best.coverWidth * 1.15f -> next
            else -> best
        }
    }
}

/** Too low for words under the covers, so they stand next to them. */
private fun planLow(width: Float, height: Float, titles: Int, wordsWidth: Float, counterWidth: (Int) -> Float): ShelfPlan {
    val cover = ((height - ShadowRoom - BoardHeight) / 1.5f).coerceIn(1f, CoverMaxWidth)
    val slot = cover + BesideGap + wordsWidth + BookGap
    val fit = ((width - Side) / slot).toInt().coerceIn(1, PerShelfMax)
    if (titles <= fit) return ShelfPlan(listOf(titles), cover, minOf(slot, width - Side), 0, 0f, beside = true)
    val counter = counterWidth(titles)
    val shown = ((width - Side - counter) / slot).toInt().coerceIn(1, fit)
    return ShelfPlan(listOf(shown), cover, minOf(slot, (width - Side - counter) / shown), titles - shown, counter, beside = true)
}

/** The words of one cover: the chapter that a tap opens and, when there is room, how many more are new after it. */
internal data class ShelfWords(val chapter: String, val more: String?)

/** Measures words the way the launcher will draw them. */
internal class Letters(private val density: Float, private val fontScale: Float) {
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG)

    fun width(words: ShelfWords, size: Float = LetterSize * fontScale): Float =
        // The space between the two is a margin in the layout.
        measure(words.chapter, size, bold = true) + (words.more?.let { 3f + measure(it, size, bold = false) } ?: 0f) + 1f

    /** Large already, so it stops growing at 1.5 and leaves the width to the chapters. */
    fun counterSize() = CounterSize * fontScale.coerceAtMost(1.5f)

    fun counterWidth(more: Int) = CounterPadding + measure("+$more", counterSize(), bold = true) + 2f

    /** One size for all, so that the row is calm, and nothing cut: words get smaller first, then drop their count. */
    fun fit(all: List<ShelfWords>, room: Float, unnamed: String): Pair<Float, List<ShelfWords>> {
        val named = all.map { words ->
            // The name of a chapter without a number can be as long as a sentence.
            val fits = width(words.copy(more = null), LetterSizeLeast * fontScale) <= room
            if (fits || words.chapter.any(Char::isDigit) && words.chapter.length <= NumberLength) words else words.copy(chapter = unnamed)
        }
        val size = named.minOf { words ->
            steps(LetterSizeWithCount).firstOrNull { width(words, it) <= room }
                ?: steps(LetterSizeLeast).firstOrNull { width(words.copy(more = null), it) <= room }
                // Two dp stay free, because letters do not shrink evenly.
                ?: ((room - 2f) / width(words.copy(more = null), 100f) * 100f).coerceAtLeast(1f)
        }
        return size to named.map { if (width(it, size) <= room) it else it.copy(more = null) }
    }

    /** The size and the number of lines at which the whole [name] fits, or null when it would be cut. */
    fun fitName(name: String, width: Float, height: Float): Pair<Float, Int>? {
        val room = (width * density).toInt()
        if (room <= 0) return null
        return generateSequence(NameSize) { it - 1f }.takeWhile { it >= LetterSize }.map { it * fontScale }.firstNotNullOfOrNull { size ->
            set(size, bold = true)
            if (name.split(' ').any { paint.measureText(it) > room }) return@firstNotNullOfOrNull null
            val layout = StaticLayout.Builder.obtain(name, 0, name.length, paint, room).setAlignment(Layout.Alignment.ALIGN_NORMAL).build()
            (size to layout.lineCount).takeIf { layout.height <= height * density }
        }
    }

    private fun steps(least: Float) = generateSequence(LetterSize) { it - 0.5f }.takeWhile { it >= least }.map { it * fontScale }

    private fun measure(text: String, size: Float, bold: Boolean): Float {
        set(size, bold)
        return paint.measureText(text) / density
    }

    private fun set(size: Float, bold: Boolean) {
        paint.textSize = size * density
        paint.typeface = if (bold) android.graphics.Typeface.DEFAULT_BOLD else Medium
    }

    private companion object {
        const val NumberLength = 12
        val Medium: android.graphics.Typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
    }
}

/** The cover as it stands on the board: whole, with round corners and a soft shadow at its top and sides. All in pixels. */
fun standing(cover: Bitmap, width: Int, height: Int, shadow: Int): Bitmap {
    // Halving first keeps a large cover from getting grainy.
    var small = cover
    while (small.width >= width * 2 && small.height >= height * 2) small = small.scale(small.width / 2, small.height / 2)
    val out = createBitmap(width + shadow * 2, height + shadow)
    val canvas = Canvas(out)
    val corner = width * 0.06f
    val left = shadow.toFloat()
    val right = left + width
    val bottom = out.height.toFloat()
    canvas.drawRoundRect(
        left, left + shadow * 0.25f, right, bottom, corner, corner,
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x80000000.toInt()
            maskFilter = BlurMaskFilter(shadow.toFloat().coerceAtLeast(1f), BlurMaskFilter.Blur.NORMAL)
        },
    )
    val picture = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        shader = BitmapShader(small, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(
                Matrix().apply {
                    setScale(width / small.width.toFloat(), height / small.height.toFloat())
                    postTranslate(left, left)
                },
            )
        }
    }
    canvas.drawRoundRect(left, left, right, bottom, corner, corner, picture)
    return out
}

/** The largest size with the shape of [cover] inside [width] by [height]. */
fun wholeCover(cover: Bitmap, width: Float, height: Float): Pair<Float, Float> {
    val scale = minOf(width / cover.width, height / cover.height)
    return cover.width * scale to cover.height * scale
}

internal fun Float.px(density: Float) = (this * density).roundToInt().coerceAtLeast(1)
