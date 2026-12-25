package dev.errnolink.tsuzuki.ui.reader

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.BookOpen
import dev.errnolink.tsuzuki.designsystem.TsuzukiButton
import dev.errnolink.tsuzuki.designsystem.TsuzukiButtonSize
import dev.errnolink.tsuzuki.designsystem.TsuzukiButtonVariant
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import dev.errnolink.tsuzuki.ui.reader.stage.ChapterCard
import dev.errnolink.tsuzuki.ui.reader.stage.InStageCard
import dev.errnolink.tsuzuki.ui.reader.stage.StageCard
import eu.kanade.presentation.manga.components.ChapterDownloadAction
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.ui.reader.chapter.ReaderChapterItem
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.source.local.isLocal

@Composable
internal fun ChapterListSheetCurrent(
    visible: Boolean = true,
    onDismissRequest: () -> Unit,
    chapters: ImmutableList<ReaderChapterItem>,
    onClickChapter: (Chapter) -> Unit,
    onBookmark: (Chapter) -> Unit,
    onDownloadAction: ((Chapter, ChapterDownloadAction) -> Unit)? = null,
) {
    // The list opens at the chapter being read, so another chapter needs a list of its own.
    val open = remember(chapters) { chapters.firstOrNull { it.isCurrent }?.chapter?.id }
    InStageCard(StageCard.Chapters, visible, onDismissRequest, ahead = chapters.isNotEmpty(), version = open) {
        ChapterCard(chapters, onDismissRequest, onClickChapter, onBookmark, onDownloadAction)
    }
}

/** The order the title page shows them in. */
internal fun List<ReaderChapterItem>.asListed(): List<ReaderChapterItem> =
    if (firstOrNull()?.manga?.sortDescending() == true) asReversed() else this

/** Who translated the chapter, if the source knows. */
internal fun ReaderChapterItem.groupName(): String? =
    chapter.scanlator?.trim()?.takeIf { it.isNotEmpty() && !it.equals("Unknown", ignoreCase = true) }

/** Whether the chapter is on the device, and how much of it while it is on its way. */
@Composable
internal fun rememberReaderDownload(item: ReaderChapterItem, queue: List<Download>, manager: DownloadManager): Pair<Download.State, Int> {
    val chapter = item.chapter
    val active = queue.find { it.chapter.id == chapter.id }
    val progress = active?.let {
        remember(chapter.id) { manager.progressFlow().filter { it.chapter.id == chapter.id }.map { it.progress } }.collectAsState(0).value
    } ?: 0
    val downloaded = item.manga.isLocal() || manager.isChapterDownloaded(chapter.name, chapter.scanlator, chapter.url, item.manga.ogTitle, item.manga.source)
    return (active?.status ?: if (downloaded) Download.State.DOWNLOADED else Download.State.NOT_DOWNLOADED) to progress
}

/** Fades out what scrolls away at the top. */
internal fun Modifier.fadedTop(list: LazyListState): Modifier = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
    drawContent()
    if (list.canScrollBackward) {
        val fade = 16.dp.toPx().coerceAtMost(size.height)
        drawRect(
            brush = Brush.verticalGradient(0f to Color.Transparent, 1f to Color.Black, startY = 0f, endY = fade),
            size = Size(size.width, fade),
            blendMode = BlendMode.DstIn,
        )
    }
}

/** Leads back to the open chapter once it is scrolled out of sight. */
@Composable
internal fun BackToCurrent(list: LazyListState, chapters: List<ReaderChapterItem>, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    val index = chapters.indexOfFirst { it.isCurrent }
    val key = chapters.getOrNull(index)?.chapter?.id
    val away by remember(list, key) { derivedStateOf { key != null && list.layoutInfo.visibleItemsInfo.none { it.key == key } } }
    androidx.compose.animation.AnimatedVisibility(
        visible = away,
        modifier = modifier,
        enter = androidx.compose.animation.fadeIn(),
        exit = androidx.compose.animation.fadeOut(),
    ) {
        TsuzukiButton(
            label = stringResource(MR.strings.transition_current).removeSuffix(":"),
            onClick = { scope.launch { list.animateScrollToItem(chapterListInitialScroll(index, chapters.size)) } },
            size = TsuzukiButtonSize.Xs,
            variant = TsuzukiButtonVariant.Container,
            icon = { Icon(TsuzukiIcons.BookOpen, null, Modifier.size(14.dp)) },
            minWidth = 0.dp,
        )
    }
}
