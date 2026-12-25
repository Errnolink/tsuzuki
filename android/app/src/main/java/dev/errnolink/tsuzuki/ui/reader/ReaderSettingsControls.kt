package dev.errnolink.tsuzuki.ui.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.GroupSurface
import dev.errnolink.tsuzuki.designsystem.GroupedRow
import dev.errnolink.tsuzuki.designsystem.SegmentedControl
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.ContextMenuAction
import dev.errnolink.tsuzuki.designsystem.GlassMenu
import tachiyomi.core.common.preference.Preference
import tachiyomi.presentation.core.util.collectAsState

/** Set inside [ReaderSettingRows]: the group whose rows everything below joins. */
private val LocalRowsOf = compositionLocalOf<ColumnScope?> { null }

/** Joins all the settings in [content] into the rows of one group, however they are grouped by themselves. */
@Composable
internal fun ReaderSettingRows(content: @Composable () -> Unit) {
    GroupSurface { CompositionLocalProvider(LocalRowsOf provides this, content = content) }
}

@Composable
internal fun ReaderSettingGroup(content: @Composable ColumnScope.() -> Unit) {
    LocalRowsOf.current?.let {
        it.content()
        return
    }
    GroupSurface(content = content)
}

@Composable
internal fun ReaderToggle(label: String, pref: Preference<Boolean>) {
    val checked by pref.collectAsState()
    GroupedRow(label, checked = checked, onCheckedChange = pref::set)
}

@Composable
internal fun ReaderChoice(label: String, options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val availableWidth = maxWidth
        val density = LocalDensity.current
        val textMeasurer = rememberTextMeasurer()
        val subhead = TsuzukiTheme.typography.subhead
        val measure: (String) -> Float = { text ->
            with(density) {
                textMeasurer
                    .measure(
                        text,
                        style = subhead.copy(fontWeight = FontWeight.Medium),
                        maxLines = 1,
                    )
                    .size
                    .width
                    .toDp()
                    .value
            }
        }
        ReaderSettingGroup {
            if (settingControl(options, (availableWidth - (if (LocalRowsOf.current != null) 12.dp else SegmentedRowInset) * 2).value, measure) == SettingControl.Segmented) {
                Column {
                    val joined = LocalRowsOf.current != null
                    if (joined) {
                        TsuzukiText(label, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp), TsuzukiTheme.typography.subhead)
                    } else {
                        TsuzukiText(label, Modifier.padding(12.dp), TsuzukiTheme.typography.headline)
                    }
                    val side = if (joined) 12.dp else 8.dp
                    SegmentedControl(options, selected.coerceIn(options.indices), onSelect, Modifier.padding(start = side, end = side, bottom = 8.dp))
                }
            } else {
                ReaderChoiceRow(label, options, selected, onSelect, chevron = LocalRowsOf.current == null)
            }
        }
    }
}

/** One row that names what is chosen and opens the other choices beside it. */
@Composable
internal fun ReaderChoiceRow(label: String, options: List<String>, selected: Int, onSelect: (Int) -> Unit, chevron: Boolean = false) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        GroupedRow(label, value = options.getOrNull(selected), chevron = chevron, onClick = { expanded = true })
        Box(Modifier.matchParentSize(), contentAlignment = androidx.compose.ui.Alignment.CenterEnd) {
            Box(Modifier.padding(end = 16.dp).size(24.dp)) {
                GlassMenu(
                    expanded,
                    label,
                    options.mapIndexed { index, option ->
                        ContextMenuAction(
                            option,
                            selected = index == selected,
                            onClick = { onSelect(index) },
                        )
                    },
                    onDismissRequest = { expanded = false },
                )
            }
        }
    }
}

private val SegmentedRowInset = 8.dp

@Composable
internal fun ReaderSettingSlider(
    value: Int,
    valueRange: IntRange,
    label: String,
    onChange: (Int) -> Unit,
    valueString: String = value.toString(),
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        GroupedRow(label, value = valueString)
        ReaderSlider(value, valueRange, onChange, label = label, onPreview = { it?.let(onChange) })
    }
}
