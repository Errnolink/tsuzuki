package dev.errnolink.tsuzuki.designsystem

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The three places of a [GrowingSheet]. */
const val SheetGone = -1f
const val SheetCard = 0f
const val SheetPage = 1f

/** Where a sheet that was let go at [at] goes. [velocity] is in ways a second, positive towards the page. */
internal fun growingRelease(at: Float, velocity: Float, fast: Float, growable: Boolean): Float {
    val aim = when {
        velocity > fast -> if (at < -0.4f) SheetCard else SheetPage
        velocity < -fast -> if (at > 0.4f) SheetCard else SheetGone
        else -> {
            val projected = at + velocity * DetentSheetGeometry.DragProjectionShare
            if (projected > 0.35f) SheetPage else if (projected < -0.35f) SheetGone else SheetCard
        }
    }
    return if (growable) aim else minOf(aim, SheetCard)
}

@Stable
class GrowingSheetState internal constructor(internal val scope: CoroutineScope, opened: Boolean) {
    /** From [SheetGone] over [SheetCard] to [SheetPage]. */
    var at by mutableFloatStateOf(if (opened) SheetCard else SheetGone)
        private set

    /** The card at rest in the window, in pixels. */
    var card by mutableStateOf(Rect.Zero)
        internal set

    internal var window by mutableStateOf(Size.Zero)
    internal var reduced = false
    internal var wide = false
    internal var growable = false
    internal var onClosed: () -> Unit = {}
    internal var onGrown: () -> Unit = {}
    internal var fastPx = 1f

    /** How much of the card's way down is a way of its place and not only of its opacity: a finger that pulls it. */
    internal var pulled by mutableFloatStateOf(1f)
    internal var leaving by mutableStateOf(false)
        private set
    private var job: Job? = null

    /** The way from the card up to the page and down to nothing, in pixels a finger makes. */
    internal val up get() = maxOf(card.top, window.height * 0.3f, 1f)
    internal val down get() = if (wide) maxOf(window.height * 0.4f, 1f) else maxOf(window.height - card.top, 1f)

    /** The sheet's place in the window now. */
    val bounds: Rect
        get() {
            val p = at.coerceAtLeast(0f)
            if (reduced) return card
            return Rect(
                lerp(card.left, 0f, p), lerp(card.top, 0f, p),
                lerp(card.right, window.width, p), lerp(card.bottom, window.height, p),
            )
        }

    /** Brings the card to its place, from wherever it is. */
    fun open() {
        leaving = false
        settle(SheetCard, if (wide) panel(opening = true) else KasaneSprings.sheet(M3Motion.Calm.SheetOpen))
    }

    fun close(velocity: Float = 0f) {
        if (leaving) return
        leaving = true
        settle(SheetGone, if (wide) panel(opening = false) else KasaneSprings.sheet(M3Motion.Calm.SheetClose), velocity)
    }

    fun grow(velocity: Float = 0f) {
        if (growable && !leaving) settle(SheetPage, KasaneSprings.zoomOpen(), velocity, inWays = true)
    }

    fun rest(velocity: Float = 0f) = settle(SheetCard, KasaneSprings.sheet(M3Motion.Calm.SheetSettle), velocity)

    private fun panel(opening: Boolean): AnimationSpec<Float> =
        if (opening) tween(M3Motion.Calm.PanelOpen, easing = M3Motion.EmphasizedDecelerate) else tween(M3Motion.Calm.PanelClose, easing = M3Motion.EmphasizedAccelerate)

