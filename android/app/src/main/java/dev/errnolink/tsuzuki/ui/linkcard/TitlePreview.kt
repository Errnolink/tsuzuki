package dev.errnolink.tsuzuki.ui.linkcard

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import cafe.adriel.voyager.navigator.Navigator
import dev.errnolink.tsuzuki.designsystem.ToastHostState
import dev.errnolink.tsuzuki.ui.details.MangaScreen
import dev.errnolink.tsuzuki.ui.motion.TsuzukiScreenTransition
import eu.kanade.presentation.util.Screen
import eu.kanade.presentation.util.isTabletUi
import eu.kanade.tachiyomi.ui.manga.MangaScreenModel
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.library.service.LibraryPreferences

internal class PreviewedTitle(val page: MangaScreenModel.State.Success, val next: Chapter?)

internal val LocalPreviewedTitle = staticCompositionLocalOf<PreviewedTitle?> { null }

/** The title page as the app draws it, to look at: the app's own page takes its place before it can be touched. */
@Composable
internal fun TitlePreview() {
    Navigator(remember { TitlePreviewScreen() }) { TsuzukiScreenTransition(it, Modifier.fillMaxSize()) }
}

internal class TitlePreviewScreen : Screen() {
    @Composable
    override fun Content() {
        val title = LocalPreviewedTitle.current ?: return
        val source = title.page.source
        MangaScreen(
            state = title.page,
            toasts = remember { ToastHostState() },
            nextUpdate = title.page.manga.expectedNextUpdate,
            isTabletUi = isTabletUi(),
            chapterSwipeStartAction = LibraryPreferences.ChapterSwipeAction.Disabled,
            chapterSwipeEndAction = LibraryPreferences.ChapterSwipeAction.Disabled,
            navigateUp = {},
            onChapterClicked = {},
            onDownloadChapter = { _, _ -> },
            onAddToLibraryClicked = {},
            onWebViewClicked = {},
            onWebViewLongClicked = {},
            onTrackingClicked = {},
            onTagSearch = {},
            onFilterButtonClicked = {},
            onRefresh = {},
            onContinueReading = {},
            continueChapter = title.next,
            onSearch = { _, _ -> },
            onCoverClicked = {},
            onShareClicked = {},
            onDownloadActionClicked = {},
            onEditFetchIntervalClicked = null,
            onMigrateClicked = null,
            onMetadataViewerClicked = {},
            onEditInfoClicked = {},
            onRecommendClicked = {},
            onMergedSettingsClicked = {},
            onMergeClicked = {},
            onMergeWithAnotherClicked = {},
            onMultiBookmarkClicked = { _, _ -> },
            onMultiMarkAsReadClicked = { _, _ -> },
            onMarkPreviousAsReadClicked = {},
            onMultiDeleteClicked = {},
            onChapterSwipe = { _, _ -> },
            onChapterSelected = { _, _, _ -> },
            onAllChapterSelected = {},
            onInvertSelection = {},
            getMangaState = { manga -> produceState(manga, manga) { value = manga } },
            onClickSourceSettingsClicked = null,
            onClearManga = {},
            onOpenMangaFolder = null,
            onRelatedMangasScreenClick = {},
            onRelatedMangaClick = {},
            onRelatedMangaLongClick = {},
            librarySearch = {},
            onSourceClick = {},
            coverRatio = remember(source) { mutableFloatStateOf(1f) },
            onDownloadAllClicked = {},
            onRemoveDownloadsClicked = {},
        )
    }
}
