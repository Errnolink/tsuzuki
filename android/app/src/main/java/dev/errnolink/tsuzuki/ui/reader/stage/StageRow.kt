package dev.errnolink.tsuzuki.ui.reader.stage

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import dev.errnolink.tsuzuki.designsystem.GlassContext
import dev.errnolink.tsuzuki.designsystem.GlassMaterial
import dev.errnolink.tsuzuki.designsystem.GlassSurface
import dev.errnolink.tsuzuki.designsystem.KasaneSprings
import dev.errnolink.tsuzuki.designsystem.LocalOpaqueGlass
import dev.errnolink.tsuzuki.designsystem.SliderLens
import dev.errnolink.tsuzuki.designsystem.drawSliderHandle
import dev.errnolink.tsuzuki.designsystem.MaterialSymbols
import dev.errnolink.tsuzuki.designsystem.TsuzukiColors
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.ui.reader.CardMargin
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import kotlin.math.abs
import kotlin.math.roundToInt

/** Every icon of the stage has this size. */
internal val StageIcon = 24.dp

/** The row and everything in it is this high; round at rest, [RowFirmCorner] while something is held or open. */
internal val RowHeight = 56.dp
internal val RowFirmCorner = 16.dp
private val RowMaxWidth = 520.dp
private val RowGap = 8.dp
private val RowGrow = 20.dp
private val RowGive = 8.dp
private val StepWidth = 48.dp
private val StepGrow = 8.dp
private val StepWell = 40.dp
private val StepFirmCorner = 12.dp
private val AboveHeight = 48.dp
private val RowTravel = 36.dp

/** One of the two buttons at the ends of the pill. */
internal class ChapterStep(val isNext: Boolean, val enabled: Boolean, val go: () -> Unit)

/** The chapters to the left and to the right: a book read from the right has its next one at the left, where its slider ends. */
internal fun chapterSteps(chapters: StageChapters, rtl: Boolean): Pair<ChapterStep, ChapterStep> {
    val previous = ChapterStep(isNext = false, chapters.hasPrevious, chapters.onPrevious)
    val next = ChapterStep(isNext = true, chapters.hasNext, chapters.onNext)
    return if (rtl) next to previous else previous to next
}

/** The moving parts of the row. All of it is read while measuring and drawing. */
@Stable
private class RowMotion(val chapters: State<Float>, val settings: State<Float>, val left: State<Float>, val right: State<Float>, val held: State<Float>) {
    /** The row itself, which does not move, and in it the ends of the pill once it has all the room. */
    var row: LayoutCoordinates? = null
    var pillLeft = 0f
    var pillRight = 0f

    /** What a page number takes at each end of it. */
    var slot = 0f
}

/**
 * The controls below the page, in one row: chapters, a pill with the chapters before and after around the page slider,
 * and settings. Beside a strip the slider stands at the edge of the screen, and the pill holds the page number.
 */
