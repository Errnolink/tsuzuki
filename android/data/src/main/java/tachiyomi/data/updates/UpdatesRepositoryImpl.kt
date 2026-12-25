package tachiyomi.data.updates

import kotlinx.coroutines.flow.Flow
import tachiyomi.core.common.util.lang.toLong
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.domain.merge.MergeUseSwitch
import tachiyomi.domain.updates.model.UpdatesWithRelations
import tachiyomi.domain.updates.repository.UpdatesRepository

class UpdatesRepositoryImpl(
    private val databaseHandler: DatabaseHandler,
) : UpdatesRepository {

    override suspend fun awaitFeedChapterIds(
        after: Long,
        query: String,
        hideExcludedScanlators: Boolean,
    ): List<Long> {
        val search = query.trim()
        val rows = if (MergeUseSwitch.enabled) {
            databaseHandler.awaitList {
                merge_libraryQueries.getFeedChapterIdsConverted(after, hideExcludedScanlators.toLong()) { chapterId, mangaId, mangaTitle ->
                    Triple(chapterId, mangaId, mangaTitle)
                }
            }
        } else {
            databaseHandler.awaitList {
                updatesViewQueries.getFeedChapterIds(after, hideExcludedScanlators.toLong()) { chapterId, mangaId, mangaTitle ->
                    Triple(chapterId, mangaId, mangaTitle)
                }
            }
        }
        // A chapter can appear under multiple parents. Match the displayed title
        // before deduplication; SQLite LIKE treats % and _ as wildcards.
        return buildSet<Long> {
            for ((chapterId, mangaId, mangaTitle) in rows) {
                if (search.isEmpty() ||
                    UpdatesWithRelations.displayTitle(mangaId, mangaTitle).contains(search, ignoreCase = true)
                ) {
                    add(chapterId)
                }
            }
        }.toList()
    }

    override suspend fun awaitWithRead(
        read: Boolean,
        after: Long,
        limit: Long,
    ): List<UpdatesWithRelations> {
        return if (MergeUseSwitch.enabled) {
            databaseHandler.awaitList {
                merge_libraryQueries.getUpdatesByReadStatusConverted(
                    read = read,
                    after = after,
                    limit = limit,
                    mapper = ::mapConvertedUpdatesWithRelations,
                )
            }
        } else {
            databaseHandler.awaitList {
                updatesViewQueries.getUpdatesByReadStatus(
                    read = read,
                    after = after,
                    limit = limit,
                    mapper = ::mapUpdatesWithRelations,
                )
            }
        }
    }

    override fun subscribeAll(
        after: Long,
        limit: Long,
        unread: Boolean?,
        started: Boolean?,
        bookmarked: Boolean?,
        hideExcludedScanlators: Boolean,
    ): Flow<List<UpdatesWithRelations>> {
        return databaseHandler.subscribeToList {
            if (MergeUseSwitch.enabled) {
                merge_libraryQueries.getRecentUpdatesWithFiltersConverted(
                    after = after,
                    limit = limit,
                    // invert because unread in Kotlin -> read column in SQL
                    read = unread?.let { !it },
                    started = started?.toLong(),
                    bookmarked = bookmarked,
                    hideExcludedScanlators = hideExcludedScanlators.toLong(),
                    mapper = ::mapConvertedUpdatesWithRelations,
                )
            } else {
                updatesViewQueries.getRecentUpdatesWithFilters(
                    after = after,
                    limit = limit,
                    // invert because unread in Kotlin -> read column in SQL
                    read = unread?.let { !it },
                    started = started?.toLong(),
                    bookmarked = bookmarked,
                    hideExcludedScanlators = hideExcludedScanlators.toLong(),
                    mapper = ::mapUpdatesWithRelations,
                )
            }
        }
    }

    override fun subscribeWithRead(
        read: Boolean,
        after: Long,
        limit: Long,
    ): Flow<List<UpdatesWithRelations>> {
        // Debounced like the library flow: the process-lifetime widget subscription
        // re-runs the full updatesView query on every mangas/chapters/history notify,
        // and bursts of notifies would otherwise execute it once per notify
        // (~0.5-1 s of device DB/CPU each). First emission stays immediate.
        return databaseHandler.subscribeToList(debounceMillis = 300) {
            if (MergeUseSwitch.enabled) {
                merge_libraryQueries.getUpdatesByReadStatusConverted(
                    read = read,
                    after = after,
                    limit = limit,
                    mapper = ::mapConvertedUpdatesWithRelations,
                )
            } else {
                updatesViewQueries.getUpdatesByReadStatus(
                    read = read,
                    after = after,
                    limit = limit,
                    mapper = ::mapUpdatesWithRelations,
                )
            }
        }
    }

    private fun mapConvertedUpdatesWithRelations(
        mangaId: Long,
        mangaTitle: String,
        chapterId: Long,
        chapterName: String,
        scanlator: String?,
        chapterUrl: String,
        read: Boolean,
        bookmark: Boolean,
        lastPageRead: Long,
        sourceId: Long,
        favorite: Boolean,
        thumbnailUrl: String?,
        coverLastModified: Long,
        @Suppress("UNUSED_PARAMETER") dateUpload: Long,
        dateFetch: Long,
        @Suppress("UNUSED_PARAMETER") excludedScanlator: String?,
        mangaSourceId: Long,
    ): UpdatesWithRelations = UpdatesWithRelations(
        mangaId = mangaId,
        ogMangaTitle = mangaTitle,
        chapterId = chapterId,
        chapterName = chapterName,
        scanlator = scanlator,
        chapterUrl = chapterUrl,
        read = read,
        bookmark = bookmark,
        lastPageRead = lastPageRead,
        sourceId = sourceId,
        dateFetch = dateFetch,
        coverData = MangaCover(
            mangaId = mangaId,
            sourceId = mangaSourceId,
            isMangaFavorite = favorite,
            ogUrl = thumbnailUrl,
            lastModified = coverLastModified,
        ),
    )

    private fun mapUpdatesWithRelations(
        mangaId: Long,
        mangaTitle: String,
        chapterId: Long,
        chapterName: String,
        scanlator: String?,
        chapterUrl: String,
        read: Boolean,
        bookmark: Boolean,
        lastPageRead: Long,
        sourceId: Long,
        favorite: Boolean,
        thumbnailUrl: String?,
        coverLastModified: Long,
        @Suppress("UNUSED_PARAMETER") dateUpload: Long,
        dateFetch: Long,
        excludedScanlator: String?,
    ): UpdatesWithRelations = UpdatesWithRelations(
        mangaId = mangaId,
        // SY -->
        ogMangaTitle = mangaTitle,
        // SY <--
        chapterId = chapterId,
        chapterName = chapterName,
        scanlator = scanlator,
        chapterUrl = chapterUrl,
        read = read,
        bookmark = bookmark,
        lastPageRead = lastPageRead,
        sourceId = sourceId,
        dateFetch = dateFetch,
        coverData = MangaCover(
            mangaId = mangaId,
            sourceId = sourceId,
            isMangaFavorite = favorite,
            ogUrl = thumbnailUrl,
            lastModified = coverLastModified,
        ),
    )
}
