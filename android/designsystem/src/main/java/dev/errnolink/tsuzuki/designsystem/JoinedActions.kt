package dev.errnolink.tsuzuki.designsystem

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** How tall one segment of a joined set is, and how wide a small one. */
val JoinedSize: Dp = 56.dp
internal val JoinedCut = 3.dp
private val JoinedInner = 8.dp
private val JoinedOuter = JoinedSize / 2
private val JoinedStart = 16.dp
private val JoinedIcon = 24.dp
private val JoinedIconGap = 10.dp

/**
 * What the main button of a set says. [detail] is the small line under [title]; none leaves the title
 * alone in the middle. A null [title] is a button that does not know its words yet.
 */
data class JoinedWords(val title: String?, val detail: String? = null) {
    val spoken: String? get() = title?.let { listOfNotNull(it, detail).joinToString(", ") }
}

/** The names of folding and unfolding the main button, for a reader that does not swipe. */
data class JoinedFold(val fold: String, val unfold: String)

/**
 * One small button of a set. The [content] draws itself with the modifier it is given, which holds
 * its size and shape; see [JoinedSquare]. A menu it opens goes beside it, outside that modifier.
 */
class JoinedAction(val key: Any, val content: @Composable (shape: Modifier) -> Unit)

/** Where the parts of a set on one line stand, in pixels: open and folded. */
internal data class JoinedWidths(val open: Int, val folded: Int, val foldedAction: Int, val whole: Int)

/**
 * The main button takes at least its [words], then as many actions as stand whole beside it, at most
 * [beside], and fills what is left. Two always stay. Folded, it is one segment and all share the rest.
 */
internal fun joinedWidths(width: Int, cut: Int, words: Int, action: Int, count: Int, beside: Int): JoinedWidths {
    val most = minOf(count, beside)
    val whole = ((width - words) / (action + cut)).coerceIn(minOf(most, 2), most)
    val open = (width - (action + cut) * whole).coerceAtLeast(action)
    val share = if (count == 0) 0 else (width - action - cut * count) / count
    return JoinedWidths(open, action, share, whole)
}

/** The words leave before the button is narrow and come back last. */
internal fun foldedWordsAlpha(fold: Float): Float = (1f - fold / 0.4f).coerceIn(0f, 1f)

/** Where a drag that ends at [fold] settles. [velocity] is in widths per second, positive towards folded. */
internal fun settledFold(fold: Float, velocity: Float): Boolean = when {
    velocity > 1.2f -> true
    velocity < -1.2f -> false
    else -> fold > 0.5f
}

@Stable
private class FoldState(folded: Boolean) {
    val at = Animatable(if (folded) 1f else 0f)
    var folded by mutableStateOf(folded)
    var whole by mutableIntStateOf(Int.MAX_VALUE)
}

/**
 * One main action and a few small ones as a single joined shape: the ends of the set are round, the
 * cuts inside it narrow. On one line the small ones are squares and only those that fit whole are
 * there; [onWhole] hears how many, so the caller can offer the others elsewhere. With large text the
 * main button takes the whole first line and all the others share a second one evenly.
 *
 * With [fold] a drag towards the start turns the main button into its icon and gives the line to the
 * others. A long press does the same without a drag, and so does an action that receives the keyboard focus.
 */
