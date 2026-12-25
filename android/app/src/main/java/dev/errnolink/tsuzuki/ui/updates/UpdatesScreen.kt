package dev.errnolink.tsuzuki.ui.updates

import dev.errnolink.tsuzuki.ui.shell.SelectionView
import dev.errnolink.tsuzuki.ui.shell.SelectionAction
import dev.errnolink.tsuzuki.designsystem.MenuSymbols
import dev.errnolink.tsuzuki.designsystem.MaterialSymbols
import dev.errnolink.tsuzuki.designsystem.Download
import dev.errnolink.tsuzuki.designsystem.ArrowUp
import dev.errnolink.tsuzuki.designsystem.BookmarkFilled
import dev.errnolink.tsuzuki.designsystem.Bookmark
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import dev.errnolink.tsuzuki.designsystem.Calendar
import dev.errnolink.tsuzuki.designsystem.ListFilter
import dev.errnolink.tsuzuki.designsystem.RefreshCw
import dev.errnolink.tsuzuki.designsystem.ToastHostState
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.groupRowShape
import dev.errnolink.tsuzuki.ui.shell.ShellCaption
import dev.errnolink.tsuzuki.ui.shell.ShellEmpty
import dev.errnolink.tsuzuki.ui.shell.ShellList
import dev.errnolink.tsuzuki.ui.shell.ShellUpdate
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import dev.errnolink.tsuzuki.ui.shell.ShellTopAction
import dev.errnolink.tsuzuki.ui.shell.SkeletonCaption
import dev.errnolink.tsuzuki.ui.shell.SkeletonCrossfade
import dev.errnolink.tsuzuki.ui.shell.UpdateRowSkeleton
import eu.kanade.presentation.manga.components.ChapterDownloadAction
import eu.kanade.presentation.updates.UpdatesUiModel
import eu.kanade.tachiyomi.ui.updates.UpdatesItem
import eu.kanade.tachiyomi.ui.updates.UpdatesScreenModel
import eu.kanade.tachiyomi.ui.updates.UpdatesScreenModel.UpdateSelectionOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tachiyomi.domain.library.service.LibraryPreferences.ChapterSwipeAction
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

enum class UpdatesContentState { Loading, Empty, Content }

fun updatesContentState(isLoading: Boolean, hasItems: Boolean, hasModels: Boolean): UpdatesContentState =
    when {
        isLoading -> UpdatesContentState.Loading
        !hasItems -> UpdatesContentState.Empty
        hasModels -> UpdatesContentState.Content
        else -> UpdatesContentState.Loading
    }

suspend fun prepareUpdatesUiModels(state: UpdatesScreenModel.State): List<UpdatesUiModel> =
    withContext(Dispatchers.Default) {
        state.getUiModel()
    }

@Composable
fun UpdateScreen(
    state: UpdatesScreenModel.State,
    toasts: ToastHostState,
    lastUpdated: Long,
    preserveReadingPosition: Boolean,
    onClickCover: (UpdatesItem) -> Unit,
    onSelectAll: (Boolean) -> Unit,
    onInvertSelection: () -> Unit,
    onCalendarClicked: () -> Unit,
    onUpdateLibrary: () -> Unit,
    onDownloadChapter: (List<UpdatesItem>, ChapterDownloadAction) -> Unit,
    onMultiBookmarkClicked: (List<UpdatesItem>, bookmark: Boolean) -> Unit,
    onMultiMarkAsReadClicked: (List<UpdatesItem>, read: Boolean) -> Unit,
    onMultiDeleteClicked: (List<UpdatesItem>) -> Unit,
    updateSwipeStartAction: ChapterSwipeAction,
    updateSwipeEndAction: ChapterSwipeAction,
    onUpdateSwipe: (UpdatesItem, ChapterSwipeAction) -> Unit,
    onUpdateSelected: (UpdatesItem, UpdateSelectionOptions) -> Unit,
    onOpenChapter: (UpdatesItem) -> Unit,
    onFilterClicked: () -> Unit,
    hasActiveFilters: Boolean,
    usePanoramaCover: Boolean,
    collapseToggle: (key: String) -> Unit,
) {
    BackHandler(enabled = state.selectionMode, onBack = { onSelectAll(false) })
    val navigator = LocalNavigator.current
    val uiModels by produceState(initialValue = emptyList<UpdatesUiModel>(), state.items) {
        value = prepareUpdatesUiModels(state)
    }
    val startRefresh: () -> Unit = { onUpdateLibrary(); Unit }
    val selection = updatesSelection(state, onSelectAll, onInvertSelection, onDownloadChapter, onMultiBookmarkClicked, onMultiMarkAsReadClicked, onMultiDeleteClicked)
    val listState = rememberLazyListState()
    ShellUpdate(listState, onUpdate = startRefresh, enabled = !state.selectionMode) {
        @Composable
        fun UpdatesShellList(list: LazyListState = rememberLazyListState(), content: LazyListScope.() -> Unit) {
            ShellList(
                "Updates",
                state = list,
                reselectKey = "eu.kanade.tachiyomi.ui.updates.UpdatesTab",
                toasts = toasts,
                navigateUp = if (navigator?.canPop == true) { { navigator.pop() } } else null,
                itemSpacing = 0.dp,
                status = true,
                selection = selection,
                content = content,
                actions = listOf(
                    ShellTopAction(stringResource(MR.strings.action_filter), TsuzukiIcons.ListFilter, onFilterClicked, active = hasActiveFilters),
                    ShellTopAction(stringResource(MR.strings.action_view_upcoming), TsuzukiIcons.Calendar, onCalendarClicked),
                    ShellTopAction(stringResource(MR.strings.action_update_library), TsuzukiIcons.RefreshCw, startRefresh),
                ),
            )
        }
        SkeletonCrossfade(
            loading = updatesContentState(state.isLoading, state.items.isNotEmpty(), uiModels.isNotEmpty()) == UpdatesContentState.Loading,
            skeleton = { UpdatesShellList { updatesLoadingSkeleton() } },
            content = {
                UpdatesShellList(listState) {
                    when (updatesContentState(state.isLoading, state.items.isNotEmpty(), uiModels.isNotEmpty())) {
                        UpdatesContentState.Loading -> updatesLoadingSkeleton()
                        UpdatesContentState.Empty -> item(key = "updates-empty") {
                            ShellEmpty(
                                "No chapter updates",
                                "New chapters from your library appear here. Pull down or tap the refresh action to check now.",
                            )
                        }
                        UpdatesContentState.Content -> {
                            updatesLastUpdatedItem(lastUpdated)
                            updatesUiItems(
                                uiModels = uiModels,
                                expandedState = state.expandedState,
                                collapseToggle = collapseToggle,
                                usePanoramaCover = usePanoramaCover,
                                selectionMode = state.selectionMode,
                                preserveReadingPosition = preserveReadingPosition,
                                onUpdateSelected = onUpdateSelected,
                                onClickCover = onClickCover,
                                onClickUpdate = onOpenChapter,
                                onDownloadChapter = onDownloadChapter,
                                updateSwipeStartAction = updateSwipeStartAction,
                                updateSwipeEndAction = updateSwipeEndAction,
                                onUpdateSwipe = onUpdateSwipe,
                            )
                        }
                    }
                }
            },
        )
    }
}

