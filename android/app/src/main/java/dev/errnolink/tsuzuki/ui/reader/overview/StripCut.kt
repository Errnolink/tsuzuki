package dev.errnolink.tsuzuki.ui.reader.overview

import kotlin.math.abs
import kotlin.math.ceil

/** A place in a strip that stays the same when heights change: [share] counts from the top of the page's picture. Above 1 it lies in the gap below. */
internal data class StripSpot(val page: Int, val share: Float)

/**
 * A long strip cut into screenfuls. Everything is in pixels of the reader's own screen, so a tile is the screen as it
 * will be. A page whose height nobody knows yet stands in with a guess; see [recut] for what happens once it is known.
 */
internal class StripCut private constructor(
    val heights: FloatArray,
    val known: BooleanArray,
    val gap: Float,
    val screen: Float,
    /** Where each tile starts. Regular from the kept tile on; above it neighbours may share a little of the strip. */
    val tiles: FloatArray,
) {
    val tops: FloatArray = topsOf(heights, gap)
    val total: Float = if (heights.isEmpty()) 0f else tops.last() + heights.last()

    /** How much of the strip tile [index] shows; less than a screen at the end only. */
    fun tileHeight(index: Int): Float = (total - tiles[index]).coerceIn(0f, screen)

    fun pageAt(y: Float): Int {
        val found = tops.binarySearch(y)
        return (if (found >= 0) found else -found - 2).coerceIn(0, heights.lastIndex.coerceAtLeast(0))
    }

    fun spotAt(y: Float): StripSpot {
        val page = pageAt(y)
        val inside = (y - tops[page]).coerceAtLeast(0f)
        val height = heights[page]
        return StripSpot(page, if (inside <= height) inside / height else 1f + (inside - height) / gap.coerceAtLeast(1f))
    }

    fun yOf(spot: StripSpot): Float = tops[spot.page] + inside(spot, heights[spot.page])

    /** How far below the top of its page [spot] lies when that page is [height] tall. */
    fun inside(spot: StripSpot, height: Float): Float =
        if (spot.share <= 1f) spot.share * height else height + (spot.share - 1f) * gap

    /** The tile that shows [y] at its top or, failing that, further down. [slack] forgives a place that was rounded on its way here. */
    fun tileAt(y: Float, slack: Float = 0.5f): Int {
        val found = tiles.binarySearch(y + slack)
        return (if (found >= 0) found else -found - 2).coerceIn(0, tiles.lastIndex.coerceAtLeast(0))
    }

    /** How far the reader is when the top of the screen stands at [y]. */
    fun progress(y: Float): Float = if (total <= screen) 0f else (y / (total - screen)).coerceIn(0f, 1f)

    /** The result of [recut]; [kept] is the new number of the tile that had to stay. */
    class Recut(val cut: StripCut, val kept: Int)

    /**
     * Takes in heights that became known. The top of tile [keep] shows the same place as before and stays the first of a
     * row of [columns]. Guesses above it give or take what a known page there needs more or less, so the tiles above
     * keep their cut as well. Only when no guess is left to do that do they move closer together: nothing of the strip
     * is left out, and none of them is squashed.
     */
    fun recut(height: (Int) -> Float, keep: Int, columns: Int): Recut {
        val before = tiles.getOrElse(keep) { 0f }
        val spot = spotAt(before)
        val next = heights.copyOf()
        val sure = known.copyOf()
        for (page in next.indices) {
            val now = height(page)
            if (now > 0f) {
                next[page] = now
                sure[page] = true
            }
        }
        val usual = median(next.filterIndexed { page, _ -> sure[page] })
        if (usual != null) {
            for (page in next.indices) if (!sure[page] && (page > spot.page || known.none { it })) next[page] = usual
        }
        val inside = inside(spot, next[spot.page])
        val guessed = (0 until spot.page).filter { !sure[it] }
        if (guessed.isNotEmpty()) {
            val fixed = (0 until spot.page).sumOf { (if (sure[it]) next[it] else 0f).toDouble() + gap }
            val stretch = ((before - inside - fixed) / guessed.sumOf { next[it].toDouble() }).toFloat().coerceIn(0.5f, 2f)
            guessed.forEach { next[it] *= stretch }
        }
        val exact = topsOf(next, gap)[spot.page] + inside
        val same = abs(exact - before) < 0.5f
        val row = screen * columns
        val above = if (same) keep else ceil(exact / row - 0.0005f).toInt().coerceAtLeast(0) * columns
        val total = next.sum() + gap * (next.size - 1)
        val tiles = buildList {
            repeat(above) { add(if (same) tiles[it] else exact * it / above) }
            addAll(screens(if (above == 0) 0f else exact, total, screen))
        }
        return Recut(StripCut(next, sure, gap, screen, tiles.toFloatArray()), above)
    }

    companion object {
        /** [height] gives a page's height in pixels, or 0 while nobody knows it. [guess] serves until one is known. */
        fun of(pages: Int, gap: Float, screen: Float, guess: Float, height: (Int) -> Float): StripCut {
            val given = FloatArray(pages, height)
            val usual = median(given.filter { it > 0f }) ?: guess
            val known = BooleanArray(pages) { given[it] > 0f }
            val heights = FloatArray(pages) { if (known[it]) given[it] else usual }
            val total = heights.sum() + gap * (pages - 1).coerceAtLeast(0)
            return StripCut(heights, known, gap, screen, screens(0f, total, screen).toFloatArray())
        }

        private fun topsOf(heights: FloatArray, gap: Float): FloatArray {
            var top = 0f
            return FloatArray(heights.size) { page -> top.also { top += heights[page] + gap } }
        }

        /** The tops of whole screens from [from] on. A last bit too low to see is no tile of its own. */
        private fun screens(from: Float, total: Float, screen: Float): List<Float> = buildList {
            if (total <= 0f || screen <= 0f) return@buildList
            add(from)
            var step = 1
            while (total - (from + step * screen) > screen * 0.02f) add(from + step++ * screen)
        }

        private fun median(values: List<Float>): Float? = values.sorted().let { it.getOrNull(it.size / 2) }
    }
}

