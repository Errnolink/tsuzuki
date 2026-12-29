package dev.errnolink.tsuzuki.ui.reader

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.ui.reader.stage.ReaderStageState
import dev.errnolink.tsuzuki.ui.reader.stage.StageColor
import dev.errnolink.tsuzuki.ui.reader.stage.TopShadeSoft
import dev.errnolink.tsuzuki.ui.reader.stage.topShade
import dev.errnolink.tsuzuki.ui.reader.stage.topShadeAlpha
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** So many rows or columns beside a control stand for the page under it: enough to outweigh a thin line of the drawing. */
private const val PageSample = 4

/** Glass throws a shadow this far. */
private val GlassShadow = 12.dp

private const val Opaque = 0xFF shl 24
private val StageArgb = StageColor.toArgb()

/** The pixels of a small copy of the page. The array is kept for the next copy. */
internal class CopiedPage {
    var width = 0
        private set
    var height = 0
        private set
    var pixels = IntArray(0)
        private set

    fun resize(width: Int, height: Int) {
        this.width = width
        this.height = height
        if (pixels.size != width * height) pixels = IntArray(width * height)
    }

    /**
     * Fills [part] with what lies on both sides of it, above and below or, [sideways], left and right, going over from
     * one to the other. At an edge of the copy there is one side only. False when there is none.
     */
    fun carry(part: IntRect, sideways: Boolean): Boolean {
        val box = part.intersect(IntRect(0, 0, width, height))
        if (box.isEmpty) return true
        val step = if (sideways) 1 else width
        val line = if (sideways) width else 1
        val from = if (sideways) box.left else box.top
        val until = if (sideways) box.right else box.bottom
        val before = minOf(PageSample, from)
        val after = minOf(PageSample, (if (sideways) width else height) - until)
        if (before + after == 0) return false
        for (index in if (sideways) box.top until box.bottom else box.left until box.right) {
            val start = index * line
            val last = if (after > 0) mean(start + until * step, step, after) else 0
            val first = if (before > 0) mean(start + (from - before) * step, step, before) else last
            val end = if (after > 0) last else first
            for (at in from until until) {
                pixels[start + at * step] = mix(first, end, (2 * (at - from) + 1) * 128 / (until - from))
            }
        }
        return true
    }

    /** Takes a layer of [StageColor] off the rows from [top] to [bottom]; [alpha] says how dense it is on each. */
    fun lift(top: Int, bottom: Int, alpha: (Int) -> Float) {
        for (y in top.coerceAtLeast(0) until bottom.coerceAtMost(height)) {
            val a = alpha(y)
            if (a <= 0f) continue
            for (at in y * width until (y + 1) * width) {
                val color = pixels[at]
                pixels[at] = Opaque or lifted(color, 16, a) or lifted(color, 8, a) or lifted(color, 0, a)
            }
        }
    }

    private fun lifted(color: Int, shift: Int, alpha: Float): Int {
        val under = ((color shr shift and 0xFF) - alpha * (StageArgb shr shift and 0xFF)) / (1f - alpha)
        return under.roundToInt().coerceIn(0, 255) shl shift
    }

    private fun mean(start: Int, step: Int, count: Int): Int {
        var red = 0
        var green = 0
        var blue = 0
        for (index in 0 until count) {
            val color = pixels[start + index * step]
            red += color shr 16 and 0xFF
            green += color shr 8 and 0xFF
            blue += color and 0xFF
        }
        return Opaque or (red / count shl 16) or (green / count shl 8) or (blue / count)
    }

    /** [share] of 256 parts are [to]. */
    private fun mix(from: Int, to: Int, share: Int): Int =
        if (from == to) from else Opaque or mixed(from, to, share, 16) or mixed(from, to, share, 8) or mixed(from, to, share, 0)

    private fun mixed(from: Int, to: Int, share: Int, shift: Int): Int =
        (((from shr shift and 0xFF) * (256 - share) + (to shr shift and 0xFF) * share) shr 8) shl shift
}

/** What the controls cover in a copy of the page, in its pixels. */
internal class PageCovers(
    /** The slider at the side and the notice: narrow things with the page left and right of them. */
    private val beside: List<IntRect>,
    /** The row at the bottom with the page number above it. */
    private val row: IntRect,
    /** The line at the top; with a shade, all from the upper edge down to its end. */
    private val top: IntRect,
    /** The strength of the shade at the top, and the row where it ends. */
    private val shade: Float = 0f,
    private val shadeEnd: Float = 0f,
) {
    /** Puts the page beside each control in its place. False when they leave no page between them. */
    fun takeOut(page: CopiedPage): Boolean {
        if (!row.isEmpty && !top.isEmpty && row.top - top.bottom < PageSample) return false
        // The bands come last: the page beside them is clean by then.
        if (!beside.all { page.carry(it, sideways = true) }) return false
        if (shade > 0f) page.lift(top.bottom, ceil(shadeEnd).toInt()) { shade * topShadeAlpha((it + 0.5f) / shadeEnd) }
        return page.carry(row, sideways = false) && page.carry(top, sideways = false)
    }
}

/** Where the controls stand at this moment in a copy of [width] by [height] of the window's [area]. */
internal fun ReaderStageState.covers(area: Rect, width: Int, height: Int, density: Density): PageCovers {
    val scaleX = width / area.width
    val scaleY = height / area.height

    // One pixel more on each side: scaling down mixes what lies next to each other.
    fun inCopy(part: Rect, around: Float): IntRect = if (part.isEmpty) IntRect.Zero else IntRect(
        floor((part.left - around - area.left) * scaleX).toInt() - 1,
        floor((part.top - around - area.top) * scaleY).toInt() - 1,
        ceil((part.right + around - area.left) * scaleX).toInt() + 1,
        ceil((part.bottom + around - area.top) * scaleY).toInt() + 1,
    )

    val shadow = with(density) { GlassShadow.toPx() }
    val line = inCopy(topLineAt, shadow)
    val shade = if (line.isEmpty) 0f else topShade(density)
    return PageCovers(
        beside = listOf(inCopy(sliderAt, 0f), inCopy(noticeAt, shadow)),
        row = inCopy(rowAt, shadow),
        top = if (shade > 0f) IntRect(0, 0, width, line.bottom) else line,
        shade = shade,
        shadeEnd = (topEdge + with(density) { TopShadeSoft.toPx() } - area.top) * scaleY,
    )
}