@Composable
internal fun BoxScope.StageRow(
    stage: ReaderStageState,
    cards: StageCards,
    glass: GlassContext?,
    chapters: StageChapters,
    /** Null where the reader took its button away in the settings. */
    onChapterList: (() -> Unit)?,
    onSettings: () -> Unit,
    page: Int,
    totalPages: Int,
    rtl: Boolean,
    scrub: StageScrub,
    enabled: Boolean,
    hasSlider: Boolean,
    /** What a card takes of the right side; null where it covers the row instead. */
    cardRoom: Dp?,
    back: PageReturn?,
    onBack: () -> Unit,
    onJump: (Int) -> Unit,
) {
    val reduced = TsuzukiTheme.motion.reduced
    val dragged = hasSlider && scrub.held
    val chaptersSource = remember { MutableInteractionSource() }
    val settingsSource = remember { MutableInteractionSource() }
    val leftSource = remember { MutableInteractionSource() }
    val rightSource = remember { MutableInteractionSource() }

    @Composable
    fun firm(source: MutableInteractionSource, open: Boolean = false): State<Float> {
        val pressed by source.collectIsPressedAsState()
        return animateFloatAsState(if (pressed || open) 1f else 0f, KasaneSprings.fastSpatial(reduced), label = "Firm")
    }

    val firmChapters = firm(chaptersSource, cards.shows(StageCard.Chapters))
    val firmSettings = firm(settingsSource, cards.shows(StageCard.Settings))
    val firmLeft = firm(leftSource)
    val firmRight = firm(rightSource)
    SideEffect { cards.firm = { if (it == StageCard.Chapters) firmChapters.value else firmSettings.value } }
    val held = animateFloatAsState(if (dragged) 1f else 0f, KasaneSprings.spatialFast(reduced), label = "Slider held")
    val motion = remember(firmChapters, firmSettings, firmLeft, firmRight, held) { RowMotion(firmChapters, firmSettings, firmLeft, firmRight, held) }
    val fade = remember { Animatable(1f) }
    if (reduced) {
        var was by remember { mutableStateOf(dragged) }
        LaunchedEffect(dragged) {
            if (dragged == was) return@LaunchedEffect
            was = dragged
            fade.snapTo(0f)
            fade.animateTo(1f, tween(FadeMillis))
        }
    }
    val kept = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
    // Under a card there is nothing to press, and no screen reader finds it there.
    val covered = cards.open && cardRoom == null
    val usable = enabled && !covered
    val (left, right) = chapterSteps(chapters, rtl)

    Layout(
        content = {
            Box(Modifier.graphicsLayer { alpha = 1f - held.value.coerceIn(0f, 1f) }) {
                if (hasSlider) AbovePill(page, totalPages)
            }
            if (onChapterList != null) {
                RowButton(stringResource(MR.strings.chapters), MaterialSymbols.Chapters, firmChapters, cards.shows(StageCard.Chapters), usable && !dragged, chaptersSource, glass) {
                    if (cards.shows(StageCard.Chapters)) cards.card?.onDismiss?.invoke() else onChapterList()
                }
            }
            GlassSurface(glass, shape = remember { RoundedCornerShape(RowHeight / 2) }, material = GlassMaterial.Thick) {
                Pill(motion, left, right, totalPages.takeIf { hasSlider }, if (rtl) totalPages else 1, if (rtl) 1 else totalPages, usable && !dragged, leftSource, rightSource) {
                    if (hasSlider) {
                        RowSlider(motion, page, totalPages, rtl, scrub, usable, back, onBack, onJump)
                    } else {
                        PageCount(page, totalPages, scrub)
                    }
                }
            }
            RowButton(stringResource(MR.strings.tsuzuki_reader_settings_short), MaterialSymbols.Settings, firmSettings, cards.shows(StageCard.Settings), usable && !dragged, settingsSource, glass) {
                if (cards.shows(StageCard.Settings)) cards.card?.onDismiss?.invoke() else onSettings()
            }
        },
        modifier = Modifier
            .matchParentSize()
            .graphicsLayer {
                // A card can be open before the page stepped back: a turned screen brings it back first.
                val open = cards.progress.value.coerceIn(0f, 1f)
                val p = maxOf(stage.progress.value, open).coerceIn(0f, 1f)
                alpha = arrival(p) * fade.value * (if (cardRoom == null) 1f - (open / 0.4f).coerceAtMost(1f) else 1f)
                translationY = (1f - p) * RowTravel.toPx()
            }
            .onPlaced { motion.row = it }
            .then(if (covered) Modifier.clearAndSetSemantics {} else Modifier),
    ) { parts, room ->
        val height = RowHeight.roundToPx()
        val edge = CardMargin.toPx()
        val startEdge = kept.getLeft(this, layoutDirection) + edge
        val card = (cardRoom?.toPx() ?: 0f) * cards.progress.value.coerceIn(0f, 1f)
        val space = room.maxWidth - startEdge - edge - kept.getRight(this, layoutDirection) - card
        val width = minOf(space, RowMaxWidth.toPx()).coerceAtLeast(0f)
        val start = startEdge + (space - width) / 2f
        val top = room.maxHeight - kept.getBottom(this) - edge - height
        val has = parts.size > 3
        val places = rowPlaces(
            width, RowHeight.toPx(), RowGap.toPx(), RowGrow.toPx(), RowGive.toPx(), has,
            firmChapters.value, firmSettings.value, held.value,
        )
        fun at(span: Span) = Rect(start + span.left, top, start + span.right, top + height)
        cards.settingsAt = at(places.settings)
        cards.chaptersAt = if (has) at(places.chapters) else cards.settingsAt
        motion.pillLeft = start
        motion.pillRight = start + width

        val above = parts[0].measure(Constraints(maxWidth = width.roundToInt(), maxHeight = AboveHeight.roundToPx()))
        val spans = if (has) listOf(places.chapters, places.pill, places.settings) else listOf(places.pill, places.settings)
        val row = spans.mapIndexed { index, span ->
            // Folded away: too narrow for anything to be drawn.
            if (span.width < 1f) null else parts[index + 1].measure(Constraints.fixed(span.width.roundToInt(), height))
        }
        val aboveTop = (top + 4.dp.toPx()).roundToInt() - above.height
        stage.rowAt = Rect(start, minOf(top, aboveTop.toFloat()), start + width, top + height).translate(stage.origin)
        layout(room.maxWidth, room.maxHeight) {
            above.place((start + (width - above.width) / 2f).roundToInt(), aboveTop)
            row.forEachIndexed { index, part -> part?.place((start + spans[index].left).roundToInt(), top.roundToInt()) }
        }
    }
}

