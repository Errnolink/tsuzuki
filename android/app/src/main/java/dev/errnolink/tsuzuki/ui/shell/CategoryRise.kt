package dev.errnolink.tsuzuki.ui.shell

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.M3Motion
import dev.errnolink.tsuzuki.designsystem.TsuzukiCorners
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.floor

/** The library's pages as the rest of the shell may name them. The library itself keeps this up to date. */
object LibraryPages {
    data class Page(val id: Long, val name: String)

    /** The current page first, then the ones after it, round to the one before it. */
    var order: List<Page> by mutableStateOf(emptyList())

    /** A page asked for from outside the library, until the library has gone there. */
    val wanted = MutableStateFlow<Long?>(null)
}

/** What a tab does while it is held. Positions are in the root. */
interface TabHold {
    /** False when there is nothing to show; the touch then stays an ordinary one. */
    fun raise(tab: Rect): Boolean
    fun move(finger: Offset)
    fun release()
    fun cancel()
}

/**
 * Hands a touch that rests on this tab to [hold]. A tap and a drag along the bar are over, or on
 * their way, before the wait ends, so they never get here.
 */
internal fun Modifier.tabHold(hold: TabHold?): Modifier = if (hold == null) this else composed {
    val place = remember { arrayOfNulls<LayoutCoordinates>(1) }
    onGloballyPositioned { place[0] = it }.pointerInput(hold) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val ended = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (true) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed || change.isConsumed || (change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                }
            } != null
            val tab = place[0]?.takeIf { it.isAttached }
            if (ended || tab == null || !hold.raise(tab.boundsInRoot())) return@awaitEachGesture
            var finished = false
            try {
                while (true) {
                    // Ahead of the bar's own tap and drag, which let go of a touch that is taken.
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                    val taken = change.isConsumed
                    change.consume()
                    if (!change.pressed) {
                        if (!taken) {
                            finished = true
                            hold.release()
                        }
                        break
                    }
                    place[0]?.takeIf { it.isAttached }?.let { hold.move(it.localToRoot(change.position)) }
                }
            } finally {
                if (!finished) hold.cancel()
            }
        }
    }
}

/**
 * The row under a finger that is [up] above the foot of a stack of [count] rows, or -1 below it.
 * When the stack is taller than its [room], going up the room goes through the whole of it.
 */
internal fun riseIndex(up: Float, pitch: Float, count: Int, room: Float): Int {
    if (up < 0f || count == 0) return -1
    return floor((up.coerceAtMost(room) + riseShift(up, pitch, count, room)) / pitch).toInt().coerceIn(0, count - 1)
}

/** How far down a stack that does not fit has moved for that finger. */
internal fun riseShift(up: Float, pitch: Float, count: Int, room: Float): Float =
    (count * pitch - room).coerceAtLeast(0f) * (up / room.coerceAtLeast(1f)).coerceIn(0f, 1f)

@Stable
internal class CategoryRise(private val onPick: (LibraryPages.Page) -> Unit, private val haptic: (raised: Boolean) -> Unit) : TabHold {
    var raised by mutableStateOf(false)
        private set
    var pages by mutableStateOf(emptyList<LibraryPages.Page>())
        private set
    var tab by mutableStateOf(Rect.Zero)
        private set
    var under by mutableIntStateOf(-1)
        private set
    var up by mutableFloatStateOf(-1f)
        private set

    /** Set by the layout: where the stack stands, how tall it may be, and the height of one row. */
    var foot = 0f
    var room = 0f
    var pitch = 1f

    override fun raise(tab: Rect): Boolean {
        val order = LibraryPages.order
        if (order.size < 2) return false
        pages = order
        this.tab = tab
        under = -1
        up = -1f
        raised = true
        haptic(true)
        return true
    }

    override fun move(finger: Offset) {
        up = foot - finger.y
        val next = riseIndex(up, pitch, pages.size, room)
        if (next != under) {
            under = next
            if (next >= 0) haptic(false)
        }
    }

    override fun release() {
        raised = false
        pages.getOrNull(under)?.let(onPick)
    }

    override fun cancel() {
        raised = false
    }
}

/** The categories above the held Library tab, nearest first. The names stand beside the thumb's way up. */
@Composable
internal fun CategoryRiseLayer(rise: CategoryRise, barHeight: Dp, modifier: Modifier = Modifier) {
    val reduced = TsuzukiTheme.motion.reduced
    val shown = remember { Animatable(0f) }
    var mounted by remember { mutableStateOf(false) }
    LaunchedEffect(rise.raised) {
        if (rise.raised) mounted = true
        shown.animateTo(
            if (rise.raised) 1f else 0f,
            when {
                reduced -> M3Motion.reducedFade()
                rise.raised -> tween(M3Motion.Short4, easing = M3Motion.EmphasizedDecelerate)
                else -> tween(M3Motion.Short3, easing = M3Motion.EmphasizedAccelerate)
            },
        )
        if (!rise.raised) mounted = false
    }
    if (!mounted && !rise.raised) return

    val colors = TsuzukiTheme.colors
    val density = LocalDensity.current
    val style = TsuzukiTheme.typography.callout.copy(fontWeight = FontWeight.SemiBold)
    val pill = with(density) { maxOf(48.dp, style.lineHeight.toDp() + 20.dp) }
    val top = statusBarTopInset() + 16.dp
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    // Only a way for a finger to get there sooner; every name is in the library's title as well.
    BoxWithConstraints(modifier.fillMaxSize().clearAndSetSemantics { }) {
        val width = constraints.maxWidth
        val pitchPx = with(density) { (pill + RiseGap).toPx() }
        with(density) {
            rise.pitch = pitchPx
            rise.foot = constraints.maxHeight - (barHeight + RiseGap).toPx()
            rise.room = rise.foot - top.toPx()
        }
        Box(
            Modifier.fillMaxSize().drawBehind {
                drawRect(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.35f to colors.background.copy(alpha = 0.3f),
                        0.8f to colors.background.copy(alpha = 0.9f),
                        1f to colors.background,
                    ),
                    alpha = shown.value.coerceIn(0f, 1f),
                )
            },
        )
        rise.pages.forEachIndexed { index, page ->
            val under = index == rise.under
            Box(
                Modifier
                    .align(if (rtl) AbsoluteAlignment.BottomRight else AbsoluteAlignment.BottomLeft)
                    .graphicsLayer {
                        val seat = index * pitchPx - riseShift(rise.up, pitchPx, rise.pages.size, rise.room)
                        val away = if (reduced) 0f else (1f - shown.value) * (index + 1).coerceAtMost(5) * 14.dp.toPx()
                        translationX = if (rtl) rise.tab.right - width else rise.tab.left
                        translationY = -(barHeight + RiseGap).toPx() - seat + away
                        // Rows past either end of the room wait out of sight.
                        val head = ((rise.room - seat) / pitchPx).coerceIn(0f, 1f)
                        val foot = (1f + seat / pitchPx).coerceIn(0f, 1f)
                        alpha = shown.value.coerceIn(0f, 1f) * head * foot
                    }
                    .height(pill)
                    .widthIn(max = 280.dp)
                    .background(if (under) colors.accent else colors.elevated, TsuzukiCorners.pill)
                    .padding(horizontal = 20.dp),
                contentAlignment = Alignment.Center,
            ) {
                TsuzukiText(page.name, style = style, color = if (under) colors.onAccent else colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

private val RiseGap = 8.dp
