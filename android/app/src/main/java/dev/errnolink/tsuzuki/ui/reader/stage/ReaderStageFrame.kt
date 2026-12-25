package dev.errnolink.tsuzuki.ui.reader.stage

import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.util.lerp
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.ui.reader.viewer.TapNavigationClaim
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Room beside the page for its neighbours, as a part of its width. Inside the pager, so they are drawn without a
 * reload. Enough for a page that shrank to a third of its size above a sheet, and less than a page, so no further
 * one is loaded for it.
 */
internal const val StageSideShare = 0.96f
private val StageGap = 12.dp

/** Above and below the page while a card stands under it. */
internal val SheetGap = 16.dp

/** A page above a card gets at least this part of the height. With less it stays where it is and the card lies over it. */
private const val LeastPageShare = 0.2f

/**
 * Holds the viewer and lets it step back: one spring scales the layer that is already drawn. The viewer
 * keeps its full size and place the whole time, so it comes back sharp and exactly where it was.
 */
@Composable
internal fun ReaderStageFrame(
    stage: ReaderStageState,
    strip: Boolean,
    canvasColor: Color,
    tapClaim: TapNavigationClaim,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val reduced = TsuzukiTheme.motion.reduced
    val bars = WindowInsets.systemBarsIgnoringVisibility
    val topInset = bars.getTop(density).toFloat()
    val bottomInset = bars.getBottom(density).toFloat()
    // Two poses: pushed in where it is, and above a card that changes the page. On the way between them the
    // page follows the edge of that card to the pixel.
    val step = remember(stage, strip) { derivedStateOf { if (strip) stripPose(stage.viewport) else pushedInPose(stage.viewport, stage.page()) } }
    val above = remember(stage, strip, density, topInset, bottomInset) {
        derivedStateOf { stage.poseByCard(strip, density, topInset, bottomInset) }
    }
    stage.pose = { val s = stage.cardProgress(); if (s == 0f) step.value else lerp(step.value, above.value, s) }
    LaunchedEffect(stage, reduced) {
        snapshotFlow { stage.open to stage.held }.collectLatest { (open, held) ->
            if (held) return@collectLatest
            val end = if (open) 1f else 0f
            if (reduced) stage.progress.snapTo(end) else stage.progress.animateTo(end, if (open) StageOpening else StageClosing)
        }
    }
    Box(
        modifier
            .fillMaxSize()
            .onGloballyPositioned {
                stage.viewport = it.size.toSize()
                stage.origin = it.positionInWindow()
            }
            // Around the page it is the page's own ground that goes dark, so nothing but the page seems to move.
            .drawBehind { drawRect(lerp(stage.slot?.ground ?: canvasColor, StageColor, stage.progress.value.coerceIn(0f, 1f))) }
            .stageGestures(stage, strip, tapClaim),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val p = stage.progress.value
                    if (p == 0f) return@graphicsLayer
                    val at = stage.pose()
                    val s = lerp(1f, at.scale, p)
                    scaleX = s
                    scaleY = s
                    translationX = at.dx * p
                    translationY = at.dy * p
                },
        ) { content() }
    }
}

/** Opening may swing a little; coming back to the page is faster and lands without a bounce. */
internal val StageOpening = spring<Float>(0.82f, 420f)
internal val StageClosing = spring<Float>(1f, 700f)

/** The room a card leaves, then the pose that fits the page into it. */
private fun ReaderStageState.poseByCard(strip: Boolean, density: Density, topInset: Float, bottomInset: Float): StagePose = with(density) {
    if (strip) return stripPose(viewport, cardBeside, SheetGap.toPx())
    // Before the top line was drawn once, its usual size stands in for it.
    val top = (if (topEdge > 0f) topEdge else topInset + 64.dp.toPx()) - origin.y + (SheetGap - StageTopPadding).toPx()
    val bottom = viewport.height - SheetGap.toPx() - if (cardBeside > 0f) bottomInset else cardHeight()
    if (bottom - top < viewport.height * LeastPageShare) return pushedInPose(viewport, page())
    fittedPose(viewport, Rect(0f, top, viewport.width - cardBeside, bottom), page())
}

/** The part of the open page that is drawn; the whole viewport while nothing is. A strip reaches past it at both ends. */
private fun ReaderStageState.page(): Rect {
    val whole = Rect(0f, 0f, viewport.width, viewport.height)
    val slot = slot ?: return whole.copy(top = -viewport.height * StripOverscan, bottom = viewport.height * (1f + StripOverscan))
    return slot.drawnIn(whole)
}

/** The part of the page inside its viewport; all of it while nothing is drawn yet. */
private fun StagePageSlot.drawnIn(whole: Rect): Rect {
    val drawn = drawn()
    if (drawn.isEmpty || !drawn.width.isFinite() || !drawn.height.isFinite()) return whole
    return drawn.intersect(whole).takeIf { !it.isEmpty } ?: whole
}

