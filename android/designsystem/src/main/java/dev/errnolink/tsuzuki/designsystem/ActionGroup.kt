package dev.errnolink.tsuzuki.designsystem

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/** One button of an [ActionGroup]. */
class GroupAction(
    val key: Any,
    val label: String,
    val icon: ImageVector,
    val onClick: () -> Unit,
    val enabled: Boolean = true,
    /** Filled with the accent: the one thing most taps are for. */
    val prominent: Boolean = false,
    /** Its share of the row beside the shares of the others. */
    val weight: Float = 1f,
    /** What a screen reader says, where the label is short for something. */
    val spoken: String = label,
)

/**
 * Buttons with names in one row, in the manner of Material 3 Expressive: the one under the finger gets
 * wider and squarer, its neighbours give way, and the row as a whole keeps its width.
 *
 * [stacked] puts the icon over the name, for three or more; otherwise it stands before it.
 */
@Composable
fun ActionGroup(actions: List<GroupAction>, modifier: Modifier = Modifier, stacked: Boolean = true) {
    val policy = remember(stacked) { GroupPolicy(if (stacked) StackedHeight else InlineHeight) }
    policy.weights = actions.map { it.weight }
    policy.squeezes = actions.map { action -> key(action.key) { remember { Animatable(0f) } } }
    Layout(
        modifier = modifier,
        content = {
            actions.forEachIndexed { index, action ->
                key(action.key) { GroupButton(action, policy.squeezes[index], stacked) { policy.rest.getOrElse(index) { 0 } } }
            }
        },
        measurePolicy = policy,
    )
}

/** Release gate: the return spring only starts once the squeeze has passed this fraction (or 1 s). */
internal const val SqueezeReleaseGate = 0.75f

internal const val SqueezeGrowth = 0.15f

/**
 * Pixel deltas for a press. The pressed item wants `growth` of its own width; neighbours give up to
 * `max(minNeighbourPx, width * minNeighbourFraction)`; the deltas always sum to zero, so the group
 * width never changes.
 */
internal fun squeezeDeltas(
    widths: List<Float>,
    pressedIndex: Int,
    growth: Float = SqueezeGrowth,
    minNeighbourFraction: Float = 0.6f,
    minNeighbourPx: Float = 32f,
): List<Float> {
    val count = widths.size
    if (count < 2 || pressedIndex !in 0 until count) return List(count) { 0f }
    val want = widths[pressedIndex] * growth
    fun give(j: Int): Float = maxOf(0f, widths[j] - maxOf(minNeighbourPx, widths[j] * minNeighbourFraction))
    val l = if (pressedIndex > 0) pressedIndex - 1 else -1
    val r = if (pressedIndex < count - 1) pressedIndex + 1 else -1
    var sl = 0f
    var sr = 0f
    if (l >= 0 && r >= 0) {
        sl = minOf(want / 2f, give(l))
        sr = minOf(want - sl, give(r))
        if (sl + sr < want) sl = minOf(want - sr, give(l))
    } else if (l >= 0) {
        sl = minOf(want, give(l))
    } else if (r >= 0) {
        sr = minOf(want, give(r))
    }
    val grow = sl + sr
    return List(count) {
        when (it) {
            pressedIndex -> grow
            l -> -sl
            r -> -sr
            else -> 0f
        }
    }
}

/** Shares [room] by [weights], to the pixel. */
internal fun sharedWidths(room: Int, weights: List<Float>): List<Int> {
    val total = weights.sum()
    var sum = 0f
    val edges = weights.map { sum += it; (room * sum / total).roundToInt() }
    return edges.mapIndexed { i, edge -> edge - if (i == 0) 0 else edges[i - 1] }
}

/** [shares] with room for the longest word of every button, [needs], as far as the row has it. */
internal fun fittedWidths(shares: List<Int>, needs: List<Int>): List<Int> {
    val short = shares.indices.sumOf { (needs[it] - shares[it]).coerceAtLeast(0) }
    if (short == 0) return shares
    val spare = shares.indices.map { (shares[it] - needs[it]).coerceAtLeast(0) }
    if (spare.sum() < short) return sharedWidths(shares.sum(), needs.map { it.toFloat() })
    val given = sharedWidths(short, spare.map { it.toFloat() })
    return shares.indices.map { maxOf(shares[it], needs[it]) - given[it] }
}

/** The widths in [rest] while the buttons are pressed by [press]. However many are, the sum stays the same. */
internal fun pressedWidths(rest: List<Int>, press: List<Float>): List<Int> {
    if (press.all { it == 0f }) return rest
    val natural = rest.map { it.toFloat() }
    val wide = natural.toFloatArray()
    press.forEachIndexed { index, by ->
        if (by != 0f) squeezeDeltas(natural, index).forEachIndexed { i, delta -> wide[i] += delta * by }
    }
    var sum = 0f
    val edges = wide.map { sum += it; sum.roundToInt() }
    return edges.mapIndexed { i, edge -> edge - if (i == 0) 0 else edges[i - 1] }
}

private class GroupPolicy(private val low: androidx.compose.ui.unit.Dp) : MeasurePolicy {
    var weights = emptyList<Float>()
    var squeezes = emptyList<Animatable<Float, AnimationVector1D>>()
    var rest = emptyList<Int>()
        private set

