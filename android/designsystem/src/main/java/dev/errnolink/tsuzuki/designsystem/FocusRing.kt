package dev.errnolink.tsuzuki.designsystem

import android.os.SystemClock
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Indication
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.onFocusedBoundsChanged
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Stable
private class FocusRing {
    var host: LayoutCoordinates? = null
    var focused by mutableStateOf<LayoutCoordinates?>(null, neverEqualPolicy())
    var ownMark by mutableStateOf(false)

    /** The page that was last given its place back. */
    var returned: KeyboardPlace? = null
}

private val LocalFocusRing = staticCompositionLocalOf<FocusRing?> { null }

private val RingWidth = 2.dp

/** A control lower than this and not much wider than high is taken for a pill or a circle. */
private val PillHeight = 60.dp
private const val PillRatio = 6f
private val RingCorner = 12.dp

private fun DrawScope.cornerOf(size: Size): Float =
    if (size.height <= PillHeight.toPx() && size.width <= size.height * PillRatio) size.height / 2 else RingCorner.toPx()

/**
 * One ring around whatever the keyboard is on in this window, drawn over the page. A finger never
 * sees it. [separateWindow] is a dialog's: it needs a ring of its own.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FocusRingHost(separateWindow: Boolean = false, content: @Composable () -> Unit) {
    if (!separateWindow && LocalFocusRing.current != null) {
        content()
        return
    }
    val ring = remember { FocusRing() }
    val input = LocalInputModeManager.current
    val color = LocalTsuzukiColors.current.accent
    Box(
        Modifier
            .onGloballyPositioned { ring.host = it }
            .onFocusedBoundsChanged { ring.focused = it }
            .drawWithContent {
                drawContent()
                val focused = ring.focused
                val host = ring.host
                if (input.inputMode != InputMode.Keyboard || ring.ownMark) return@drawWithContent
                if (focused == null || host == null || !focused.isAttached || !host.isAttached) return@drawWithContent
                val at = host.localBoundingBoxOf(focused)
                if (at.isEmpty) return@drawWithContent
                val line = RingWidth.toPx()
                val radius = cornerOf(at.size)
                drawRoundRect(color, at.topLeft, at.size, CornerRadius(radius), Stroke(line))
            },
        propagateMinConstraints = true,
    ) {
        CompositionLocalProvider(LocalFocusRing provides ring, content = content)
    }
}

private class KeyboardPlace {
    var inside = false

    /** When it was last inside. */
    var gone = 0L
    var left: LayoutCoordinates? = null

    /** Where the last key went. What it opens can take the focus away before the page is told that it is covered. */
    var pressed: LayoutCoordinates? = null
}

/** More controls than a page shows at once. */
private const val PlaceSearch = 150

/** What a key opened may take the focus this long before its page covers the one under it. */
private const val JustLeft = 1000L

/**
 * Keeps the keyboard out of what lies covered: a page under another page or under an open menu. Its
 * place comes back with the page.
 */
@Composable
fun Modifier.keyboardAsleep(covered: Boolean): Modifier {
    val focus = remember { FocusRequester() }
    val input = LocalInputModeManager.current
    val manager = LocalFocusManager.current
    val ring = LocalFocusRing.current
    val place = remember { KeyboardPlace() }
    LaunchedEffect(covered) {
        if (input.inputMode != InputMode.Keyboard) return@LaunchedEffect
        // A page that closes loses the keyboard to the one below, which has its place back by now. That is not to be cleared.
        val taken = !place.inside && ring?.returned?.inside == true
        if (covered && !taken && (place.inside || SystemClock.uptimeMillis() - place.gone < JustLeft)) {
            place.left = place.pressed ?: ring?.focused
            manager.clearFocus(force = true)
        } else if (!covered) {
            val left = place.left ?: return@LaunchedEffect
            place.left = null
            if (!left.isAttached || !focus.requestFocus()) return@LaunchedEffect
            ring?.returned = place
            // Compose remembers one level of a page only. The control itself is still there, so go to it, all in one frame.
            var steps = 0
            while (ring?.focused !== left && steps++ < PlaceSearch && manager.moveFocus(FocusDirection.Next)) Unit
        }
    }
    return focusRequester(focus)
        .onFocusChanged {
            if (place.inside && !it.hasFocus) place.gone = SystemClock.uptimeMillis()
            place.inside = it.hasFocus
        }
        .onPreviewKeyEvent {
            if (it.type == KeyEventType.KeyDown) place.pressed = ring?.focused
            false
        }
        .focusProperties { if (covered) onEnter = { cancelFocusChange() } }
        .focusGroup()
}

