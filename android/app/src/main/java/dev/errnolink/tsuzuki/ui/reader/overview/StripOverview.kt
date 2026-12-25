package dev.errnolink.tsuzuki.ui.reader.overview

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.scrollBy
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.verticalScrollAxisRange
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import dev.errnolink.tsuzuki.designsystem.KasaneSprings
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.ui.reader.stage.ScrubPictures
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import java.text.NumberFormat
import kotlin.math.roundToInt

/** The strip of the open chapter as the reader has it now, cut into screens, and the place being read in it. */
internal class StripNow(val cut: StripCut, val here: Float, val slack: Float)

/** The strip as it was drawn when a finger went down. Tiles are numbered again while pictures arrive; a tap goes to what it touched. */
internal class PressedView(val cut: StripCut, place: StripSpot, slack: Float) {
    /** The tile that was being read then. */
    val here = cut.tileAt(cut.yOf(place), slack)
}

/** The state of the open overview, for tests that make it learn a height at a chosen moment. */
internal val StripOverviewStateKey = SemanticsPropertyKey<StripOverviewState>("StripOverviewState")

/** Null while the reader has not laid out the strip. */
internal fun stripNow(reader: StripReader, measure: StripMeasure, pages: Int, currentPage: Int): StripNow? {
    if (pages <= 0 || measure.inner <= 0f || measure.height <= 0f) return null
    val cut = StripCut.of(pages, measure.gap, measure.height, measure.inner * UnknownPageHeight) { reader.parts(it).sum() * measure.inner }
    // While a jump is on its way the reader still reports the page it left.
    val at = reader.progress.value.takeIf { it.pageIndex == currentPage - 1 }
    val page = (at?.pageIndex ?: (currentPage - 1)).coerceIn(0, pages - 1)
    val height = cut.heights[page]
    val inside = insideFromReader(at?.inPageFraction ?: 0f, height, measure.gap, reader.parts(page))
    // The reader reports thousandths of a page.
    return StripNow(cut, cut.tops[page] + inside, slack = height / 1000f + 1f)
}

/**
 * The whole chapter of a long strip: one tile for each screenful, and by pinch or double tap the strip itself.
 * A tap jumps to what it shows; the tile being read only closes the overview, because the reader still stands there.
 */
