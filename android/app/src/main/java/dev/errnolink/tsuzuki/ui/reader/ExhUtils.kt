package dev.errnolink.tsuzuki.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.ContextMenuAction
import dev.errnolink.tsuzuki.designsystem.DetentSheet
import dev.errnolink.tsuzuki.designsystem.GlassMenu
import dev.errnolink.tsuzuki.designsystem.GroupedRow
import dev.errnolink.tsuzuki.designsystem.Minus
import dev.errnolink.tsuzuki.designsystem.Plus
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.i18n.MR

@Composable
fun ExhUtils(state: ReaderToolsState, actions: ReaderToolsActions) {
    DetentSheet(state.visible, stringResource(MR.strings.tsuzuki_reader_tools), { actions.setVisible(false) }) {
        GroupedRow(stringResource(SYMR.strings.eh_autoscroll), checked = state.autoScroll, onCheckedChange = actions.setAutoScroll, enabled = state.autoScrollEnabled)
        var helpExpanded by remember { mutableStateOf(false) }
        IntervalStepperRow(state.interval, actions.setInterval)
        if (!state.autoScrollEnabled) TsuzukiText(stringResource(SYMR.strings.eh_autoscroll_freq_invalid), color = TsuzukiTheme.colors.destructive)
        GroupedRow(stringResource(SYMR.strings.eh_retry_all), onClick = actions.retryAll)
        GroupedRow(stringResource(SYMR.strings.eh_boost_page), onClick = actions.boostPage)
        Box {
            GroupedRow(stringResource(MR.strings.label_help), chevron = true, onClick = { helpExpanded = true })
            GlassMenu(
                expanded = helpExpanded,
                label = stringResource(MR.strings.label_help),
                listOf(
                    ContextMenuAction(stringResource(SYMR.strings.eh_autoscroll_help)) { helpExpanded = false; actions.explainAutoScroll() },
                    ContextMenuAction(stringResource(SYMR.strings.eh_retry_all_help)) { helpExpanded = false; actions.explainRetryAll() },
                    ContextMenuAction(stringResource(SYMR.strings.eh_boost_page_help)) { helpExpanded = false; actions.explainBoostPage() },
                ),
                onDismissRequest = { helpExpanded = false },
            )
        }
    }
}

@Composable
private fun IntervalStepperRow(frequency: String, onSet: (String) -> Unit) {
    val parsed = frequency.toDoubleOrNull()
    val seconds = (parsed ?: 5.0).coerceIn(0.5, 60.0)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TsuzukiText(stringResource(MR.strings.tsuzuki_interval), Modifier.weight(1f))
        StepperButton(stringResource(MR.strings.tsuzuki_decrease_interval), decrease = true) {
            onSet(formatInterval((seconds - 0.5).coerceAtLeast(0.5)))
        }
        TsuzukiText(
            "${formatInterval(seconds)} s",
            style = TsuzukiTheme.typography.subhead,
            color = TsuzukiTheme.colors.text,
        )
        StepperButton(stringResource(MR.strings.tsuzuki_increase_interval), decrease = false) {
            onSet(formatInterval((seconds + 0.5).coerceAtMost(60.0)))
        }
    }
}

private fun formatInterval(value: Double): String =
    if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()

@Composable
private fun StepperButton(label: String, decrease: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(TsuzukiTheme.colors.elevated),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (decrease) TsuzukiIcons.Minus else TsuzukiIcons.Plus,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = TsuzukiTheme.colors.text,
            )
        }
    }
}