/** A round button that answers a press with its shape, and keeps that shape and the accent while its card is open. */
@Composable
private fun RowButton(
    label: String,
    icon: ImageVector,
    firm: State<Float>,
    open: Boolean,
    enabled: Boolean,
    source: MutableInteractionSource,
    glass: GlassContext?,
    onClick: () -> Unit,
) {
    val shape = remember(firm) { RoundedCornerShape(MovingCorner { buttonCorner(firm.value) }) }
    val colors = TsuzukiTheme.colors
    GlassSurface(glass, shape = shape, material = GlassMaterial.Thick) {
        Box(
            Modifier
                .fillMaxSize()
                .drawBehind { buttonGround(colors, firm.value) }
                .clickable(source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
                .semantics {
                    contentDescription = label
                    selected = open
                }
                .symbol(icon) { colors.buttonInk(firm.value) },
        )
    }
}

/** Draws [icon] in the middle, in a colour that can change with every frame. */
@Composable
private fun Modifier.symbol(icon: ImageVector, tint: () -> Color): Modifier {
    val painter = rememberVectorPainter(icon)
    return drawBehind { symbol(painter, center, tint()) }
}

internal fun DrawScope.symbol(painter: Painter, middle: Offset, tint: Color, alpha: Float = 1f) {
    val side = StageIcon.toPx()
    translate(middle.x - side / 2f, middle.y - side / 2f) {
        with(painter) { draw(Size(side, side), alpha, ColorFilter.tint(tint)) }
    }
}

// How a round button looks at any point between rest, 0, and pressed or open, 1. The sheet starts and ends as one.

internal fun Density.buttonCorner(firm: Float): Float = lerp(RowHeight.toPx() / 2f, RowFirmCorner.toPx(), firm)

internal fun DrawScope.buttonGround(colors: TsuzukiColors, firm: Float, alpha: Float = 1f) {
    drawRect(colors.text, alpha = 0.05f * alpha)
    drawRect(colors.accent, alpha = firm.coerceIn(0f, 1f) * alpha)
}

/** Changes at once: halfway between the two the icon would have the colour of its ground. */
internal fun TsuzukiColors.buttonInk(firm: Float): Color = if (firm < 0.5f) text else onAccent

/** The chapters before and after with [middle] between them. While the slider is held, the first and the last page take their place. */
@Composable
private fun Pill(
    motion: RowMotion,
    left: ChapterStep,
    right: ChapterStep,
    longest: Int?,
    leftNumber: Int,
    rightNumber: Int,
    enabled: Boolean,
    leftSource: MutableInteractionSource,
    rightSource: MutableInteractionSource,
    middle: @Composable () -> Unit,
) {
    Layout(
        content = {
            StepButton(left, false, motion.left, enabled, leftSource, Modifier.graphicsLayer { alpha = stepShown(motion) })
            StepButton(right, true, motion.right, enabled, rightSource, Modifier.graphicsLayer { alpha = stepShown(motion) })
            Box(contentAlignment = Alignment.Center) { middle() }
            if (longest != null) {
                PageNumber(leftNumber, longest, Modifier.graphicsLayer { alpha = 1f - stepShown(motion) })
                PageNumber(rightNumber, longest, Modifier.graphicsLayer { alpha = 1f - stepShown(motion) })
            }
        },
    ) { parts, room ->
        val height = room.maxHeight
        val held = motion.held.value.coerceIn(0f, 1f)
        val numbers = parts.drop(3).map { it.measure(Constraints(maxHeight = height)) }
        val number = maxOf(50.dp.toPx(), (numbers.maxOfOrNull { it.width } ?: 0) + 28.dp.toPx())
        motion.slot = number
        val steps = listOf(motion.left, motion.right).map { lerp(StepWidth.toPx() + StepGrow.toPx() * it.value, number, held) }
        val inner = (room.maxWidth - steps[0] - steps[1]).coerceAtLeast(0f)
        val between = parts[2].measure(Constraints.fixed(inner.roundToInt(), height))
        val ends = steps.mapIndexed { index, width -> parts[index].measure(Constraints.fixed(width.roundToInt(), height)) }
        layout(room.maxWidth, height) {
            ends[0].place(0, 0)
            ends[1].place(room.maxWidth - ends[1].width, 0)
            between.place(steps[0].roundToInt(), 0)
            numbers.forEachIndexed { index, part ->
                val middleAt = if (index == 0) number / 2f + 4.dp.toPx() else room.maxWidth - number / 2f - 4.dp.toPx()
                part.place((middleAt - part.width / 2f).roundToInt(), (height - part.height) / 2)
            }
        }
    }
}

private fun stepShown(motion: RowMotion): Float = 1f - motion.held.value.coerceIn(0f, 1f)

/** The icon points to where the button stands, and the name says which chapter that is. */
@Composable
private fun StepButton(step: ChapterStep, atRight: Boolean, firm: State<Float>, enabled: Boolean, source: MutableInteractionSource, modifier: Modifier) {
    val haptics = TsuzukiTheme.haptics
    val colors = TsuzukiTheme.colors
    val label = stringResource(if (step.isNext) MR.strings.action_next_chapter else MR.strings.action_previous_chapter)
    Box(
        modifier
            .fillMaxSize()
            .drawBehind {
                val p = firm.value
                if (p <= 0.01f) return@drawBehind
                val well = Size(StepWell.toPx() + StepGrow.toPx() * p, StepWell.toPx())
                val corner = lerp(StepWell.toPx() / 2f, StepFirmCorner.toPx(), p).coerceAtLeast(0f)
                drawRoundRect(colors.accent, Offset((size.width - well.width) / 2f, (size.height - well.height) / 2f), well, CornerRadius(corner), alpha = p.coerceIn(0f, 1f))
            }
            .clickable(source, indication = null, enabled = enabled && step.enabled, role = Role.Button) {
                haptics.chapterArm()
                step.go()
            }
            .semantics { contentDescription = label }
            .symbol(if (atRight) MaterialSymbols.SkipNext else MaterialSymbols.SkipPrevious) {
                if (step.enabled) colors.buttonInk(firm.value) else colors.text.copy(alpha = 0.32f)
            },
    )
}

private val TrackHeight = 16.dp
private val HandleHeight = 44.dp
private val HandleGap = 6.dp
private val TrackCorner = 8.dp
private val TrackInnerCorner = 3.dp

/** The middle of the handle comes this close to the ends of the track. */
private val TrackInset = 2.dp

/** A finger this close to the handle takes it; anywhere else the handle comes to the finger. */
private val HandleReach = 24.dp
private val MarkReach = 22.dp

/**
 * The page slider: a thick track that breaks around a thin handle. It grows under the finger without moving the page,
 * and the handle opens into the lens of [drawSliderHandle], which the track runs through.
 */
@Composable
private fun RowSlider(
    motion: RowMotion,
    page: Int,
    totalPages: Int,
    rtl: Boolean,
    scrub: StageScrub,
    enabled: Boolean,
    back: PageReturn?,
    onBack: () -> Unit,
    onJump: (Int) -> Unit,
) {
    val haptics = TsuzukiTheme.haptics
    val colors = TsuzukiTheme.colors
    var held by remember(totalPages, scrub) { mutableFloatStateOf(-1f) }
    var preview by remember(totalPages, scrub) { mutableStateOf<Int?>(null) }
    val reduced = TsuzukiTheme.motion.reduced
    var pressed by remember { mutableStateOf(false) }
    val press = animateFloatAsState(if (pressed) 1f else 0f, KasaneSprings.fastSpatial(reduced), label = "Slider press")
    val opened = animateFloatAsState(if (pressed && !reduced) 1f else 0f, KasaneSprings.fastSpatial(reduced), label = "Slider lens")
    val solid = LocalOpaqueGlass.current
    val shown = preview ?: page
    val value = if (held >= 0f) held else stageFraction(page, totalPages)
    val mark = back?.let { stageFraction(it.page, totalPages) }
    fun change(to: Float) {
        held = to
        val next = stagePageAt(to, totalPages) + 1
        if (next != preview) {
            if (next == 1 || next == totalPages) haptics.pageTurn() else haptics.detent()
        }
        preview = next
    }
    fun rest() {
        scrub.release()
        preview = null
        held = -1f
    }
    fun done() {
        val chosen = preview
        rest()
        chosen?.let { if (it == back?.page) onBack() else onJump(it - 1) }
    }
    val move by rememberUpdatedState(::change)
    val finish by rememberUpdatedState(::done)
    val cancel by rememberUpdatedState(::rest)
    val now by rememberUpdatedState(value)
    val marked by rememberUpdatedState(mark)
    var self by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val label = stringResource(MR.strings.tsuzuki_page)
    val valueText = stringResource(MR.strings.tsuzuki_page_n_of_m, shown, totalPages)
    val usable = enabled && totalPages > 1
    val wayBack = back?.let { stringResource(MR.strings.tsuzuki_reader_return_to_page, it.page) }
    Canvas(
        Modifier
            .fillMaxSize()
            .onPlaced { self = it }
            .semantics {
                contentDescription = label
                stateDescription = valueText
                progressBarRangeInfo = ProgressBarRangeInfo(value, 0f..1f, (totalPages - 2).coerceAtLeast(0))
                if (usable) {
                    setProgress { target ->
                        change(target.coerceIn(0f, 1f))
                        done()
                        true
                    }
                    if (wayBack != null) customActions = listOf(CustomAccessibilityAction(wayBack) { onBack(); true })
                } else {
                    disabled()
                }
            }
            .then(
                if (!usable) {
                    Modifier
                } else {
                    Modifier.pointerInput(rtl, totalPages, scrub) {
                        val inset = TrackInset.toPx()
                        // Counted from the left here; a book read from the right starts at the other end.
                        fun turned(part: Float) = if (rtl) 1f - part else part
                        fun resting(x: Float) = ((x - inset) / (size.width - inset * 2f).coerceAtLeast(1f)).coerceIn(0f, 1f)
                        fun inRow(at: Offset): Float = motion.row?.let { row -> self?.takeIf { it.isAttached }?.let { row.localPositionOf(it, at).x } } ?: at.x
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            pressed = true
                            try {
                                val handle = turned(now)
                                val run = size.width - inset * 2f
                                val near = abs(down.position.x - inset - handle * run) <= HandleReach.toPx()
                                val took = if (near) handle else resting(down.position.x)
                                val start = inRow(down.position)
                                val first = awaitHorizontalTouchSlopOrCancellation(down.id) { slide, _ -> slide.consume() }
                                if (first == null) {
                                    val last = currentEvent.changes.firstOrNull { it.id == down.id }
                                    if (last != null && last.changedToUp()) {
                                        last.consume()
                                        val tap = turned(resting(last.position.x))
                                        move(marked?.takeIf { abs(it - tap) * run <= MarkReach.toPx() } ?: tap)
                                        finish()
                                    }
                                    return@awaitEachGesture
                                }
                                fun follow(at: Offset) = turned(
                                    heldPlace(took, start, inRow(at), motion.pillLeft + motion.slot + inset, motion.pillRight - motion.slot - inset),
                                ).let {
                                    move(it)
                                    scrub.hold(stagePageAt(it, totalPages).toFloat())
                                }
                                var lifted = false
                                try {
                                    follow(first.position)
                                    while (true) {
                                        val slide = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                        // A cancelled finger also arrives as one that is up, but already consumed.
                                        lifted = slide.changedToUp()
                                        if (!slide.pressed && !lifted) break
                                        slide.consume()
                                        follow(slide.position)
                                        if (lifted) break
                                    }
                                } finally {
                                    // Only a finger that was lifted chose a page: not one the system took, nor one the row lost.
                                    if (lifted) finish() else cancel()
                                }
                            } finally {
                                pressed = false
                            }
                        }
                    }
                },
            ),
    ) {
        val rest = lerp(colors.background, colors.text, 0.3f)
        val open = opened.value.coerceIn(0f, 1f)
        val handle = lerp(4.dp.toPx(), 3.dp.toPx(), press.value.coerceIn(0f, 1f))
        // The open lens ends where the track ends, beside the page numbers, and never outside it.
        val inset = lerp(TrackInset.toPx(), minOf(SliderLens.width.toPx(), size.width) / 2f, open)
        fun along(part: Float) = inset + (size.width - inset * 2f) * (if (rtl) 1f - part else part)
        val at = along(value)
        val gap = (handle / 2f + HandleGap.toPx()) * (1f - open)
        fun tracks(scale: Float) {
            track(0f, at - gap, if (rtl) rest else colors.accent, roundLeft = true, open, scale)
            track(at + gap, size.width, if (rtl) colors.accent else rest, roundLeft = false, open, scale)
        }
        tracks(1f)
        if (mark != null) {
            val spot = along(mark)
            val filled = mark < value
            if (abs(spot - at) > gap + 4.dp.toPx()) drawCircle(if (filled) colors.onAccent else colors.accent, 3.5.dp.toPx(), Offset(spot.coerceIn(8.dp.toPx(), size.width - 8.dp.toPx()), size.height / 2f))
        }
        drawSliderHandle(
            Offset(at, size.height / 2f),
            Size(handle, HandleHeight.toPx()),
            open,
            colors.text,
            lerp(colors.background, colors.elevated, 0.5f),
            solid,
            bar = { bar, rested -> drawRoundRect(colors.text, bar.topLeft, bar.size, CornerRadius(handle / 2f), alpha = rested) },
            track = { scale -> tracks(scale) },
        )
    }
}

