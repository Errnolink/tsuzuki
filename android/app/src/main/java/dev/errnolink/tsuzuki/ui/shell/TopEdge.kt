package dev.errnolink.tsuzuki.ui.shell

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.GlassContext
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme

fun scrolledUnder(firstVisibleIndex: Int, firstVisibleOffset: Int, thresholdPx: Float): Boolean =
    firstVisibleIndex > 0 || firstVisibleOffset > thresholdPx

/**
 * Pure (TOP-02): how much the top band should rise as the list first scrolls under the row — 0 at
 * rest, 1 after [rampPx] of offset (the fold distance), so the band tracks the scroll instead of
 * flipping a boolean at one pixel and chasing it with a tween.
 */
fun scrolledUnderFraction(firstVisibleIndex: Int, firstVisibleOffsetPx: Float, rampPx: Float): Float = when {
    firstVisibleIndex > 0 -> 1f
    rampPx <= 0f -> if (firstVisibleOffsetPx > 0f) 1f else 0f
    else -> (firstVisibleOffsetPx / rampPx).coerceIn(0f, 1f)
}

/** How far below the row the band's progressive blur and dim fade out. */
internal val BandFade = 44.dp

/**
 * Pure (TOP-01): the height the top-edge treatment must cover — the status bar, the row's body
 * (plus its 4 dp top and bottom padding) and the [BandFade] tail under it. `ShellScrollEdge` and
 * the fallback gradient use it so neither ends short of the band.
 */
fun topEdgeHeight(statusBar: Dp, rowBody: Dp): Dp = statusBar + rowBody + 8.dp + BandFade

/** The status-bar top inset as a composable value. */
@Composable
fun statusBarTopInset(): Dp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

/**
 * The band behind the status bar and the top row on scrolled pages: [PageFade], and the page's own
 * colour at the very top where a page asks for an edge at rest.
 *
 * TOP-02: [edgeAlpha] and [band] are progress providers read in draw, so a scrolling list moves
 * the band without recomposing the row; [motionFraction], when a transition is in flight, drives
 * the glass input scale continuously instead of a boolean snap (WP6.6).
 */
@Composable
fun TopEdge(
    edgeAlpha: () -> Float,
    band: () -> Float,
    glass: GlassContext?,
    modifier: Modifier = Modifier,
    motionFraction: (() -> Float)? = null,
) {
    val colors = TsuzukiTheme.colors
    val edgeBrush = remember(colors.background) {
        Brush.verticalGradient(listOf(colors.background.copy(alpha = 0.96f), Color.Transparent))
    }
    PageFade(
        band,
        glass,
        modifier.drawBehind {
            val rest = (1f - band().coerceIn(0f, 1f)) * edgeAlpha().coerceIn(0f, 1f)
            if (rest > 0f) drawRect(brush = edgeBrush, alpha = rest)
        },
        motionFraction,
    )
}