/**
 * The reader counts a place as a share of its list items: a page together with the gap under it, or the slices a tall
 * page is cut into, each counted alike. [parts] are the heights of those items without the gap, in any unit;
 * [inside] is the place in pixels below the top of a page [height] pixels tall, and [gap] what follows its last part.
 */
internal fun shareForReader(inside: Float, height: Float, gap: Float, parts: FloatArray): Float {
    val sum = parts.sum()
    if (parts.size <= 1 || sum <= 0f) return (inside / (height + gap)).coerceIn(0f, 1f)
    var top = 0f
    for (index in parts.indices) {
        val part = parts[index] / sum * height
        val whole = part + if (index == parts.lastIndex) gap else 0f
        if (inside < top + whole || index == parts.lastIndex) {
            // The reader rounds down to a slice, so the first line of one must not fall into the slice before.
            return ((index + ((inside - top) / whole).coerceIn(0f, 1f)) / parts.size + 1e-6f).coerceIn(0f, 1f)
        }
        top += whole
    }
    return 0f
}

/** The way back from [shareForReader]: pixels below the top of the page. */
internal fun insideFromReader(share: Float, height: Float, gap: Float, parts: FloatArray): Float {
    val sum = parts.sum()
    if (parts.size <= 1 || sum <= 0f) return share * (height + gap)
    val scaled = share.coerceIn(0f, 0.9999f) * parts.size
    val index = scaled.toInt().coerceIn(0, parts.lastIndex)
    val above = parts.take(index).sum() / sum * height
    val part = parts[index] / sum * height + if (index == parts.lastIndex) gap else 0f
    return above + (scaled - index) * part
}

/** The numbers under which the small pictures of a strip are kept: a page, a stretch of it, and how sharp it is. */
internal object StripBand {
    /** The height of one stretch in widths of the page. */
    const val SHAPE = 1.5f

    fun key(page: Int, band: Int, sharp: Boolean): Int = (page shl 12) or ((if (sharp) 1 else 0) shl 11) or band.coerceIn(0, 2047)
    fun page(key: Int): Int = key ushr 12
    fun sharp(key: Int): Boolean = key ushr 11 and 1 == 1
    fun band(key: Int): Int = key and 2047

    /**
     * The stretches between [from] and [to], in reader pixels. Of a page whose shape is not [seen] only the first is
     * named: making it is what finds the shape.
     */
    fun between(cut: StripCut, from: Float, to: Float, width: Float, sharp: Boolean, seen: (Int) -> Float?): List<Int> {
        if (cut.heights.isEmpty() || width <= 0f || to <= from) return emptyList()
        return buildList {
            for (page in cut.pageAt(from)..cut.pageAt(to)) {
                val top = cut.tops[page]
                val height = cut.heights[page]
                if (top >= to || top + height <= from) continue
                val shape = seen(page)
                if (shape == null) {
                    add(key(page, 0, false))
                    continue
                }
                // In widths of the page, as the picture has it.
                val scale = shape / height
                val first = ((from - top).coerceAtLeast(0f) * scale / SHAPE).toInt()
                val end = ((to - top).coerceAtMost(height) * scale).coerceAtMost(shape)
                var band = first
                while (band * SHAPE < end - 0.001f) add(key(page, band++, sharp))
            }
        }
    }
}
