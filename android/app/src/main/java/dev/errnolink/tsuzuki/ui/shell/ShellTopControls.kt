package dev.errnolink.tsuzuki.ui.shell

import dev.errnolink.tsuzuki.designsystem.SearchFieldMaxWidth
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import dev.errnolink.tsuzuki.designsystem.LocalWindowWidthClass
import dev.errnolink.tsuzuki.designsystem.WindowWidthClass
import kotlin.math.roundToInt
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.errnolink.tsuzuki.designsystem.Check
import dev.errnolink.tsuzuki.designsystem.GlassContext
import dev.errnolink.tsuzuki.designsystem.GlassMaterial
import dev.errnolink.tsuzuki.designsystem.GlassSurface
import dev.errnolink.tsuzuki.designsystem.LocalMenuMorphSource
import dev.errnolink.tsuzuki.designsystem.M3Motion
import dev.errnolink.tsuzuki.designsystem.MenuMorphSource
import dev.errnolink.tsuzuki.designsystem.MorphingSearchButton
import dev.errnolink.tsuzuki.designsystem.MorphingSearchOverlay
import dev.errnolink.tsuzuki.designsystem.PullDownAction
import dev.errnolink.tsuzuki.designsystem.PullDownMenu
import dev.errnolink.tsuzuki.designsystem.TopBarSearch
import dev.errnolink.tsuzuki.designsystem.TsuzukiCorners
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiSize
import dev.errnolink.tsuzuki.designsystem.TsuzukiSpacing
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.TsuzukiTopBar
import dev.errnolink.tsuzuki.designsystem.X
import dev.errnolink.tsuzuki.designsystem.menuMorphSource
import dev.errnolink.tsuzuki.designsystem.menuScrubLauncher
import dev.errnolink.tsuzuki.designsystem.pressScale
import dev.errnolink.tsuzuki.designsystem.rememberMenuMorphSource
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

private val MorphBlurRadius = 10.dp
private val SettledSwapMillis: Int get() = M3Motion.Calm.HeaderSwap
private const val IconOutEnd = 0.6f
private const val IconInStart = 0.25f
private const val IconBlurShare = 0.5f
/** How far the actions slide away while the morphing field lands over the row (Kasane search). */
private val SearchSlideAwayPx = 12.dp

class ShellTopAction(
    val label: String,
    val icon: ImageVector,
    val onClick: () -> Unit,
    val active: Boolean = false,
    val enabled: Boolean = true,
    val menuTitle: String? = null,
    val menu: List<PullDownAction>? = null,
    /** Draws the rows of [menu] itself; it is given what closes the menu. */
    val menuRows: (@Composable ColumnScope.(dismiss: () -> Unit) -> Unit)? = null,
    val menuWidth: Dp? = null,
    val content: (@Composable () -> Unit)? = null,
    /** The back slot's mode-switch morph: rests as glass, active becomes a tinted check circle. */
    val checkMorph: Boolean = false,
    /** Keep the last action in a circle apart from the rest of the capsule. */
    val separate: Boolean = false,
    /** The width and height of its place where that is more than a circle's, as in a pill whose neighbours and edge leave no touch area around it. */
    val room: Dp? = null,
    /** Comes and goes between the others: its place opens and closes, and theirs keep their icons. */
    val inserted: Boolean = false,
    /** Takes the focus back to this control, as after the search it opened. */
    val focus: FocusRequester? = null,
    /** Says its label in words instead of the icon, in a place this wide. */
    val wide: Dp? = null,
) {
    /**
     * The page's last action for this button. Two that look the same are equal, so that a page drawn anew does not
     * move its header; the button on screen keeps standing and runs this one. A new list from the page is no reason
     * to draw either: this is read at the tap and when a menu opens.
     */
    internal var newest: ShellTopAction = this
        private set

    internal fun runs(action: ShellTopAction) { newest = action }

    override fun equals(other: Any?): Boolean =
        other is ShellTopAction &&
            other.label == label &&
            other.icon == icon &&
            other.active == active &&
            other.enabled == enabled &&
            other.menuTitle == menuTitle &&
            other.checkMorph == checkMorph &&
            other.separate == separate &&
            other.room == room &&
            other.wide == wide &&
            other.inserted == inserted &&
            other.menu?.map(PullDownAction::label) == menu?.map(PullDownAction::label)

    override fun hashCode(): Int = label.hashCode() * 31 + icon.hashCode()
}

@Stable
class ShellTopDeclaration {
    var title: String by mutableStateOf("")
    var glass: GlassContext? by mutableStateOf(null)
    var back: ShellTopAction? by mutableStateOf(null)
    var actions: List<ShellTopAction> by mutableStateOf(emptyList())
    var search: TopBarSearch? by mutableStateOf(null)
    /** The pane at the start that a [TopBarSearch.replacesHeader] field stays in; null for a page of its own. */
    var searchPane: Dp? by mutableStateOf(null)
    var onTitleClick: (() -> Unit)? by mutableStateOf(null)
    var inlineTitleFraction: (() -> Float)? by mutableStateOf(null)
    var edge: Boolean by mutableStateOf(true)
    /** Covers run up behind the title: [CoverFade] instead of the page-coloured band. */
    var coverGround: CoverGround? by mutableStateOf(null)
    var scrolledUnder: Boolean by mutableStateOf(false)
    /** Continuous scrolled-under progress (TOP-02); wins over the boolean when provided. */
    var scrolledUnderFraction: (() -> Float)? by mutableStateOf(null)
    /** The page that slides down under this header; the band goes with it. */
    internal var pulled: PullPanelState? by mutableStateOf(null)
    var tint: Color? by mutableStateOf(null)
    /** The page shows the app's status chip, and makes room for its card with [dev.errnolink.tsuzuki.designsystem.LocalTopRoom]. */
    var status: Boolean by mutableStateOf(false)
    var leadingContent: (@Composable () -> Unit)? by mutableStateOf(null)
    var leadingKey: Any? by mutableStateOf(null)

    /** The title takes the whole row for now, and the bar in its middle makes way. */
    var takesRow: Boolean by mutableStateOf(false)
}

internal fun ShellTopDeclaration.inlineTitleNow(): Float = inlineTitleFraction?.invoke() ?: 1f

val LocalShellTopOwner = staticCompositionLocalOf<String?> { null }

object ShellTopControls {
    val declarations = mutableStateMapOf<String, ShellTopDeclaration>()

    /** What a pull on the page does, for its name in the header. */
    internal val pulls = mutableStateMapOf<String, PullAction>()

    /** The shell body's tab-switch morph (0 the frame the switch starts, 1 settled), published by
     *  HomeShell so the top row's header swap rides the same clock as the body's fade-through
     *  (one transition, one progress; WP3.2). */
    var tabMorph by mutableStateOf<(() -> Float)?>(null)
        private set

