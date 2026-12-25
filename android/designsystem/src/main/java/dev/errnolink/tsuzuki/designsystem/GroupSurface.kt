package dev.errnolink.tsuzuki.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** Between two rows of a group. */
val SegmentGap: Dp = 2.dp
private val SegmentOuterCorner = 24.dp
private val SegmentInnerCorner = 6.dp

/**
 * The shape of one row in a grouped list whose rows are laid out one by one, as in a lazy list.
 * [first] and [last] say where the row stands in its group. The shape ends early, so the cut to the
 * next row needs no spacing from the list.
 */
@Composable
fun groupRowShape(first: Boolean, last: Boolean): Shape = remember(first, last) {
    val top = if (first) SegmentOuterCorner else SegmentInnerCorner
    val bottom = if (last) SegmentOuterCorner else SegmentInnerCorner
    val row = RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
    if (last) row else SegmentShape(row)
}

private class SegmentShape(private val row: RoundedCornerShape) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val gap = with(density) { SegmentGap.toPx() }
        return row.createOutline(Size(size.width, (size.height - gap).coerceAtLeast(0f)), layoutDirection, density)
    }
}

/** The surface behind the rows of one group: a card cut into its rows, round at both ends and nearly square in between. */
@Composable
fun GroupSurface(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val fill = TsuzukiTheme.colors.grouped
    // The arrangement knows where every row went, so the cuts follow rows that grow or leave.
    val segments = remember { SegmentArrangement() }
    val path = remember { Path() }
    Column(
        modifier.fillMaxWidth().drawWithContent {
            path.rewind()
            val rows = segments.rows
            rows.forEachIndexed { index, (top, bottom) ->
                val outer = CornerRadius(minOf(SegmentOuterCorner.toPx(), (bottom - top) / 2f))
                val inner = CornerRadius(SegmentInnerCorner.toPx())
                val above = if (index == 0) outer else inner
                val below = if (index == rows.lastIndex) outer else inner
                path.addRoundRect(RoundRect(Rect(0f, top.toFloat(), size.width, bottom.toFloat()), above, above, below, below))
            }
            clipPath(path) {
                drawRect(fill)
                this@drawWithContent.drawContent()
            }
        },
        verticalArrangement = segments,
        content = content,
    )
}

private class SegmentArrangement : Arrangement.Vertical {
    var rows: List<Pair<Int, Int>> by mutableStateOf(emptyList())
        private set

    override val spacing: Dp = SegmentGap

    override fun Density.arrange(totalSize: Int, sizes: IntArray, outPositions: IntArray) {
        val gap = SegmentGap.roundToPx()
        var at = 0
        val placed = ArrayList<Pair<Int, Int>>(sizes.size)
        sizes.forEachIndexed { index, size ->
            outPositions[index] = at
            // A row that folded away leaves no cut behind.
            if (size > 0) {
                placed += at to at + size
                at += size + gap
            }
        }
        if (placed != rows) rows = placed
    }
}
