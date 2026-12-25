package dev.errnolink.tsuzuki.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import dev.errnolink.tsuzuki.designsystem.DetentSheet
import dev.errnolink.tsuzuki.designsystem.GroupedRow
import dev.errnolink.tsuzuki.designsystem.InsetGroupedList
import dev.errnolink.tsuzuki.designsystem.SheetKind
import dev.errnolink.tsuzuki.system.AppExit
import dev.errnolink.tsuzuki.system.timeText
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/** Every time the app ended by itself, the newest first. */
@Composable
internal fun ExitHistorySheet(visible: Boolean, exits: List<AppExit>, onDismissRequest: () -> Unit) {
    val context = LocalContext.current
    DetentSheet(
        visible = visible,
        title = stringResource(MR.strings.tsuzuki_exit_history),
        onDismissRequest = onDismissRequest,
        kind = SheetKind.Picker,
    ) {
        InsetGroupedList {
            exits.forEach { exit ->
                val time = exit.timeText(context)
                GroupedRow(
                    title = stringResource(exit.kind.label),
                    subtitle = if (exit.onScreen) time else stringResource(MR.strings.tsuzuki_exit_in_background, time),
                )
            }
        }
    }
}
