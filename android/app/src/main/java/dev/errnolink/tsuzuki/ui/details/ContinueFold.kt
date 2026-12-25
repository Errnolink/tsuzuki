package dev.errnolink.tsuzuki.ui.details

import android.app.Application
import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import dev.errnolink.tsuzuki.designsystem.Check
import dev.errnolink.tsuzuki.designsystem.JoinedFold
import dev.errnolink.tsuzuki.designsystem.KasaneSprings
import dev.errnolink.tsuzuki.designsystem.M3Motion
import dev.errnolink.tsuzuki.designsystem.Play
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiSize
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** How tall the row is drawn. A finger has [ContinueTouch] to hit. */
internal val ContinueHeight: Dp = 44.dp
internal val ContinueTouch: Dp = 48.dp
internal val ContinueCut: Dp = 3.dp
private val ContinueInset = (ContinueTouch - ContinueHeight) / 2
private val ContinueInner = 8.dp
private val ContinueIcon = 22.dp
private val ContinueEdge = 16.dp
private val ContinueGap = 8.dp
private val ContinuePadV = 6.dp

/** The most actions that stand beside Continue while it is open. */
private const val MostBeside = 3

/** Less than this is no way for a finger to go; a short one would make the row jump. */
private val ShortestTravel = 24.dp

/**
 * How the row divides its line, in pixels. Open: Continue is [open] wide and the first [whole] actions
 * are [action] each. Folded: Continue and every action are [share].
 */
internal data class FoldWidths(val open: Int, val action: Int, val whole: Int, val share: Int)

/**
 * An action takes a sixth of the line beside an open Continue, or less when the [words] need the room,
 * and never less than [touch]. Null when the words do not even fit beside [least]: they need a line of their own.
 */
internal fun foldWidths(available: Int, cut: Int, words: Int, touch: Int, count: Int, least: Int = minOf(count, 2)): FoldWidths? {
    if (count == 0) return FoldWidths(available, 0, 0, available)
    val share = ((available - cut * count) / (count + 1)).coerceAtLeast(0)
    for (whole in minOf(count, MostBeside) downTo least) {
        val action = minOf(maxOf(available / 6, touch), (available - words) / whole - cut)
        if (action >= touch) return FoldWidths(available - whole * (action + cut), action, whole, share)
    }
    return null
}

/** Where a drag that ends at [fold] settles. [velocity] is in widths per second, positive towards folded. */
internal fun settledFold(fold: Float, velocity: Float): Boolean = when {
    velocity > 1.2f -> true
    velocity < -1.2f -> false
    else -> fold > 0.5f
}

/** The words are gone by the time the narrowing edge would cut them. */
internal fun foldedWordsAlpha(fold: Float): Float = (1f - fold / 0.3f).coerceIn(0f, 1f)

/**
 * Whether Continue is folded, kept for the next time the app opens. One choice for every title:
 * whoever wants the small play button wants it everywhere.
 */
internal object ContinueFoldMemory {
    private val preferences get() = Injekt.get<Application>().getSharedPreferences("tsuzuki_continue_fold", Context.MODE_PRIVATE)

    var folded by mutableStateOf(false)
        private set

    init {
        folded = runCatching { preferences.getBoolean("folded", false) }.getOrDefault(false)
    }

    fun set(folded: Boolean) {
        this.folded = folded
        preferences.edit().putBoolean("folded", folded).apply()
    }
}

/** One action of the row. The [content] draws a [FoldActionSegment] in the place it is given. */
internal class FoldAction(val key: Any, val content: @Composable (FoldPlace) -> Unit)

/** The corners of one segment, read while it is drawn, so they can change without a new composition. */
internal class FoldPlace(val corners: () -> FoldCorners)

internal class FoldCorners(val topStart: Dp, val topEnd: Dp, val bottomEnd: Dp, val bottomStart: Dp)

/** The drawn part of a segment: lower than what a finger can hit, clipped to its corners. */
private fun Modifier.segment(corners: () -> FoldCorners): Modifier = padding(vertical = ContinueInset).graphicsLayer {
    val c = corners()
    clip = true
    shape = RoundedCornerShape(topStart = c.topStart, topEnd = c.topEnd, bottomEnd = c.bottomEnd, bottomStart = c.bottomStart)
}

