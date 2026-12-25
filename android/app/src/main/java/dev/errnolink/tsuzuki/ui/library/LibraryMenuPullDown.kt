package dev.errnolink.tsuzuki.ui.library

import androidx.compose.runtime.Composable
import dev.errnolink.tsuzuki.designsystem.MaterialSymbols
import dev.errnolink.tsuzuki.designsystem.MenuSymbols
import dev.errnolink.tsuzuki.designsystem.PullDownSectionDivider
import dev.errnolink.tsuzuki.designsystem.PullDownMenu
import dev.errnolink.tsuzuki.designsystem.PullDownMenuItem
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun LibraryMenuPullDown(
    expanded: Boolean,
    incognito: Boolean,
    onToggleIncognito: () -> Unit,
    downloadedOnly: Boolean,
    onToggleDownloadedOnly: () -> Unit,
    onOpenDownloadQueue: () -> Unit,
    onOpenLibraryUpdateErrors: () -> Unit,
    /** Null where there is no E-Hentai account to sync with. */
    onSyncFavorites: (() -> Unit)?,
    onOpenHelp: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenStats: () -> Unit,
    onOpenAbout: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    PullDownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        paneTitle = stringResource(MR.strings.tsuzuki_library_pull_down),
    ) {
        PullDownMenuItem(
            text = stringResource(MR.strings.tsuzuki_incognito),
            icon = MenuSymbols.EyeOff,
            selected = incognito,
            onClick = {
                onToggleIncognito()
            },
        )
        PullDownMenuItem(
            text = stringResource(MR.strings.label_downloaded_only),
            icon = MenuSymbols.Download,
            selected = downloadedOnly,
            onClick = {
                onToggleDownloadedOnly()
            },
        )
        PullDownSectionDivider()
        PullDownMenuItem(
            text = stringResource(MR.strings.label_download_queue),
            icon = MenuSymbols.Layers,
            onClick = {
                onDismissRequest()
                onOpenDownloadQueue()
            },
        )
        PullDownMenuItem(
            text = stringResource(MR.strings.tsuzuki_update_errors),
            icon = MenuSymbols.Warning,
            onClick = {
                onDismissRequest()
                onOpenLibraryUpdateErrors()
            },
        )
        if (onSyncFavorites != null) {
            PullDownMenuItem(
                text = stringResource(SYMR.strings.sync_favorites),
                icon = MenuSymbols.Heart,
                onClick = {
                    onDismissRequest()
                    onSyncFavorites()
                },
            )
        }
        PullDownSectionDivider()
        PullDownMenuItem(
            text = stringResource(MR.strings.label_settings),
            icon = MaterialSymbols.Settings,
            onClick = {
                onDismissRequest()
                onOpenSettings()
            },
        )
        PullDownMenuItem(
            text = stringResource(MR.strings.tsuzuki_stats),
            icon = MenuSymbols.Stats,
            onClick = {
                onDismissRequest()
                onOpenStats()
            },
        )
        PullDownMenuItem(
            text = stringResource(MR.strings.pref_category_about),
            icon = MenuSymbols.Info,
            onClick = {
                onDismissRequest()
                onOpenAbout()
            },
        )
        PullDownMenuItem(
            text = stringResource(MR.strings.label_help),
            icon = MaterialSymbols.MenuBook,
            onClick = {
                onDismissRequest()
                onOpenHelp()
            },
        )
    }
}