/** The page itself, with the square corners of paper. */
private class PaperShape(private val rect: Rect) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline = Outline.Rectangle(rect)
}

/** Widens the pager by [room] on both sides without moving its pages. */
internal fun Modifier.stageRoom(room: Dp): Modifier = layout { measurable, constraints ->
    val extra = room.roundToPx()
    val placeable = measurable.measure(constraints.copy(minWidth = constraints.maxWidth + extra * 2, maxWidth = constraints.maxWidth + extra * 2))
    layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(-extra, 0) }
}

/** Lengthens a strip by [room] at both ends without moving it, so there is more of it once it gets smaller. */
internal fun Modifier.stripRoom(room: Dp): Modifier = layout { measurable, constraints ->
    val extra = room.roundToPx()
    val placeable = measurable.measure(constraints.copy(minHeight = constraints.maxHeight + extra * 2, maxHeight = constraints.maxHeight + extra * 2))
    layout(placeable.width, constraints.maxHeight) { placeable.place(0, -extra) }
}

/** One page of the pager as a card on the stage: its edge, its distance and its light. */
internal fun Modifier.stagePage(
    stage: ReaderStageState,
    slot: StagePageSlot,
    state: PagerState,
    index: Int,
    vertical: Boolean,
    /** A page that arrived on the way can miss the last steps of it, so at rest every card is placed once more. */
    rest: Boolean,
): Modifier = graphicsLayer {
    val p = if (rest) 1f else stage.progress.value.coerceIn(0f, 1f)
    if (p == 0f) return@graphicsLayer
    val drawn = slot.drawnIn(Rect(0f, 0f, size.width, size.height))
    val s = lerp(1f, stage.pose().scale, p)
    val away = (index - state.currentPage - state.currentPageOffsetFraction).coerceIn(-1.5f, 1.5f)
    // The neighbours come closer, until they stand one gap beside the page.
    if (!vertical) translationX = p * away * (drawn.width - size.width + StageGap.toPx() / s)
    alpha = 1f - NeighbourShade * abs(away).coerceAtMost(1f) * p
    clip = true
    // The page alone from the first frame on: an edge that closes in from the screen's would look like a crop.
    shape = PaperShape(drawn)
}

/** The pages beside the open one step back a little further into the dark. */
private const val NeighbourShade = 0.4f

/**
 * Taps and pinches while the page stands back, and the pinch that makes it step back. Drags go on
 * to the viewer, which still turns pages and scrolls. A tap is claimed, so it never turns a page or
 * zooms, except on a control of the page itself, such as Retry.
 */
private fun Modifier.stageGestures(
    stage: ReaderStageState,
    strip: Boolean,
    tapClaim: TapNavigationClaim,
): Modifier = composed {
    val scope = rememberCoroutineScope()
    pointerInput(stage, strip, tapClaim) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val open = stage.open
            var zoom = 1f
            var pinching = false
            var still = true
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.count { it.pressed } > 1) {
                    still = false
                    // A strip already uses the pinch to zoom out while reading, and a page to come back from a zoom.
                    if (open || (!strip && stage.slot?.zoomed?.invoke() != true)) {
                        zoom *= event.calculateZoom()
                        if (!pinching && (if (open) abs(zoom - 1f) > 0.04f else zoom < 0.96f)) pinching = true
                        if (pinching) {
                            event.changes.forEach { it.consume() }
                            stage.held = true
                            scope.launch { stage.progress.snapTo(stagePinchProgress(zoom, open)) }
                        }
                    }
                }
                val change = event.changes.firstOrNull { it.id == down.id }
                if (change != null && (change.position - down.position).getDistance() > viewConfiguration.touchSlop) still = false
                if (event.changes.none { it.pressed }) {
                    val quick = change != null && change.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis
                    if (open && still && quick && !tapClaim.isClaimed(down.id)) {
                        tapClaim.claim(down.id)
                        change.consume()
                        val neighbour = if (strip) 0 else stageTapTarget(change.position.x, stage.card(stage.pose()))
                        if (neighbour != 0) stage.onNeighbour(neighbour)
                        stage.onClose()
                    }
                    break
                }
            }
            if (pinching) {
                when (stagePinch(zoom, open)) {
                    StagePinch.StepBack -> { stage.open = true; stage.onOpen() }
                    StagePinch.Return -> { stage.open = false; stage.onClose() }
                    StagePinch.WholeChapter -> stage.onWholeChapter()
                    StagePinch.None -> Unit
                }
                stage.held = false
            }
        }
    }
}

/** Where the page in the middle stands on the stage, in viewport pixels. */
internal fun ReaderStageState.card(pose: StagePose): Rect = pose.place(page(), viewport)