/** One side of the track: round at its outer end, nearly square beside the handle, and square where it runs through the [open] lens. */
private fun DrawScope.track(from: Float, to: Float, color: Color, roundLeft: Boolean, open: Float, scale: Float) {
    val width = to - from
    if (width < 1f) return
    val outer = CornerRadius(minOf(TrackCorner.toPx() * scale, width / 2f))
    val inner = CornerRadius(minOf(TrackInnerCorner.toPx() * (1f - open), width / 2f))
    val thick = TrackHeight.toPx() * scale
    val top = (size.height - thick) / 2f
    val left = if (roundLeft) outer else inner
    val right = if (roundLeft) inner else outer
    drawPath(Path().apply { addRoundRect(RoundRect(from, top, to, top + thick, left, right, right, left)) }, color)
}

/** The page under the finger, or [page] while none is on the slider. */
private fun StageScrub.pageOr(page: Int): Int = if (held) at.toInt() + 1 else page

/** Above the row: the page. Readable on any page. The way back after a jump is the mark on the slider. */
@Composable
private fun AbovePill(page: Int, totalPages: Int) {
    Box(Modifier.heightIn(min = AboveHeight), contentAlignment = Alignment.Center) {
        if (page in 1..totalPages) {
            TsuzukiText(
                "$page / $totalPages",
                // The slider speaks for it.
                Modifier.clearAndSetSemantics {}.background(AboveGround, CircleShape).padding(horizontal = 10.dp, vertical = 4.dp),
                style = numberStyle(),
                maxLines = 1,
            )
        }
    }
}

private val AboveGround = StageColor.copy(alpha = 0.72f)

/** Where the reader is in a strip, whose slider stands at the side. Follows the finger on it, as the number over the preview does. */
@Composable
private fun PageCount(page: Int, totalPages: Int, scrub: StageScrub) {
    val under by remember(scrub, page, totalPages) { derivedStateOf { scrub.pageOr(page).coerceAtMost(totalPages) } }
    if (under > 0) TsuzukiText("$under / $totalPages", Modifier.clearAndSetSemantics {}, style = numberStyle(), maxLines = 1)
}

@Composable
private fun numberStyle() = TsuzukiTheme.typography.footnote.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum")

/** A number as wide as the longest one, so nothing moves while it changes. The slider speaks for it. */
@Composable
private fun PageNumber(number: Int, longest: Int, modifier: Modifier) {
    val style = numberStyle()
    Box(modifier.clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        TsuzukiText("0".repeat(longest.toString().length), Modifier.alpha(0f), style = style, maxLines = 1)
        if (number > 0) TsuzukiText(number.toString(), style = style, maxLines = 1)
    }
}
