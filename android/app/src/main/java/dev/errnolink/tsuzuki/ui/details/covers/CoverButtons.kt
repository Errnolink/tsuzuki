package dev.errnolink.tsuzuki.ui.details.covers

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.KasaneSprings
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.tonal
import kotlin.math.roundToInt

/** @property on whether what the button does is already so; null when it has no such state. */
@Immutable
internal class CoverButton(val key: String, val label: String, val icon: ImageVector, val on: Boolean? = null, val onClick: () -> Unit)

/**
 * Buttons of one width in one joined shape, icons only. A tap acts. A button that is held grows until its name fits,
 * the others give way evenly, and letting go only brings it back.
 */
@Composable
internal fun CoverButtonRow(buttons: List<CoverButton>, enabled: Boolean, modifier: Modifier = Modifier) {
    val reduced = TsuzukiTheme.motion.reduced
    var held by remember { mutableStateOf<String?>(null) }
    val grown = remember { mutableStateMapOf<String, Animatable<Float, *>>() }
    buttons.forEach { button -> grown.getOrPut(button.key) { Animatable(0f) } }
    // A button that joins later grows into the row.
    val first = remember { buttons.map { it.key }.toSet() }
    val there = remember { mutableStateMapOf<String, Animatable<Float, *>>() }
    buttons.forEach { button -> there.getOrPut(button.key) { Animatable(if (button.key in first) 1f else 0f) } }
    there.keys.filter { key -> key !in first && buttons.none { it.key == key } }.forEach(there::remove)
    Layout(
        modifier = modifier.fillMaxWidth(),
        content = {
            buttons.forEachIndexed { index, button ->
                key(button.key) {
                    val wide = grown.getValue(button.key)
                    val arrived = there.getValue(button.key)
                    LaunchedEffect(held == button.key) { wide.animateTo(if (held == button.key) 1f else 0f, KasaneSprings.spatialFast(reduced)) }
                    LaunchedEffect(arrived) { arrived.animateTo(1f, KasaneSprings.spatialSoft(reduced)) }
                    Segment(
                        button,
                        enabled,
                        start = index == 0,
                        end = index == buttons.lastIndex,
                        grown = { wide.value },
                        onHold = { on -> if (on) held = button.key else if (held == button.key) held = null },
                    )
                }
            }
        },
    ) { measurables, constraints ->
        val cut = Cut.roundToPx()
        val width = constraints.maxWidth
        val edges = segmentEdges(
            width = width,
            cut = cut,
            shares = buttons.map { there.getValue(it.key).value },
            grown = buttons.map { grown.getValue(it.key).value },
            words = measurables.map { it.maxIntrinsicWidth(Constraints.Infinity) },
            least = 32.dp.roundToPx(),
        )
        val height = Height.roundToPx()
        val parts = measurables.mapIndexed { i, part -> part.measure(Constraints.fixed((edges[i + 1] - edges[i] - cut).coerceAtLeast(0), height)) }
        layout(width, height) { parts.forEachIndexed { i, part -> part.placeRelative(edges[i], 0) } }
    }
}

/**
 * Where the parts of a row begin, and one [cut] past its end. At rest each has its share of the [width]. One that is
 * [grown] gets room for its [words], and at least a third more than before, while the others keep [least].
 */
internal fun segmentEdges(width: Int, cut: Int, shares: List<Float>, grown: List<Float>, words: List<Int>, least: Int): List<Int> {
    val count = shares.size
    if (count == 0) return listOf(0)
    val room = (width - cut * (count - 1)).toFloat()
    val all = shares.sum().coerceAtLeast(0.01f)
    val rest = shares.map { room * it / all }
    val most = room - least * (count - 1)
    val extra = List(count) { i -> (maxOf(words[i].toFloat(), rest[i] * 4f / 3f).coerceAtMost(maxOf(most, rest[i])) - rest[i]) * grown[i].coerceAtLeast(0f) }
    val sizes = List(count) { i ->
        if (count == 1) rest[i] else rest[i] + extra[i] - (extra.sum() - extra[i]) / (count - 1)
    }
    var at = 0f
    return List(count + 1) { i -> at.roundToInt().also { if (i < count) at += sizes[i] + cut } }
}