    private fun settle(target: Float, spec: AnimationSpec<Float>, velocity: Float = 0f, inWays: Boolean = false) {
        job?.cancel()
        // The springs of a sheet count in pixels and end within half a one, the one of the page counts in ways.
        val unit = if (inWays) 1f else if (at > SheetCard) up else down
        // A sheet that leaves is off the screen while it still moves, and does not creep over the edge.
        val aim = if (target == SheetGone && !reduced && !wide) target - 0.06f else target
        job = scope.launch {
            try {
                animate(at * unit, aim * unit, velocity * unit, if (reduced) M3Motion.reducedFade() else spec) { value, _ ->
                    at = (value / unit).coerceIn(SheetGone, SheetPage)
                    if (at <= SheetGone && target == SheetGone) throw Arrived()
                }
                at = target
            } catch (_: Arrived) {
                // Let go of the last bit of the spring.
            }
            if (target == SheetGone) onClosed() else if (target == SheetPage) onGrown()
        }
    }

    private class Arrived : RuntimeException() {
        override fun fillInStackTrace(): Throwable = this
    }

    internal fun caught() {
        job?.cancel()
        leaving = false
        if (at >= SheetCard) pulled = 1f
    }

    internal fun drag(delta: Float): Float {
        if (leaving) return 0f
        job?.cancel()
        if (at >= SheetCard) pulled = 1f
        var left = delta
        // Down from the page first closes the way it grew, then takes the card away; up the other way round.
        fun part(limit: Float, way: Float) {
            val next = at - left / way
            val stop = if (left > 0f) next.coerceAtLeast(limit) else next.coerceAtMost(limit)
            left -= (at - stop) * way
            at = stop
        }
        if (delta > 0f) {
            if (at > SheetCard) part(SheetCard, up)
            if (left > 0f) part(SheetGone, down)
        } else {
            if (at < SheetCard) part(SheetCard, down)
            if (left < 0f && growable) part(SheetPage, up)
        }
        return delta - left
    }

    internal fun release(velocityPx: Float) {
        if (leaving) return
        val way = if (at > SheetCard) up else down
        val velocity = -velocityPx / way
        when (growingRelease(at, velocity, fastPx / way, growable)) {
            SheetPage -> grow(velocity.coerceAtLeast(0f))
            SheetGone -> close(velocity.coerceAtMost(0f))
            else -> rest(velocity)
        }
    }
}

@Composable
fun rememberGrowingSheetState(): GrowingSheetState {
    val scope = rememberCoroutineScope()
    // A turned screen finds the card where it stood.
    var opened by rememberSaveable { mutableStateOf(false) }
    val state = remember { GrowingSheetState(scope, opened) }
    LaunchedEffect(state) { opened = true }
    return state
}

/**
 * A sheet for a window that shows another app behind it. It hugs its [content], is one with the lower edge of an
 * upright phone and stands free in the middle of a wide window, and a pull upwards makes it the whole window: the [page] lies in it at its
 * full size from the start, rises with it and comes out from under the [content]. [over] is drawn above both.
 *
 * Only for an activity of its own. Over the app's own pages [DetentSheet] is the sheet.
 */