@Composable
fun JoinedActionSet(
    words: JoinedWords,
    onClick: () -> Unit,
    actions: List<JoinedAction>,
    modifier: Modifier = Modifier,
    icon: ImageVector = TsuzukiIcons.Play,
    enabled: Boolean = true,
    color: () -> Color = TsuzukiTheme.colors.accent.let { { it } },
    unknown: String = "",
    fold: JoinedFold? = null,
    beside: Int = 3,
    onWhole: (Int) -> Unit = {},
    mainModifier: Modifier = Modifier,
) {
    val stacked = LocalDensity.current.fontScale > 1.2f
    var saved by rememberSaveable { mutableStateOf(false) }
    val state = remember { FoldState(saved) }
    val reduced = TsuzukiTheme.motion.reduced
    val scope = rememberCoroutineScope()
    var travel by remember { mutableFloatStateOf(1f) }
    var dragging by remember { mutableStateOf(false) }
    val sign = if (LocalLayoutDirection.current == LayoutDirection.Ltr) -1f else 1f
    val at = { if (stacked || fold == null) 0f else state.at.value }
    val whole = if (stacked) actions.size else state.whole
    LaunchedEffect(whole) { if (whole != Int.MAX_VALUE) onWhole(whole) }
    LaunchedEffect(state.folded, dragging) {
        saved = state.folded
        if (!dragging) state.at.animateTo(if (state.folded) 1f else 0f, KasaneSprings.spatialSoft(reduced))
    }
    val drag = rememberDraggableState { delta ->
        scope.launch { state.at.snapTo((state.at.value + delta * sign / travel).coerceIn(0f, 1f)) }
    }
    val last = actions.lastIndex
    Layout(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (fold == null || stacked) {
                    Modifier
                } else {
                    Modifier.draggable(
                        drag,
                        Orientation.Horizontal,
                        onDragStarted = { dragging = true },
                        onDragStopped = { velocity ->
                            state.folded = settledFold(state.at.value, velocity * sign / travel)
                            dragging = false
                        },
                    )
                },
            ),
        content = {
            MainSegment(
                words = words,
                icon = icon,
                enabled = enabled,
                color = color,
                unknown = unknown,
                onClick = onClick,
                foldLabel = fold?.takeIf { !stacked }?.let { if (state.folded) it.unfold else it.fold },
                onFold = { state.folded = !state.folded },
                at = at,
                modifier = mainModifier.joinedShape {
                    when {
                        stacked && actions.isNotEmpty() -> Corners(JoinedOuter, JoinedOuter, JoinedInner, JoinedInner)
                        actions.isEmpty() -> Corners(JoinedOuter, JoinedOuter, JoinedOuter, JoinedOuter)
                        else -> Corners(JoinedOuter, JoinedInner, JoinedInner, JoinedOuter)
                    }
                },
            )
            actions.forEachIndexed { index, action ->
                key(action.key) {
                    val waits = index >= whole
                    Box(
                        Modifier
                            .then(if (fold != null) Modifier.onFocusChanged { if (it.hasFocus) state.folded = true } else Modifier)
                            .then(if (waits && !state.folded) Modifier.focusProperties { canFocus = false }.clearAndSetSemantics {} else Modifier)
                            .then(if (waits) Modifier.graphicsLayer { alpha = ((at() - 0.3f) / 0.7f).coerceIn(0f, 1f) } else Modifier),
                    ) {
                        action.content(
                            Modifier.fillMaxSize().joinedShape {
                                // The end of the line moves on to the next one while the others come in.
                                val end = when (index) {
                                    last -> JoinedOuter
                                    whole - 1 -> androidx.compose.ui.unit.lerp(JoinedOuter, JoinedInner, at().coerceIn(0f, 1f))
                                    else -> JoinedInner
                                }
                                if (stacked) Corners(JoinedInner, JoinedInner, end, if (index == 0) JoinedOuter else JoinedInner) else Corners(JoinedInner, end, end, JoinedInner)
                            },
                        )
                    }
                }
            }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val cut = JoinedCut.roundToPx()
        val size = JoinedSize.roundToPx()
        val main = measurables.first()
        val small = measurables.drop(1)
        if (stacked) {
            val head = main.measure(Constraints(minWidth = width, maxWidth = width, minHeight = size))
            val room = width - cut * (small.size - 1).coerceAtLeast(0)
            val edges = List(small.size + 1) { room * it / small.size.coerceAtLeast(1) }
            val cells = small.mapIndexed { i, cell -> cell.measure(Constraints.fixed(edges[i + 1] - edges[i], size)) }
            layout(width, head.height + if (cells.isEmpty()) 0 else cut + size) {
                head.placeRelative(0, 0)
                cells.forEachIndexed { i, cell -> cell.placeRelative(edges[i] + cut * i, head.height + cut) }
            }
        } else {
            val widths = joinedWidths(width, cut, main.maxIntrinsicWidth(Constraints.Infinity), size, small.size, beside)
            if (state.whole != widths.whole) state.whole = widths.whole
            travel = (widths.open - widths.folded).toFloat().coerceAtLeast(1f)
            val t = at()
            val head = main.measure(Constraints(minWidth = lerp(widths.open, widths.folded, t).coerceIn(1, width), maxWidth = lerp(widths.open, widths.folded, t).coerceIn(1, width), minHeight = size))
            // One edge for both sides of a cut, so it stays as narrow while everything moves.
            val starts = List(small.size + 1) { i ->
                val open = widths.open + cut + minOf(i, widths.whole) * (size + cut)
                val folded = if (i == small.size) width + cut else widths.folded + cut + i * (widths.foldedAction + cut)
                lerp(open.toFloat(), folded.toFloat(), t).roundToInt()
            }
            val cells = small.mapIndexed { i, cell -> cell.measure(Constraints.fixed((starts[i + 1] - starts[i] - cut).coerceAtLeast(0), head.height)) }
            layout(width, head.height) {
                head.placeRelative(0, 0)
                cells.forEachIndexed { i, cell -> cell.placeRelative(starts[i], 0) }
            }
        }
    }
}

private class Corners(val topStart: Dp, val topEnd: Dp, val bottomEnd: Dp, val bottomStart: Dp)

/** Read while the layer is drawn, so a corner can change without a new composition. */
private fun Modifier.joinedShape(corners: () -> Corners): Modifier = graphicsLayer {
    val c = corners()
    clip = true
    shape = RoundedCornerShape(topStart = c.topStart, topEnd = c.topEnd, bottomEnd = c.bottomEnd, bottomStart = c.bottomStart)
}

/** The fill at which black and white text read equally well. */
private const val EvenContrastLuminance = 0.18f