    override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
        if (measurables.isEmpty()) return layout(constraints.minWidth, constraints.minHeight) {}
        val gap = GroupGap.roundToPx()
        rest = restOf(measurables, constraints.maxWidth - gap * (measurables.size - 1))
        val height = heightOf(measurables, rest, low.roundToPx())
        val widths = pressedWidths(rest, squeezes.map { it.value })
        val placeables = measurables.mapIndexed { i, button -> button.measure(Constraints.fixed(widths[i].coerceAtLeast(0), height)) }
        return layout(constraints.maxWidth, height) {
            var x = 0
            placeables.forEach { it.placeRelative(x, 0); x += it.width + gap }
        }
    }

    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int =
        if (measurables.isEmpty()) 0 else heightOf(measurables, restOf(measurables, width - GroupGap.roundToPx() * (measurables.size - 1)), low.roundToPx())

    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int = maxIntrinsicHeight(measurables, width)

    private fun restOf(buttons: List<IntrinsicMeasurable>, room: Int) =
        fittedWidths(sharedWidths(room, weights), buttons.map { it.minIntrinsicWidth(Constraints.Infinity) })

    private fun heightOf(buttons: List<IntrinsicMeasurable>, widths: List<Int>, low: Int) =
        maxOf(low, buttons.mapIndexed { i, button -> button.maxIntrinsicHeight(widths[i]) }.max())
}

/** The words keep the lines they have at rest, so a button that gives way never breaks its name anew. */
private class ButtonPolicy(private val rest: () -> Int) : MeasurePolicy {
    override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
        val words = measurables.single().measure(Constraints(maxWidth = (rest() - Side.roundToPx() * 2).coerceAtLeast(0)))
        return layout(constraints.maxWidth, constraints.maxHeight) {
            words.place((constraints.maxWidth - words.width) / 2, (constraints.maxHeight - words.height) / 2)
        }
    }

    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int =
        measurables.single().minIntrinsicWidth(height) + Side.roundToPx() * 2

    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int =
        measurables.single().maxIntrinsicHeight((width - Side.roundToPx() * 2).coerceAtLeast(0)) + Over.roundToPx() * 2
}

@Composable
private fun GroupButton(action: GroupAction, squeeze: Animatable<Float, AnimationVector1D>, stacked: Boolean, rest: () -> Int) {
    val colors = TsuzukiTheme.colors
    val reduced = TsuzukiTheme.motion.reduced
    val interaction = remember { MutableInteractionSource() }
    LaunchedEffect(interaction, reduced) { squeeze.follow(interaction.interactions, reduced) }
    val fill = animateColorAsState(
        when {
            !action.enabled -> colors.selectedFill.copy(alpha = 0.45f)
            action.prominent -> colors.accent
            else -> colors.tonal
        },
        tween(ColorMillis),
        label = "group button",
    )
    val ink = animateColorAsState(
        when {
            !action.enabled -> colors.secondary
            action.prominent -> colors.onAccent
            else -> colors.text
        },
        tween(ColorMillis),
        label = "group button words",
    )
    Layout(
        modifier = Modifier
            .graphicsLayer {
                clip = true
                shape = RoundedCornerShape(lerp(RestCorner, HeldCorner, squeeze.value.coerceIn(0f, 1f)))
            }
            .drawBehind { drawRect(fill.value) }
            .clickable(interaction, null, enabled = action.enabled, role = Role.Button, onClick = action.onClick)
            .semantics { contentDescription = action.spoken },
        content = {
            val painter = rememberVectorPainter(action.icon)
            val icon: @Composable () -> Unit = {
                androidx.compose.foundation.layout.Spacer(
                    Modifier.size(20.dp).drawBehind { with(painter) { draw(size, colorFilter = ColorFilter.tint(ink.value)) } },
                )
            }
            val words: @Composable () -> Unit = {
                BasicText(
                    action.label,
                    Modifier.clearAndSetSemantics {},
                    TsuzukiTheme.typography.footnote.copy(fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center),
                    overflow = TextOverflow.Ellipsis,
                    maxLines = 2,
                    color = { ink.value },
                )
            }
            if (stacked) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) { icon(); words() }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { icon(); words() }
            }
        },
        measurePolicy = remember { ButtonPolicy(rest) },
    )
}

/** Goes with the finger; after a quick tap it first gets far enough to be seen. */
private suspend fun Animatable<Float, AnimationVector1D>.follow(interactions: Flow<Interaction>, reduced: Boolean) = coroutineScope {
    if (reduced) {
        snapTo(0f)
        return@coroutineScope
    }
    val held = mutableSetOf<PressInteraction.Press>()
    interactions.collect { interaction ->
        when (interaction) {
            is PressInteraction.Press -> {
                held += interaction
                launch { animateTo(1f, KasaneSprings.fastSpatial(false)) }
            }
            is PressInteraction.Release -> {
                held -= interaction.press
                if (held.isEmpty()) launch {
                    withTimeoutOrNull(300) { snapshotFlow { value }.first { it >= SqueezeReleaseGate } }
                    if (held.isEmpty()) animateTo(0f, KasaneSprings.fastSpatial(false))
                }
            }
            is PressInteraction.Cancel -> {
                held -= interaction.press
                if (held.isEmpty()) launch { animateTo(0f, KasaneSprings.fastSpatial(false)) }
            }
        }
    }
}

private val GroupGap = 6.dp
private val StackedHeight = 64.dp
private val InlineHeight = 48.dp
private val Side = 8.dp
private val Over = 8.dp
private val RestCorner = 24.dp
private val HeldCorner = 12.dp
private const val ColorMillis = 180
