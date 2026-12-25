package dev.errnolink.tsuzuki.ui.reader

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.LocalWindowWidthClass
import dev.errnolink.tsuzuki.designsystem.WindowWidthClass
import dev.errnolink.tsuzuki.ui.shell.LowScreenDp
import dev.errnolink.tsuzuki.ui.shell.fitsWide

/** A card at the side, and the margins on both sides of it. */
internal val SideCardWidth = 380.dp
internal val CardMargin = 12.dp
private val BottomCardWidth = 560.dp
private val SideCardHeight = 640.dp

/** Beside the page a card leaves it its height, so it goes there wherever the page keeps a phone's width. */
internal fun cardStandsBeside(widthClass: WindowWidthClass, screenHeightDp: Int): Boolean =
    widthClass == WindowWidthClass.Expanded || widthClass == WindowWidthClass.Medium && screenHeightDp < LowScreenDp

@Composable
internal fun readerCardsStandBeside(): Boolean =
    fitsWide() && cardStandsBeside(LocalWindowWidthClass.current, LocalConfiguration.current.screenHeightDp)

/** Where a card of the reader's controls stands and how large it gets. */
internal class ReaderCardPlace(val modifier: Modifier, val alignment: Alignment, val maxWidth: Dp, val maxHeight: Dp)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun readerCardPlace(maxHeight: Dp): ReaderCardPlace = when {
    readerCardsStandBeside() -> ReaderCardPlace(
        Modifier.windowInsetsPadding(
            WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top),
        ),
        AbsoluteAlignment.BottomRight,
        SideCardWidth,
        SideCardHeight,
    )
    fitsWide() -> ReaderCardPlace(Modifier, Alignment.BottomCenter, BottomCardWidth, maxHeight)
    else -> ReaderCardPlace(Modifier, Alignment.BottomCenter, Dp.Unspecified, maxHeight)
}
