package dev.errnolink.tsuzuki.ui.shell

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.LocalWindowWidthClass
import dev.errnolink.tsuzuki.designsystem.WindowWidthClass

/** Below this height a screen lies on its side: what stands under each other elsewhere stands side by side. */
internal const val LowScreenDp = 480

/** Whether the page has more than a phone's width. */
@Composable
internal fun fitsWide(): Boolean = LocalWindowWidthClass.current != WindowWidthClass.Compact

@Composable
internal fun isLowScreen(): Boolean = LocalConfiguration.current.screenHeightDp < LowScreenDp

/** Keeps the content clear of a camera cutout or a navigation bar at the sides. The page's ground still runs under them. */
@Composable
internal fun Modifier.clearOfSides(): Modifier =
    windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))

/** The width of a tab's page, for counting columns before it is measured. */
@Composable
internal fun tabPageWidth(): Dp {
    val window = LocalConfiguration.current.screenWidthDp.dp
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val insets = WindowInsets.safeDrawing
    val sides = with(density) { (insets.getLeft(density, direction) + insets.getRight(density, direction)).toDp() }
    return window - sides
}
