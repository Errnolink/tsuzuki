package tachiyomi.data.history

import kotlinx.coroutines.flow.Flow
import logcat.LogPriority
import tachiyomi.core.common.util.lang.toLong
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.history.model.History
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.merge.MergeUseSwitch

class HistoryRepositoryImpl(
    private val handler: DatabaseHandler,
) : HistoryRepository {

    override fun getHistory(
        query: String,
        // KMK -->
        unfinishedManga: Boolean?,
        unfinishedChapter: Boolean?,
        nonLibraryEntries: Boolean?,
        // KMK <--
    ): Flow<List<HistoryWithRelations>> {
        return handler.subscribeToList {
            if (MergeUseSwitch.enabled) {
                merge_libraryQueries.historyConverted(
                    Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                    Manga.CHAPTER_SHOW_BOOKMARKED,
                    unfinishedManga?.toLong(),
                    unfinishedChapter,
                    nonLibraryEntries,
                    query,
                    HistoryMapper::mapHistoryWithRelations,
                )
            } else {
                historyViewQueries.history(
                    // KMK -->
                    Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                    Manga.CHAPTER_SHOW_BOOKMARKED,
                    unfinishedManga?.toLong(),
                    unfinishedChapter,
                    nonLibraryEntries,
                    // KMK <--
                    query,
                    HistoryMapper::mapHistoryWithRelations,
                )
            }
        }
    }

    override fun getRecentHistory(
        query: String,
        unfinishedManga: Boolean?,
        unfinishedChapter: Boolean?,
        nonLibraryEntries: Boolean?,
        limit: Long,
    ): Flow<List<HistoryWithRelations>> {
        return handler.subscribeToList {
            if (MergeUseSwitch.enabled) {
                merge_libraryQueries.getRecentHistoryConverted(
                    Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                    Manga.CHAPTER_SHOW_BOOKMARKED,
                    unfinishedManga?.toLong(),
                    unfinishedChapter,
                    nonLibraryEntries,
                    query,
                    limit,
                    HistoryMapper::mapHistoryWithRelations,
                )
            } else {
                historyViewQueries.getRecentHistory(
                    Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                    Manga.CHAPTER_SHOW_BOOKMARKED,
                    unfinishedManga?.toLong(),
                    unfinishedChapter,
                    nonLibraryEntries,
                    query,
                    limit,
                    HistoryMapper::mapHistoryWithRelations,
                )
            }
        }
    }

    override fun getLatestHistoryByMangaIds(mangaIds: Collection<Long>): Flow<List<HistoryWithRelations>> {
        return handler.subscribeToList {
            if (MergeUseSwitch.enabled) {
                merge_libraryQueries.getLatestHistoryByMangaIdsConverted(
                    Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                    Manga.CHAPTER_SHOW_BOOKMARKED,
                    mangaIds,
                    HistoryMapper::mapHistoryWithRelations,
                )
            } else {
                historyViewQueries.getLatestHistoryByMangaIds(
                    Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                    Manga.CHAPTER_SHOW_BOOKMARKED,
                    mangaIds,
                    HistoryMapper::mapHistoryWithRelations,
                )
            }
        }
    }

    override fun subscribeToLastHistory(): Flow<HistoryWithRelations?> {
        return handler.subscribeToOneOrNull {
            if (MergeUseSwitch.enabled) {
                merge_libraryQueries.getLatestHistoryConverted(
                    Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                    Manga.CHAPTER_SHOW_BOOKMARKED,
                    HistoryMapper::mapHistoryWithRelations,
                )
            } else {
                historyViewQueries.getLatestHistory(
                    Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                    Manga.CHAPTER_SHOW_BOOKMARKED,
                    HistoryMapper::mapHistoryWithRelations,
                )
            }
        }
    }

    override suspend fun getLastHistory(): HistoryWithRelations? {
        return handler.awaitOneOrNull {
            if (MergeUseSwitch.enabled) {
                merge_libraryQueries.getLatestHistoryConverted(
                    Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                    Manga.CHAPTER_SHOW_BOOKMARKED,
                    HistoryMapper::mapHistoryWithRelations,
                )
            } else {
                historyViewQueries.getLatestHistory(
                    Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                    Manga.CHAPTER_SHOW_BOOKMARKED,
                    HistoryMapper::mapHistoryWithRelations,
                )
            }
        }
    }

    override suspend fun getTotalReadDuration(): Long {
        return handler.awaitOne { historyQueries.getReadDuration() }
    }

    override suspend fun getHistoryByMangaId(mangaId: Long): List<History> {
        return handler.awaitList { historyQueries.getHistoryByMangaId(mangaId, HistoryMapper::mapHistory) }
    }

    // KMK -->
    override suspend fun resetHistory(historyIds: List<Long>) {
        try {
            historyIds.distinct().chunked(MAX_SQL_VARIABLES).forEach { chunk ->
                handler.await { historyQueries.resetHistoryByIds(chunk) }
            }
            // KMK <--
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
        }
    }

    // KMK -->
    override suspend fun resetHistoryByMangaIds(mangaIds: List<Long>) {
        try {
            mangaIds.distinct().chunked(MAX_SQL_VARIABLES).forEach { chunk ->
                handler.await { historyQueries.resetHistoryByMangaIds(chunk) }
            }
            // KMK <--
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
        }
    }

    override suspend fun deleteAllHistory(): Boolean {
        return try {
            handler.await { historyQueries.removeAllHistory() }
            true
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
            false
        }
    }

    override suspend fun upsertHistory(historyUpdate: HistoryUpdate) {
        try {
            handler.await {
                historyQueries.upsert(
                    historyUpdate.chapterId,
                    historyUpdate.readAt,
                    historyUpdate.sessionReadDuration,
                )
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
        }
    }

    // SY -->
    override suspend fun upsertHistory(historyUpdates: List<HistoryUpdate>) {
        try {
            handler.await(true) {
                historyUpdates.forEach { historyUpdate ->
                    historyQueries.upsert(
                        historyUpdate.chapterId,
                        historyUpdate.readAt,
                        historyUpdate.sessionReadDuration,
                    )
                }
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e)
        }
    }
    // SY <--

    private companion object {
        private const val MAX_SQL_VARIABLES = 900
    }
}
