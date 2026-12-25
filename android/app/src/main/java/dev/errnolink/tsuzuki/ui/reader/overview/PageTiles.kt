package dev.errnolink.tsuzuki.ui.reader.overview

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import kotlin.math.floor

/** How many tiles stand side by side in [width] when none may be narrower than [least]. */
internal fun pageColumns(width: Dp, least: Dp): Int = floor((width + PageGapX) / (least + PageGapX)).toInt().coerceAtLeast(3)

@Composable
private fun pageNumberStyle(): TextStyle =
    TsuzukiTheme.typography.footnote.copy(fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum")

/** The height of a tile that is [width] wide, with its number. */
@Composable
internal fun pageTileHeight(width: Dp): Dp =
    width * PageShape + PageNumberGap + with(LocalDensity.current) { pageNumberStyle().lineHeight.toDp() }

/** Pages as small pictures with their numbers: the overview of the reader, and all pages of a gallery. */
@Composable
internal fun PageTiles(
    total: Int,
    columns: Int,
    padding: PaddingValues,
    state: LazyGridState,
    /** A [PageTile] for the page at that place. */
    tile: @Composable (Int) -> Unit,
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        state = state,
        contentPadding = padding,
        horizontalArrangement = Arrangement.spacedBy(PageGapX),
        verticalArrangement = Arrangement.spacedBy(PageGapY),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(total, key = { it }) { tile(it) }
    }
}

/**
 * One page. The tile takes the shape of its page, so nothing of the page is cut off.
 *
 * @param shape the width of the page by its height, once it is known.
 * @param current whether this is the page being read, which wears a ring.
 */
@Composable
internal fun PageTile(
    index: Int,
    shape: Float?,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
    current: Boolean = false,
    picture: @Composable BoxScope.() -> Unit,
) {
    val colors = TsuzukiTheme.colors
    val number = pageNumberStyle()
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(PageNumberGap)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f / PageShape), contentAlignment = Alignment.Center) {
            val ratio = shape ?: (1f / PageShape)
            Box(
                Modifier
                    .aspectRatio(ratio, matchHeightConstraintsFirst = ratio < 1f / PageShape)
                    .then(if (current) Modifier.ring() else Modifier)
                    .clip(RoundedCornerShape(TileCorner))
                    .background(colors.elevated)
                    .clickable(role = Role.Button, onClick = onSelect)
                    .semantics { selected = current },
                content = picture,
            )
        }
        TsuzukiText(
            "${index + 1}",
            style = if (current) number.copy(fontWeight = FontWeight.Bold) else number,
            color = if (current) colors.accent else colors.secondary,
            maxLines = 1,
        )
    }
}

@Composable
private fun Modifier.ring(): Modifier {
    val accent = TsuzukiTheme.colors.accent
    return drawBehind {
        val away = RingGap.toPx() + RingWidth.toPx() / 2f
        drawRoundRect(accent, Offset(-away, -away), Size(size.width + away * 2f, size.height + away * 2f), CornerRadius(TileCorner.toPx() + away), Stroke(RingWidth.toPx()))
    }
}

internal val PageGapX = 10.dp
internal val PageGapY = 14.dp
private val PageNumberGap = 8.dp

/** Height by width of a page nobody has seen yet. */
private const val PageShape = 1.45f
