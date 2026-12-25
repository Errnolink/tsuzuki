package dev.errnolink.tsuzuki.ui.feed

import dev.errnolink.tsuzuki.data.merge.use.isMergeUseEnabled
import eu.kanade.presentation.manga.components.ChapterDownloadAction
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.model.Download
import exh.source.MERGED_SOURCE_ID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MergeOriginRepository
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The stored chapters behind [items]. Those of a merged title are stored under its sources. */
internal suspend fun ChapterRepository.feedChapters(manga: Manga, items: List<FeedChapterItem>): List<Chapter> {
    val ids = items.mapNotNullTo(HashSet()) { it.chapterId }
    // Only a chapter that isn't stored yet is known by its address alone, which two sources can share
    val urls = items.mapNotNullTo(HashSet()) { item -> item.chapterUrl.takeIf { item.chapterId == null } }
    val originRepo = if (isMergeUseEnabled()) runCatching { Injekt.get<MergeOriginRepository>() }.getOrNull() else null
    val stored = when {
        manga.source == MERGED_SOURCE_ID -> getMergedChapterByMangaId(manga.id)
        originRepo != null && originRepo.isConverted(manga.id) -> originRepo.getChaptersByConvertedMangaId(manga.id, applyFilter = false)
        else -> getChapterByMangaId(manga.id)
    }
    return stored.filter { it.id in ids || it.url in urls }.distinctBy { it.id }
}

internal class FeedDownloads(
    val manga: Manga,
    val chapters: List<Chapter>,
    val next: Chapter?,
    private val manager: DownloadManager,
    private val sources: SourceManager,
    private val scope: CoroutineScope,
) {
    private val byId = chapters.associateBy { it.id }
    private val byUrl = chapters.associateBy { it.url }
    val availability = combine(manager.queueState, Injekt.get<DownloadCache>().changes.onStart { emit(Unit) }) { queue, _ ->
        val queued = queue.filter { it.chapter.id in byId }.associateBy { it.chapter.id }
        Availability(queued, manager.getDownloadedChapterIds(chapters, manga))
    }.flowOn(Dispatchers.IO)

    data class Availability(val queued: Map<Long, Download>, val saved: Set<Long>)

    fun chapter(item: FeedChapterItem): Chapter? = if (item.chapterId != null) byId[item.chapterId] else byUrl[item.chapterUrl]

    fun act(chapter: Chapter, action: ChapterDownloadAction) {
        scope.launchIO {
            when (action) {
                ChapterDownloadAction.START -> manager.downloadChapters(manga, listOf(chapter))
                ChapterDownloadAction.START_NOW -> manager.startDownloadNow(chapter.id)
                ChapterDownloadAction.CANCEL -> manager.getQueuedDownloadOrNull(chapter.id)?.let { manager.cancelQueuedDownloads(listOf(it)) }
                ChapterDownloadAction.DELETE -> manager.deleteChapters(
                    listOf(chapter),
                    manga,
                    sources.getOrStub(manga.source),
                    ignoreCategoryExclusion = true,
                )
            }
        }
    }
}