@Composable
internal fun StripOverview(
    reader: StripReader,
    measure: StripMeasure,
    now: StripNow,
    room: OverviewRoom,
    pageProvider: (Int) -> ReaderPage?,
    onProgress: (Float) -> Unit,
    onSelect: (page: Int, share: Float) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = TsuzukiTheme.colors
    val reduced = TsuzukiTheme.motion.reduced
    val scope = rememberCoroutineScope()
    val pages by rememberUpdatedState(pageProvider)
    val state = remember(now, room) { StripOverviewState(now.cut, measure, room, now.here) }
    // The place itself keeps its page when heights change around it.
    val place = remember(now) { now.cut.spotAt(now.here) }
    val here = state.cut.tileAt(state.cut.yOf(place), now.slack)

    val files = remember(now) { mutableStateMapOf<Int, StripFile>() }
    val gridWidth = state.tileWidth.roundToInt()
    val sharpWidth = (measure.inner * state.stripScale).roundToInt().coerceAtMost(SharpestWidth)
    val pictures = remember(now, room) {
        ScrubPictures(scope, { pages(it) }, StripBand::page) { page, key ->
            val index = StripBand.page(key)
            val file = files[index] ?: readStripFile(page, reader)?.also {
                files[index] = it
                reader.learn(index, it.width, it.height, it.shape)
            }
            file?.let { decodeStripBand(page, it, reader, StripBand.band(key), if (StripBand.sharp(key)) sharpWidth else gridWidth) }
        }
    }
    DisposableEffect(pictures) { onDispose { pictures.forget() } }
    val seen: (Int) -> Float? = remember(files) { { files[it]?.shape?.height } }

    LaunchedEffect(state) {
        snapshotFlow { files.size }.distinctUntilChanged().collect { count ->
            if (count > 0) state.learn { page -> reader.parts(page).sum().let { if (it > 0f) it else seen(page) ?: 0f } * measure.inner }
        }
    }
    val scroll = rememberScrollableState { delta -> -state.scrollBy(-delta) }
    var sharp by remember(state) { mutableStateOf(false) }
    LaunchedEffect(state) {
        snapshotFlow { state.inStrip && !scroll.isScrollInProgress }.collectLatest { still ->
            if (still) delay(SharpAfterMillis)
            sharp = still
        }
    }
    LaunchedEffect(state, pictures) {
        snapshotFlow { state.wanted(state.cut.tileAt(state.cut.yOf(place), now.slack), sharp, seen) }.distinctUntilChanged().collect { pictures.show(it) }
    }
    LaunchedEffect(state) {
        snapshotFlow { if (state.zoom.value > 0.5f) state.stripProgress() else state.cut.progress(state.cut.yOf(place)) }.collect { onProgress(it) }
    }

    /** Goes to what stands at [y] of [cut] when it is at the top of the reader's screen. */
    fun goTo(cut: StripCut, y: Float) {
        val spot = cut.spotAt(y)
        val parts = reader.parts(spot.page)
        val height = parts.sum().let { if (it > 0f) it * measure.inner else cut.heights[spot.page] }
        onSelect(spot.page, shareForReader(cut.inside(spot, height), height, measure.gap, parts))
    }
    /** In the open strip a tap goes to the line it touches, as the strip lies then. */
    fun select(y: Float) = goTo(state.cut, y)
    /** Goes to the top of the tile [index] of [cut]: the cut a finger saw when it went down, or the one on screen for a click without a finger. */
    fun selectTile(index: Int, cut: StripCut, current: Boolean) {
        if (current) onDismiss() else goTo(cut, cut.tiles[index])
    }
    var pressedView by remember { mutableStateOf<PressedView?>(null) }
    /** A finger's tap on tile [index]: what was drawn under it when it went down, for as long as it is a tap. */
    fun tapTile(index: Int) {
        val seen = pressedView
        pressedView = null
        selectTile(index, seen?.cut ?: state.cut, index == (seen?.here ?: here))
    }
    fun zoomTo(open: Boolean, speed: Float = 0f) {
        scope.launch { state.zoom.animateTo(if (open) 1f else 0f, zoomSpring(reduced), speed) }
    }
    val select by rememberUpdatedState(::select)

    var pressed by remember { mutableStateOf(Offset.Zero) }
    val percent = remember { NumberFormat.getPercentInstance() }
    val zoomIn = stringResource(MR.strings.tsuzuki_reader_overview_strip)
    val zoomOut = stringResource(MR.strings.tsuzuki_reader_overview_grid)
    val inStrip by remember(state) { derivedStateOf { state.inStrip } }
    val inGrid by remember(state) { derivedStateOf { state.inGrid } }
    Box(
        modifier
            .fillMaxSize()
            .pointerInput(state) {
                // Seen before the tiles and the scrolling, which a second finger ends.
                awaitEachGesture {
                    val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    pressed = first.position
                    pressedView = PressedView(state.cut, place, now.slack)
                    var began = 0f
                    var spread = 0f
                    val speed = VelocityTracker()
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val down = event.changes.count { it.pressed }
                        // What no longer can be a tap keeps nothing for one.
                        if (down > 1 || event.changes.any { (it.position - first.position).getDistance() > viewConfiguration.touchSlop }) pressedView = null
                        if (down > 1) {
                            val size = event.calculateCentroidSize(useCurrent = true)
                            if (spread == 0f && size > 0f) {
                                if (state.inGrid || state.inStrip) state.aim(event.calculateCentroid(useCurrent = true))
                                began = state.zoom.value
                                spread = size
                            }
                            if (spread > 0f && size > 0f) {
                                val to = (began + state.zoomOf(size / spread)).coerceIn(-0.06f, 1.06f)
                                speed.addPosition(event.changes.first().uptimeMillis, Offset(to, 0f))
                                scope.launch { state.zoom.snapTo(to) }
                            }
                        }
                        // The finger that is left over does nothing more.
                        if (spread > 0f) event.changes.forEach { it.consume() }
                        if (down == 0) break
                    }
                    if (spread > 0f) {
                        val at = state.zoom.value
                        val v = runCatching { speed.calculateVelocity().x }.getOrDefault(0f).takeIf { it.isFinite() } ?: 0f
                        zoomTo(settledZoom(began, at, v) == 1f, v)
                    }
                }
            }
            .scrollable(scroll, Orientation.Vertical)
            .pointerInput(state) {
                // In the grid the tiles take their taps themselves; what comes here fell between them.
                detectTapGestures(
                    onDoubleTap = { if (state.inStrip || state.inGrid) { val open = state.inGrid; state.aim(it); zoomTo(open) } },
                    onTap = { if (state.inStrip) select(state.topFor(it)) },
                )
            }
            .semantics {
                verticalScrollAxisRange = ScrollAxisRange({ state.scrolled }, { state.scrollEnd })
                scrollBy { _, y -> scope.launch { scroll.scrollBy(-y) }; true }
                customActions = listOf(
                    CustomAccessibilityAction(if (inStrip) zoomOut else zoomIn) {
                        state.aim(Offset(room.view.width / 2f, room.top + 1f))
                        zoomTo(!inStrip)
                        true
                    },
                )
                this[StripOverviewStateKey] = state
            },
    ) {
        val plain = colors.elevated
        val shapes = remember { Path() }
        Canvas(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - ease(state.zoom.value, 0.45f, 0.8f) }) {
            val t = state.zoom.value
            if (t >= 0.8f) return@Canvas
            for (index in state.shownTiles()) {
                val rect = state.growing(index)
                if (rect.bottom < 0f || rect.top > size.height || rect.right < 0f || rect.left > size.width) continue
                // The tiles above and below the growing one make room for the strip that comes out of it.
                val column = index % room.columns == state.focus % room.columns && index != state.focus
                val left = if (column) 1f - ease(t, 0.02f, 0.22f) else 1f
                if (left == 0f) continue
                val scale = rect.width / measure.width
                drawStretch(shapes, rect, state.cut.tiles[index], scale, state.cut, measure, plain, pictures, files, left)
                if (index == here) {
                    val away = RingGap.toPx() + RingWidth.toPx() / 2f
                    drawRoundRect(
                        colors.accent, rect.topLeft - Offset(away, away), Size(rect.width + away * 2f, rect.height + away * 2f),
                        CornerRadius(TileCorner.toPx() + away), Stroke(RingWidth.toPx()), alpha = left,
                    )
                }
            }
        }
        Canvas(Modifier.fillMaxSize().graphicsLayer { alpha = ease(state.zoom.value, 0.16f, 0.42f) }) {
            if (state.zoom.value <= 0.16f) return@Canvas
            val pose = state.stripPose()
            val top = pose.zero.coerceAtLeast(-TileCorner.toPx())
            val end = (pose.zero + state.cut.total * pose.scale).coerceAtMost(size.height + TileCorner.toPx())
            if (end <= top) return@Canvas
            drawStretch(
                shapes, Rect(pose.left, top, pose.left + measure.width * pose.scale, end), (top - pose.zero) / pose.scale, pose.scale,
                state.cut, measure, plain, pictures, files, 1f, sharp = true,
            )
        }
        val shown by remember(state) { derivedStateOf { if (state.inGrid) state.shownTiles() else IntRange.EMPTY } }
        if (inGrid) {
            for (index in shown) {
                key(index) {
                    val name = percent.format(state.cut.progress(state.cut.tiles[index]).toDouble())
                    Box(
                        Modifier
                            .at { state.tile(index) }
                            .clip(RoundedCornerShape(TileCorner))
                            .combinedClickable(
                                role = Role.Button,
                                onDoubleClick = { state.aim(pressed); zoomTo(true) },
                                onClick = { tapTile(index) },
                            )
                            .semantics {
                                contentDescription = name
                                selected = index == here
                            },
                    )
                }
            }
        }
        if (inStrip) {
            val first by remember(state) { derivedStateOf { state.shownStrip().let { state.cut.tileAt(it.start)..state.cut.tileAt(it.endInclusive) } } }
            for (index in first) {
                key(index) {
                    val name = percent.format(state.cut.progress(state.cut.tiles[index]).toDouble())
                    // For screen readers only; a finger goes to the exact line it touches.
                    Box(
                        Modifier
                            .at {
                                val pose = state.stripPose()
                                val top = pose.zero + state.cut.tiles[index] * pose.scale
                                Rect(pose.left, top, pose.left + measure.width * pose.scale, top + state.cut.tileHeight(index) * pose.scale)
                            }
                            .semantics {
                                contentDescription = name
                                role = Role.Button
                                onClick { tapTile(index); true }
                            },
                    )
                }
            }
        }
    }
}