    /** Called by HomeShell each composition; the lambda instance is remembered, so this writes once. */
    fun publishTabMorph(morph: () -> Float) {
        if (tabMorph !== morph) tabMorph = morph
    }

    /** The bar of a wide window, for the header of the tabs; null where it floats at the bottom. */
    internal var navigation by mutableStateOf<TopNavigation?>(null)

    /** The navigation stands in this row, not at the foot of the screen. */
    internal var besideBar: Boolean by mutableStateOf(false)

    /** Kasane's close rule for the bottom dock's × circle, and the collapsed tab bar tap. */
    fun closeSearch(search: TopBarSearch) {
        search.onClose?.invoke()
        search.state.collapse()
    }
}

val LocalShellTopActive = androidx.compose.runtime.compositionLocalOf { true }

@Composable
fun DeclareShellTop(
    title: String,
    glass: GlassContext? = null,
    navigateUp: (() -> Unit)? = null,
    backLabel: String = stringResource(MR.strings.tsuzuki_back),
    backIcon: ImageVector = TsuzukiIcons.Back,
    actions: List<ShellTopAction> = emptyList(),
    search: TopBarSearch? = null,
    onTitleClick: (() -> Unit)? = null,
    inlineTitle: (() -> Float)? = null,
    edge: Boolean = true,
    /** For a page with a [PageTitle] in [leadingContent]: covers stay recognisable behind it. */
    coverGround: CoverGround? = null,
    scrolledUnder: Boolean = false,
    /** Continuous 0..1 scrolled-under progress (TOP-02); screens with a list state pass it so the
     *  band tracks the scroll. The boolean stays for screens without one. */
    scrolledUnderFraction: (() -> Float)? = null,
    tint: Color? = null,
    // Mode-switch morph: while selection is active the back slot rests as the tinted check circle.
    backCheckMorph: Boolean = false,
    leadingContent: (@Composable () -> Unit)? = null,
    leadingKey: Any? = null,
    takesRow: Boolean = false,
    /** Shows the status chip at the end of the title's room. */
    status: Boolean = false,
    searchPane: Dp? = null,
    /** While items are chosen the header is theirs, whatever the page says above. */
    selection: SelectionView? = null,
) {
    if (selection != null) {
        DeclareShellTop(
            title = selectedWords(selection.count),
            glass = glass,
            navigateUp = selection.onEnd,
            backLabel = stringResource(MR.strings.action_close),
            backIcon = TsuzukiIcons.X,
            actions = listOf(selectAllAction(selection.onSelectAll)),
            inlineTitle = { 1f },
            scrolledUnder = scrolledUnder,
            scrolledUnderFraction = scrolledUnderFraction,
            tint = tint,
            leadingKey = SelectionHeader,
            takesRow = true,
        )
        return
    }
    val owner = LocalShellTopOwner.current ?: return
    val active = LocalShellTopActive.current
    val declaration = remember(owner) { ShellTopDeclaration() }
    val currentTitle by rememberUpdatedState(title)
    val currentGlass by rememberUpdatedState(glass)
    val currentBack = remember(navigateUp, backLabel, backIcon, backCheckMorph) {
        navigateUp?.let {
            ShellTopAction(
                label = backLabel,
                icon = backIcon,
                onClick = it,
                checkMorph = backCheckMorph,
            )
        }
    }
    val currentSearch by rememberUpdatedState(search)
    val currentTitleClick by rememberUpdatedState(onTitleClick)
    val currentInline by rememberUpdatedState(inlineTitle)
    val currentLeading by rememberUpdatedState(leadingContent)
    val currentLeadingKey by rememberUpdatedState(leadingKey)
    SideEffect {
        if (!active) return@SideEffect
        declaration.title = currentTitle
        declaration.glass = currentGlass
        declaration.back = currentBack
        currentBack?.let { declaration.back?.runs(it) }
        declaration.actions = actions
        declaration.actions.zip(actions) { shown, now -> shown.runs(now) }
        declaration.search = currentSearch
        declaration.searchPane = searchPane
        declaration.onTitleClick = currentTitleClick
        declaration.inlineTitleFraction = currentInline
        declaration.edge = edge
        declaration.coverGround = coverGround
        declaration.scrolledUnder = scrolledUnder
        declaration.scrolledUnderFraction = scrolledUnderFraction
        declaration.tint = tint
        declaration.status = status
        declaration.leadingContent = currentLeading
        declaration.leadingKey = currentLeadingKey
        declaration.takesRow = takesRow
        ShellTopControls.declarations[owner] = declaration
    }
    DisposableEffect(owner) {
        onDispose {
            if (ShellTopControls.declarations[owner] === declaration) {
                ShellTopControls.declarations.remove(owner)
            }
        }
    }
}

private class ShellTopSnap(
    val declaration: ShellTopDeclaration?,
    val title: String = declaration?.title.orEmpty(),
    val back: ShellTopAction? = declaration?.back,
    val actions: List<ShellTopAction> = declaration?.actions.orEmpty(),
    val glass: GlassContext? = declaration?.glass,
    val onTitleClick: (() -> Unit)? = declaration?.onTitleClick,
    val leadingContent: (@Composable () -> Unit)? = declaration?.leadingContent,
    val leadingKey: Any? = declaration?.leadingKey,
) {
    val counts: Boolean get() = leadingKey === SelectionHeader

    override fun equals(other: Any?): Boolean =
        other is ShellTopSnap &&
            (other.title == title || counts && other.counts) &&
            other.back == back &&
            other.actions == actions &&
            other.glass === glass &&
            other.leadingKey == leadingKey

    override fun hashCode(): Int = if (counts) 0 else title.hashCode()
}

internal data class TopRowMorphState(val showFrom: Boolean, val morph: Float)

internal fun resolveTopRowMorph(
    moving: Boolean,
    justSettled: Boolean,
    tabJustSettled: Boolean,
    progress: Float,
    tabMorph: Float,
    hasDiff: Boolean,
    reduced: Boolean,
    armedMatches: Boolean,
    swapValue: Float,
): TopRowMorphState = when {
    moving -> TopRowMorphState(showFrom = true, morph = progress.coerceIn(0f, 1f))
    justSettled || tabJustSettled || !hasDiff -> TopRowMorphState(showFrom = false, morph = 1f)
    tabMorph < 0.999f -> TopRowMorphState(showFrom = true, morph = tabMorph.coerceIn(0f, 1f))
    reduced -> TopRowMorphState(showFrom = true, morph = 1f)
    !armedMatches -> TopRowMorphState(showFrom = true, morph = 0f)
    else -> TopRowMorphState(showFrom = true, morph = swapValue)
}

/**
 * The place in the way back where the words look as they do at [morph] of the way there: what was coming
 * has all of the fade out before it, or what was leaving some of its fade in behind it.
 */
