package dev.errnolink.tsuzuki.ui.reader.stage

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.util.lerp
import kotlin.math.abs
import kotlin.math.roundToInt

/** Where the viewer stands while the page has stepped back, relative to the centre of its own viewport. */
data class StagePose(val scale: Float, val dx: Float, val dy: Float)

fun lerp(from: StagePose, to: StagePose, at: Float) = StagePose(
    lerp(from.scale, to.scale, at),
    lerp(from.dx, to.dx, at),
    lerp(from.dy, to.dy, at),
)

/** Where [rect] of a [viewport] in this pose is drawn. */
fun StagePose.place(rect: Rect, viewport: Size): Rect {
    val middle = Offset(viewport.width / 2f, viewport.height / 2f)
    fun at(point: Offset) = middle + (point - middle) * scale + Offset(dx, dy)
    return Rect(at(rect.topLeft), at(rect.bottomRight))
}

/** What is left of a page's size when the controls open: a small push in, the same for pages and strips. */
const val StageStep = 0.86f

/** Drawn above and below a strip, as a part of its height, so it still fills the screen when it is [StageStep] of its size. */
internal const val StripOverscan = (1f / StageStep - 1f) / 2f

/** The same above a sheet, where height is short: a little wider, so the page fills the room to its margins. */
internal const val SheetPageShare = 0.84f

/** The page gets smaller around its own middle, so nothing on it moves aside. */
fun pushedInPose(viewport: Size, drawn: Rect): StagePose = StagePose(
    scale = StageStep,
    dx = (drawn.center.x - viewport.width / 2f) * (1f - StageStep),
    dy = (drawn.center.y - viewport.height / 2f) * (1f - StageStep),
)

/** Fits the drawn part of a page into [area]; all in viewport pixels. */
fun fittedPose(viewport: Size, area: Rect, drawn: Rect, widthShare: Float = SheetPageShare): StagePose {
    if (viewport.isEmpty() || area.width <= 0f || area.height <= 0f || drawn.isEmpty) return StagePose(1f, 0f, 0f)
    val scale = minOf(area.width * widthShare / drawn.width, area.height / drawn.height, 1f)
    return StagePose(
        scale = scale,
        dx = area.center.x - viewport.width / 2f - (drawn.center.x - viewport.width / 2f) * scale,
        dy = area.center.y - viewport.height / 2f - (drawn.center.y - viewport.height / 2f) * scale,
    )
}

/** A strip keeps its scroll position and its middle. A sheet that takes [aside] of the right side leaves it the rest. */
fun stripPose(viewport: Size, aside: Float = 0f, margin: Float = 0f): StagePose {
    if (aside <= 0f || viewport.isEmpty()) return StagePose(StageStep, 0f, 0f)
    val room = (viewport.width - aside - margin * 2f).coerceAtLeast(0f)
    return StagePose(minOf(StageStep, room / viewport.width), -aside / 2f, 0f)
}

/** The page under a slider at [fraction], as an index. It never leaves the chapter. */
fun stagePageAt(fraction: Float, totalPages: Int): Int {
    val last = (totalPages - 1).coerceAtLeast(0)
    return (fraction.coerceIn(0f, 1f) * last).roundToInt()
}

/** Where the slider stands for the page with this number (from 1). */
fun stageFraction(page: Int, totalPages: Int): Float =
    if (totalPages <= 1) 1f else ((page - 1).toFloat() / (totalPages - 1)).coerceIn(0f, 1f)

/** The place a jump left: its page (from 1), how far into it, and the page the jump landed on. */
data class PageReturn(val page: Int, val inPage: Float, val landed: Int)

/** A jump this short is a page turn: nobody needs a way back from it. */
private const val ReturnDistance = 3

/** A spread reports either of its two pages, and a strip the one before; further away the reader has read on. */
private const val ReadOnDistance = 2

/** The way back after a jump. Further jumps keep the first place; one that ends near it needs none. */
fun PageReturn?.afterJump(from: Int, inPage: Float, to: Int): PageReturn? {
    if (from < 1 || to < 1) return this
    val left = this ?: PageReturn(from, inPage, to)
    return left.copy(landed = to).takeIf { abs(to - left.page) >= ReturnDistance }
}

/** The way back once [page] is on screen: gone when the reader is there again, or read on from where the jump landed. */
fun PageReturn?.afterReading(page: Int): PageReturn? =
    this?.takeIf { page < 1 || page != it.page && abs(page - it.landed) < ReadOnDistance }

/** How a tap at [x] on the open stage is meant: -1 the card to the left, 1 the one to the right, 0 back to reading. */
fun stageTapTarget(x: Float, card: Rect): Int = when {
    x < card.left -> -1
    x > card.right -> 1
    else -> 0
}

/** What a pinch asks for once the fingers lift. */
enum class StagePinch { None, StepBack, Return, WholeChapter }

fun stagePinch(zoom: Float, open: Boolean): StagePinch = when {
    !open && zoom < 0.88f -> StagePinch.StepBack
    open && zoom > 1.12f -> StagePinch.Return
    open && zoom < 0.88f -> StagePinch.WholeChapter
    else -> StagePinch.None
}

/** How far the stage has opened while two fingers are still down. */
fun stagePinchProgress(zoom: Float, open: Boolean): Float =
    if (open) (1f - (zoom - 1f).coerceAtLeast(0f) * 1.6f).coerceIn(0f, 1f) else ((1f - zoom) * 2.2f).coerceIn(0f, 1f)
