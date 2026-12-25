package dev.errnolink.tsuzuki.ui.details

import androidx.compose.runtime.Composable
import dev.errnolink.tsuzuki.designsystem.Bookmark
import dev.errnolink.tsuzuki.designsystem.BookmarkFilled
import dev.errnolink.tsuzuki.designsystem.CheckCheck
import dev.errnolink.tsuzuki.designsystem.Download
import dev.errnolink.tsuzuki.designsystem.MaterialSymbols
import dev.errnolink.tsuzuki.designsystem.MenuSymbols
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.ui.shell.SelectionAction
import dev.errnolink.tsuzuki.ui.shell.SelectionView
import eu.kanade.tachiyomi.ui.manga.ChapterList
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/** What the title page does with the chosen chapters. */
@Composable
internal fun chapterSelection(
    selected: List<ChapterList.Item>,
    onRead: (Boolean) -> Unit,
    onBookmark: (Boolean) -> Unit,
    onPrevious: () -> Unit,
    onDownload: (() -> Unit)?,
    onDelete: () -> Unit,
    onSelectAll: () -> Unit,
    onInvert: () -> Unit,
    onEnd: () -> Unit,
): SelectionView {
    val allRead = selected.all { it.chapter.read }
    val begun = selected.any { it.chapter.read || it.chapter.lastPageRead > 0 }
    val bookmarked = selected.all { it.chapter.bookmark }
    return SelectionView(
        count = selected.size,
        main = if (allRead) {
            SelectionAction(stringResource(MR.strings.tsuzuki_mark_unread), MenuSymbols.EyeOff) { onRead(false) }
        } else {
            SelectionAction(stringResource(MR.strings.tsuzuki_mark_read), MaterialSymbols.MenuBook) { onRead(true) }
        },
        beside = listOfNotNull(
            if (bookmarked) {
                SelectionAction(stringResource(MR.strings.tsuzuki_unbookmark), TsuzukiIcons.BookmarkFilled) { onBookmark(false) }
            } else {
                SelectionAction(stringResource(MR.strings.tsuzuki_bookmark), TsuzukiIcons.Bookmark) { onBookmark(true) }
            },
            // It keeps its place where there is nothing left to download.
            onDownload?.let { SelectionAction(stringResource(MR.strings.action_download), TsuzukiIcons.Download, enabled = selected.any { !it.isDownloaded }, onClick = it) },
        ),
        more = buildList {
            if (!allRead && begun) add(SelectionAction(stringResource(MR.strings.action_mark_as_unread), MenuSymbols.EyeOff) { onRead(false) })
            if (selected.size == 1) add(SelectionAction(stringResource(MR.strings.action_mark_previous_as_read), TsuzukiIcons.CheckCheck, onClick = onPrevious))
            if (selected.any { it.isDownloaded }) add(SelectionAction(stringResource(MR.strings.tsuzuki_delete_downloads), MenuSymbols.Delete, removes = true, onClick = onDelete))
        },
        onSelectAll = onSelectAll,
        onInvert = onInvert,
        onEnd = onEnd,
    )
}