@Composable
private fun MainSegment(
    words: JoinedWords,
    icon: ImageVector,
    enabled: Boolean,
    color: () -> Color,
    unknown: String,
    onClick: () -> Unit,
    foldLabel: String?,
    onFold: () -> Unit,
    at: () -> Float,
    modifier: Modifier,
) {
    val haptics = TsuzukiTheme.haptics
    val reduced = TsuzukiTheme.motion.reduced
    val disabledFill = TsuzukiTheme.colors.selectedFill
    // The fill may come from a cover, so the words take whichever of black and white reads on it.
    val dark by remember(color) { derivedStateOf { color().luminance() > EvenContrastLuminance } }
    val ink = if (!enabled) TsuzukiTheme.colors.secondary else if (dark) Color(0xFF101114) else Color.White
    Layout(
        modifier = modifier
            .drawBehind { drawRect(if (enabled) color() else disabledFill) }
            .combinedClickable(
                enabled = enabled,
                role = Role.Button,
                onLongClickLabel = foldLabel,
                onLongClick = if (foldLabel == null) null else ({ haptics.lift(); onFold() }),
                onClick = onClick,
            )
            .semantics(mergeDescendants = true) {
                words.spoken.let { if (it != null) contentDescription = it else stateDescription = unknown }
            },
        content = {
            Icon(icon, null, Modifier.size(JoinedIcon), tint = ink)
            AnimatedContent(
                words,
                Modifier.graphicsLayer { alpha = foldedWordsAlpha(at()) }.clearAndSetSemantics {},
                transitionSpec = {
                    // The old words are gone before the new ones come, so they are never drawn over each other.
                    if (reduced) {
                        fadeIn(M3Motion.reducedFade()) togetherWith fadeOut(M3Motion.reducedFade())
                    } else {
                        fadeIn(tween(M3Motion.Short3, M3Motion.Short3, M3Motion.Standard)) togetherWith fadeOut(tween(M3Motion.Short3, easing = M3Motion.Standard))
                    }
                },
                contentAlignment = Alignment.CenterStart,
                label = "Joined words",
            ) { shown ->
                Column(Modifier.padding(vertical = 7.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    shown.title?.let {
                        TsuzukiText(it, style = TsuzukiTheme.typography.callout.copy(fontWeight = FontWeight.Bold), color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    shown.detail?.let {
                        TsuzukiText(it, style = TsuzukiTheme.typography.footnote, color = ink.copy(alpha = 0.82f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        measurePolicy = MainPolicy(at),
    )
}

/** The icon at the start and the words after it; folded, the icon alone in the middle. */
private class MainPolicy(private val at: () -> Float) : androidx.compose.ui.layout.MeasurePolicy {
    override fun androidx.compose.ui.layout.MeasureScope.measure(
        measurables: List<androidx.compose.ui.layout.Measurable>,
        constraints: Constraints,
    ): androidx.compose.ui.layout.MeasureResult {
        val t = at()
        val icon = measurables[0].measure(Constraints())
        val left = JoinedStart.roundToPx() + icon.width + JoinedIconGap.roundToPx()
        // The words keep their line while the button narrows over them.
        val natural = measurables[1].maxIntrinsicWidth(Constraints.Infinity)
        val room = (constraints.maxWidth - left - JoinedEnd.roundToPx()).coerceAtLeast(0)
        val words = measurables[1].measure(Constraints(maxWidth = if (t > 0f) maxOf(natural, room) else room))
        val height = maxOf(constraints.minHeight, words.height)
        return layout(constraints.maxWidth, height) {
            icon.placeRelative(lerp(JoinedStart.toPx(), (constraints.maxWidth - icon.width) / 2f, t).roundToInt(), (height - icon.height) / 2)
            words.placeRelative(left, (height - words.height) / 2)
        }
    }

    override fun androidx.compose.ui.layout.IntrinsicMeasureScope.maxIntrinsicWidth(
        measurables: List<androidx.compose.ui.layout.IntrinsicMeasurable>,
        height: Int,
    ): Int = JoinedStart.roundToPx() + JoinedIcon.roundToPx() + JoinedIconGap.roundToPx() + measurables[1].maxIntrinsicWidth(Constraints.Infinity) + JoinedEnd.roundToPx()
}

private val JoinedEnd = 14.dp

/** The drawing of one small button: an icon on a quiet shade of the accent. */
@Composable
fun JoinedSquare(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    shape: Modifier,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    /** What a screen reader says about it beside its name, such as on or off. */
    state: String? = null,
    enabled: Boolean = true,
) {
    val colors = TsuzukiTheme.colors
    Box(
        shape
            .background(colors.accent.copy(alpha = if (colors.text.luminance() > 0.5f) 0.18f else 0.13f))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = label
                state?.let { stateDescription = it }
            }
            .then(modifier),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(TsuzukiSize.icon), tint = when {
            !enabled -> colors.secondary
            active -> colors.accent
            else -> colors.text
        })
    }
}
