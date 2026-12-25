package dev.errnolink.tsuzuki.ui.reader.stage

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.MaterialSymbols
import dev.errnolink.tsuzuki.designsystem.SearchField
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.groupRowShape
import dev.errnolink.tsuzuki.designsystem.tsuzukiFlingBehavior
import dev.errnolink.tsuzuki.ui.details.ChapterLabel
import dev.errnolink.tsuzuki.ui.details.MangaChapterListItem
import dev.errnolink.tsuzuki.ui.details.chapterRowStrings
import dev.errnolink.tsuzuki.ui.details.chapterRowTitle
import dev.errnolink.tsuzuki.ui.details.rememberChapterDateFormatter
import dev.errnolink.tsuzuki.ui.reader.BackToCurrent
import dev.errnolink.tsuzuki.ui.reader.asListed
import dev.errnolink.tsuzuki.ui.reader.chapterListInitialScroll
import dev.errnolink.tsuzuki.ui.reader.fadedTop
import dev.errnolink.tsuzuki.ui.reader.groupName
import dev.errnolink.tsuzuki.ui.reader.rememberReaderDownload
import eu.kanade.presentation.manga.components.ChapterDownloadAction
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.ui.reader.chapter.ReaderChapterItem
import kotlinx.collections.immutable.ImmutableList
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

internal const val ChapterCardTag = "reader chapters"

/** The chapters as the title page lists them, opened at the one being read. */
@Composable
internal fun ChapterCard(
    chapters: ImmutableList<ReaderChapterItem>,
    onDismissRequest: () -> Unit,
    onClickChapter: (Chapter) -> Unit,
    onBookmark: (Chapter) -> Unit,
    onDownloadAction: ((Chapter, ChapterDownloadAction) -> Unit)?,
) {
    val listed = remember(chapters) { chapters.asListed() }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val shown = remember(listed, query) { if (query.isBlank()) listed else listed.filter { it.chapter.name.contains(query.trim(), ignoreCase = true) } }
    val current = shown.indexOfFirst { it.isCurrent }
    val list = rememberLazyListState(chapterListInitialScroll(current, shown.size))
    // Who translated a chapter only tells chapters apart where there is more than one group.
    val oneGroup = remember(listed) { listed.distinctBy { it.groupName() }.size <= 1 }
    fun stopSearch() {
        searching = false
        query = ""
    }
    BackHandler(searching) { stopSearch() }
    val inset = LocalCardInset.current

    Column(Modifier.fillMaxWidth().testTag(ChapterCardTag)) {
        if (searching) {
            val focus = remember { FocusRequester() }
            LaunchedEffect(focus) { focus.requestFocus() }
            SearchField(
                value = query,
                onValueChange = { query = it },
                onSearch = {},
                placeholder = stringResource(MR.strings.tsuzuki_search_chapters),
                focusRequester = focus,
                onClose = ::stopSearch,
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 8.dp),
            )
        } else {
            Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 24.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TsuzukiText(
                    stringResource(MR.strings.chapters),
                    Modifier.weight(1f).semantics { heading() },
                    TsuzukiTheme.typography.headline.copy(fontWeight = FontWeight.Bold),
                )
                HeaderButton(stringResource(MR.strings.tsuzuki_search_chapters), MaterialSymbols.Search) { searching = true }
                HeaderButton(stringResource(MR.strings.action_close), MaterialSymbols.Close, onDismissRequest)
            }
        }
        if (shown.isEmpty()) {
            TsuzukiText(
                stringResource(if (listed.isEmpty()) MR.strings.tsuzuki_no_chapters else MR.strings.tsuzuki_no_matches),
                Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 28.dp + inset),
                TsuzukiTheme.typography.subhead,
                TsuzukiTheme.colors.secondary,
            )
            return@Column
        }
        Box(Modifier.fillMaxWidth().weight(1f, fill = false)) {
            LazyColumn(
                state = list,
                flingBehavior = tsuzukiFlingBehavior(),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 12.dp + inset),
                modifier = Modifier.fillMaxWidth().fadedTop(list),
            ) {
                itemsIndexed(shown, key = { _, item -> item.chapter.id }, contentType = { _, _ -> "chapter" }) { index, item ->
                    ChapterRow(item, index == 0, index == shown.lastIndex, oneGroup, onClickChapter, onBookmark, onDownloadAction)
                }
            }
            BackToCurrent(list, shown, Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp + inset))
        }
    }
}

@Composable
private fun ChapterRow(
    item: ReaderChapterItem,
    first: Boolean,
    last: Boolean,
    oneGroup: Boolean,
    onClickChapter: (Chapter) -> Unit,
    onBookmark: (Chapter) -> Unit,
    onDownloadAction: ((Chapter, ChapterDownloadAction) -> Unit)?,
) {
    val chapter = item.chapter
    val haptics = TsuzukiTheme.haptics
    val byNumber = item.manga.displayMode == Manga.CHAPTER_DISPLAY_NUMBER
    val dates = rememberChapterDateFormatter()
    val downloads = remember { Injekt.get<DownloadManager>() }
    val queue by downloads.queueState.collectAsState()
    val (download, progress) = rememberReaderDownload(item, queue, downloads)
    // Dimmed means done with, and the open chapter is not.
    val read = chapter.read && !item.isCurrent
    MangaChapterListItem(
        shape = groupRowShape(first, last),
        numbered = ChapterLabel.splitNumber(chapter.name, chapter.chapterNumber, byNumber),
        title = chapterRowTitle(chapter.name, chapter.chapterNumber, byNumber, chapterRowStrings()),
        date = chapter.dateUpload.takeIf { it > 0L }?.let { dates.format(it) },
        lastPageRead = chapter.lastPageRead.takeIf { it > 0L && !chapter.read },
        pageTotal = null,
        scanlator = item.groupName().takeUnless { oneGroup },
        sourceName = null,
        read = read,
        bookmark = chapter.bookmark,
        selected = false,
        downloadIndicatorEnabled = onDownloadAction != null,
        showDownload = onDownloadAction != null,
        downloadStateProvider = { download },
        downloadProgressProvider = { progress },
        chapterSwipeStartAction = LibraryPreferences.ChapterSwipeAction.ToggleBookmark,
        chapterSwipeEndAction = LibraryPreferences.ChapterSwipeAction.ToggleBookmark,
        onLongClick = { onBookmark(chapter) },
        onClick = { haptics.chapterArm(); onClickChapter(chapter) },
        onDownloadClick = onDownloadAction?.let { act -> { act(chapter, it) } },
        onChapterSwipe = { onBookmark(chapter) },
        isCurrent = item.isCurrent,
    )
}

@Composable
private fun HeaderButton(label: String, icon: ImageVector, onClick: () -> Unit) {
    Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(StageIcon), tint = TsuzukiTheme.colors.text)
    }
}
