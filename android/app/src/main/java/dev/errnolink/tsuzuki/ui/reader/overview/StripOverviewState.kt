package dev.errnolink.tsuzuki.ui.reader.overview

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.util.lerp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.pow

/** Where the overview puts things, in its own pixels. [top] and [bottom] are kept free for what floats over it. */
internal data class OverviewRoom(
    val view: Size,
    val left: Float,
    val width: Float,
    val top: Float,
    val bottom: Float,
    val columns: Int,
    val gapX: Float,
    val gapY: Float,
) {
    val cell: Float get() = (width - gapX * (columns - 1)) / columns
}

/** The strip as it stands while its zoom is at some point: where its left edge and its first line are, and its size against the reader. */
internal class StripPose(val left: Float, val zero: Float, val scale: Float)

/**
 * The overview of a long strip: a grid of screenfuls at [zoom] 0, one scrolling strip at 1. On the way the tile in
 * [focus] grows from its place in the grid to its place in the strip, and everything else keeps its distance to it.
 */
@Stable
internal class StripOverviewState(cut: StripCut, private val measure: StripMeasure, val room: OverviewRoom, here: Float) {
    var cut by mutableStateOf(cut)
        private set
    var gridScroll by mutableFloatStateOf(0f)
        private set
    var stripScroll by mutableFloatStateOf(0f)
        private set
    val zoom = Animatable(0f)
    var focus by mutableIntStateOf(0)
        private set

    val tileWidth = room.cell
    val tileHeight = tileWidth * measure.height / measure.width
    private val pitch = tileHeight + room.gapY

    /** The strip's size against the reader's screen, in the grid and in the scrolling strip. */
    val gridScale = tileWidth / measure.width
    val stripScale = room.width / measure.width
    private val growth = stripScale / gridScale

    private val rows get() = (cut.tiles.size + room.columns - 1) / room.columns
    private val maxGrid get() = (room.top + rows * pitch - room.gapY + room.bottom - room.view.height).coerceAtLeast(0f)
    private val maxStrip get() = (room.top + cut.total * stripScale + room.bottom - room.view.height).coerceAtLeast(0f)

    init {
        // The place being read stands in the middle, with what came before it above.
        val row = cut.tileAt(here) / room.columns
        val free = room.view.height - room.top - room.bottom
        gridScroll = (row * pitch - (free - tileHeight) / 2f).coerceIn(0f, maxGrid)
        focus = cut.tileAt(here)
    }

    val inGrid: Boolean get() = zoom.value == 0f && !zoom.isRunning
    val inStrip: Boolean get() = zoom.value == 1f && !zoom.isRunning

    /** Where tile [index] stands in the grid. */
    fun tile(index: Int): Rect {
        val left = room.left + index % room.columns * (tileWidth + room.gapX)
        val top = room.top + index / room.columns * pitch - gridScroll
        return Rect(left, top, left + tileWidth, top + cut.tileHeight(index) * gridScale)
    }

    /** The strip at rest. */
    private val restingZero get() = room.top - stripScroll

    fun stripPose(): StripPose {
        val t = zoom.value
        if (t == 1f) return StripPose(room.left, restingZero, stripScale)
        val at = focusRect(t)
        val scale = at.width / measure.width
        return StripPose(at.left, at.top - cut.tiles[focus] * scale, scale)
    }

    /** Where tile [index] of the grid stands while the grid grows around the one in focus. */
    fun growing(index: Int): Rect {
        val t = zoom.value
        val resting = tile(index)
        if (t == 0f) return resting
        val from = tile(focus)
        val at = focusRect(t)
        val k = at.width / tileWidth
        val left = at.left + (resting.left - from.left) * k
        val top = at.top + (resting.top - from.top) * k
        return Rect(left, top, left + resting.width * k, top + resting.height * k)
    }

    private fun focusRect(t: Float): Rect {
        val from = tile(focus)
        val width = tileWidth * growth.pow(t)
        val way = (width - tileWidth) / (room.width - tileWidth).coerceAtLeast(1f)
        val left = lerp(from.left, room.left, way)
        val top = lerp(from.top, restingZero + cut.tiles[focus] * stripScale, way)
        return Rect(left, top, left + width, top + measure.height * width / measure.width)
    }

    /** What part of the way a pinch by [factor] is. */
    fun zoomOf(factor: Float): Float = if (growth <= 1.01f) factor - 1f else kotlin.math.ln(factor) / kotlin.math.ln(growth)

    /** Prepares a zoom around [at]: what lies there in the one view lies there in the other. */
    fun aim(at: Offset) {
        if (cut.tiles.isEmpty()) return
        if (zoom.value > 0.5f) {
            val y = (at.y - restingZero) / stripScale
            focus = cut.tileAt(y, slack = 0f)
            val inside = (y - cut.tiles[focus]) * gridScale
            gridScroll = (room.top + focus / room.columns * pitch + inside - at.y).coerceIn(0f, maxGrid)
        } else {
            val near = cut.tiles.indices.minByOrNull { tile(it).let { r -> hypot(outside(at.x, r.left, r.right), outside(at.y, r.top, r.bottom)) } } ?: return
            val rect = tile(near)
            focus = near
            val y = cut.tiles[near] + (at.y - rect.top).coerceIn(0f, rect.height) / gridScale
            stripScroll = (room.top + y * stripScale - at.y).coerceIn(0f, maxStrip)
        }
    }

