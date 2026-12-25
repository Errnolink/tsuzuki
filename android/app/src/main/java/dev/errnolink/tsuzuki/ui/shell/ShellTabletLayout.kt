package dev.errnolink.tsuzuki.ui.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.LocalWindowWidthClass
import dev.errnolink.tsuzuki.designsystem.WindowWidthClass
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.TabletUiMode
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Where the navigation bar floats. */
internal enum class NavigationPlace { Bottom, TopCentre }

/** The one place to change where the bar of a wide window floats. On a phone it is at the bottom. */
internal val WideNavigationPlace = NavigationPlace.TopCentre

/** A narrower window has no room for a title, the bar and the buttons in one row, whatever its layout is set to. */
private const val TopNavigationDp = 600f

internal fun navigationPlace(wide: Boolean, widthDp: Float, wanted: NavigationPlace = WideNavigationPlace): NavigationPlace =
    if (wide && widthDp >= TopNavigationDp) wanted else NavigationPlace.Bottom

/** Material's large window. */
private const val LargeWindowDp = 1200

internal enum class TabletLayout { Automatic, Tablet, Phone }

internal fun tabletLayout(mode: TabletUiMode, landscape: Boolean): TabletLayout = when (mode) {
    TabletUiMode.AUTOMATIC -> TabletLayout.Automatic
    TabletUiMode.ALWAYS -> TabletLayout.Tablet
    TabletUiMode.LANDSCAPE -> if (landscape) TabletLayout.Tablet else TabletLayout.Phone
    TabletUiMode.NEVER -> TabletLayout.Phone
}

/** Whether the shell is laid out for a wide window: the bar has the [WideNavigationPlace] then. */
internal fun shellIsWide(layout: TabletLayout, widthClass: WindowWidthClass): Boolean = when (layout) {
    TabletLayout.Automatic -> widthClass != WindowWidthClass.Compact
    TabletLayout.Tablet -> true
    TabletLayout.Phone -> false
}

/** From here an upright tablet has room for the list of settings and a page of a phone's width beside it. Larger text needs as much more. */
internal const val SettingsTwoPaneDp = 776

/** [widthDp] is the window's width. */
internal fun settingsUsesTwoPane(layout: TabletLayout, widthClass: WindowWidthClass, widthDp: Float, fontScale: Float = 1f): Boolean = when (layout) {
    TabletLayout.Automatic -> widthClass == WindowWidthClass.Expanded || widthDp >= SettingsTwoPaneDp * fontScale.coerceAtLeast(1f)
    TabletLayout.Tablet -> widthClass != WindowWidthClass.Compact
    TabletLayout.Phone -> false
}

@Composable
private fun rememberTabletLayout(): TabletLayout {
    val preferences = remember { Injekt.get<UiPreferences>() }
    val mode by preferences.tabletUiMode().collectAsState()
    val container = LocalWindowInfo.current.containerSize
    return tabletLayout(mode, container.width > container.height)
}

@Composable
internal fun rememberNavigationPlace(): NavigationPlace =
    navigationPlace(shellIsWide(rememberTabletLayout(), LocalWindowWidthClass.current), windowDp().width.value)

@Composable
internal fun rememberSettingsUsesTwoPane(): Boolean =
    settingsUsesTwoPane(
        rememberTabletLayout(),
        LocalWindowWidthClass.current,
        windowDp().width.value,
        LocalDensity.current.fontScale,
    )

/** The list of settings beside its page: Material's fixed pane, and less where the page would get too narrow. */
internal fun settingsListWidth(widthDp: Float, heightDp: Float): Dp = when {
    widthDp < 840f || heightDp < LowScreenDp -> 320.dp
    widthDp < LargeWindowDp -> 360.dp
    else -> 412.dp
}

@Composable
internal fun rememberSettingsListWidth(): Dp =
    windowDp().let { settingsListWidth(it.width.value, it.height.value) }

@Composable
private fun windowDp(): DpSize {
    val window = LocalWindowInfo.current.containerSize
    return with(LocalDensity.current) { DpSize(window.width.toDp(), window.height.toDp()) }
}
