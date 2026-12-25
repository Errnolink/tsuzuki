package dev.errnolink.tsuzuki.ui.library

import android.graphics.Paint
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextMotion
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.errnolink.tsuzuki.designsystem.TsuzukiSpacing
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.forWords
import dev.errnolink.tsuzuki.ui.shell.LocalTitleRoom
import dev.errnolink.tsuzuki.ui.shell.rememberPullAction
import dev.errnolink.tsuzuki.ui.shell.CoverInk
import dev.errnolink.tsuzuki.ui.shell.CoverText
import dev.errnolink.tsuzuki.ui.shell.pageTitleHeight
import dev.errnolink.tsuzuki.ui.shell.rememberCoverInk
import kotlin.math.abs

/** Pages in the order their names stand in: the current one, the ones after it, then round again. */
internal fun categoryOrder(current: Int, count: Int): List<Int> = List(count) { (current + it).mod(count) }

/** Which category name shows in the library's title, and whether the others stand beside it. */
@Stable
internal class CategoryTitleState {
    var open by mutableStateOf(false)
        private set

    /** The pages beside each other while [open]. */
    var order by mutableStateOf(emptyList<Int>())
        private set

    /** A name still stands or moves where the buttons beside the title belong. */
    var takesLine by mutableStateOf(false)
        internal set

    /** Every opening starts at the front of the row. */
    var scroll by mutableStateOf(ScrollState(0))
        private set

    private var heading by mutableStateOf<Int?>(null)

    /** False from the tap on a name until its covers are there. */
    val followsCovers: Boolean get() = heading == null

    /** The page to name while the covers are at [page]: a tapped name shows at once, before they arrive. */
    fun shown(page: Int): Int = heading ?: page

    /** With a single category there is nothing to open. */
    fun toggle(page: Int, count: Int) {
        if (open) {
            close()
        } else if (count > 1) {
            order = categoryOrder(shown(page).coerceIn(0, count - 1), count)
            scroll = ScrollState(0)
            open = true
        }
    }

    fun pick(page: Int) {
        heading = page
        open = false
    }

    /** Back, or a move of the covers. True when there was something to close. */
    fun close(): Boolean {
        val wasOpen = open
        open = false
        return wasOpen
    }

    /** The covers are at [page], or gave up on the way there. */
    fun arrived(page: Int) {
        if (heading == page) heading = null
    }
}

/**
 * The library's name: the current category, very large, with a small bracket after it. A tap slides
 * the other names out in the same line; a tap on one of those brings it to the front.
 */
