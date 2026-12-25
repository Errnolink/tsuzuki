package dev.errnolink.tsuzuki.ui.feed

import androidx.compose.runtime.Composable
import dev.errnolink.tsuzuki.designsystem.ArrowUp
import dev.errnolink.tsuzuki.designsystem.Bookmark
import dev.errnolink.tsuzuki.designsystem.BookmarkFilled
import dev.errnolink.tsuzuki.designsystem.Download
import dev.errnolink.tsuzuki.designsystem.MaterialSymbols
import dev.errnolink.tsuzuki.designsystem.MenuSymbols
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.ui.shell.SelectionAction
import dev.errnolink.tsuzuki.ui.shell.SelectionView
import eu.kanade.presentation.manga.components.ChapterDownloadAction
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * What the Feed does with what is chosen: the same as Updates, over its own chapters. [items] are the chosen chapters as
 * the page shows them; [stored] those of them the library holds, which alone can be marked or downloaded.
 * [undoTitle] names what was marked in the toast: the one title, or the page.
 */
@Composable
internal fun feedSelection(items: List<FeedChapterItem>, stored: List<Chapter>, undoTitle: String, model: UnifiedFeedScreenModel): SelectionView {
    val allRead = items.all { it.isRead }
    val canMark = items.any(::canMarkChapterRead)
    val held = stored.isNotEmpty()
    val bookmarked = stored.all { it.bookmark }
    val bookmark = SelectionAction(stringResource(MR.strings.tsuzuki_bookmark), TsuzukiIcons.Bookmark, enabled = held) { model.bookmarkChosen(true) }
    val noBookmark = SelectionAction(stringResource(MR.strings.tsuzuki_unbookmark), TsuzukiIcons.BookmarkFilled, enabled = held) { model.bookmarkChosen(false) }
    val read = SelectionAction(stringResource(MR.strings.tsuzuki_mark_read), MaterialSymbols.MenuBook, enabled = canMark) { model.markChosenRead(undoTitle) }
    val unread = SelectionAction(stringResource(if (allRead) MR.strings.tsuzuki_mark_unread else MR.strings.action_mark_as_unread), MenuSymbols.EyeOff, enabled = held) { model.markChosenUnread() }
    return SelectionView(
        count = items.size,
        main = if (allRead) unread else read,
        beside = listOf(
            if (bookmarked) noBookmark else bookmark,
            SelectionAction(stringResource(MR.strings.action_download), TsuzukiIcons.Download, enabled = held) { model.downloadChosen(ChapterDownloadAction.START) },
        ),
        more = listOf(
            if (allRead) read else unread,
            if (bookmarked) bookmark else noBookmark,
            SelectionAction(stringResource(MR.strings.tsuzuki_download_next), TsuzukiIcons.ArrowUp, enabled = held) { model.downloadChosen(ChapterDownloadAction.START_NOW) },
            SelectionAction(stringResource(MR.strings.tsuzuki_delete_downloads), MenuSymbols.Delete, enabled = held, removes = true) { model.downloadChosen(ChapterDownloadAction.DELETE) },
        ),
        onSelectAll = model::selectAll,
        onInvert = model::invertSelection,
        onEnd = model::endChoosing,
    )
}

/** The words of the toast for a mark: the one title chosen, else the page's name. */
internal fun feedUndoTitle(items: List<FeedChapterItem>, page: String): String = items.map { it.mangaTitle }.distinct().singleOrNull() ?: page
