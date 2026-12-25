package dev.errnolink.tsuzuki.ui.reader.stage

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.ThickSlider
import dev.errnolink.tsuzuki.designsystem.ThickSliderReach
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.ui.reader.WebtoonProgressState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import kotlin.math.roundToInt

private val StoppedStrip = MutableStateFlow(WebtoonProgressState())

/** The part of the height the slider takes, a little above and below the middle. */
private const val SideSliderShare = 0.44f
private val SideSliderMin = 200.dp

/** The track is drawn this far from the edge at least, so all of its handle is on the screen. */
private val SideSliderEdge = 13.dp

/** Thin and out of the page: everything it draws fits in the margin the strip leaves on a phone. */
private val SideTrack = 4.dp
private val SideHandle = 20.dp

/**
 * The slider beside a long strip. It stands in the middle of the edge, in reach of the thumb, in the margin the
 * strip gives up. Its touch area is wider than what it draws, and takes upward and downward moves only: a move
 * from the edge stays the system's way back.
 */
@Composable
internal fun BoxScope.SideSlider(
    stage: ReaderStageState,
    page: Int,
    totalPages: Int,
    strip: Boolean,
    scrub: StageScrub,
    progress: StateFlow<WebtoonProgressState>?,
    onLeft: Boolean,
    enabled: Boolean,
    back: PageReturn?,
    onBack: () -> Unit,
    onBounds: (Rect) -> Unit,
    onJump: (Int, Float) -> Unit,
) {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val haptics = TsuzukiTheme.haptics
    val window = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
    val centre = with(density) {
        val kept = if (onLeft) window.getLeft(density, direction) else window.getRight(density, direction)
        val margin = stage.viewport.width * (1f - StageStep) / 2f - kept
        (margin / 2f).toDp().coerceAtLeast(SideSliderEdge)
    }
    val reach = ThickSliderReach / 2
    val aside = (centre - reach).coerceAtLeast(0.dp)
    val shift = (reach - centre).coerceAtLeast(0.dp)
    val moving by (progress ?: StoppedStrip).collectAsState()
    var held by remember(totalPages, scrub) { mutableFloatStateOf(-1f) }
    var preview by remember(totalPages, scrub) { mutableStateOf<Int?>(null) }
    val last = (totalPages - 1).coerceAtLeast(1)
    val rest = if (strip && progress != null) {
        ((moving.pageIndex + moving.inPageFraction) / last).coerceIn(0f, 1f)
    } else {
        stageFraction(page, totalPages)
    }
    val shown = preview ?: page
    val mark = back?.let { ((it.page - 1 + if (strip) it.inPage else 0f) / last).coerceIn(0f, 1f) }
    Box(
        Modifier
            .align(if (onLeft) AbsoluteAlignment.CenterLeft else AbsoluteAlignment.CenterRight)
            .arriving(stage, if (onLeft) -24f else 24f, across = true)
            .absolutePadding(left = if (onLeft) aside else 0.dp, right = if (onLeft) 0.dp else aside)
            .heightIn(min = SideSliderMin)
            .fillMaxHeight(SideSliderShare)
            .onGloballyPositioned { onBounds(it.boundsInWindow()) },
    ) {
        // A finger that was down when the chapter changed has nothing to choose in the next one.
        key(scrub) {
            val wayBack = back?.let { stringResource(MR.strings.tsuzuki_reader_return_to_page, it.page) }
            ThickSlider(
                modifier = if (wayBack == null || !enabled) {
                    Modifier
                } else {
                    Modifier.semantics { customActions = listOf(CustomAccessibilityAction(wayBack) { onBack(); true }) }
                },
                fraction = if (held >= 0f) held else rest,
                onChange = {
                    held = it
                    val at = it * last
                    scrub.hold(at)
                    val next = (if (strip) at.toInt() else at.roundToInt()) + 1
                    if (next != preview) {
                        if (next == 1 || next == totalPages) haptics.pageTurn() else haptics.detent()
                    }
                    preview = next
                },
                onDone = {
                    scrub.release()
                    if (held >= 0f) {
                        // The far end is the top of the last page, never the chapter after it.
                        val at = held * last
                        when {
                            held == mark -> onBack()
                            strip -> onJump(at.toInt(), at - at.toInt())
                            else -> onJump(at.roundToInt(), 0f)
                        }
                    }
                    preview = null
                    held = -1f
                },
                onCancel = {
                    scrub.release()
                    preview = null
                    held = -1f
                },
                orientation = Orientation.Vertical,
                label = stringResource(MR.strings.tsuzuki_page),
                valueText = stringResource(MR.strings.tsuzuki_page_n_of_m, shown, totalPages),
                track = SideTrack,
                handle = SideHandle,
                shift = if (onLeft) -shift else shift,
                steps = (totalPages - 2).coerceAtLeast(0),
                enabled = enabled && totalPages > 1,
                mark = mark,
            )
        }
    }
}

/** A part of one page in the preview: which page, and where its top stands, in preview pixels. */
internal data class StripPiece(val index: Int, val top: Float, val height: Float)

/**
 * The pages a screen of [screen] shows when it stands at [at] pages into the strip. [heightOf] gives
 * a page's height for the width it has there; the gap under a page belongs to it, as in the viewer.
 */