/**
 * Takes the keyboard to the first control of a menu or a card when it opens, or when a key is first
 * pressed over it. With [yields] a place the content took itself, such as a text field, stays.
 */
@Composable
internal fun Modifier.keyboardStartsHere(yields: Boolean = false): Modifier {
    val focus = remember { FocusRequester() }
    val input = LocalInputModeManager.current
    val manager = LocalFocusManager.current
    val starting = remember { booleanArrayOf(false) }
    val inside = remember { booleanArrayOf(false) }
    LaunchedEffect(input.inputMode) {
        if (input.inputMode != InputMode.Keyboard) return@LaunchedEffect
        // The rows of a menu are laid out a frame after it opens.
        repeat(3) { withFrameNanos { } }
        if (yields && inside[0]) return@LaunchedEffect
        // Asked for a place, a group gives the nearest control. The group itself for an instant, then the first one.
        starting[0] = true
        if (focus.requestFocus()) manager.moveFocus(FocusDirection.Next)
        starting[0] = false
    }
    return focusRequester(focus).onFocusChanged { inside[0] = it.hasFocus }.focusProperties { canFocus = starting[0] }.focusTarget()
}

/** A control that is chosen or moved by its own touch handling, for the keyboard: Enter or Space press it, the arrows along it [step] it. */
@Composable
internal fun Modifier.worksWithKeys(enabled: Boolean = true, step: ((Int) -> Unit)? = null, press: (() -> Unit)? = null): Modifier {
    val forward = if (LocalLayoutDirection.current == LayoutDirection.Rtl) Key.DirectionLeft else Key.DirectionRight
    return onKeyEvent { event ->
        when (event.key) {
            Key.Enter, Key.NumPadEnter, Key.Spacebar, Key.DirectionCenter -> {
                if (press != null && event.type == KeyEventType.KeyUp) press()
                press != null
            }
            Key.DirectionLeft, Key.DirectionRight -> {
                if (step != null && event.type == KeyEventType.KeyDown) step(if (event.key == forward) 1 else -1)
                step != null
            }
            else -> false
        }
    }.focusable(enabled)
}

private val LocalUnderMenus = staticCompositionLocalOf { false }

/** The app in its window, under the menus drawn over it. */
@Composable
internal fun UnderMenus(content: @Composable () -> Unit) {
    val menus = LocalMenuLayer.current
    if (menus == null || LocalUnderMenus.current) {
        content()
        return
    }
    Box(Modifier.keyboardAsleep(menus.entries.isNotEmpty()), propagateMinConstraints = true) {
        CompositionLocalProvider(LocalUnderMenus provides true, content = content)
    }
}

/** For controls that show the keyboard's place themselves. */
@Composable
fun Modifier.ownFocusMark(): Modifier {
    val ring = LocalFocusRing.current ?: return this
    return onFocusChanged { ring.ownMark = it.hasFocus }
}

/** A tint under the mouse for a control that shows a press in its own way. [round] ends like a pill. */
@Composable
fun hoverIndication(round: Boolean = false): Indication {
    val color = LocalTsuzukiColors.current.text
    return remember(color, round) { HoverIndication(color, round) }
}

private data class HoverIndication(val color: Color, val round: Boolean) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = HoverNode(interactionSource, this)
}

internal const val HoverAlpha = 0.08f

internal fun ContentDrawScope.drawHover(color: Color, round: Boolean = size.height <= PillHeight.toPx() && size.width <= size.height * PillRatio) =
    drawRoundRect(color.copy(alpha = HoverAlpha), cornerRadius = CornerRadius(if (round) size.minDimension / 2 else RingCorner.toPx()))

private class HoverNode(private val source: InteractionSource, private val spec: HoverIndication) : Modifier.Node(), DrawModifierNode {
    private var hovers = 0

    override fun onAttach() {
        hovers = 0
        coroutineScope.launch {
            source.interactions.collect {
                when (it) {
                    is HoverInteraction.Enter -> hovers++
                    is HoverInteraction.Exit -> hovers--
                    else -> return@collect
                }
                invalidateDraw()
            }
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (hovers > 0) drawHover(spec.color, spec.round)
    }
}
