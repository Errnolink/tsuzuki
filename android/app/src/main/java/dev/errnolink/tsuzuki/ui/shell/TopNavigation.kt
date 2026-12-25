package dev.errnolink.tsuzuki.ui.shell

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.GlassContext
import dev.errnolink.tsuzuki.designsystem.KasaneSprings
import dev.errnolink.tsuzuki.designsystem.TopBarSearch
import dev.errnolink.tsuzuki.designsystem.TsuzukiCorners
import dev.errnolink.tsuzuki.designsystem.TsuzukiSpacing
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.preference.BarHiding
import kotlin.math.roundToInt

/** The bar at the top, a finger high like the buttons in its row. */
internal val TopNavigationHeight = 48.dp

/** Air between the bar and the title or the buttons. */
internal val TopNavigationGap = 12.dp

/** Between the capsule and the round search button. */
private val SearchGap = 8.dp

/** What the shell hands to the header row, which has the room and the ground for the bar. */
internal class TopNavigation(
    val tabs: List<TsuzukiTab>,
    val selectedIndex: Int,
    val showLabels: Boolean,
    val search: TopBarSearch?,
    val glass: GlassContext,
    val pill: TsuzukiPillMotion,
    val folded: Boolean,
    val fold: BarFold,
)

/** How much of the header a title may take beside the bar at the top; null without that bar. */
internal val LocalTitleRoom = compositionLocalOf<Dp?> { null }

/** Room a title gets on its side of the bar before the bar gives up names for it: every name, then all but the chosen one's. */
private val TitleRoom = 148.dp
private val TightTitleRoom = 104.dp

/** The names that fit a bar in the middle of [row] with [buttons] at its end. Null where not even the icons do. */
internal fun namesThatFit(row: Dp, gutter: Dp, buttons: Dp, fontScale: Float, width: (NamesShown) -> Dp): NamesShown? {
    val scale = fontScale.coerceIn(1f, 1.3f)
    return NamesShown.entries.firstOrNull { shown ->
        val title = if (shown == NamesShown.Every) TitleRoom * scale else TightTitleRoom
        row / 2 - gutter - maxOf(title, buttons) - TopNavigationGap >= width(shown) / 2
    }
}

/** The bar as it stands in this header: which names it says and how wide it is unfolded. */
internal class TopNavigationFit(val shown: NamesShown, val width: Dp)

@Composable
internal fun rememberTopNavigationFit(navigation: TopNavigation, row: Dp, buttons: Dp): TopNavigationFit? {
    val density = LocalDensity.current
    val named = rememberNamedWidths(navigation.tabs, besideNameStyle())
    val ends = 8.dp + if (navigation.search != null) SearchGap + TopNavigationHeight else 0.dp
    fun width(shown: NamesShown): Dp = with(density) { besideBarWidth(named, BesideNames.Bare.toPx(), ends.toPx(), shown).toDp() }
    val shown = if (!navigation.showLabels) {
        NamesShown.None.takeIf { namesThatFit(row, TsuzukiSpacing.gutter, buttons, density.fontScale) { width(NamesShown.None) } != null }
    } else {
        namesThatFit(row, TsuzukiSpacing.gutter, buttons, density.fontScale, ::width)
    }
    return shown?.let { TopNavigationFit(it, width(it)) }
}

/** What stays for the title before a bar of [fit]. */
internal fun titleRoomBeside(row: Dp, fit: TopNavigationFit): Dp =
    ((row - fit.width) / 2 - TopNavigationGap - TsuzukiSpacing.gutter).coerceAtLeast(0.dp)

/** The phone's bar in the middle of the header, 48 dp high, with its names beside the icons. */
@Composable
internal fun TopNavigationBar(navigation: TopNavigation, fit: TopNavigationFit?, visible: Boolean, bodyHeight: Dp, alpha: () -> Float) {
    val shown = animateFloatAsState(if (visible) 1f else 0f, KasaneSprings.nav(TsuzukiTheme.motion.reduced), label = "top navigation")
    // While it leaves the bar keeps the names it had.
    val last = androidx.compose.runtime.remember { arrayOfNulls<TopNavigationFit>(1) }
    SideEffect { if (fit != null) last[0] = fit }
    val names = (fit ?: last[0])?.shown ?: return
    val gone by androidx.compose.runtime.remember { androidx.compose.runtime.derivedStateOf { shown.value < 0.01f } }
    if (!visible && gone) return
    val slides = navigation.fold.hiding == BarHiding.SLIDE
    val density = LocalDensity.current
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = bodyHeight)
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) {
                    val away = if (slides) navigation.fold.progress().coerceIn(0f, 1f) else 0f
                    placeable.placeWithLayer(IntOffset(0, (-with(density) { 120.dp.toPx() } * away).roundToInt())) {
                        this.alpha = alpha() * shown.value
                    }
                }
            }
            .semantics { isTraversalGroup = true },
        contentAlignment = Alignment.Center,
    ) {
        TsuzukiTabBarCurrent(
            tabs = navigation.tabs,
            selectedIndex = navigation.selectedIndex,
            isInline = navigation.folded && !slides,
            progress = if (slides) ({ 0f }) else navigation.fold.progress,
            onExpand = { navigation.glass.expandNavigation() },
            showLabels = navigation.showLabels,
            search = navigation.search,
            shapes = TsuzukiTabBarDefaults.shapes().copy(tabBarShape = TsuzukiCorners.pill, tabShape = TsuzukiCorners.pill),
            sizes = TsuzukiTabBarDefaults.sizes().copy(barHeight = TopNavigationHeight),
            glass = navigation.glass,
            pill = navigation.pill,
            beside = BesideNames(names, besideNameStyle()),
        )
    }
}