internal fun stripPieces(at: Float, totalPages: Int, screen: Float, gap: Float, heightOf: (Int) -> Float): List<StripPiece> {
    if (totalPages <= 0 || screen <= 0f) return emptyList()
    val first = at.toInt().coerceIn(0, totalPages - 1)
    val pieces = mutableListOf<StripPiece>()
    var top = 0f
    for (index in first until totalPages) {
        val height = heightOf(index).coerceAtLeast(1f)
        val whole = height + if (index < totalPages - 1) gap else 0f
        if (index == first) top = (first - at).coerceIn(-1f, 0f) * whole
        pieces += StripPiece(index, top, height)
        top += whole
        if (top >= screen) break
    }
    return pieces
}

/**
 * The screen as it will be at the place under the finger: the same width, the same margins and gaps,
 * the same cut. It follows the finger without steps, because it is the strip itself, only smaller.
 */
@Composable
internal fun BoxScope.StripPreview(
    stage: ReaderStageState,
    scrub: StageScrub,
    held: State<Float>,
    slider: Rect,
    totalPages: Int,
    onLeft: Boolean,
    pictures: ScrubPictures,
) {
    val shown by remember(held) { derivedStateOf { held.value > 0.01f } }
    val viewport = stage.viewport
    val look = stage.stripLook
    if (!shown || viewport.isEmpty()) return
    val density = LocalDensity.current
    var host by remember { mutableStateOf(Rect.Zero) }
    val scale = with(density) {
        minOf(StripPreviewWidth.toPx() / viewport.width, 0.62f)
    }
    val size = with(density) { DpSize((viewport.width * scale).toDp(), (viewport.height * scale).toDp()) }
    val inner = viewport.width * (1f - 2f * look.sideShare)
    fun pieces() = stripPieces(scrub.at, totalPages, viewport.height, look.gap) { index ->
        val picture = pictures[index] ?: pictures.any()
        inner * if (picture != null) picture.height / picture.width.toFloat() else UnknownPageShape
    }
    // What the preview shows, then what comes next on both sides.
    val wanted by remember(viewport, totalPages, look, pictures) {
        derivedStateOf {
            val seen = pieces().map { it.index }
            if (seen.isEmpty()) seen else (seen + listOf(seen.last() + 1, seen.first() - 1)).filter { it in 0 until totalPages }
        }
    }
    LaunchedEffect(pictures, wanted) { pictures.show(wanted) }
    DisposableEffect(pictures) { onDispose { pictures.rest() } }
    val measurer = rememberTextMeasurer()
    val number = TsuzukiTheme.typography.title1.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum", color = TsuzukiTheme.colors.secondary)
    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { host = it.boundsInWindow() }
            .graphicsLayer { alpha = held.value.coerceIn(0f, 1f) }
            .clearAndSetSemantics {},
    ) {
        Column(
            Modifier.layout { measurable, constraints ->
                val placed = measurable.measure(Constraints())
                layout(constraints.maxWidth, constraints.maxHeight) {
                    val away = 8.dp.roundToPx()
                    val x = if (onLeft) slider.right - host.left + away else slider.left - host.left - away - placed.width
                    val handle = slider.top - host.top + slider.height * (scrub.at / (totalPages - 1).coerceAtLeast(1)).coerceIn(0f, 1f)
                    val room = (constraints.maxHeight - placed.height).coerceAtLeast(0)
                    placed.place(x.roundToInt(), (handle - placed.height / 2f).roundToInt().coerceIn(0, room))
                }
            },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val page = scrub.at.toInt().coerceIn(0, (totalPages - 1).coerceAtLeast(0)) + 1
            TsuzukiText(
                "$page / $totalPages",
                style = TsuzukiTheme.typography.title2.copy(fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"),
                maxLines = 1,
            )
            Canvas(Modifier.size(size).clipToBounds().background(look.canvas).border(2.5.dp, Color.White)) {
                pieces().forEach { piece ->
                    val picture = pictures[piece.index]
                    val at = Offset(viewport.width * look.sideShare * scale, piece.top * scale)
                    val extent = Size(inner * scale, piece.height * scale)
                    if (picture == null) {
                        drawRect(EmptyPage, at, extent)
                        // In the middle of what can be seen of the page.
                        val words = measurer.measure((piece.index + 1).toString(), number)
                        val from = at.y.coerceAtLeast(0f)
                        val until = (at.y + extent.height).coerceAtMost(this.size.height)
                        if (until - from > words.size.height) {
                            drawText(words, topLeft = Offset(at.x + (extent.width - words.size.width) / 2f, (from + until - words.size.height) / 2f))
                        }
                    } else {
                        drawImage(
                            picture,
                            dstOffset = IntOffset(at.x.roundToInt(), at.y.roundToInt()),
                            // Rounded up, so two pages never leave a line between them.
                            dstSize = IntSize(extent.width.roundToInt(), extent.height.roundToInt() + 1),
                            filterQuality = FilterQuality.Medium,
                        )
                    }
                }
            }
        }
    }
}

private val StripPreviewWidth = 172.dp
private const val UnknownPageShape = 1.45f
private val EmptyPage = Color(0xFF2A2B31)