@Composable
internal fun CategoryTitle(
    names: List<String>,
    page: Int,
    /** Said after the name by a screen reader. */
    caption: String?,
    state: CategoryTitleState,
    /** How far covers are under the title, 0 to 1. */
    under: () -> Float,
    /** How far the covers are swiped off [page], -0.5 to 0.5. */
    swipe: () -> Float,
    maxNameWidth: Dp,
    openLabel: String,
    onPick: (Int) -> Unit,
) {
    // Beside a bar in the middle of the header, what that leaves less the bracket.
    @Suppress("NAME_SHADOWING")
    val maxNameWidth = LocalTitleRoom.current?.let { (it - BracketRoom).coerceIn(48.dp, maxNameWidth) } ?: maxNameWidth
    val reduced = TsuzukiTheme.motion.reduced
    val haptics = TsuzukiTheme.haptics
    val ink = rememberCoverInk(under)
    // Every name is the large one, drawn smaller: growing changes no letter and measures nothing.
    val large = TsuzukiTheme.typography.largeTitle
    val style = remember(large) { large.copy(textMotion = TextMotion.Animated) }
    val density = LocalDensity.current
    val shown = state.shown(page).coerceIn(names.indices)
    val scope = rememberCoroutineScope()
    val motion = remember { CategoryTitleMotion(shown, scope) }
    LaunchedEffect(state.open, state.order, shown, state.followsCovers, reduced) {
        motion.go(state.open, state.order, shown, state.followsCovers, state.scroll, reduced)
    }
    LaunchedEffect(names.size, shown, state.order) {
        if (state.order.any { it !in names.indices } || state.order.firstOrNull() != shown) state.close()
    }

    val update = rememberPullAction()
    val beside = !motion.resting
    // At rest a swipe of the covers changes the name in the same frame.
    val row = if (beside || !state.followsCovers || state.open) motion.row.filter { it in names.indices } else listOf(shown)
    val places = rememberPlaces(row, motion.scroll, names, style, maxNameWidth)
    val roomPx = with(density) { (maxNameWidth + BracketRoom).toPx() }
    val aheadPx = with(density) { ButtonsAhead.toPx() }
    val takesLine by remember(motion, roomPx, aheadPx) { derivedStateOf { motion.end(aheadPx) > roomPx } }
    SideEffect {
        motion.places = places
        state.takesLine = takesLine
    }
    DisposableEffect(state) { onDispose { state.takesLine = false } }
    val edge = TsuzukiSpacing.gutter
    val edgePx = with(density) { edge.roundToPx() }
    val rowEndPx = with(density) { (edge + 12.dp).roundToPx() }
    // The buttons beside the title come back while the names leave; the line keeps its length until then.
    val reach = remember(beside) { IntArray(1) }

    Box(
        if (beside) {
            Modifier
                .layout { measurable, constraints ->
                    // The names run to both edges of the screen, past the room of the title.
                    reach[0] = maxOf(reach[0], constraints.maxWidth + edgePx + rowEndPx)
                    val placeable = measurable.measure(constraints.copy(minWidth = reach[0], maxWidth = reach[0]))
                    layout(constraints.maxWidth, placeable.height) { placeable.placeRelative(-edgePx, 0) }
                }
                .horizontalScroll(motion.scroll, enabled = state.open)
                .padding(horizontal = edge)
                .width(with(density) { (places.starts.last() + places.whole.last()).toDp() })
        } else {
            Modifier
        },
        contentAlignment = Alignment.CenterStart,
    ) {
        row.forEachIndexed { place, index ->
            key(index) {
                val name = names[index]
                val whole = place > 0 && places.whole[place] > places.cut[place]
                if (index == shown) {
                    val description = listOfNotNull(name, caption).joinToString(", ")
                    Row(
                        Modifier
                            .zIndex(1f)
                            .motionX(motion, 0.dp) { motion.x(index) }
                            .height(pageTitleHeight())
                            .then(
                                if (names.size > 1) {
                                    Modifier.clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        role = Role.Button,
                                        onClickLabel = openLabel,
                                    ) {
                                        haptics.select()
                                        state.toggle(page, names.size)
                                    }
                                } else {
                                    Modifier
                                },
                            )
                            .semantics(mergeDescendants = true) {
                                contentDescription = description
                                heading()
                                update()
                                if (names.size > 1) {
                                    if (state.open) {
                                        collapse { state.close() }
                                    } else {
                                        expand { state.toggle(page, names.size); true }
                                    }
                                }
                            }
                            .nameScale(motion, index),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // The name leaves with its covers and the next one comes in with its own.
                        val away = { swipe().coerceIn(-0.5f, 0.5f) * motion.swiped }
                        Name(name, ink, style, maxNameWidth, whole, motion, index, lead = true, away)
                        if (names.size > 1) {
                            CategoryBracket(ink, { motion.bracketAlpha }, Modifier.motionX(motion, 0.dp, scrolls = false) { motion.bracketShift() })
                        }
                    }
                } else {
                    val width = with(density) {
                        ((if (place == 0) places.cut[place] else places.whole[place] * OtherNameScale) + places.gap).toDp()
                    }
                    Box(
                        Modifier
                            .motionX(motion, NameGap / 2) { motion.x(index) }
                            .height(pageTitleHeight())
                            .width(width)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                role = Role.Button,
                            ) {
                                // On its way out a name can be taken back as long as it is there to see.
                                if (state.open || motion.alpha(index) > 0.3f) {
                                    haptics.select()
                                    onPick(index)
                                }
                            }
                            .padding(start = NameGap / 2)
                            .wrapContentWidth(Alignment.Start, unbounded = true)
                            .nameScale(motion, index),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Name(name, ink, style, maxNameWidth, whole, motion, index, lead = false) { 0f }
                    }
                }
            }
        }
    }
}

