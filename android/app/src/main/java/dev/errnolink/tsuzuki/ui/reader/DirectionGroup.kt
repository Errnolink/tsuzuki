package dev.errnolink.tsuzuki.ui.reader

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.Check
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcon
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme

/** The arrow says which way the next page lies, the words say it too. */
internal class Direction(val label: String, val arrow: ImageVector)

private val SegmentHeight = 74.dp
private val Cut = 3.dp
private val Outer = 20.dp
private val Inner = 8.dp

/** The least room between a label and the edge of its segment. */
internal val DirectionLabelMargin = 12.dp

/** Whether [count] equal segments of a group [width] wide hold labels up to [longest] wide, each on one line. */
internal fun directionsStandSideBySide(width: Float, longest: Float, count: Int, cut: Float, margin: Float): Boolean =
    longest + margin * 2 <= (width - cut * (count - 1)) / count

/**
 * One group of connected choices. Its segments share one shape and the chosen one differs in colour
 * alone. They stand side by side while every label keeps its margin, and become rows once one does not.
 */
@Composable
internal fun DirectionGroup(directions: List<Direction>, selected: Int, onSelect: (Int) -> Unit) {
    val style = TsuzukiTheme.typography.footnote.copy(fontWeight = FontWeight.SemiBold)
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val width = constraints.maxWidth
        val beside = remember(directions.map { it.label }, style, width, density) {
            val longest = directions.maxOf { measurer.measure(it.label, style, maxLines = 1, softWrap = false).size.width }
            with(density) { directionsStandSideBySide(width.toFloat(), longest.toFloat(), directions.size, Cut.toPx(), DirectionLabelMargin.toPx()) }
        }
        val last = directions.lastIndex
        if (beside) {
            Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(Cut)) {
                directions.forEachIndexed { index, direction ->
                    val ink = ink(index == selected)
                    Column(
                        Modifier
                            .weight(1f)
                            .heightIn(min = SegmentHeight)
                            .segment(start = corner(index == 0), end = corner(index == last), row = false, index == selected) { onSelect(index) },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
                    ) {
                        TsuzukiIcon(direction.arrow, null, Modifier.size(24.dp), tint = ink)
                        TsuzukiText(direction.label, style = style, color = ink, maxLines = 1)
                    }
                }
            }
        } else {
            Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(Cut)) {
                directions.forEachIndexed { index, direction ->
                    val ink = ink(index == selected)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .segment(start = corner(index == 0), end = corner(index == last), row = true, index == selected) { onSelect(index) }
                            // The drawing of an icon starts 3 dp inside its box, so it stands over the words of the rows below.
                            .padding(horizontal = 13.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        TsuzukiIcon(direction.arrow, null, Modifier.size(24.dp), tint = ink)
                        TsuzukiText(direction.label, Modifier.weight(1f), TsuzukiTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold), color = ink)
                        // Keeps its place, so a label does not break differently once it is chosen.
                        Box(Modifier.size(24.dp)) { if (index == selected) TsuzukiIcon(TsuzukiIcons.Check, null, Modifier.size(24.dp), tint = ink) }
                    }
                }
            }
        }
    }
}

private fun corner(outside: Boolean): Dp = if (outside) Outer else Inner

@Composable
private fun ink(selected: Boolean) = if (selected) TsuzukiTheme.colors.onAccent else TsuzukiTheme.colors.text

/** [start] and [end] are the corners at the two ends of the group: left and right, or above and below in a [row]. */
@Composable
private fun Modifier.segment(start: Dp, end: Dp, row: Boolean, selected: Boolean, onClick: () -> Unit): Modifier {
    val fill by animateColorAsState(if (selected) TsuzukiTheme.colors.accent else TsuzukiTheme.colors.grouped, label = "Direction fill")
    val shape = if (row) RoundedCornerShape(start, start, end, end) else RoundedCornerShape(topStart = start, topEnd = end, bottomEnd = end, bottomStart = start)
    return clip(shape).background(fill).selectable(selected, role = Role.RadioButton, onClick = onClick)
}
