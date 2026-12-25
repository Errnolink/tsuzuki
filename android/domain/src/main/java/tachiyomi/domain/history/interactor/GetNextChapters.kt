package tachiyomi.domain.history.interactor

import dev.errnolink.tsuzuki.domain.newestVersion
import exh.source.MERGED_SOURCE_ID
import exh.source.isEhBasedManga
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.GetMergedChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.service.getChapterSort
import tachiyomi.domain.chapter.service.resolveMergedChapter
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.repository.MergeOriginRepository
import tachiyomi.domain.merge.MergeUseSwitch
import kotlin.math.max

class GetNextChapters(
    private val getChaptersByMangaId: GetChaptersByMangaId,
    // SY -->
    private val getMergedChaptersByMangaId: GetMergedChaptersByMangaId,
    // SY <--
    private val getManga: GetManga,
    private val historyRepository: HistoryRepository,
    private val mergeOriginRepository: MergeOriginRepository? = null,
) {

    suspend fun await(onlyUnread: Boolean = true): List<Chapter> {
        val history = historyRepository.getLastHistory() ?: return emptyList()
        return await(history.mangaId, history.chapterId, onlyUnread)
    }

    suspend fun await(mangaId: Long, onlyUnread: Boolean = true): List<Chapter> {
        val resolvedId = if (MergeUseSwitch.enabled) {
            mergeOriginRepository?.currentMangaId(mangaId) ?: mangaId
        } else {
            mangaId
        }
        val manga = getManga.await(resolvedId) ?: return emptyList()

        // SY -->
        if (manga.source == MERGED_SOURCE_ID ||
            (MergeUseSwitch.enabled && mergeOriginRepository?.isConverted(resolvedId) == true)
        ) {
            val chapters = getMergedChaptersByMangaId.await(resolvedId, applyFilter = true)
                .sortedWith(getChapterSort(manga, sortDescending = false))

            return if (onlyUnread) {
                chapters.filterNot { it.read }
            } else {
                chapters
            }
        }
        // SY <--

        val chapters = getChaptersByMangaId.await(resolvedId, applyFilter = true)
            .sortedWith(getChapterSort(manga, sortDescending = false))

        return if (onlyUnread) {
            // SY -->
            if (manga.isEhBasedManga()) return listOfNotNull(chapters.newestVersion()?.takeUnless { it.read })
            // SY <--
            chapters.filterNot { it.read }
        } else {
            chapters
        }
    }

    suspend fun await(
        mangaId: Long,
        fromChapterId: Long,
        onlyUnread: Boolean = true,
    ): List<Chapter> {
        val resolvedId = if (MergeUseSwitch.enabled) {
            mergeOriginRepository?.currentMangaId(mangaId) ?: mangaId
        } else {
            mangaId
        }
        val chapters = await(resolvedId, onlyUnread)
        val currChapterIndex = chapters.indexOfFirst { it.id == fromChapterId }
        if (currChapterIndex < 0 && MergeUseSwitch.enabled && mergeOriginRepository?.isConverted(resolvedId) == true) {
            val allActive = getMergedChaptersByMangaId.await(resolvedId, dedupe = false, applyFilter = false)
            val actual = allActive.firstOrNull { it.id == fromChapterId }
            if (actual != null) {
                val resolved = resolveMergedChapter(fromChapterId, chapters, allActive)
                val resolvedIdx = resolved?.let { r -> chapters.indexOfFirst { it.id == r.id } } ?: -1
                val tail = if (resolvedIdx >= 0) chapters.drop(resolvedIdx + 1) else emptyList()
                return if (!actual.read) {
                    listOf(actual) + tail
                } else {
                    tail
                }
            }
        }
        val nextChapters = chapters.subList(max(0, currChapterIndex), chapters.size)

        if (onlyUnread) {
            return nextChapters
        }

        // The "next chapter" is either:
        // - The current chapter if it isn't completely read
        // - The chapters after the current chapter if the current one is completely read
        val fromChapter = chapters.getOrNull(currChapterIndex)
        return if (fromChapter != null && !fromChapter.read) {
            nextChapters
        } else {
            nextChapters.drop(1)
        }
    }
}