    private fun outside(v: Float, from: Float, to: Float) = maxOf(from - v, v - to, 0f)

    /** Moves what is in view by [delta] and returns how far it went. */
    fun scrollBy(delta: Float): Float = when {
        inGrid -> gridScroll.let { from -> gridScroll = (from + delta).coerceIn(0f, maxGrid); gridScroll - from }
        inStrip -> stripScroll.let { from -> stripScroll = (from + delta).coerceIn(0f, maxStrip); stripScroll - from }
        else -> 0f
    }

    val scrolled: Float get() = if (zoom.value > 0.5f) stripScroll else gridScroll
    val scrollEnd: Float get() = if (zoom.value > 0.5f) maxStrip else maxGrid

    /** How far the strip in view is through the chapter. */
    fun stripProgress(): Float = if (maxStrip <= 0f) 0f else (stripScroll / maxStrip).coerceIn(0f, 1f)

    /** The tile under a finger, if there is one. */
    fun tileUnder(at: Offset): Int? = shownTiles().firstOrNull { tile(it).contains(at) }

    /** The place that stands as far down the overview as [at], as the top of the reader's screen that shows it at the same height. */
    fun topFor(at: Offset): Float = ((at.y - restingZero) / stripScale - at.y).coerceIn(0f, cut.total)

    /** The numbers of the tiles that can be seen in the grid at rest. */
    fun shownTiles(): IntRange {
        if (cut.tiles.isEmpty()) return IntRange.EMPTY
        val first = floor((gridScroll - room.top - tileHeight) / pitch).toInt() + 1
        val last = floor((gridScroll + room.view.height - room.top) / pitch).toInt()
        val from = first.coerceAtLeast(0) * room.columns
        return from..((last + 1) * room.columns - 1).coerceAtMost(cut.tiles.lastIndex)
    }

    /** The part of the strip that can be seen in the scrolling view at rest, in reader pixels. */
    fun shownStrip(): ClosedFloatingPointRange<Float> {
        val from = -restingZero / stripScale
        return from.coerceIn(0f, cut.total)..(from + room.view.height / stripScale).coerceIn(0f, cut.total)
    }

    /** Takes in heights that became known; what stands first in either view stays where it is. */
    fun learn(height: (Int) -> Float) {
        val old = cut
        if (old.heights.isEmpty()) return
        val row = (floor((gridScroll - tileHeight) / pitch).toInt() + 1).coerceIn(0, (rows - 1).coerceAtLeast(0))
        val keep = if (zoom.value > 0.5f) focus / room.columns * room.columns else row * room.columns
        val lineY = (stripScroll / stripScale).coerceIn(0f, old.total)
        val line = old.spotAt(lineY)
        val aimed = old.spotAt(old.tiles[focus])
        val recut = old.recut(height, keep, room.columns)
        cut = recut.cut
        gridScroll = (gridScroll + (recut.kept - keep) / room.columns * pitch).coerceIn(0f, maxGrid)
        stripScroll = (stripScroll + (recut.cut.yOf(line) - lineY) * stripScale).coerceIn(0f, maxStrip)
        focus = recut.cut.tileAt(recut.cut.yOf(aimed), slack = 1f)
    }

    /** The pictures to have, the most important first. [sharp] once the scrolling strip stands still. */
    fun wanted(here: Int, sharp: Boolean, seen: (Int) -> Float?): List<Int> {
        val cut = cut
        val out = LinkedHashSet<Int>()
        fun add(from: Float, to: Float, fine: Boolean = false) { out += StripBand.between(cut, from, to, measure.inner, fine, seen) }
        fun addTile(index: Int) = add(cut.tiles[index], cut.tiles[index] + cut.tileHeight(index))
        if (zoom.value > 0.16f || zoom.targetValue == 1f) {
            val shown = shownStrip()
            add(shown.start, shown.endInclusive)
            if (sharp) add(shown.start, shown.endInclusive, fine = true)
        }
        if (zoom.value < 0.8f || zoom.targetValue == 0f) {
            val shown = shownTiles()
            if (here in shown) addTile(here)
            shown.forEach(::addTile)
            if (inGrid) (shown.last + 1..shown.last + room.columns).filter { it in cut.tiles.indices }.forEach(::addTile)
        } else {
            val shown = shownStrip()
            add(shown.endInclusive, shown.endInclusive + measure.height / 2f)
        }
        return out.toList()
    }
}

/** 0 before [from], 1 after [to], smooth in between. */
internal fun ease(t: Float, from: Float, to: Float): Float = ((t - from) / (to - from)).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }

/** Where a pinch comes to rest that started from the view [from] and was let go at [at], still moving at [speed] per second. */
internal fun settledZoom(from: Float, at: Float, speed: Float): Float = when {
    speed > 2f -> 1f
    speed < -2f -> 0f
    from < 0.5f -> if (at > 0.3f) 1f else 0f
    else -> if (at < 0.7f) 0f else 1f
}