@Composable
fun GrowingSheet(
    state: GrowingSheetState,
    title: String,
    /** Whether there is a page to grow into. */
    growable: Boolean,
    growLabel: String,
    onClosed: () -> Unit,
    onGrown: () -> Unit,
    page: @Composable () -> Unit,
    over: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val motion = TsuzukiTheme.motion
    val wide = LocalWindowWidthClass.current != WindowWidthClass.Compact
    state.reduced = motion.reduced
    state.wide = wide
    state.growable = growable
    state.fastPx = with(density) { 800.dp.toPx() }
    val closed by rememberUpdatedState(onClosed)
    val grown by rememberUpdatedState(onGrown)
    state.onClosed = { closed() }
    state.onGrown = { grown() }
    val tracker = remember { VelocityCarryTracker() }
    var fingerAt by remember { mutableFloatStateOf(0f) }
    val back = remember { mutableFloatStateOf(0f) }

    fun drag(delta: Float): Float {
        fingerAt += delta
        tracker.onMove(fingerAt)
        return state.drag(delta)
    }
    fun begin() {
        fingerAt = 0f
        tracker.onStart(0f)
        state.caught()
    }
    fun release(velocity: Float) {
        val resolved = tracker.resolveReleaseVelocity(velocity, fingerAt)
        tracker.reset()
        state.release(resolved)
    }
    val nested = remember(state) {
        object : NestedScrollConnection {
            private var moved = false

            private fun take(delta: Float): Offset {
                if (!moved) begin()
                moved = true
                return Offset(0f, drag(delta))
            }

            // Away from its place the sheet follows the finger alone; there the words scroll first.
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
                if (source == NestedScrollSource.UserInput && state.at != SheetCard && available.y != 0f && (moved || state.at > SheetCard)) take(available.y) else Offset.Zero

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
                if (source == NestedScrollSource.UserInput && available.y != 0f) take(available.y) else Offset.Zero

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (!moved) return Velocity.Zero
                moved = false
                if (state.at == SheetCard) return Velocity.Zero
                release(available.y)
                return available
            }
        }
    }

    PredictiveBackHandler(enabled = !state.leaving) { events ->
        try {
            events.collect { if (!motion.reduced && state.at <= SheetCard) back.floatValue = M3Motion.StandardDecelerate.transform(it.progress) }
            if (state.at > SheetCard) state.rest() else state.close()
        } catch (e: CancellationException) {
            state.scope.launch { animate(back.floatValue, 0f, animationSpec = tween(M3Motion.Short4, easing = BackEasing)) { value, _ -> back.floatValue = value } }
            throw e
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val windowWidth = constraints.maxWidth
        val windowHeight = constraints.maxHeight
        val insets = WindowInsets.safeDrawing
        val top = insets.getTop(density)
        val bottom = insets.getBottom(density)
        val left = insets.getLeft(density, direction)
        val right = insets.getRight(density, direction)
        var contentHeight by remember { mutableFloatStateOf(0f) }
        val edge = with(density) { 24.dp.roundToPx() }
        val beyond = with(density) { 2.dp.toPx() }
        val roomWidth = windowWidth - left - right
        val cardWidth = with(density) {
            if (wide) minOf(PanelWidth.roundToPx(), roomWidth - 2 * edge) else windowWidth
        }.coerceAtLeast(1)
        val room = windowHeight - top - bottom
        val cardMost = with(density) {
            when {
                !wide -> windowHeight - top - 12.dp.roundToPx()
                room < 480.dp.roundToPx() -> room - edge
                else -> (room * 0.8f).roundToInt()
            }
        }.coerceAtLeast(1)
        state.window = Size(windowWidth.toFloat(), windowHeight.toFloat())
        val height = contentHeight.coerceAtMost(cardMost.toFloat())
        // On an upright phone the card is one with the screen's edges, and its content keeps clear of the gesture bar itself.
        val round = if (wide) tsuzukiRounded(TsuzukiCorners.sheet) else tsuzukiRounded(TsuzukiCorners.sheet, TsuzukiCorners.sheet, 0.dp, 0.dp)
        val cardLeft = if (wide) left + (roomWidth - cardWidth) / 2f else 0f
        val cardTop = if (wide) top + (room - height) / 2f else windowHeight - height
        state.card = Rect(cardLeft, cardTop, cardLeft + cardWidth, cardTop + height)
        LaunchedEffect(state, contentHeight > 0f) {
            if (contentHeight > 0f && state.at <= SheetGone && !state.leaving) {
                state.pulled = if (wide) 0f else 1f
                state.open()
            }
        }

        Box(
            Modifier.fillMaxSize()
                .graphicsLayer { alpha = (1f + state.at).coerceIn(0f, 1f) }
                .background(Color.Black.copy(alpha = 0.35f))
                .focusProperties { canFocus = false }
                .clickable(interactionSource = null, indication = null) { state.close() }
                .clearAndSetSemantics {},
        )
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                val gone = (-state.at).coerceIn(0f, 1f)
                val preview = back.floatValue
                val card = state.card
                transformOrigin = TransformOrigin(0.5f, if (size.height > 0f) (if (wide) card.center.y else card.bottom) / size.height else 1f)
                // A card that stands free shrinks under a back gesture. One at the edges sinks, so that it never leaves them.
                val given = 48.dp.toPx() * preview
                var scale = if (wide) 1f - given / card.width.coerceAtLeast(1f) else 1f
                if (motion.reduced) {
                    alpha = 1f - gone
                } else {
                    translationY = gone * state.down * state.pulled + if (wide) 0f else given
                    if (wide) {
                        alpha = 1f - gone
                        scale *= lerp(1f, 0.92f, gone * (1f - state.pulled))
                    }
                }
                scaleX = scale
                scaleY = scale
            },
        ) {
            // The other app cannot be blurred from here, so nothing of it may shine through.
            CompositionLocalProvider(LocalGlassFallbackAlpha provides 1f) {
                GlassSurface(
                    context = null,
                    // At the screen's edges it goes on beyond them: no spring and no rim of light may show an end there.
                    modifier = Modifier.at { if (wide) state.bounds else state.bounds.let { Rect(it.left - beyond, it.top, it.right + beyond, it.bottom + 32 * beyond) } },
                    shape = round,
                    material = GlassMaterial.Thick,
                ) {}
            }
            Box(
                Modifier.fillMaxSize().graphicsLayer {
                    val p = state.at.coerceAtLeast(0f)
                    alpha = if (motion.reduced) p else (p / PageShown).coerceAtMost(1f)
                    shape = WindowCut(if (motion.reduced) Rect(Offset.Zero, state.window) else state.bounds, TsuzukiCorners.sheet.toPx() * (1f - p), free = wide)
                    clip = true
                }.drawWithContent {
                    // The page rises with the card it lies in. Only drawn there: its parts keep their places for the layout.
                    val at = if (motion.reduced) Rect(Offset.Zero, state.window) else state.bounds
                    translate(if (direction == LayoutDirection.Rtl) at.right - state.window.width else at.left, at.top) { this@drawWithContent.drawContent() }
                },
            ) { page() }
            Box(
                Modifier
                    .at(Constraints(minWidth = cardWidth, maxWidth = cardWidth, maxHeight = cardMost)) { state.bounds }
                    .onSizeChanged { contentHeight = it.height.toFloat() }
                    .graphicsLayer {
                        alpha = 1f - (state.at / CardHidden).coerceIn(0f, 1f)
                        shape = round
                        clip = true
                    }
                    .nestedScroll(nested)
                    .draggable(
                        rememberDraggableState { drag(it) },
                        Orientation.Vertical,
                        onDragStarted = { begin() },
                        onDragStopped = { release(it) },
                    )
                    .semantics {
                        paneTitle = title
                        dismiss { state.close(); true }
                        if (growable) expand(growLabel) { state.grow(); true }
                    },
                contentAlignment = Alignment.TopStart,
            ) { content() }
            over()
        }
    }
}

/** The page has covered the card's ground here, and the card's own words are gone there. */
private const val PageShown = 0.3f
private const val CardHidden = 0.25f
private val PanelWidth = 560.dp
private val BackEasing = CubicBezierEasing(0.1f, 0.1f, 0f, 1f)

/** Lies at [bounds] of the window, whichever way it is read, and takes its size, or keeps the one of [own]. */
private fun Modifier.at(own: Constraints? = null, bounds: () -> Rect): Modifier = layout { measurable, constraints ->
    val rect = bounds()
    val placeable = measurable.measure(own ?: Constraints.fixed(rect.width.roundToInt().coerceAtLeast(0), rect.height.roundToInt().coerceAtLeast(0)))
    layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(rect.left.roundToInt(), rect.top.roundToInt()) }
}

/** The part of the window at [rect]. One that does not stand [free] is round only at the top. */
private class WindowCut(private val rect: Rect, private val radius: Float, private val free: Boolean) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        CornerRadius(radius).let { top ->
            val bottom = if (free) top else CornerRadius.Zero
            Outline.Rounded(RoundRect(rect, topLeft = top, topRight = top, bottomRight = bottom, bottomLeft = bottom))
        }
}