/** Cut to the room of the title, and beside the title [whole] when it is longer than that. */
@Composable
private fun Name(
    name: String,
    ink: CoverInk,
    style: TextStyle,
    maxWidth: Dp,
    whole: Boolean,
    motion: CategoryTitleMotion,
    index: Int,
    lead: Boolean,
    away: () -> Float,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Box {
        CoverText(
            name,
            ink,
            style,
            Modifier.widthIn(max = maxWidth).graphicsLayer {
                val swiped = if (lead) away() else 0f
                // One of the two is always solid, so the letters they share never dim.
                val cut = if (whole) (2f * motion.cut(index)).coerceAtMost(1f) else 1f
                alpha = motion.alpha(index) * cut * (1f - 2f * abs(swiped))
                translationX = -swiped * 48.dp.toPx() * if (rtl) -1f else 1f
            },
        )
        if (whole) {
            CoverText(
                name,
                ink,
                style,
                Modifier
                    .clearAndSetSemantics {}
                    .layout { measurable, _ ->
                        val placeable = measurable.measure(Constraints())
                        layout(0, placeable.height) { placeable.placeRelative(0, 0) }
                    }
                    .graphicsLayer { alpha = motion.alpha(index) * (2f - 2f * motion.cut(index)).coerceIn(0f, 1f) },
            )
        }
    }
}

/** Moves by [x], counted from the front of the title and towards the end of the line. */
@Composable
private fun Modifier.motionX(motion: CategoryTitleMotion, before: Dp, scrolls: Boolean = true, x: () -> Float): Modifier {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    return graphicsLayer {
        val scrolled = if (scrolls) motion.scrolled else 0
        translationX = (x() + scrolled - before.toPx()) * if (rtl) -1f else 1f
    }
}

/** Grows from its start and along the line the letters stand on, which all names share. */
@Composable
private fun Modifier.nameScale(motion: CategoryTitleMotion, index: Int): Modifier {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val lineHeight = TsuzukiTheme.typography.largeTitle.lineHeight
    return graphicsLayer {
        val baseline = 0.5f + BaselineBelowMiddle * lineHeight.toPx() / size.height.coerceAtLeast(1f)
        transformOrigin = TransformOrigin(if (rtl) 1f else 0f, baseline)
        val scale = motion.scale(index)
        scaleX = scale
        scaleY = scale
    }
}

@Composable
private fun rememberPlaces(row: List<Int>, scroll: ScrollState, names: List<String>, style: TextStyle, maxWidth: Dp): CategoryPlaces {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(row, scroll, names, style, maxWidth, density, measurer) {
        with(density) {
            val gap = NameGap.toPx()
            val room = maxWidth.roundToPx().toFloat()
            val whole = row.map { measurer.measure(names[it], style.forWords(names[it]), softWrap = false, maxLines = 1).size.width.toFloat() }
            val cut = whole.map { it.coerceAtMost(room) }
            var start = 0f
            val starts = row.indices.map { place ->
                start.also { start += gap + if (place == 0) cut[0] else whole[place] * OtherNameScale }
            }
            CategoryPlaces(row, scroll, starts, whole, cut, gap, NameSlide.toPx())
        }
    }
}

private val NameGap = 22.dp
private val NameSlide = 16.dp
private val BracketRoom = 24.dp
private val ButtonsAhead = 72.dp

/** How far the line the letters stand on lies below the middle of their box, as a part of the line. */
private const val BaselineBelowMiddle = 0.28f

/** Says that there are more names: a small round-ended angle bracket, on nothing. */
@Composable
private fun CategoryBracket(ink: CoverInk, alpha: () -> Float, modifier: Modifier) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val scale = LocalDensity.current.fontScale.coerceIn(1f, 1.3f)
    Spacer(
        modifier
            .padding(start = 9.dp, end = 7.dp, top = 4.dp)
            .size(8.dp * scale, 14.dp * scale)
            .graphicsLayer {
                this.alpha = alpha()
                if (rtl) scaleX = -1f
            }
            .drawWithCache {
                val stroke = 2.8.dp.toPx() * scale
                val inset = stroke / 2f
                val path = Path().apply {
                    moveTo(inset, inset)
                    lineTo(size.width - inset, size.height / 2f)
                    lineTo(inset, size.height - inset)
                }.asAndroidPath()
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = stroke
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                    ink.shadow?.let { setShadowLayer(it.blurRadius, it.offset.x, it.offset.y, it.color.toArgb()) }
                }
                onDrawBehind {
                    paint.color = ink.color().toArgb()
                    drawIntoCanvas { it.nativeCanvas.drawPath(path, paint) }
                }
            },
    )
}