internal fun turnedBack(morph: Float): Float {
    val share = M3Motion.FadeThroughThreshold
    return if (morph >= share) share * (1f - M3Motion.fadeThroughIn(morph)) else share + (1f - share) * M3Motion.fadeThroughOut(morph)
}

/** Words that were called back before they had arrived: at [clock] of the tabs' morph they begin at [share]. */
internal class WordsTurn(private val clock: Float, private val share: Float) {
    fun at(now: Float): Float = if (now <= clock) share else share + (1f - share) * (now - clock) / (1f - clock)
}

@Composable
internal fun ShellTopControlRow(
    frontKey: String?,
    backKey: String?,
    moving: Boolean,
    progress: () -> Float,
    frontTint: Color? = null,
    /** The screen with the tabs: the bar at the top belongs to it. */
    homeKey: String? = null,
    /** 3B: pushed pages host the morphing search in this row; tab roots use the bottom dock. */
    topSearch: Boolean = false,
) {
    val front = frontKey?.let { ShellTopControls.declarations[it] }
    val back = backKey?.let { ShellTopControls.declarations[it] }
    val motion = TsuzukiTheme.motion
    val density = LocalDensity.current

    var shown by remember { mutableStateOf(ShellTopSnap(front)) }
    val swap = remember { Animatable(1f) }
    // NAV-01/SEL-01: a changed declaration must not draw its destination at morph 1 before the
    // swap has armed. `armed` turns set the same moment the snap to 0 happens inside the effect;
    // until then (and on the restart frame of a superseded swap) composition reads morph 0.
    var armed by remember { mutableStateOf<ShellTopSnap?>(null) }
    // Words called back half way go on from the mixture that stands there: what was coming leaves, from
    // as far as it had come. [turned] holds that place until the swap has taken it over, [tabTurn] while a
    // switch of tabs lasts.
    var turned by remember { mutableStateOf<Float?>(null) }
    var tabTurn by remember { mutableStateOf<WordsTurn?>(null) }
    val coming = remember { arrayOfNulls<ShellTopSnap>(1) }
    val counts = front?.leadingKey === SelectionHeader
    LaunchedEffect(if (counts) SelectionHeader else front?.title, front?.back, front?.actions, front?.glass, front?.leadingKey, moving) {
        val target = ShellTopSnap(front)
        if (moving) return@LaunchedEffect
        if (shown == target) {
            swap.snapTo(1f)
            armed = null
            return@LaunchedEffect
        }
        // A tab switch rides the shell body's own morph (WP3.2): header and body crossfade on one
        // clock; the swap machinery only syncs `shown` once that morph has settled.
        val shared = ShellTopControls.tabMorph
        if (!motion.reduced && shared != null && shared() < 0.999f) {
            // Cut short, it leaves the words that go where they are: a page that comes often names its buttons
            // a frame after its title, and the old words would be gone at once.
            snapshotFlow { shared() }.first { it >= 0.999f }
            swap.snapTo(1f)
            shown = target
            armed = null
            return@LaunchedEffect
        }
        if (motion.reduced) {
            shown = target
        } else {
            try {
                swap.snapTo(turned ?: 0f)
                armed = target
                turned = null
                swap.animateTo(1f, tween(SettledSwapMillis, easing = M3Motion.Emphasized))
            } finally {
                withContext(NonCancellable) {
                    swap.snapTo(1f)
                    shown = target
                    armed = null
                }
            }
        }
    }

    val to = ShellTopSnap(front)
    val tabMorph = ShellTopControls.tabMorph?.invoke() ?: 1f
    var prevMoving by remember { mutableStateOf(moving) }
    var prevTabMorphing by remember { mutableStateOf(tabMorph < 0.999f) }
    val called = coming[0]
    if (!moving && !motion.reduced && called != null && called != to && shown == to) {
        if (tabMorph > 0.001f && tabMorph < 0.999f) {
            tabTurn = WordsTurn(tabMorph, turnedBack(tabTurn?.at(tabMorph) ?: tabMorph))
            shown = called
        } else if (armed == called) {
            turned = turnedBack(turned ?: swap.value)
            shown = called
        }
    }
    val justSettled = prevMoving && !moving
    val tabJustSettled = prevTabMorphing && tabMorph >= 0.999f
    SideEffect {
        coming[0] = to
        prevMoving = moving
        if (moving || tabMorph <= 0.001f || tabMorph >= 0.999f) tabTurn = null
        if (moving) turned = null
        prevTabMorphing = tabMorph < 0.999f
        if (justSettled || tabJustSettled) {
            shown = to
            armed = null
            turned = null
        } else if (!moving && armed == null && shown == to && shown.leadingContent !== to.leadingContent) {
            shown = to
        }
    }
    val hasDiff = shown != to
    val morphState = resolveTopRowMorph(
        moving = moving,
        justSettled = justSettled,
        tabJustSettled = tabJustSettled,
        progress = progress(),
        tabMorph = if (tabMorph < 0.999f) minOf(tabTurn?.at(tabMorph) ?: tabMorph, 0.998f) else tabMorph,
        hasDiff = hasDiff,
        reduced = motion.reduced,
        armedMatches = turned != null || armed == to,
        swapValue = turned ?: swap.value,
    )
    val from: ShellTopSnap? = if (morphState.showFrom) {
        if (moving) ShellTopSnap(back) else shown
    } else {
        null
    }
    val morph: Float = morphState.morph

    val visible = from != null || to.declaration != null
    val baseColors = TsuzukiTheme.colors
    val fromTint = from?.declaration?.tint ?: (if (to.declaration == null) frontTint else to.declaration.tint)?.takeIf { from == null }
    val toTint = if (to.declaration == null) frontTint else to.declaration.tint
    // A cover-tinted page wears the same cover scheme as its body (CoverTheme), not the raw swatch.
    val dark = baseColors.isDark
    val fromColors = fromTint?.let { remember(it, dark) { dev.errnolink.tsuzuki.designsystem.expressiveCoverColors(it, dark) } }
    val toColors = toTint?.let { remember(it, dark) { dev.errnolink.tsuzuki.designsystem.expressiveCoverColors(it, dark) } }
    val colors = dev.errnolink.tsuzuki.designsystem.lerpColors(fromColors ?: baseColors, toColors ?: baseColors, morph)
    val fontScale = density.fontScale
    val largeTitlesHere = dev.errnolink.tsuzuki.designsystem.largeTitlesEnabled()
    val bodyHeight = TsuzukiSize.topRow * fontScale.coerceIn(1f, 1.3f)
    val edgeAlpha = {
        lerpValues(
            if (from?.declaration?.edge != false) from?.declaration?.pulled.shade() else 0f,
            if (to.declaration?.edge != false) to.declaration?.pulled.shade() else 0f,
            morph,
        ).coerceIn(0f, 1f)
    }
    // 3B: pushed pages keep the magnifier in the top bar; the field lands in this row. Tab roots
    // host their search at the bottom (the dock), and so do pushed pages that declare
    // `bottomHosted` (round 12: Global search) — exactly one field per screen.
    // With the navigation at the top nothing is left at the foot of the screen to open a field from.
    val headerSearch = rememberNavigationPlace() != NavigationPlace.Bottom
    SideEffect { ShellTopControls.besideBar = headerSearch }
    val search = if (topSearch || headerSearch) front?.search?.takeIf { headerSearch || !it.bottomHosted } else null
    val navigation = ShellTopControls.navigation
    val atHome = homeKey != null && frontKey == homeKey
    val leavesHome = homeKey != null && moving && backKey == homeKey
    val searchOpen = !moving && search?.state?.expanded == true
    var rowWidth by remember { mutableStateOf(0.dp) }
    // The buttons of the page that is there or on its way; measured ones would follow a tick later.
    val buttons = front?.actions?.let { it.takeIf { it.isNotEmpty() }?.let { shown -> capsuleWidth(shown) + if (shown.last().separate && shown.size > 1) 2.dp else 0.dp } } ?: 0.dp
    val chipRoom = if (atHome && front?.status == true && LocalStatusLayer.current?.note != null) StatusChipRoom else 0.dp
    val shownNavigation = navigation?.takeIf { (atHome || leavesHome) && rowWidth > 0.dp }
    val fit = shownNavigation?.let { rememberTopNavigationFit(it, rowWidth, if (atHome) buttons + chipRoom else 0.dp) }
    val takesRow = atHome && front?.takesRow == true
    val titleRoom = fit?.takeIf { atHome && !takesRow }?.let { titleRoomBeside(rowWidth, it) }
    // The flight's own progress drives the fold-away: the title and the actions fade and
    // slide with the drop, and back closes the field first.
    // A page that is left with its header turned into a field takes the field along, and comes back with it.
    val leaving = if (moving) back?.search?.takeIf { it.replacesHeader && it.state.flown > 0.001f } else null
    val field = leaving ?: search?.takeIf { !moving }
    val ownsHeader = field?.replacesHeader == true
    val searchFraction = {
        when {
            leaving != null -> leaving.state.flown * (1f - M3Motion.fadeThroughIn(morph))
            field == null -> 0f
            else -> field.state.flightProgress
        }
    }
    // N18 + TOP-02: the band rises with the inline title OR the first 24 dp of content scrolling
    // under the row — whichever first — and the value is read in draw, so scrolling moves the
    // band without recomposing the row and no tween chases the scroll.
    val band = {
        val inline = lerpValues(from?.declaration?.inlineBand(largeTitlesHere) ?: 0f, to.declaration?.inlineBand(largeTitlesHere) ?: 0f, morph)
            .coerceIn(0f, 1f)
        val under = lerpValues(
            from?.declaration?.scrolledUnderNow() ?: 0f,
            to.declaration?.scrolledUnderNow() ?: 0f,
            morph,
        ).coerceIn(0f, 1f)
        val flight = searchFraction()
        // A page whose title starts in the bar has nothing under the bar until it scrolls.
        val rest = maxOf(inline, under)
        // Rows still pass above and beside a field that stands where the header was.
        if (ownsHeader) lerpValues(rest, under, flight.coerceIn(0f, 1f)) else rest * (1f - flight)
    }
    // WP6.6: while the stack stage flies, the band's glass rides the same progress (a bell: 0 at
    // rest and at settle, 1 mid-flight) so the input scale never snaps at a stage boundary.
    val bandMotion = { if (moving) 1f - kotlin.math.abs(2f * progress().coerceIn(0f, 1f) - 1f) else 0f }
    val glassSource = if (morph < 0.5f) from ?: to else to ?: from

    var leadingWidth by remember { mutableStateOf(0.dp) }
    var trailingWidth by remember { mutableStateOf(0.dp) }
    // On a tab the field lands between the title and the buttons where that leaves it enough, and else over both.
    val fieldRoom = rowWidth - (maxOf(leadingWidth, trailingWidth) + TsuzukiSpacing.gutter + TopNavigationGap) * 2
    val keepsRow = atHome && search != null && fieldRoom >= FieldBetween
    var rowOrigin by remember { mutableStateOf(Offset.Zero) }
    var rowContentRect by remember { mutableStateOf(Rect.Zero) }
    androidx.compose.runtime.CompositionLocalProvider(
        LocalHeaderPullAction provides frontKey?.let { ShellTopControls.pulls[it] },
        dev.errnolink.tsuzuki.designsystem.LocalTsuzukiColors provides colors,
        dev.errnolink.tsuzuki.designsystem.LocalTsuzukiContentColor provides colors.text,
        dev.errnolink.tsuzuki.designsystem.LocalGlassContext provides (glassSource?.glass ?: dev.errnolink.tsuzuki.designsystem.LocalGlassContext.current),
    ) {
    Box(
        Modifier
            .fillMaxWidth()
            .onGloballyPositioned { rowOrigin = it.positionInWindow() },
    ) {
        val coverGround = glassSource?.declaration?.coverGround
        if (visible && coverGround != null) {
            CoverFade(
                band, coverGround, glassSource?.glass, Modifier.matchParentSize(), bandMotion,
            )
        } else if (visible) {
            TopEdge(
                edgeAlpha = edgeAlpha,
                band = band,
                glass = glassSource?.glass,
                motionFraction = bandMotion,
                // The rows beside the list have not moved with it.
                modifier = Modifier.matchParentSize().then(glassSource?.declaration?.searchPane?.let { Modifier.clearOfSides().padding(end = (rowWidth - it).coerceAtLeast(0.dp)) } ?: Modifier),
            )
        }
        val currentBand by rememberUpdatedState(band)
        val underCovers by remember(coverGround) { derivedStateOf { coverGround != null && currentBand() * coverGround.share > CoverInkTurn } }
        CoverStatusBar(underCovers)
        Row(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .clearOfSides()
                .onSizeChanged { rowWidth = with(density) { it.width.toDp() } }
                .padding(start = TsuzukiSpacing.gutter, end = TsuzukiSpacing.gutter, top = 4.dp, bottom = 4.dp)
                .heightIn(min = bodyHeight)
                .onGloballyPositioned { rowContentRect = it.boundsInWindow() }
                .onSizeChanged { size ->
                    with(density) { TsuzukiTopBar.bodyHeightDp = size.height.toDp().value + 8f }
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val statusWanted = lerpValues(
                if ((from ?: to)?.declaration?.status == true) 1f else 0f,
                if (to.declaration?.status == true) 1f else 0f,
                morph,
            ) * (1f - if (searchOpen) 1f else 0f)
            StatusSlot(
                Modifier.weight(1f), statusWanted, { rowContentRect },
                // Between the bar and the buttons, not under the bar.
                atEnd = titleRoom?.let { it - (if (buttons > 0.dp) buttons + 12.dp else 0.dp) },
            ) {
                // Measured inside the weight: the slot itself fills the row and would leave the title no width.
                Box(
                    Modifier.onSizeChanged { leadingWidth = with(density) { it.width.toDp() } },
                    contentAlignment = Alignment.CenterStart,
                ) {
                    CompositionLocalProvider(LocalTitleRoom provides titleRoom) {
                        Box(
                            Modifier
                                .then(if (titleRoom != null) Modifier.widthIn(max = titleRoom) else Modifier)
                                .graphicsLayer { alpha = 1f - if (keepsRow) 0f else searchFraction() },
                        ) { LeadingContentSlot(from, to, morph) }
                    }
                    Box(
                        if (ownsHeader) {
                            Modifier.graphicsLayer { alpha = 1f - searchFraction().coerceIn(0f, 1f) }
                                .then(if (searchOpen) Modifier.clearAndSetSemantics { } else Modifier)
                        } else {
                            Modifier
                        },
                    ) {
                        BackCircleSlot(from, to, morph, moving, searchOpen) {
                            search?.let { ShellTopControls.closeSearch(it) }
                        }
                    }
                }
            }
            Row(
                Modifier.onSizeChanged { trailingWidth = with(density) { it.width.toDp() } },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Search leads the trailing group; the actions (the menu last) sit at the edge.
                if (search != null && !search.replacesHeader && !moving && !atHome) {
                    MorphingSearchButton(
                        state = search.state,
                        glass = to.glass,
                        modifier = Modifier.padding(end = 8.dp).size(topControl),
                        contentDescription = search.placeholder,
                    )
                }
                ActionsSlot(from, to, morph, if (keepsRow) ({ 0f }) else searchFraction, moving)
            }
        }
        val titleAhead = TsuzukiSpacing.gutter + leadingWidth
        val titleBehind = if (titleRoom != null) rowWidth - TsuzukiSpacing.gutter - titleRoom else TsuzukiSpacing.gutter + trailingWidth + 4.dp
        // The number of chosen items is worth more than its place in the middle: beside long words it moves over.
        val headline = TsuzukiTheme.typography.headline
        val measurer = rememberTextMeasurer()
        val countFits = !counts || remember(front?.title, headline, density, rowWidth, titleAhead, titleBehind) {
            with(density) { measurer.measure(front?.title.orEmpty(), headline, maxLines = 1).size.width.toDp() } + 8.dp <= rowWidth - maxOf(titleAhead, titleBehind) * 2
        }
        // N16: the collapsed title is plain centred text between the bar buttons — no container,
        // so nothing reads as an empty input field while it forms.
        Box(
            Modifier
                .matchParentSize()
                .statusBarsPadding()
                .clearOfSides()
                .padding(vertical = 4.dp)
                .titleRoom(titleAhead, titleBehind, centred = titleRoom == null && countFits)
                .heightIn(min = bodyHeight),
            contentAlignment = Alignment.Center,
        ) {
            CompositionLocalProvider(LocalTitleRoom provides titleRoom) { TitleSlot(from, to, morph, searchFraction) }
        }
        shownNavigation?.let {
            Box(Modifier.matchParentSize().statusBarsPadding().clearOfSides().padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
                TopNavigationBar(it, fit, visible = fit != null && !takesRow, bodyHeight = bodyHeight) {
                    val at = if (moving) progress().coerceIn(0f, 1f) else 1f
                    lerpValues(if (!moving || backKey == homeKey) 1f else 0f, if (atHome) 1f else 0f, at)
                }
            }
        }
        if (field != null && ownsHeader) {
            val declaration = if (leaving != null) back else front
            val page = when (LocalWindowWidthClass.current) {
                WindowWidthClass.Compact -> null
                WindowWidthClass.Medium -> 640.dp
                WindowWidthClass.Expanded -> 720.dp
            }
            val mirrored = LocalLayoutDirection.current == LayoutDirection.Rtl
            val rects = with(density) {
                headerFieldRects(
                    row = rowContentRect.translate(-rowOrigin),
                    room = declaration?.searchPane?.let { it.toPx() - TsuzukiSpacing.gutter.toPx() * 2 }
                        ?: page?.let { it.toPx() - TsuzukiSpacing.gutter.toPx() * 2 },
                    centred = declaration?.searchPane == null,
                    gap = TsuzukiSpacing.small.toPx(),
                    mirrored = mirrored,
                )
            }
            Box(Modifier.matchParentSize().graphicsLayer { alpha = if (leaving != null) M3Motion.fadeThroughOut(morph) else 1f }) {
                val glass = if (leaving != null) from?.glass else to.glass
                MorphingSearchOverlay(
                    search = field,
                    glass = glass,
                    targetRect = rects.first,
                    hostOrigin = rowOrigin,
                    modifier = Modifier.matchParentSize(),
                    inlineClose = false,
                    live = !moving,
                )
                val closes by remember(field.state) { derivedStateOf { field.state.flightProgress > 0.001f } }
                if (closes) {
                    val circle = rects.second
                    SearchCloseCircle(
                        field, glass, progress = { field.state.flightProgress }, opening = { field.state.expanded },
                        modifier = with(density) {
                            Modifier.align(AbsoluteAlignment.TopLeft)
                                .absoluteOffset { IntOffset(circle.left.roundToInt(), circle.top.roundToInt()) }
                                .size(circle.width.toDp())
                        },
                    )
                }
            }
        } else if (search != null && !moving) {
            // Field landing: the padded row content, minus the back slot; vertically centred on it.
            val inset = when {
                keepsRow -> with(density) { ((rowWidth - fieldRoom) / 2 - TsuzukiSpacing.gutter).toPx() }
                // A page that opens with its field keeps the way back beside it, and the field in the middle.
                !atHome && headerSearch && search.bottomHosted && leadingWidth > 0.dp -> with(density) { (leadingWidth + TopNavigationGap).toPx() }
                else -> 0f
            }
            // Where the page is no wider than the field, the field goes on to the page's edge.
            val endInset = if (keepsRow || with(density) { (rowContentRect.width - inset * 2).toDp() } > SearchFieldMaxWidth) inset else 0f
            val mirrored = LocalLayoutDirection.current == LayoutDirection.Rtl
            val content = Rect(
                rowContentRect.left - rowOrigin.x + if (mirrored) endInset else inset,
                rowContentRect.top - rowOrigin.y,
                rowContentRect.right - rowOrigin.x - if (mirrored) inset else endInset,
                rowContentRect.bottom - rowOrigin.y,
            )
            val fieldHeight = if (atHome) with(density) { TopNavigationHeight.toPx() } else content.height
            MorphingSearchOverlay(
                search = search,
                glass = to.glass,
                targetRect = Rect(content.left, content.top, content.right, content.top + fieldHeight),
                hostOrigin = rowOrigin,
                modifier = Modifier.matchParentSize(),
            )
        }
    }
    }
}

/**
 * Where a header that turned into a field has the field, and the circle with its × after it.
 * [room] is how wide both are together: in the middle of the row, or at its start in a pane.
 */
internal fun headerFieldRects(row: Rect, room: Float?, centred: Boolean, gap: Float, mirrored: Boolean): Pair<Rect, Rect> {
    val width = (room ?: row.width).coerceAtMost(row.width)
    val before = if (centred) (row.width - width) / 2 else 0f
    val left = if (mirrored) row.right - before - width else row.left + before
    val whole = Rect(left, row.top, left + width, row.bottom)
    val size = row.height
    return if (mirrored) {
        Rect(whole.left + size + gap, whole.top, whole.right, whole.bottom) to Rect(whole.left, whole.top, whole.left + size, whole.bottom)
    } else {
        Rect(whole.left, whole.top, whole.right - size - gap, whole.bottom) to Rect(whole.right - size, whole.top, whole.right, whole.bottom)
    }
}

/** The room between the buttons; a centred title keeps the wider side free on both, so it stays in the middle of the page. */
private fun Modifier.titleRoom(leading: Dp, trailing: Dp, centred: Boolean): Modifier =
    if (centred) padding(horizontal = maxOf(leading, trailing)) else padding(start = leading, end = trailing)

@Composable
private fun LeadingContentSlot(
    from: ShellTopSnap?,
    to: ShellTopSnap?,
    morph: Float,
) {
    val outFraction = M3Motion.fadeThroughOut(morph)
    val inFraction = M3Motion.fadeThroughIn(morph)
    val fromLeading = from?.leadingContent
    val toLeading = to?.leadingContent
    if (from == null || from.leadingKey == to?.leadingKey) {
        toLeading?.invoke()
        return
    }
    if (fromLeading != null && outFraction > 0.01f) {
        Box(Modifier.alpha(outFraction)) { fromLeading() }
    }
    if (toLeading != null && inFraction > 0.01f) {
        Box(Modifier.alpha(inFraction)) { toLeading() }
    }
}

@Composable
private fun BackCircleSlot(
    from: ShellTopSnap?,
    to: ShellTopSnap?,
    morph: Float,
    moving: Boolean,
    searchOpen: Boolean = false,
    onCloseSearch: () -> Unit = {},
) {
    val toAlpha = if (to?.back != null) 1f else 0f
    val fromAlpha = when {
        from == null -> toAlpha
        from.back != null -> 1f
        else -> 0f
    }
    val alpha = lerpValues(fromAlpha, toAlpha, morph).coerceIn(0f, 1f)
    val fromAction = from?.back
    val toAction = to?.back
    // The settled swap and the navigation morph both ride morph: the outgoing icon blurs out while
    // the incoming one blurs in, and a checkMorph target pours its tinted fill over the glass.
    val crossfade = fromAction != null && fromAction != toAction
    val outFraction = M3Motion.fadeThroughOut(morph)
    val inFraction = M3Motion.fadeThroughIn(morph)
    val checkFill = lerpValues(
        if (fromAction?.checkMorph == true) 1f else 0f,
        if (toAction?.checkMorph == true) 1f else 0f,
        if (crossfade) inFraction else 1f,
    ).coerceIn(0f, 1f)
    val action = toAction ?: fromAction
    val glassSource = if (morph < 0.5f) from ?: to else to ?: from
    if (alpha <= 0.01f) {
        Spacer(Modifier.size(0.dp))
        return
    }
    Box(Modifier.alpha(alpha)) {
        val backInteraction = remember { MutableInteractionSource() }
        TopChrome(
            glassSource?.glass,
            Modifier.size(topControl),
            shape = RoundedCornerShape(TsuzukiCorners.capsulePercent),
            material = GlassMaterial.Thick,
        ) {
            Box(
                Modifier
                    .matchParentSize()
                    .pressScale(backInteraction)
                    .clickable(
                        interactionSource = backInteraction,
                        indication = null,
                        enabled = !moving && (action != null || searchOpen),
                        role = Role.Button,
                        onClickLabel = if (searchOpen) null else action?.label,
                    ) {
                        // An open search closes first; the back action runs when it is closed.
                        if (searchOpen) onCloseSearch() else action?.newest?.onClick?.invoke()
                    }
                    .semantics { contentDescription = action?.label ?: "" },
                contentAlignment = Alignment.Center,
            ) {
                // The tinted check circle under the mode-switch morph; the glass shows through
                // until the fill covers it.
                if (checkFill > 0.01f) {
                    Box(
                        Modifier
                            .matchParentSize()
                            .graphicsLayer { this.alpha = checkFill }
                            .clip(CircleShape)
                            .background(TsuzukiTheme.colors.accent.copy(alpha = 0.22f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            TsuzukiIcons.Check,
                            null,
                            Modifier
                                .size(TsuzukiSize.icon)
                                .alpha(checkFill)
                                .then(
                                    if (TsuzukiTheme.motion.reduced || moving || checkFill >= 0.99f) Modifier
                                    else Modifier.blur(MorphBlurRadius * (1f - checkFill)),
                                ),
                            tint = TsuzukiTheme.colors.accent,
                        )
                    }
                }
                if (!crossfade) {
                    if (action != null && action.checkMorph != true) {
                        Icon(action.icon, null, Modifier.size(TsuzukiSize.icon), tint = TsuzukiTheme.colors.text)
                    }
                } else {
                    if (fromAction != null && outFraction > 0.01f && fromAction.checkMorph != true) {
                        Icon(
                            fromAction.icon,
                            null,
                            Modifier
                                .size(TsuzukiSize.icon)
                                .alpha(outFraction)
                                .then(if (TsuzukiTheme.motion.reduced || moving) Modifier else Modifier.blur(MorphBlurRadius * (1f - outFraction))),
                            tint = TsuzukiTheme.colors.text,
                        )
                    }
                    if (toAction != null && inFraction > 0.01f && toAction.checkMorph != true) {
                        Icon(
                            toAction.icon,
                            null,
                            Modifier
                                .size(TsuzukiSize.icon)
                                .alpha(inFraction * (1f - checkFill))
                                .then(if (TsuzukiTheme.motion.reduced || moving) Modifier else Modifier.blur(MorphBlurRadius * (1f - inFraction))),
                            tint = TsuzukiTheme.colors.text,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TitleSlot(
    from: ShellTopSnap?,
    to: ShellTopSnap?,
    morph: Float,
    searchFraction: () -> Float,
) {
    val outFraction = M3Motion.fadeThroughOut(morph)
    val inFraction = M3Motion.fadeThroughIn(morph)
    val fromDecl = from?.declaration
    val toDecl = to?.declaration
    if (from == to) {
        if (to != null && to.title.isNotEmpty()) {
            CollapsedTitle(to.title, { (toDecl?.inlineTitleNow() ?: 0f) * (1f - searchFraction()) }, to.onTitleClick)
        }
    } else {
        if (from != null && outFraction > 0.01f && from.title.isNotEmpty()) {
            CollapsedTitle(from.title, { outFraction * (fromDecl?.inlineTitleNow() ?: 0f) * (1f - searchFraction()) }, from.onTitleClick)
        }
        if (to != null && inFraction > 0.01f && to.title.isNotEmpty()) {
            CollapsedTitle(to.title, { inFraction * (toDecl?.inlineTitleNow() ?: 0f) * (1f - searchFraction()) }, to.onTitleClick)
        }
    }
}

/**
 * N16: the collapsed page title — plain centred text (~17 sp semibold, the row's headline style)
 * cross-fading with the large title as the scroll collapses it. No glass container (the wide
 * outlined capsule read as an empty input field) and no blur while it forms (the blur smeared
 * the glyphs mid-transition).
 */
@Composable
private fun CollapsedTitle(
    title: String,
    alpha: () -> Float,
    onTitleClick: (() -> Unit)?,
) {
    // The caller hands over a new lambda while the row morphs; the first one would hide the title for good.
    val currentAlpha by rememberUpdatedState(alpha)
    val visible by remember { derivedStateOf { currentAlpha().coerceIn(0f, 1f) > 0.01f } }
    if (!visible) return
    // The middle belongs to the bar where that is at the top.
    val centred = LocalTitleRoom.current == null
    val headline = TsuzukiTheme.typography.headline
    val pull = headerPullAction()
    TsuzukiText(
        title,
        Modifier
            .fillMaxWidth()
            .graphicsLayer { this.alpha = currentAlpha().coerceIn(0f, 1f) }
            .then(if (onTitleClick != null) Modifier.clickable(role = Role.Button, onClick = onTitleClick) else Modifier)
            .semantics { contentDescription = title; pull() }
            .padding(horizontal = 4.dp),
        if (centred) headline.copy(textAlign = TextAlign.Center) else headline,
        color = TsuzukiTheme.colors.text,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        autoSize = TextAutoSize.StepBased(headline.fontSize * TitleShrink, headline.fontSize, 0.25.sp),
    )
}

/** The middle is narrow beside three buttons: a title gets this much smaller before it is cut. */
private const val TitleShrink = 0.72f

/** A field between the title and the buttons still shows a long word and its hint. */
private val FieldBetween = 360.dp

@Composable
private fun ActionsSlot(
    from: ShellTopSnap?,
    to: ShellTopSnap?,
    morph: Float,
    searchFraction: () -> Float,
    moving: Boolean,
) {
    val before = from?.actions.orEmpty()
    val after = to?.actions.orEmpty()
    val lastBefore = before.lastOrNull()?.takeIf { it.separate }
    val lastAfter = after.lastOrNull()?.takeIf { it.separate }
    val source = if (morph < 0.5f) from ?: to else to ?: from
    ActionCapsule(
        if (lastBefore != null) before.dropLast(1) else before,
        if (lastAfter != null) after.dropLast(1) else after,
        source?.glass, from != null && from != to, morph, searchFraction, moving,
    )
    if (lastBefore != null || lastAfter != null) {
        val gap = lerpDp(if (lastBefore != null && before.size > 1) 8.dp else 0.dp,
            if (lastAfter != null && after.size > 1) 8.dp else 0.dp, morph)
        Spacer(Modifier.width(gap))
        ActionCapsule(listOfNotNull(lastBefore), listOfNotNull(lastAfter), source?.glass,
            from != null && from != to, morph, searchFraction, moving)
    }
}

@Composable
private fun ActionCapsule(
    fromActions: List<ShellTopAction>,
    toActions: List<ShellTopAction>,
    glass: GlassContext?,
    changing: Boolean,
    morph: Float,
    searchFraction: () -> Float,
    moving: Boolean,
) {
    val morphing = moving || changing
    val fromWidth = capsuleWidth(fromActions)
    val toWidth = capsuleWidth(toActions)
    val width = if (morphing) lerpDp(fromWidth, toWidth, morph) else toWidth
    val height = if (morphing && fromActions.isNotEmpty()) lerpDp(capsuleHeight(fromActions), capsuleHeight(toActions), morph) else capsuleHeight(toActions)
    val baseAlpha = lerpValues(
        if (fromActions.isNotEmpty() || !morphing) 1f else 0f,
        if (toActions.isNotEmpty()) 1f else 0f,
        morph,
    ).coerceIn(0f, 1f)
    val visible by remember(baseAlpha) {
        derivedStateOf { width > 0.dp && baseAlpha * (1f - searchFraction()) > 0.01f }
    }
    if (!visible) {
        Spacer(Modifier.width(0.dp))
        return
    }
    // The actions slide away with the field's flight so the capsule never sits under the glass.
    val baseSlidePx = with(LocalDensity.current) { SearchSlideAwayPx.toPx() } *
        (if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f)
    val places = topActionPlaces(fromActions, toActions)
    // Every capsule pours into its menus as one glass (iOS 26 Calendar: the long-pressed back button
    // swells over the neighbouring toolbar group as one liquid): with several actions the menu still
    // covers the whole capsule and the sibling icons ride into the liquid with it.
    val capsuleSource = rememberMenuMorphSource()
    TopChrome(
        glass,
        Modifier.width(width).height(height)
            .graphicsLayer {
                val flight = searchFraction()
                alpha = baseAlpha * (1f - flight)
                translationX = baseSlidePx * flight
            }
            .menuMorphSource(capsuleSource),
        material = GlassMaterial.Thick,
    ) {
        Box(Modifier.matchParentSize(), contentAlignment = Alignment.Center) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                places.forEach { (before, after) ->
                    ActionSlot(before, after, morph, moving, enabled = true, capsuleSource = capsuleSource)
                }
            }
        }
    }
}

/**
 * What each place of a capsule showed and will show. Actions meet by their order, except when the two
 * lists differ only by inserted ones: those get places of their own.
 */
internal fun topActionPlaces(from: List<ShellTopAction>, to: List<ShellTopAction>): List<Pair<ShellTopAction?, ShellTopAction?>> {
    val more = if (from.size > to.size) from else to
    val fewer = if (from.size > to.size) to else from
    if (fewer.isNotEmpty() && fewer.size < more.size) {
        var next = 0
        val met = more.map { action -> fewer.getOrNull(next)?.takeIf { it.label == action.label }?.also { next++ } }
        if (next == fewer.size && more.indices.all { met[it] != null || more[it].inserted }) {
            return more.mapIndexed { index, action -> if (more === from) action to met[index] else met[index] to action }
        }
    }
    return List(more.size) { from.getOrNull(it) to to.getOrNull(it) }
}

private fun ShellTopAction.slotWidth(): Dp = wide ?: room ?: topControl

private fun ShellTopAction.slotHeight(): Dp = room ?: topControl

/** A control of this row: beside the bar at the top as high as the bar, on every page, so nothing changes its size on the way to a title. */
private val topControl: Dp get() = if (ShellTopControls.besideBar) TopNavigationHeight else TsuzukiSize.touch

/** The capsule of these actions: [capsuleWidth] by their number, and what their rooms add to it. */
internal fun capsuleWidth(actions: List<ShellTopAction>): Dp =
    actions.fold(capsuleWidth(actions.size)) { width, action -> width + action.slotWidth() - TsuzukiSize.touch }

private fun capsuleHeight(actions: List<ShellTopAction>): Dp = actions.maxOfOrNull { it.slotHeight() } ?: topControl

/** One action is a 48 dp circle (like the search circle beside it); more share a capsule with 4 dp ends. */
private fun capsuleWidth(actionCount: Int): Dp = when {
    actionCount <= 0 -> 0.dp
    actionCount == 1 -> TsuzukiSize.touch
    else -> TsuzukiSize.touch * actionCount + 6.dp
}

@Composable
private fun TopChrome(
    glass: dev.errnolink.tsuzuki.designsystem.GlassContext?,
    modifier: Modifier,
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(TsuzukiCorners.capsulePercent),
    material: GlassMaterial,
    content: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit,
) {
    GlassSurface(glass, modifier, shape = shape, material = material, content = content)
}

@Composable
private fun ActionSlot(
    from: ShellTopAction?,
    to: ShellTopAction?,
    morph: Float,
    moving: Boolean,
    enabled: Boolean = true,
    capsuleSource: MenuMorphSource? = null,
) {
    if (from == to || (from != null && to != null && from.label == to.label && from.icon == to.icon)) {
        to?.let { RowTopButton(it, 1f, 0f, moving, enabled, capsuleSource) }
        return
    }
    val outFraction = (1f - morph / IconOutEnd).coerceIn(0f, 1f)
    val inFraction = ((morph - IconInStart) / (1f - IconInStart)).coerceIn(0f, 1f)
    val opens = (from ?: to)?.takeIf { it.inserted && (from == null || to == null) }
    val place = if (opens == null) {
        (to ?: from).let { Modifier.size(it?.slotWidth() ?: topControl, it?.slotHeight() ?: topControl) }
    } else {
        Modifier.requiredSize(opens.slotWidth() * (if (from == null) morph else 1f - morph).coerceIn(0f, 1f), opens.slotHeight())
    }
    Box(place, contentAlignment = Alignment.Center) {
        if (from != null && outFraction > 0.01f) {
            RowTopButton(from, outFraction, (1f - outFraction) * IconBlurShare, moving, enabled, capsuleSource)
        }
        if (to != null && inFraction > 0.01f) {
            RowTopButton(to, inFraction, (1f - inFraction) * IconBlurShare, moving, enabled, capsuleSource)
        }
    }
}

@Composable
private fun RowTopButton(
    action: ShellTopAction,
    alpha: Float,
    blurFraction: Float,
    moving: Boolean,
    enabled: Boolean = true,
    capsuleSource: MenuMorphSource?,
) {
    val motion = TsuzukiTheme.motion
    val colors = TsuzukiTheme.colors
    var menuOpen by remember(action.label) { mutableStateOf(false) }
    val hasMenu = !action.menu.isNullOrEmpty()
    val interaction = remember(action.label) { MutableInteractionSource() }
    // A menu pours out of the whole capsule (sole capsule: the button IS the capsule); the capsule
    // carries the morph source, so its sibling icons ride into the liquid with the open menu.
    val morphSource = capsuleSource ?: rememberMenuMorphSource()
    Box(
        Modifier
            .then(if (action.inserted) Modifier.requiredSize(action.slotWidth(), action.slotHeight()) else if (action.wide != null) Modifier.requiredSize(action.wide, action.slotHeight()) else Modifier.size(action.slotWidth(), action.slotHeight()))
            .then(if (hasMenu) Modifier.menuScrubLauncher(morphSource) { menuOpen = true } else Modifier)
            .alpha(alpha)
            .then(if (motion.reduced || moving || blurFraction <= 0.01f) Modifier else Modifier.blur(MorphBlurRadius * blurFraction)),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .matchParentSize()
                .then(if (hasMenu) Modifier else Modifier.pressScale(interaction))
                .then(action.focus?.let { Modifier.focusRequester(it) } ?: Modifier)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    enabled = action.enabled && enabled && !moving,
                    role = Role.Button,
                    onClickLabel = action.label,
                ) { if (hasMenu) menuOpen = true else action.newest.onClick() }
                .semantics { contentDescription = action.label },
            contentAlignment = Alignment.Center,
        ) {
            if (action.content != null) {
                // A menu declared in the content (Library's) pours from this button.
                CompositionLocalProvider(LocalMenuMorphSource provides morphSource) { action.content() }
            } else if (action.wide != null) {
                TsuzukiText(action.label, Modifier.padding(horizontal = 12.dp), selectAllStyle(), colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else {
                Icon(
                    action.icon,
                    null,
                    Modifier.size(TsuzukiSize.icon),
                    tint = if (action.active) colors.accent else colors.text,
                )
            }
        }
        if (hasMenu) {
            val rows = action.newest.menuRows
            if (rows != null) {
                PullDownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false },
                    paneTitle = action.menuTitle,
                    width = action.menuWidth,
                    morphSource = morphSource,
                ) { rows { menuOpen = false } }
            } else {
                PullDownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false },
                    actions = action.newest.menu.orEmpty(),
                    paneTitle = action.menuTitle,
                    morphSource = morphSource,
                )
            }
        }
    }
}

private fun lerpValues(from: Float, to: Float, fraction: Float): Float = from + (to - from) * fraction

private fun lerpDp(from: Dp, to: Dp, fraction: Float): Dp = Dp(from.value + (to.value - from.value) * fraction)

/** With large text, or on a page without an edge, the title is in the bar from the start, so it doesn't say that rows are under the bar; the scroll does. */
private fun ShellTopDeclaration.inlineBand(largeTitles: Boolean): Float =
    if (leadingKey === SelectionHeader && scrolledUnderFraction != null) 0f
    else if (largeTitles && edge || scrolledUnderFraction == null) inlineTitleNow() * pulled.shade() else 0f

/** The declaration's scrolled-under progress: the fraction when provided, else the boolean. */
private fun ShellTopDeclaration.scrolledUnderNow(): Float =
    scrolledUnderFraction?.invoke() ?: if (scrolledUnder) 1f else 0f

