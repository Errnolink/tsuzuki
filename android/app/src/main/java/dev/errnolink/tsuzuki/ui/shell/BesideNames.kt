package dev.errnolink.tsuzuki.ui.shell

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.ContextMenuAction
import dev.errnolink.tsuzuki.designsystem.GlassMenu
import dev.errnolink.tsuzuki.designsystem.KasaneSprings
import dev.errnolink.tsuzuki.designsystem.TsuzukiSize
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.hoverIndication
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/** Which items of the bar at the top say their name. */
internal enum class NamesShown { Every, Chosen, None }

/** How a bar with the names beside its icons looks. */
@Immutable
internal class BesideNames(val shown: NamesShown, val style: TextStyle) {
    companion object {
        /** An item without its name is a circle that a finger can hit, with the icon in its middle. */
        val Bare: Dp = 48.dp
        val Start: Dp get() = (Bare - TsuzukiSize.icon) / 2
        val Gap: Dp = 8.dp
        val End: Dp = 16.dp

        /** A count at the icon's corner keeps clear of the name. */
        fun gap(tab: TsuzukiTab): Dp = if (tab.badge) Gap + 8.dp else Gap
    }
}

/** The names' style: large enough to read beside a 22 dp icon and no taller than the bar. */
@Composable
internal fun besideNameStyle(): TextStyle = TsuzukiTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold)

/** The width of every item with its name. */
@Composable
internal fun rememberNamedWidths(tabs: List<TsuzukiTab>, style: TextStyle): List<Float> {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val names = tabs.map { it.title to BesideNames.gap(it) }
    return remember(names, style, density) {
        with(density) {
            names.map { (name, gap) ->
                (BesideNames.Start + TsuzukiSize.icon + gap + BesideNames.End).toPx() + measurer.measure(name, style, softWrap = false, maxLines = 1).size.width
            }
        }
    }
}

/** The width of the whole bar with [shown] names; with only one name, as wide as the longest makes it. */
internal fun besideBarWidth(named: List<Float>, bare: Float, ends: Float, shown: NamesShown): Float = ends + when (shown) {
    NamesShown.Every -> named.sum()
    NamesShown.Chosen -> bare * (named.size - 1) + (named.maxOrNull() ?: bare)
    NamesShown.None -> bare * named.size
}

/** The widths of the items while names open and close; read in layout and draw. */
internal class BesideWidths(private val bare: Float, private val named: List<Float>, private val opened: List<Animatable<Float, AnimationVector1D>>) {
    /** How far the name of item [index] is out. */
    fun open(index: Int): Float = opened.getOrNull(index)?.value?.coerceIn(0f, 1f) ?: 0f

    fun width(index: Int): Float = bare + ((named.getOrNull(index) ?: bare) - bare) * open(index)

    fun start(index: Int): Float {
        var sum = 0f
        for (before in 0 until index) sum += width(before)
        return sum
    }

    fun total(): Float = start(named.size)
}

@Composable
internal fun rememberBesideWidths(tabs: List<TsuzukiTab>, selected: Int, names: BesideNames): BesideWidths {
    val reduced = TsuzukiTheme.motion.reduced
    val named = rememberNamedWidths(tabs, names.style)
    val bare = with(LocalDensity.current) { BesideNames.Bare.toPx() }
    fun goal(index: Int) = if (names.shown == NamesShown.Every || names.shown == NamesShown.Chosen && index == selected) 1f else 0f
    val opened = remember(tabs.size) { List(tabs.size) { Animatable(goal(it)) } }
    opened.forEachIndexed { index, open ->
        val goal = goal(index)
        LaunchedEffect(open, goal) { if (open.targetValue != goal || open.value != goal) open.animateTo(goal, KasaneSprings.nav(reduced)) }
    }
    return remember(bare, named, opened) { BesideWidths(bare, named, opened) }
}

/** The menu of a tab in the bar at the top. */
class TabMenu(private val label: String, private val actions: () -> List<ContextMenuAction>) {
    private var open by mutableStateOf(false)

    val any: Boolean get() = actions().size > 1

    fun raise() { open = true }

    @Composable
    internal fun Content() = GlassMenu(expanded = open, label = label, actions = actions(), onDismissRequest = { open = false })
}

/** One control of the bar: a tap, a long touch or the right button for its [menu], and a tint under the mouse. */
internal fun Modifier.barItem(interaction: MutableInteractionSource, role: Role, label: String, menu: TabMenu?, onClick: () -> Unit): Modifier = composed {
    val haptics = TsuzukiTheme.haptics
    val open: (() -> Unit)? = menu?.takeIf { it.any }?.let { { haptics.lift(); it.raise() } }
    (if (open != null) Modifier.onSecondaryPress(open) else Modifier).combinedClickable(
        interactionSource = interaction,
        indication = hoverIndication(round = true),
        role = role,
        onClickLabel = label,
        onLongClickLabel = open?.let { stringResource(MR.strings.categories) },
        onLongClick = open,
        onClick = onClick,
    )
}

/** The right button of a mouse, or two fingers on a trackpad. */
private fun Modifier.onSecondaryPress(action: () -> Unit): Modifier = pointerInput(action) {
    awaitPointerEventScope {
        while (true) {
            // Before the tap sees it, which takes every button for a finger.
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                event.changes.forEach { it.consume() }
                action()
            }
        }
    }
}
