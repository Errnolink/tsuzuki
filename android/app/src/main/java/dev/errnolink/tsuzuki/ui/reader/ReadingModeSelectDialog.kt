package dev.errnolink.tsuzuki.ui.reader

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.Check
import dev.errnolink.tsuzuki.designsystem.DetentSheet
import dev.errnolink.tsuzuki.designsystem.GroupedRow
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcon
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import eu.kanade.domain.manga.model.readingMode
import eu.kanade.tachiyomi.ui.reader.setting.ReaderSettingsScreenModel
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.i18n.MR

@Composable
fun ReadingModeSelectDialog(
    onDismissRequest: () -> Unit,
    screenModel: ReaderSettingsScreenModel,
) {
    val manga by screenModel.mangaFlow.collectAsState()
    val current = ReadingMode.fromPreference(manga?.readingMode?.toInt())
    DetentSheet(true, stringResource(MR.strings.viewer), onDismissRequest) {
        ReadingMode.entries.forEach { mode ->
            val isSelected = mode == current
            GroupedRow(
                stringResource(mode.stringRes),
                selected = isSelected,
                trailing = if (isSelected) {
                    { TsuzukiIcon(TsuzukiIcons.Check, stringResource(MR.strings.tsuzuki_selected), Modifier.size(18.dp), tint = TsuzukiTheme.colors.accent) }
                } else null,
                onClick = {
                    screenModel.onChangeReadingMode(mode)
                    onDismissRequest()
                },
            )
        }
    }
}