/** Puts something exactly on [rect] of its parent, read while placing, so scrolling composes nothing. */
private fun Modifier.at(rect: () -> Rect): Modifier = layout { measurable, constraints ->
    val size = rect()
    val placed = measurable.measure(Constraints.fixed(size.width.roundToInt().coerceAtLeast(0), size.height.roundToInt().coerceAtLeast(0)))
    layout(constraints.maxWidth, constraints.maxHeight) { rect().let { placed.place(it.left.roundToInt(), it.top.roundToInt()) } }
}

/** The strip from [from] on, [scale] times the reader's size, in [rect]: the same margins, gaps and ground. */
private fun DrawScope.drawStretch(
    shapes: Path,
    rect: Rect,
    from: Float,
    scale: Float,
    cut: StripCut,
    measure: StripMeasure,
    plain: Color,
    pictures: ScrubPictures,
    files: Map<Int, StripFile>,
    alpha: Float,
    sharp: Boolean = false,
) {
    if (rect.width <= 0f || rect.height <= 0f || cut.heights.isEmpty()) return
    val until = from + rect.height / scale
    shapes.rewind()
    shapes.addRoundRect(RoundRect(rect, CornerRadius(TileCorner.toPx())))
    clipPath(shapes) {
        drawRect(measure.canvas, rect.topLeft, rect.size, alpha = alpha)
        val left = rect.left + measure.left * scale
        val width = measure.inner * scale
        for (page in cut.pageAt(from)..cut.pageAt(until)) {
            val top = rect.top + (cut.tops[page] - from) * scale
            val height = cut.heights[page] * scale
            if (top >= size.height || top + height <= 0f) continue
            val shape = files[page]?.shape?.height
            if (shape == null) {
                drawRect(plain, Offset(left, top), Size(width, height), alpha = alpha)
                continue
            }
            val unit = height / shape
            var band = ((maxOf(rect.top, 0f) - top) / unit / StripBand.SHAPE).toInt().coerceAtLeast(0)
            while (band * StripBand.SHAPE < shape) {
                val start = top + band * StripBand.SHAPE * unit
                if (start >= minOf(rect.bottom, size.height)) break
                val end = minOf(top + (band + 1) * StripBand.SHAPE * unit, top + height)
                val picture = (if (sharp) pictures[StripBand.key(page, band, true)] else null) ?: pictures[StripBand.key(page, band, false)]
                if (picture == null) drawRect(plain, Offset(left, start), Size(width, end - start), alpha = alpha) else drawBand(picture, left, start, left + width, end, alpha)
                band++
            }
        }
    }
}

/** On whole pixels at every side, so two stretches never leave a line between them. */
private fun DrawScope.drawBand(picture: ImageBitmap, left: Float, top: Float, right: Float, bottom: Float, alpha: Float) {
    val x = left.roundToInt()
    val y = top.roundToInt()
    drawImage(
        picture,
        dstOffset = IntOffset(x, y),
        dstSize = IntSize((right.roundToInt() - x).coerceAtLeast(1), (bottom.roundToInt() - y).coerceAtLeast(1)),
        alpha = alpha,
        filterQuality = FilterQuality.Medium,
    )
}

/** Opening and closing the zoom: it follows the fingers and then settles without a visible bounce. */
private fun zoomSpring(reduced: Boolean): FiniteAnimationSpec<Float> =
    if (reduced) snap() else spring(dampingRatio = 0.9f, stiffness = KasaneSprings.kasaneStiffness(0.46f), visibilityThreshold = 0.0005f)

internal val TileCorner = 8.dp
internal val RingGap = 3.dp
internal val RingWidth = 3.dp

/** A page nobody has seen yet, in its own widths. */
private const val UnknownPageHeight = 1.45f
private const val SharpestWidth = 1440
private const val SharpAfterMillis = 150L