/** One action beside Continue, on a quiet shade of the accent. */
@Composable
internal fun FoldActionSegment(
    place: FoldPlace,
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    checked: Boolean = false,
    /** True only when it toggles a two-state action (Library, Tracking). */
    isToggle: Boolean = false,
    /** What a toggle is called: on without the check mark for Library, whose icon is filled instead. */
    on: Boolean = checked,
    enabled: Boolean = true,
) {
    val colors = TsuzukiTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val onLabel = stringResource(MR.strings.on)
    val offLabel = stringResource(MR.strings.off)
    Box(
        modifier
            .fillMaxSize()
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = label
                if (isToggle) stateDescription = if (on) onLabel else offLabel
            }
            .segment(place.corners)
            .background(colors.accent.copy(alpha = if (colors.text.luminance() > 0.5f) 0.18f else 0.13f))
            .indication(interaction, LocalIndication.current),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(TsuzukiSize.icon), tint = if (active) colors.accent else if (enabled) colors.text else colors.text.copy(alpha = 0.3f))
        if (checked) {
            Box(
                Modifier
                    .offset(x = 7.dp, y = (-7).dp)
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(colors.background)
                    .padding(2.dp)
                    .clip(CircleShape)
                    .background(colors.accent),
                contentAlignment = Alignment.Center,
            ) {
                Icon(TsuzukiIcons.Check, null, Modifier.size(10.dp), tint = colors.onAccent)
            }
        }
    }
}

/** The icon and the word in the middle of the button; folded, the icon alone. */
private class ContinuePolicy(private val at: () -> Float) : MeasurePolicy {
    override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
        val t = at()
        val width = constraints.maxWidth
        val icon = measurables[0].measure(Constraints())
        val beside = icon.width + ContinueGap.roundToPx()
        // The word keeps its line while the button narrows over it.
        val natural = measurables[1].maxIntrinsicWidth(Constraints.Infinity)
        val room = (width - beside - 2 * ContinueEdge.roundToPx()).coerceAtLeast(0)
        val words = measurables[1].measure(Constraints(maxWidth = if (t > 0f) maxOf(natural, room) else room))
        val height = maxOf(constraints.minHeight, words.height)
        val start = lerp((width - beside - words.width) / 2f, (width - icon.width) / 2f, t).roundToInt()
        return layout(width, height) {
            icon.placeRelative(start, (height - icon.height) / 2)
            words.placeRelative(start + beside, (height - words.height) / 2)
        }
    }

    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int =
        2 * ContinueEdge.roundToPx() + measurables[0].maxIntrinsicWidth(height) + ContinueGap.roundToPx() + measurables[1].maxIntrinsicWidth(height)
}

/** What the row knows between two frames. */
@Stable
private class FoldState(folded: Boolean, count: Int) {
    val at = Animatable(if (folded) 1f else 0f)
    var dragging by mutableStateOf(false)
    var whole by mutableIntStateOf(count)
    /** The words take the whole first line, and nothing folds. */
    var stacked by mutableStateOf(false)
    /** Where the finger has brought the fold, and how fast it let go, in ways per second. */
    var held = 0f
    var thrown = 0f
    /** The way from open to folded in pixels. */
    var travel = 1f
}

/**
 * Continue and its actions as one joined row: round at its ends, narrow cuts inside. Open, Continue
 * says its word and up to three actions of one width stand beside it. A drag anywhere along the row
 * folds Continue to its icon and brings in the others; then every button is equally wide.
 *
 * Words that leave no room for two actions, as with large text, take the whole first line and the
 * actions share a second one evenly. Then nothing folds.
 */