internal fun LazyListScope.updatesLastUpdatedItem(lastUpdated: Long) {
    if (lastUpdated <= 0L) return
    item(key = "updates-last-updated") {
        ShellCaption(
            "Updated ${eu.kanade.presentation.util.relativeTimeSpanString(lastUpdated)}",
            Modifier.padding(start = 32.dp, end = 20.dp, top = 4.dp),
        )
    }
}

internal fun LazyListScope.updatesLoadingSkeleton(rows: Int = 6) {
    item(key = "updates-skeleton-caption") { SkeletonCaption(32.dp, 0.3f) }
    items(
        count = rows,
        key = { "updates-skeleton-$it" },
        contentType = { "skeleton" },
    ) { index ->
        UpdateRowSkeleton(
            shape = groupRowShape(first = index == 0, last = index == rows - 1),
            index = index,
        )
    }
}

/** What the update list does with the chosen chapters. */
@Composable
private fun updatesSelection(
    state: UpdatesScreenModel.State,
    onSelectAll: (Boolean) -> Unit,
    onInvert: () -> Unit,
    onDownload: (List<UpdatesItem>, ChapterDownloadAction) -> Unit,
    onBookmark: (List<UpdatesItem>, Boolean) -> Unit,
    onRead: (List<UpdatesItem>, Boolean) -> Unit,
    onDelete: (List<UpdatesItem>) -> Unit,
): SelectionView? {
    val chosen = state.selected
    if (chosen.isEmpty()) return null
    val allRead = chosen.all { it.update.read }
    val bookmarked = chosen.all { it.update.bookmark }
    val bookmark = SelectionAction(stringResource(MR.strings.tsuzuki_bookmark), TsuzukiIcons.Bookmark) { onBookmark(chosen, true) }
    val noBookmark = SelectionAction(stringResource(MR.strings.tsuzuki_unbookmark), TsuzukiIcons.BookmarkFilled) { onBookmark(chosen, false) }
    return SelectionView(
        count = chosen.size,
        main = if (allRead) {
            SelectionAction(stringResource(MR.strings.tsuzuki_mark_unread), MenuSymbols.EyeOff) { onRead(chosen, false) }
        } else {
            SelectionAction(stringResource(MR.strings.tsuzuki_mark_read), MaterialSymbols.MenuBook) { onRead(chosen, true) }
        },
        beside = listOf(
            if (bookmarked) noBookmark else bookmark,
            SelectionAction(stringResource(MR.strings.action_download), TsuzukiIcons.Download) { onDownload(chosen, ChapterDownloadAction.START) },
        ),
        more = listOf(
            if (allRead) {
                SelectionAction(stringResource(MR.strings.action_mark_as_read), MaterialSymbols.MenuBook) { onRead(chosen, true) }
            } else {
                SelectionAction(stringResource(MR.strings.action_mark_as_unread), MenuSymbols.EyeOff) { onRead(chosen, false) }
            },
            if (bookmarked) bookmark else noBookmark,
            SelectionAction(stringResource(MR.strings.tsuzuki_download_next), TsuzukiIcons.ArrowUp) { onDownload(chosen, ChapterDownloadAction.START_NOW) },
            SelectionAction(stringResource(MR.strings.tsuzuki_delete_downloads), MenuSymbols.Delete, removes = true) { onDelete(chosen) },
        ),
        onSelectAll = { onSelectAll(true) },
        onInvert = onInvert,
        onEnd = { onSelectAll(false) },
    )
}
