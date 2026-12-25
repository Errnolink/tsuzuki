package tachiyomi.data.manga

import exh.source.MERGED_SOURCE_ID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.StringListColumnAdapter
import tachiyomi.data.UpdateStrategyColumnAdapter
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.merge.MergeUseSwitch
import java.time.LocalDate
import java.time.ZoneId

class MangaRepositoryImpl(
    private val handler: DatabaseHandler,
) : MangaRepository {

    override suspend fun getMangaById(id: Long): Manga {
        return handler.awaitOne { mangasQueries.getMangaById(id, MangaMapper::mapManga) }
    }

    override suspend fun getMangaByIdAsFlow(id: Long): Flow<Manga> {
        return handler.subscribeToOne { mangasQueries.getMangaById(id, MangaMapper::mapManga) }
    }

    override suspend fun getMangaByUrlAndSourceId(url: String, sourceId: Long): Manga? {
        return handler.awaitOneOrNull {
            mangasQueries.getMangaByUrlAndSource(
                url,
                sourceId,
                MangaMapper::mapManga,
            )
        }
    }

    override fun getMangaByUrlAndSourceIdAsFlow(url: String, sourceId: Long): Flow<Manga?> {
        return handler.subscribeToOneOrNull {
            mangasQueries.getMangaByUrlAndSource(
                url,
                sourceId,
                MangaMapper::mapManga,
            )
        }
    }

    override suspend fun getFavorites(): List<Manga> {
        return handler.awaitList { mangasQueries.getFavorites(MangaMapper::mapManga) }
    }

    override suspend fun getFavoritesByIds(ids: List<Long>): List<Manga> {
        if (ids.isEmpty()) return emptyList()
        return handler.awaitList { mangasQueries.getFavoritesByIds(ids, MangaMapper::mapManga) }
    }

    override fun getFavoritesAsFlow(): Flow<List<Manga>> {
        return handler.subscribeToList(debounceMillis = 300) { mangasQueries.getFavorites(MangaMapper::mapManga) }
            .distinctUntilChanged()
    }

    override suspend fun getReadMangaNotInLibrary(): List<Manga> {
        return handler.awaitList { mangasQueries.getReadMangaNotInLibrary(MangaMapper::mapManga) }
    }

    override suspend fun getLibraryManga(): List<LibraryManga> {
        return if (MergeUseSwitch.enabled) {
            handler.awaitList { merge_libraryQueries.libraryConverted(MangaMapper::mapLibraryManga) }
        } else {
            handler.awaitList { libraryViewQueries.library(MangaMapper::mapLibraryManga) }
        }
    }

    override fun getLibraryMangaAsFlow(): Flow<List<LibraryManga>> {
        return handler.subscribeToList(debounceMillis = 300) {
            if (MergeUseSwitch.enabled) {
                merge_libraryQueries.libraryConverted(MangaMapper::mapLibraryManga)
            } else {
                libraryViewQueries.library(MangaMapper::mapLibraryManga)
            }
        }.distinctUntilChanged()
    }

    override fun getFavoritesBySourceId(sourceId: Long): Flow<List<Manga>> {
        return handler.subscribeToList { mangasQueries.getFavoriteBySourceId(sourceId, MangaMapper::mapManga) }
    }

    override suspend fun getDuplicateLibraryManga(id: Long, title: String): List<MangaWithChapterCount> {
        return handler.awaitList {
            mangasQueries.getDuplicateLibraryManga(id, title, MangaMapper::mapMangaWithChapterCount)
        }
    }

    override suspend fun getUpcomingManga(statuses: Set<Long>): Flow<List<Manga>> {
        val epochMillis = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toEpochSecond() * 1000
        return handler.subscribeToList {
            mangasQueries.getUpcomingManga(epochMillis, statuses, MangaMapper::mapManga)
        }
    }

    override suspend fun resetViewerFlags(): Boolean {
        return try {
            handler.await { mangasQueries.resetViewerFlags() }
            true
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            false
        }
    }

    override suspend fun setMangaCategories(mangaId: Long, categoryIds: List<Long>) {
        handler.await(inTransaction = true) {
            mangas_categoriesQueries.deleteMangaCategoryByMangaId(mangaId)
            categoryIds.map { categoryId ->
                mangas_categoriesQueries.insert(mangaId, categoryId)
            }
        }
    }

    override suspend fun update(update: MangaUpdate): Boolean {
        return try {
            partialUpdate(update)
            true
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            false
        }
    }

    override suspend fun updateAll(mangaUpdates: List<MangaUpdate>): Boolean {
        return try {
            partialUpdate(*mangaUpdates.toTypedArray())
            true
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            false
        }
    }

    override suspend fun insertNetworkManga(
        manga: List<Manga>,
        // KMK -->
        updateInfo: Boolean,
        // KMK <--
    ): List<Manga> {
        if (manga.isEmpty()) return emptyList()
        val resolvedOwners: Map<Pair<Long, String>, Manga> = if (MergeUseSwitch.enabled) {
            handler.await {
                buildMap {
                    manga.groupBy { it.source }.forEach { (source, items) ->
                        for (chunk in items.map { it.url }.distinct().chunked(500)) {
                            merge_libraryQueries.liveOwnerMangasBySourceAndUrls(
                                source = source,
                                urls = chunk,
                                mapper = MangaMapper::mapOriginOwnerManga,
                            ).executeAsList().forEach { (originUrl, owner) ->
                                putIfAbsent(source to originUrl, owner)
                            }
                        }
                    }
                }
            }
        } else {
            emptyMap()
        }

        if (!updateInfo) {
            val unmatched = manga.filter { (it.source to it.url) !in resolvedOwners }
            val existingByKey = if (unmatched.isEmpty()) {
                emptyMap()
            } else {
                handler.await {
                    buildMap {
                        unmatched.groupBy { it.source }.forEach { (source, items) ->
                            for (chunk in items.map { it.url }.distinct().chunked(500)) {
                                mangasQueries.getMangasBySourceAndUrls(source, chunk, MangaMapper::mapManga)
                                    .executeAsList()
                                    .forEach { row -> putIfAbsent(row.source to row.url, row) }
                            }
                        }
                    }
                }
            }
            val existing = manga.map { resolvedOwners[it.source to it.url] ?: existingByKey[it.source to it.url] }
            val missing = manga.filterIndexed { index, _ -> existing[index] == null }
            if (missing.isEmpty()) return existing.map { it!! }
            val inserted = insertNetworkMangaRows(missing, updateInfo).iterator()
            return existing.map { it ?: inserted.next() }
        }
        if (resolvedOwners.isEmpty()) {
            return insertNetworkMangaRows(manga, updateInfo)
        }
        val toInsert = manga.filter { (it.source to it.url) !in resolvedOwners }
        val inserted = if (toInsert.isEmpty()) {
            emptyList<Manga>().iterator()
        } else {
            insertNetworkMangaRows(toInsert, updateInfo).iterator()
        }
        return manga.map { resolvedOwners[it.source to it.url] ?: inserted.next() }
    }

    private suspend fun insertNetworkMangaRows(manga: List<Manga>, updateInfo: Boolean): List<Manga> {
        return handler.await(inTransaction = true) {
            manga.map {
                mangasQueries.insertNetworkManga(
                    source = it.source,
                    url = it.url,
                    // SY -->
                    title = it.ogTitle,
                    artist = it.ogArtist,
                    author = it.ogAuthor,
                    thumbnailUrl = it.ogThumbnailUrl,
                    description = it.ogDescription,
                    genre = it.ogGenre,
                    status = it.ogStatus,
                    // SY <--
                    favorite = it.favorite,
                    lastUpdate = it.lastUpdate,
                    nextUpdate = it.nextUpdate,
                    calculateInterval = it.fetchInterval.toLong(),
                    initialized = it.initialized,
                    viewerFlags = it.viewerFlags,
                    chapterFlags = it.chapterFlags,
                    coverLastModified = it.coverLastModified,
                    dateAdded = it.dateAdded,
                    updateStrategy = it.updateStrategy,
                    version = it.version,
                    memo = it.memo,
                    // SY -->
                    updateTitle = it.ogTitle.isNotBlank(),
                    updateCover = !it.ogThumbnailUrl.isNullOrBlank(),
                    // SY <--
                    updateDetails = it.initialized,
                    // KMK -->
                    updateInfo = updateInfo,
                    // KMK <--
                    mapper = MangaMapper::mapManga,
                )
                    .executeAsOne()
            }
        }
    }

    private suspend fun partialUpdate(vararg mangaUpdates: MangaUpdate) {
        handler.await(inTransaction = true) {
            mangaUpdates.forEach { value ->
                // Browse, bulk-add and follows can all hold a stale copy of a now-merged child.
                val owned = value.favorite == true && (
                    mergedQueries.activeParent(value.id).executeAsOneOrNull() != null ||
                        (MergeUseSwitch.enabled && merge_libraryQueries.liveOriginOwnerOfMangaRow(value.id).executeAsOneOrNull() != null)
                    )
                mangasQueries.update(
                    source = value.source,
                    url = value.url,
                    artist = value.artist,
                    author = value.author,
                    description = value.description,
                    genre = value.genre?.let(StringListColumnAdapter::encode),
                    title = value.title,
                    status = value.status,
                    thumbnailUrl = value.thumbnailUrl,
                    favorite = if (owned) false else value.favorite,
                    lastUpdate = value.lastUpdate,
                    nextUpdate = value.nextUpdate,
                    calculateInterval = value.fetchInterval?.toLong(),
                    initialized = value.initialized,
                    viewer = value.viewerFlags,
                    chapterFlags = value.chapterFlags,
                    coverLastModified = value.coverLastModified,
                    dateAdded = if (owned) null else value.dateAdded,
                    mangaId = value.id,
                    updateStrategy = value.updateStrategy?.let(UpdateStrategyColumnAdapter::encode),
                    version = value.version,
                    isSyncing = 0,
                    notes = value.notes,
                    memo = value.memo?.let(MemoColumnAdapter::encode),
                )
            }
        }
    }

    // SY -->
    override suspend fun getMangaBySourceId(sourceId: Long): List<Manga> {
        return handler.awaitList { mangasQueries.getBySource(sourceId, MangaMapper::mapManga) }
    }

    override suspend fun getAll(): List<Manga> {
        return handler.awaitList { mangasQueries.getAll(MangaMapper::mapManga) }
    }

    override suspend fun deleteManga(mangaId: Long) {
        // KMK -->
        val manga = handler.awaitOneOrNull { mangasQueries.getMangaById(mangaId, MangaMapper::mapManga) }
        if (manga?.source == MERGED_SOURCE_ID) {
            // Archive the aggregate instead of deleting it: drop its references,
            // unfavorite it and bump version/time so sync can export the
            // dissolution. A non-favorite aggregate never shows in library/updates.
            handler.await(inTransaction = true) {
                mergedQueries.deleteByMergeId(mangaId)
                mangasQueries.archiveMerged(mangaId)
            }
            return
        }
        // KMK <--
        handler.await { mangasQueries.deleteById(mangaId) }
    }

    override suspend fun getReadMangaNotInLibraryView(): List<LibraryManga> {
        return if (MergeUseSwitch.enabled) {
            handler.awaitList { merge_libraryQueries.readMangaNonLibraryConverted(MangaMapper::mapLibraryManga) }
        } else {
            handler.awaitList { libraryViewQueries.readMangaNonLibrary(MangaMapper::mapLibraryManga) }
        }
    }
    // SY <--
}