@Composable
internal fun FoldingContinue(
    /** The word on the button; null while it is unknown. */
    title: String?,
    /** What a reader hears: the word with the chapter and the page. */
    spoken: String?,
    onContinue: () -> Unit,
    actions: List<FoldAction>,
    enabled: Boolean,
    color: () -> Color,
    unknown: String,
    /** The names of folding and unfolding, for a reader that does not swipe. */
    fold: JoinedFold,
    /** Hears how many actions stand beside an open Continue. */
    onWhole: (Int) -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector = TsuzukiIcons.Play,
    /** Measured in place of the word while it is unknown, so the row holds its shape. */
    standIn: String = "",
    mainModifier: Modifier = Modifier,
    /** False where the row stays open whatever the reader chose for the title page. */
    folds: Boolean = true,
    /** Behind the word while the button can't be used. */
    restFill: Color = TsuzukiTheme.colors.selectedFill,
) {
    val reduced = TsuzukiTheme.motion.reduced
    val scope = rememberCoroutineScope()
    val folded = folds && ContinueFoldMemory.folded
    val state = remember { FoldState(folded, actions.size) }
    val stacked = state.stacked
    LaunchedEffect(state.whole) { onWhole(state.whole) }
    LaunchedEffect(folded, state.dragging) {
        if (!state.dragging) {
            val velocity = state.thrown
            state.thrown = 0f
            state.at.animateTo(if (folded) 1f else 0f, KasaneSprings.spatialSoft(reduced), velocity)
        }
    }
    // A hard throw would carry the spring past its end; the row stops there.
    val at = { if (state.stacked) 0f else state.at.value.coerceIn(0f, 1f) }
    val sign = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 1f else -1f
    val drag = rememberDraggableState { delta ->
        state.held = (state.held + delta * sign / state.travel).coerceIn(0f, 1f)
        scope.launch { state.at.snapTo(state.held) }
    }
    val round = (ContinueHeight / 2)
    val last = actions.lastIndex
    Layout(
        modifier = modifier
            .fillMaxWidth()
            .draggable(
                drag,
                Orientation.Horizontal,
                enabled = folds && !stacked && actions.isNotEmpty(),
                // A finger catches the row while it still moves.
                startDragImmediately = state.at.isRunning,
                onDragStarted = {
                    state.held = at()
                    state.dragging = true
                    state.at.stop()
                },
                onDragStopped = { velocity ->
                    state.thrown = velocity * sign / state.travel
                    ContinueFoldMemory.set(settledFold(state.held, state.thrown))
                    state.dragging = false
                },
            ),
        content = {
            ContinueSegment(
                title = title,
                spoken = spoken,
                standIn = standIn,
                icon = icon,
                enabled = enabled,
                color = color,
                restFill = restFill,
                unknown = unknown,
                onClick = onContinue,
                onToggleFold = { ContinueFoldMemory.set(!folded) },
                foldLabel = fold.takeUnless { !folds || stacked || actions.isEmpty() }?.let { if (folded) it.unfold else it.fold },
                onUnfold = { ContinueFoldMemory.set(false) },
                unfoldLabel = fold.unfold,
                at = at,
                folded = folded && !stacked,
                corners = {
                    when {
                        actions.isEmpty() -> FoldCorners(round, round, round, round)
                        state.stacked -> FoldCorners(round, round, ContinueInner, ContinueInner)
                        else -> FoldCorners(round, ContinueInner, ContinueInner, round)
                    }
                },
                modifier = mainModifier,
            )
            actions.forEachIndexed { index, action ->
                key(action.key) {
                    val waits = !stacked && index >= state.whole
                    val place = remember(index, last) {
                        FoldPlace {
                            // The round end of the row moves on while the others come in.
                            val end = when (index) {
                                last -> round
                                state.whole - 1 -> androidx.compose.ui.unit.lerp(round, ContinueInner, at())
                                else -> ContinueInner
                            }
                            if (state.stacked) {
                                FoldCorners(ContinueInner, ContinueInner, end, if (index == 0) round else ContinueInner)
                            } else {
                                FoldCorners(ContinueInner, end, end, ContinueInner)
                            }
                        }
                    }
                    Box(
                        Modifier
                            .then(if (waits && !folded) Modifier.focusProperties { canFocus = false }.clearAndSetSemantics {} else Modifier)
                            .then(if (waits) Modifier.graphicsLayer { alpha = ((at() - 0.3f) / 0.7f).coerceIn(0f, 1f) } else Modifier),
                        propagateMinConstraints = true,
                    ) { action.content(place) }
                }
            }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val cut = ContinueCut.roundToPx()
        val touch = ContinueTouch.roundToPx()
        val main = measurables.first()
        val small = measurables.drop(1)
        val widths = foldWidths(width, cut, main.maxIntrinsicWidth(Constraints.Infinity), touch, small.size,
            // A row that does not fold has no other way to its last actions.
            least = if (folds) minOf(small.size, 2) else minOf(small.size, MostBeside))
        if (state.stacked != (widths == null)) state.stacked = widths == null
        val whole = widths?.whole ?: small.size
        if (state.whole != whole) state.whole = whole
        if (widths == null) {
            val head = main.measure(Constraints(minWidth = width, maxWidth = width, minHeight = touch))
            val cell = (width - cut * (small.size - 1)) / small.size
            val cells = small.map { it.measure(Constraints.fixed(cell, touch)) }
            // What a finger can hit is higher than what is drawn, so the drawn lines are one cut apart.
            val second = head.height + cut - 2 * ContinueInset.roundToPx()
            layout(width, second + touch) {
                head.placeRelative(0, 0)
                cells.forEachIndexed { i, it -> it.placeRelative((cell + cut) * i, second) }
            }
        } else {
            state.travel = (widths.open - widths.share).toFloat().coerceAtLeast(ShortestTravel.toPx())
            val t = at()
            val edge = lerp(widths.open, widths.share, t)
            val head = main.measure(Constraints(minWidth = edge, maxWidth = edge, minHeight = touch))
            // Both sides of a cut come from one number, so it stays as narrow while everything moves.
            val starts = List(small.size + 1) { i ->
                val open = widths.open + cut + minOf(i, widths.whole) * (widths.action + cut)
                lerp(open, (widths.share + cut) * (i + 1), t)
            }
            val cells = small.mapIndexed { i, cell -> cell.measure(Constraints.fixed((starts[i + 1] - starts[i] - cut).coerceAtLeast(0), head.height)) }
            layout(width, head.height) {
                head.placeRelative(0, 0)
                // One without any width is not there for a finger either.
                cells.forEachIndexed { i, cell -> if (cell.width > 0) cell.placeRelative(starts[i], 0) }
            }
        }
    }
}

/** The fill at which black and white text read equally well. */
private const val EvenContrastLuminance = 0.18f

@Composable
private fun ContinueSegment(
    title: String?,
    spoken: String?,
    standIn: String,
    icon: ImageVector,
    enabled: Boolean,
    color: () -> Color,
    restFill: Color,
    unknown: String,
    onClick: () -> Unit,
    onToggleFold: () -> Unit,
    foldLabel: String?,
    onUnfold: () -> Unit,
    unfoldLabel: String,
    at: () -> Float,
    folded: Boolean,
    corners: () -> FoldCorners,
    modifier: Modifier = Modifier,
) {
    val haptics = TsuzukiTheme.haptics
    val reduced = TsuzukiTheme.motion.reduced
    // The fill may come from a cover, so the word takes whichever of black and white reads on it.
    val dark by remember(color) { derivedStateOf { color().luminance() > EvenContrastLuminance } }
    val ink = if (!enabled) TsuzukiTheme.colors.secondary else if (dark) Color(0xFF101114) else Color.White
    val interaction = remember { MutableInteractionSource() }
    Layout(
        modifier = Modifier
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onLongClickLabel = foldLabel,
                onLongClick = if (foldLabel == null) null else ({ haptics.lift(); onToggleFold() }),
                onClick = onClick,
            )
            .semantics(mergeDescendants = true) {
                spoken?.let { contentDescription = it } ?: run { stateDescription = unknown }
                if (folded) customActions = listOf(CustomAccessibilityAction(unfoldLabel) { onUnfold(); true })
            }
            .segment(corners)
            .then(modifier)
            .drawBehind { drawRect(if (enabled) color() else restFill) }
            .indication(interaction, LocalIndication.current),
        content = {
            Icon(icon, null, Modifier.size(ContinueIcon), tint = ink)
            AnimatedContent(
                title,
                Modifier.graphicsLayer { alpha = foldedWordsAlpha(at()) }.clearAndSetSemantics {},
                transitionSpec = {
                    // The old word is gone before the new one comes, so they are never drawn over each other.
                    if (reduced) {
                        fadeIn(M3Motion.reducedFade()) togetherWith fadeOut(M3Motion.reducedFade())
                    } else {
                        fadeIn(tween(M3Motion.Short3, M3Motion.Short3, M3Motion.Standard)) togetherWith fadeOut(tween(M3Motion.Short3, easing = M3Motion.Standard))
                    }
                },
                contentAlignment = Alignment.CenterStart,
                label = "Continue word",
            ) { shown ->
                TsuzukiText(
                    shown ?: standIn,
                    Modifier.padding(vertical = ContinuePadV),
                    style = TsuzukiTheme.typography.callout.copy(fontWeight = FontWeight.SemiBold),
                    color = if (shown == null) Color.Transparent else ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        measurePolicy = remember { ContinuePolicy(at) },
    )
}