@Composable
private fun Segment(button: CoverButton, enabled: Boolean, start: Boolean, end: Boolean, grown: () -> Float, onHold: (Boolean) -> Unit) {
    val colors = TsuzukiTheme.colors
    val haptics = TsuzukiTheme.haptics
    val hold by rememberUpdatedState(onHold)
    val on = button.on == true
    val outer = Height / 2
    fun ink(part: Float) = if (on) colors.onAccent else lerp(colors.text, colors.onAccent, part.coerceIn(0f, 1f))
    Layout(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(topStart = if (start) outer else Inner, bottomStart = if (start) outer else Inner, topEnd = if (end) outer else Inner, bottomEnd = if (end) outer else Inner))
            .drawBehind { drawRect(if (on) colors.accent else lerp(colors.tonal, colors.accent, grown().coerceIn(0f, 1f))) }
            .pointerInput(button.key) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    // Up, or away, before it counts as held: that is a tap or a swipe, and others deal with it.
                    val early = try {
                        withTimeout(viewConfiguration.longPressTimeoutMillis) {
                            while (true) {
                                val main = awaitPointerEvent(PointerEventPass.Final)
                                if (main.changes.all { it.changedToUpIgnoreConsumed() } || main.changes.any { it.isConsumed && it.previousPressed && it.pressed }) break
                            }
                        }
                        true
                    } catch (_: PointerEventTimeoutCancellationException) {
                        false
                    }
                    if (early) return@awaitEachGesture
                    haptics.lift()
                    hold(true)
                    try {
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            // So that neither the button nor the page takes it for its own.
                            event.changes.forEach { it.consume() }
                        } while (event.changes.any { it.pressed })
                    } finally {
                        hold(false)
                    }
                }
            }
            .clickable(enabled = enabled, role = Role.Button) { if (!on) button.onClick() }
            .semantics {
                contentDescription = button.label
                button.on?.let { selected = it }
            },
        content = {
            Icon(button.icon, null, Modifier.size(24.dp), tint = ink(grown()))
            TsuzukiText(
                button.label,
                Modifier.clearAndSetSemantics {},
                TsuzukiTheme.typography.callout.copy(fontWeight = FontWeight.Medium),
                color = if (on || grown() > 0f) colors.onAccent else colors.text,
                maxLines = 1,
            )
        },
        measurePolicy = SegmentPolicy(grown),
    )
}

/** The icon in the middle; grown, the icon and the name after it. */
private class SegmentPolicy(private val grown: () -> Float) : androidx.compose.ui.layout.MeasurePolicy {
    override fun androidx.compose.ui.layout.MeasureScope.measure(
        measurables: List<androidx.compose.ui.layout.Measurable>,
        constraints: Constraints,
    ): androidx.compose.ui.layout.MeasureResult {
        val part = grown()
        val icon = measurables[0].measure(Constraints())
        val name = measurables[1].measure(Constraints())
        val gap = Gap.roundToPx()
        val width = constraints.maxWidth
        // A name that has no room gets smaller rather than cut.
        val fits = ((width - icon.width - gap - Pad.toPx() * 2f) / name.width.coerceAtLeast(1)).coerceIn(0.5f, 1f)
        val group = icon.width + gap + name.width * fits
        val from = (width - icon.width) / 2f + ((width - group) / 2f - (width - icon.width) / 2f) * part
        return layout(width, constraints.maxHeight) {
            icon.placeRelative(from.roundToInt(), (constraints.maxHeight - icon.height) / 2)
            if (part > 0.01f) {
                val side = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Ltr) 0f else 1f
                name.placeRelativeWithLayer(from.roundToInt() + icon.width + gap, (constraints.maxHeight - name.height) / 2) {
                    alpha = ((part - 0.4f) / 0.6f).coerceIn(0f, 1f)
                    transformOrigin = TransformOrigin(side, 0.5f)
                    scaleX = fits
                    scaleY = fits
                }
            }
        }
    }

    override fun androidx.compose.ui.layout.IntrinsicMeasureScope.maxIntrinsicWidth(
        measurables: List<androidx.compose.ui.layout.IntrinsicMeasurable>,
        height: Int,
    ): Int = measurables[0].maxIntrinsicWidth(height) + Gap.roundToPx() + measurables[1].maxIntrinsicWidth(height) + Pad.roundToPx() * 2
}

private val Height = 48.dp
private val Cut = 3.dp
private val Inner = 8.dp
private val Gap = 8.dp
private val Pad = 14.dp
