package dev.errnolink.tsuzuki.designsystem

import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.Brush
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlin.math.abs

/** Where a press on a slider of [length] lands, from 0 to 1. [inset] is the room the handle keeps at both ends. */
fun thickSliderFraction(at: Float, length: Float, inset: Float, reversed: Boolean): Float {
    val run = length - inset * 2f
    if (run <= 0f) return 0f
    val f = ((at - inset) / run).coerceIn(0f, 1f)
    return if (reversed) 1f - f else f
}

/**
 * The reader's slider: a track with a bar for a handle, which stands clear of the track in a dark
 * outline of its own. While held, the bar opens into a wide lens of clear glass that the track runs
 * through, and it settles back into the bar on release. Along the bottom it lies flat, beside a strip it stands upright. [reversed] fills
 * from the other end, for books that read right to left.
 */
@Composable
fun ThickSlider(
    fraction: Float,
    onChange: (Float) -> Unit,
    label: String,
    valueText: String,
    modifier: Modifier = Modifier,
    onDone: () -> Unit = {},
    /** The finger was taken away before it lifted: nothing was chosen. */
    onCancel: () -> Unit = {},
    orientation: Orientation = Orientation.Horizontal,
    reversed: Boolean = false,
    track: Dp = 9.dp,
    handle: Dp = 38.dp,
    /** Moves the drawing to the right inside the touch area of an upright slider, so it can stand close to an edge. */
    shift: Dp = 0.dp,
    /** A place worth going back to, shown on the track. A tap close to it lands on it exactly. */
    mark: Float? = null,
    /** Stops between the two ends, for screen readers. */
    steps: Int = 0,
    enabled: Boolean = true,
) {
    val colors = TsuzukiTheme.colors
    val reduced = TsuzukiTheme.motion.reduced
    val vertical = orientation == Orientation.Vertical
    val value = fraction.coerceIn(0f, 1f)
    val change by rememberUpdatedState(onChange)
    val done by rememberUpdatedState(onDone)
    val cancel by rememberUpdatedState(onCancel)
    val marked by rememberUpdatedState(mark)
    var held by remember { mutableStateOf(false) }
    val press by animateFloatAsState(if (held) 1f else 0f, KasaneSprings.fastSpatial(reduced), label = "Slider press")
    val opened by animateFloatAsState(if (held && !reduced) 1f else 0f, KasaneSprings.fastSpatial(reduced), label = "Slider lens")
    val reach = maxOf(handle, ThickSliderReach)
    Box(
        modifier
            .then(if (vertical) Modifier.width(reach).fillMaxHeight() else Modifier.height(reach).fillMaxWidth())
            .semantics {
                contentDescription = label
                stateDescription = valueText
                progressBarRangeInfo = ProgressBarRangeInfo(value, 0f..1f, steps)
                if (enabled) {
                    setProgress { target ->
                        change(target.coerceIn(0f, 1f))
                        done()
                        true
                    }
                } else {
                    disabled()
                }
            }
            .then(
                if (!enabled) {
                    Modifier
                } else {
                    Modifier.pointerInput(vertical, reversed) {
                        val inset = HandleInset.toPx()
                        fun at(position: Offset) = if (vertical) {
                            thickSliderFraction(position.y, size.height.toFloat(), inset, reversed)
                        } else {
                            thickSliderFraction(position.x, size.width.toFloat(), inset, reversed)
                        }
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            held = true
                            var moved = false
                            var lifted = false
                            try {
                                // A still finger that lifts is a tap; one that moves across belongs to the page behind.
                                var tapped = false
                                val start = if (vertical) {
                                    awaitVerticalTouchSlopOrCancellation(down.id) { slide, _ -> slide.consume() }
                                } else {
                                    awaitHorizontalTouchSlopOrCancellation(down.id) { slide, _ -> slide.consume() }
                                }
                                if (start == null) {
                                    val last = currentEvent.changes.firstOrNull { it.id == down.id }
                                    if (last != null && last.changedToUp()) {
                                        last.consume()
                                        val tap = at(last.position)
                                        val run = (if (vertical) size.height else size.width) - inset * 2f
                                        change(marked?.takeIf { abs(it - tap) * run <= MarkReach.toPx() } ?: tap)
                                        tapped = true
                                    }
                                    if (tapped) done()
                                    return@awaitEachGesture
                                }
                                moved = true
                                change(at(start.position))
                                while (true) {
                                    val slide = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                    // A cancelled finger also arrives as one that is up, but already consumed.
                                    lifted = slide.changedToUp()
                                    if (!slide.pressed && !lifted) break
                                    slide.consume()
                                    change(at(slide.position))
                                    if (lifted) break
                                }
                                if (lifted) done()
                            } finally {
                                held = false
                                if (moved && !lifted) cancel()
                            }
                        }
                    }
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        val paint = SliderPaint(
            filled = colors.accent,
            rest = lerp(colors.background, colors.text, 0.3f),
            bar = colors.text,
            outline = lerp(colors.background, colors.elevated, 0.5f),
            solid = LocalOpaqueGlass.current,
        )
        Canvas(Modifier.fillMaxSize()) {
            if (vertical) {
                // Drawn lying down, then stood up: the track starts at the top.
                withTransform({
                    translate(size.width, 0f)
                    rotate(90f, Offset.Zero)
                }) {
                    // Close to an edge the open lens would leave the screen: the line comes in as far as it needs.
                    val room = minOf(SliderLens.height.toPx() / 2f + 2.dp.toPx(), size.width / 2f)
                    val line = size.width / 2f - shift.toPx()
                    val middle = lerp(line, line.coerceIn(room, size.width - room), opened.coerceIn(0f, 1f))
                    drawThickSlider(size.height, middle, value, reversed, track, handle, press, opened, mark, paint, enabled)
                }
            } else {
                drawThickSlider(size.width, size.height / 2f, value, reversed, track, handle, press, opened, mark, paint, enabled)
            }
        }
    }
}

/** The least a finger gets across the track, however thin it is drawn. */
val ThickSliderReach = 48.dp

/** What a slider's handle opens into while it is held: its length along the track and its thickness. */
val SliderLens = DpSize(66.dp, 40.dp)

/** Half the lens, so it stays on the track at both ends. */
private val HandleInset = 8.dp

/** A finger covers this much on both sides of a mark. */
private val MarkReach = 22.dp
private val MarkWidth = 3.dp
private val MarkHeight = 16.dp

private class SliderPaint(val filled: Color, val rest: Color, val bar: Color, val outline: Color, val solid: Boolean)

private fun DrawScope.drawThickSlider(
    length: Float,
    middle: Float,
    value: Float,
    reversed: Boolean,
    track: Dp,
    handle: Dp,
    press: Float,
    opened: Float,
    mark: Float?,
    paint: SliderPaint,
    enabled: Boolean,
) {
    val inset = HandleInset.toPx()
    fun along(part: Float) = inset + (length - inset * 2f) * (if (reversed) 1f - part else part)
    val at = along(value)
    val thickness = track.toPx()
    val alpha = if (enabled) 1f else 0.4f
    val open = opened.coerceIn(0f, 1f)
    val barWidth = lerpDp(6.dp, 4.dp, press.coerceIn(0f, 1f)).toPx()

    fun line(thick: Float) {
        val top = middle - thick / 2f
        val round = CornerRadius(thick / 2f)
        // At an end the handle is the end: no crumb of track shows past it.
        val start = if (at - inset < 1f) at else 0f
        val end = if (length - inset - at < 1f) at else length
        drawRoundRect(paint.rest, Offset(start, top), Size(end - start, thick), round, alpha = alpha)
        val from = if (reversed) at else start
        val to = if (reversed) end else at
        if (to - from > 1f) drawRoundRect(paint.filled, Offset(from, top), Size(to - from, thick), round, alpha = alpha)
    }

    fun box(rect: Rect, color: Color, alpha: Float) =
        drawRoundRect(color, rect.topLeft, rect.size, CornerRadius(minOf(rect.width, rect.height) / 2f), alpha = alpha)

    line(thickness)
    if (mark != null) {
        val tick = Rect(Offset(along(mark.coerceIn(0f, 1f)) - MarkWidth.toPx() / 2f, middle - MarkHeight.toPx() / 2f), Size(MarkWidth.toPx(), MarkHeight.toPx()))
        box(tick.inflate(2.dp.toPx()), paint.outline, 1f)
        box(tick, paint.filled, alpha)
    }
    drawSliderHandle(
        Offset(at, middle),
        Size(barWidth, handle.toPx()),
        open,
        paint.bar,
        paint.outline,
        paint.solid,
        bar = { bar, rested ->
            box(bar.inflate(4.dp.toPx()), paint.outline, rested)
            box(bar, paint.bar, alpha * rested)
        },
        track = { scale -> line(thickness * scale) },
    )
}

/**
 * The handle of a slider around [center]: a bar of [size] at rest, which opens into [SliderLens] as [open] goes from
 * 0 to 1. [bar] draws the bar with the strength it still has, [track] what runs through the lens, that much thicker.
 */
fun DrawScope.drawSliderHandle(
    center: Offset,
    size: Size,
    open: Float,
    color: Color,
    ground: Color,
    solid: Boolean,
    bar: DrawScope.(Rect, Float) -> Unit,
    track: DrawScope.(Float) -> Unit,
) {
    val rested = 1f - (open / 0.45f).coerceIn(0f, 1f)
    if (rested > 0.02f) bar(Rect(center - Offset(size.width / 2f, size.height / 2f), size), rested)
    if (open <= 0.02f) return
    val shown = (open / 0.35f).coerceIn(0f, 1f)
    val lensWidth = lerp(size.width, SliderLens.width.toPx(), open)
    val lensHeight = lerp(size.height, SliderLens.height.toPx(), open)
    val lensRect = Rect(Offset(center.x - lensWidth / 2f, center.y - lensHeight / 2f), Size(lensWidth, lensHeight))
    if (solid) {
        drawRoundRect(color, lensRect.topLeft, lensRect.size, CornerRadius(minOf(lensWidth, lensHeight) / 2f), alpha = shown)
    } else {
        // Glass: what lies under it comes back a little larger and brighter, inside a lit rim.
        clipPath(Path().apply { addRoundRect(RoundRect(lensRect, CornerRadius(lensHeight / 2f))) }) {
            drawRect(ground, lensRect.topLeft, lensRect.size, alpha = 0.55f * shown)
            track(lerp(1f, 1.35f, open))
            drawRect(
                Brush.verticalGradient(
                    listOf(color.copy(alpha = 0.34f), color.copy(alpha = 0.12f), color.copy(alpha = 0.22f)),
                    lensRect.top,
                    lensRect.bottom,
                ),
                lensRect.topLeft,
                lensRect.size,
                alpha = shown,
            )
        }
        val rim = 1.dp.toPx()
        val edge = lensRect.deflate(rim / 2f)
        drawRoundRect(color.copy(alpha = 0.6f * shown), edge.topLeft, edge.size, CornerRadius(edge.height / 2f), style = Stroke(rim))
    }
}
