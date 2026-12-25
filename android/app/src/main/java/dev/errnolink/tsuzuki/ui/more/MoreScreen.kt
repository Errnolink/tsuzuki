package dev.errnolink.tsuzuki.ui.more

import dev.errnolink.tsuzuki.designsystem.GroupedRow
import dev.errnolink.tsuzuki.designsystem.InsetGroupedList
import dev.errnolink.tsuzuki.designsystem.ArrowDownUp
import dev.errnolink.tsuzuki.designsystem.ArrowLeftRight
import dev.errnolink.tsuzuki.designsystem.Bell
import dev.errnolink.tsuzuki.designsystem.ChartLine
import dev.errnolink.tsuzuki.designsystem.Download
import dev.errnolink.tsuzuki.designsystem.Folder
import dev.errnolink.tsuzuki.designsystem.Info
import dev.errnolink.tsuzuki.designsystem.Gear
import dev.errnolink.tsuzuki.designsystem.Plus
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TriangleAlert
import dev.errnolink.tsuzuki.ui.settings.SettingsSectionBadgeCurrent
import dev.errnolink.tsuzuki.ui.settings.SettingsScaffold
import eu.kanade.tachiyomi.ui.more.DownloadQueueState
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import androidx.compose.runtime.Composable
import androidx.compose.animation.graphics.res.animatedVectorResource
import androidx.compose.animation.graphics.res.rememberAnimatedVectorPainter
import androidx.compose.animation.graphics.vector.AnimatedImageVector
import eu.kanade.tachiyomi.R

@Composable
fun MoreScreen(
    downloadQueueStateProvider: () -> DownloadQueueState,
    downloadedOnly: Boolean,
    onDownloadedOnlyChange: (Boolean) -> Unit,
    incognitoMode: Boolean,
    onIncognitoModeChange: (Boolean) -> Unit,
    // SY -->
    showNavUpdates: Boolean,
    showNavHistory: Boolean,
    // SY <--
    onClickDownloadQueue: () -> Unit,
    onClickCategories: () -> Unit,
    onClickStats: () -> Unit,
    onClickBackupAndRestore: () -> Unit,
    onClickSettings: () -> Unit,
    onClickAbout: () -> Unit,
    onClickUpdates: () -> Unit,
    onClickHistory: () -> Unit,
    // KMK -->
    onClickLibraryUpdateErrors: () -> Unit,
    // KMK <--
    // SY -->
    onClickBatchAdd: (() -> Unit)? = null,
    // SY <--
) {

    SettingsScaffold(
        title = stringResource(MR.strings.label_more),
        navigateUp = null,
    ) {
        item(key = "more-modes") {
            InsetGroupedList {
                GroupedRow(
                    title = stringResource(MR.strings.label_downloaded_only),
                    subtitle = stringResource(MR.strings.downloaded_only_summary),
                    checked = downloadedOnly,
                    onCheckedChange = onDownloadedOnlyChange,
                    leading = { SettingsSectionBadgeCurrent(TsuzukiIcons.Download) },
                )
                GroupedRow(
                    title = stringResource(MR.strings.pref_incognito_mode),
                    subtitle = stringResource(MR.strings.pref_incognito_mode_summary),
                    checked = incognitoMode,
                    onCheckedChange = onIncognitoModeChange,
                    leading = {
                        SettingsSectionBadgeCurrent(
                            rememberAnimatedVectorPainter(
                                AnimatedImageVector.animatedVectorResource(R.drawable.anim_incognito),
                                incognitoMode,
                            ),
                        )
                    },
                )
            }
        }
        item(key = "more-library") {
            InsetGroupedList {
                if (!showNavUpdates) {
                    MoreRow(
                        title = stringResource(MR.strings.label_recent_updates),
                        icon = TsuzukiIcons.Bell,
                        onClick = onClickUpdates,
                    )
                }
                if (!showNavHistory) {
                    MoreRow(
                        title = stringResource(MR.strings.label_recent_manga),
                        icon = TsuzukiIcons.History,
                        onClick = onClickHistory,
                    )
                }
                val downloadQueueState = downloadQueueStateProvider()
                MoreRow(
                    title = stringResource(MR.strings.label_download_queue),
                    value = when (downloadQueueState) {
                        DownloadQueueState.Stopped -> null
                        is DownloadQueueState.Paused -> {
                            val pending = downloadQueueState.pending
                            if (pending == 0) {
                                stringResource(MR.strings.paused)
                            } else {
                                "${stringResource(MR.strings.paused)} • ${
                                    pluralStringResource(
                                        MR.plurals.download_queue_summary,
                                        count = pending,
                                        pending,
                                    )
                                }"
                            }
                        }
                        is DownloadQueueState.Downloading -> {
                            val pending = downloadQueueState.pending
                            pluralStringResource(MR.plurals.download_queue_summary, count = pending, pending)
                        }
                    },
                    icon = TsuzukiIcons.ArrowDownUp,
                    onClick = onClickDownloadQueue,
                )
                MoreRow(
                    title = stringResource(MR.strings.categories),
                    icon = TsuzukiIcons.Folder,
                    onClick = onClickCategories,
                )
                MoreRow(
                    title = stringResource(MR.strings.label_stats),
                    icon = TsuzukiIcons.ChartLine,
                    onClick = onClickStats,
                )
                // KMK -->
                MoreRow(
                    title = stringResource(KMR.strings.option_label_library_update_errors),
                    icon = TsuzukiIcons.TriangleAlert,
                    onClick = onClickLibraryUpdateErrors,
                )
                // KMK <--
            }
        }
        item(key = "more-backup") {
            InsetGroupedList {
                MoreRow(
                    title = stringResource(MR.strings.label_backup),
                    icon = TsuzukiIcons.ArrowLeftRight,
                    onClick = onClickBackupAndRestore,
                )
            }
        }
        // SY -->
        if (onClickBatchAdd != null) {
            item(key = "more-batch-add") {
                InsetGroupedList {
                    MoreRow(
                        title = stringResource(SYMR.strings.eh_batch_add),
                        icon = TsuzukiIcons.Plus,
                        onClick = onClickBatchAdd,
                    )
                }
            }
        }
        // SY <--
        item(key = "more-about") {
            InsetGroupedList {
                MoreRow(
                    title = stringResource(MR.strings.label_settings),
                    icon = TsuzukiIcons.Gear,
                    onClick = onClickSettings,
                )
                MoreRow(
                    title = stringResource(MR.strings.pref_category_about),
                    icon = TsuzukiIcons.Info,
                    onClick = onClickAbout,
                )
            }
        }
    }
}

@Composable
private fun MoreRow(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    value: String? = null,
    onClick: () -> Unit,
) {
    GroupedRow(
        title = title,
        value = value,
        chevron = true,
        leading = { SettingsSectionBadgeCurrent(icon) },
        onClick = onClick,
    )
}
