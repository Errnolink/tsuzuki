package tachiyomi.data.manga

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import tachiyomi.core.common.util.lang.toLong
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.chapter.ChapterMapper
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.ConvertedMergeInfo
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MergeOrigin
import tachiyomi.domain.manga.model.isOriginRemoved
import tachiyomi.domain.manga.repository.MergeOriginRepository
import tachiyomi.domain.merge.MergeUseSwitch

class MergeOriginRepositoryImpl(
    private val handler: DatabaseHandler,
) : MergeOriginRepository {

    override suspend fun isConverted(mangaId: Long): Boolean {
        if (!MergeUseSwitch.enabled) return false
        return handler.awaitOneOrNull { merge_useQueries.convertedJournalByMangaId(mangaId) } != null
    }

    override suspend fun getConvertedMangaIds(): Set<Long> {
        if (!MergeUseSwitch.enabled) return emptySet()
        return handler.awaitList { merge_useQueries.convertedMangaIds() }.toHashSet()
    }

    override suspend fun getConvertedInfo(mangaId: Long): ConvertedMergeInfo? {
        if (!MergeUseSwitch.enabled) return null
        return handler.await(inTransaction = true) {
            val journal = merge_useQueries.convertedJournalByMangaId(mangaId).executeAsOneOrNull()
                ?: return@await null
            val origins = merge_useQueries.allOriginsByMangaId(mangaId, ::mapOrigin).executeAsList()
            buildConvertedInfo(mangaId, journal.title, origins)
        }
    }

    override suspend fun getConvertedInfos(mangaIds: List<Long>): Map<Long, ConvertedMergeInfo> {
        if (!MergeUseSwitch.enabled || mangaIds.isEmpty()) return emptyMap()
        return handler.await(inTransaction = true) {
            val titles = HashMap<Long, String>()
            val originsByManga = HashMap<Long, MutableList<MergeOrigin>>()
            for (chunk in mangaIds.chunked(QUERY_CHUNK)) {
                merge_useQueries.convertedJournalsByMangaIds(chunk).executeAsList()
                    .forEach { titles[it.manga_id] = it.title }
                merge_useQueries.allOriginsByMangaIds(chunk, ::mapOrigin).executeAsList()
                    .forEach { originsByManga.getOrPut(it.mangaId) { ArrayList() }.add(it) }
            }
            titles.mapValues { (mangaId, title) -> buildConvertedInfo(mangaId, title, originsByManga[mangaId].orEmpty()) }
        }
    }

    override fun subscribeConvertedInfo(mangaId: Long): Flow<ConvertedMergeInfo?> {
        if (!MergeUseSwitch.enabled) return flowOf(null)
        val journalFlow = handler.subscribeToOneOrNull { merge_useQueries.convertedJournalByMangaId(mangaId) }
        val originsFlow = handler.subscribeToList { merge_useQueries.allOriginsByMangaId(mangaId, ::mapOrigin) }
        return combine(journalFlow, originsFlow) { journal, origins ->
            journal?.let { buildConvertedInfo(mangaId, it.title, origins) }
        }
    }

    override suspend fun getOriginById(originId: Long): MergeOrigin? {
        if (!MergeUseSwitch.enabled) return null
        return handler.awaitOneOrNull { merge_useQueries.originById(originId, ::mapOrigin) }
    }

    override suspend fun getActiveOrigins(mangaId: Long): List<MergeOrigin> {
        if (!MergeUseSwitch.enabled) return emptyList()
        return handler.awaitList { merge_useQueries.activeOriginsByMangaId(mangaId, ::mapOrigin) }
    }

    override suspend fun getAllActiveOriginsByMangaId(): Map<Long, List<MergeOrigin>> {
        if (!MergeUseSwitch.enabled) return emptyMap()
        return handler.awaitList { merge_libraryQueries.allActiveOrigins(::mapOrigin) }
            .groupBy { it.mangaId }
    }

    override suspend fun currentMangaId(mangaId: Long): Long {
        if (!MergeUseSwitch.enabled) return mangaId
        return handler.await {
            var id = mangaId
            // A title can move more than once: merged, then attached to another.
            repeat(MAX_MOVES) {
                if (merge_storeQueries.mangasByIds(listOf(id)).executeAsList().isNotEmpty()) return@await id
                id = merge_storeQueries.aliasByLegacyId(id).executeAsList().firstOrNull()?.manga_id ?: return@await mangaId
            }
            id
        }
    }

    override suspend fun getLiveOriginByKey(source: Long, url: String): MergeOrigin? {
        if (!MergeUseSwitch.enabled) return null
        return handler.awaitOneOrNull { merge_libraryQueries.liveOriginByKey(source, url, ::mapOrigin) }
    }

    override suspend fun getLiveOriginsByKeys(source: Long, urls: Collection<String>): Map<String, MergeOrigin> {
        if (!MergeUseSwitch.enabled || urls.isEmpty()) return emptyMap()
        return handler.await {
            buildMap {
                for (chunk in urls.distinct().chunked(500)) {
                    merge_libraryQueries.liveOriginsBySourceAndUrls(source, chunk, ::mapOrigin)
                        .executeAsList()
                        .forEach { origin -> putIfAbsent(origin.url, origin) }
                }
            }
        }
    }

    override suspend fun getChaptersByConvertedMangaId(mangaId: Long, applyFilter: Boolean): List<Chapter> {
        if (!MergeUseSwitch.enabled) return emptyList()
        return handler.awaitList {
            merge_useQueries.chaptersByConvertedMangaId(
                mangaId = mangaId,
                applyFilter = applyFilter.toLong(),
                bookmarkUnmask = Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                bookmarkMask = Manga.CHAPTER_SHOW_BOOKMARKED,
                mapper = ChapterMapper::mapChapter,
            )
        }.filterNot { it.isOriginRemoved }
    }

    override suspend fun getChaptersByConvertedMangaIds(mangaIds: List<Long>, applyFilter: Boolean): Map<Long, List<Chapter>> {
        if (!MergeUseSwitch.enabled || mangaIds.isEmpty()) return emptyMap()
        return handler.await {
            buildList {
                for (chunk in mangaIds.chunked(QUERY_CHUNK)) {
                    addAll(
                        merge_useQueries.chaptersByConvertedMangaIds(
                            mangaIds = chunk,
                            applyFilter = applyFilter.toLong(),
                            bookmarkUnmask = Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                            bookmarkMask = Manga.CHAPTER_SHOW_BOOKMARKED,
                            mapper = ChapterMapper::mapChapter,
                        ).executeAsList(),
                    )
                }
            }
        }.filterNot { it.isOriginRemoved }.groupBy { it.mangaId }
    }

    override fun subscribeChaptersByConvertedMangaId(mangaId: Long, applyFilter: Boolean): Flow<List<Chapter>> {
        if (!MergeUseSwitch.enabled) return flowOf(emptyList())
        return handler.subscribeToList {
            merge_useQueries.chaptersByConvertedMangaId(
                mangaId = mangaId,
                applyFilter = applyFilter.toLong(),
                bookmarkUnmask = Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                bookmarkMask = Manga.CHAPTER_SHOW_BOOKMARKED,
                mapper = ChapterMapper::mapChapter,
            )
        }.map { list -> list.filterNot { it.isOriginRemoved } }
    }

    override suspend fun getChaptersByOriginId(mangaId: Long, originId: Long): List<Chapter> {
        if (!MergeUseSwitch.enabled) return emptyList()
        return handler.awaitList {
            merge_useQueries.chaptersByOriginId(mangaId, originId, ChapterMapper::mapChapter)
        }
    }

    override suspend fun getScanlatorsByConvertedMangaId(mangaId: Long): List<String> {
        if (!MergeUseSwitch.enabled) return emptyList()
        return handler.awaitList {
            merge_useQueries.scanlatorsByConvertedMangaId(mangaId) { it.orEmpty() }
        }
    }

    override fun subscribeScanlatorsByConvertedMangaId(mangaId: Long): Flow<List<String>> {
        if (!MergeUseSwitch.enabled) return flowOf(emptyList())
        return handler.subscribeToList {
            merge_useQueries.scanlatorsByConvertedMangaId(mangaId) { it.orEmpty() }
        }
    }

    override suspend fun updateOriginLastFetch(originId: Long, lastFetch: Long) {
        if (!MergeUseSwitch.enabled) return
        handler.await { merge_useQueries.updateOriginLastFetch(lastFetch, originId) }
    }

    override suspend fun updateOriginTitle(originId: Long, title: String) {
        if (!MergeUseSwitch.enabled) return
        handler.await { merge_useQueries.updateOriginTitle(title, originId) }
    }

    override suspend fun updateOriginDirs(originId: Long, sourceDir: String?, titleDir: String?) {
        if (!MergeUseSwitch.enabled) return
        handler.await { merge_useQueries.updateOriginDirs(sourceDir, titleDir, originId) }
    }

    override suspend fun getChapterIdsWithHistory(chapterIds: List<Long>): Set<Long> {
        if (!MergeUseSwitch.enabled || chapterIds.isEmpty()) return emptySet()
        return handler.await {
            buildSet {
                for (chunk in chapterIds.chunked(QUERY_CHUNK)) {
                    addAll(merge_useQueries.chapterIdsWithHistory(chunk).executeAsList())
                }
            }
        }
    }

    override suspend fun moveHistoryToChapter(fromChapterId: Long, toChapterId: Long) {
        if (!MergeUseSwitch.enabled || fromChapterId == toChapterId) return
        handler.await(inTransaction = true) {
            val row = merge_useQueries.historyByChapterId(fromChapterId).executeAsOneOrNull() ?: return@await
            merge_useQueries.upsertHistoryMaxUse(toChapterId, row.last_read, row.time_read)
            // Kept on both rows, the reading time would count twice.
            merge_useQueries.deleteHistoryOfChapter(fromChapterId)
        }
    }

    private fun buildConvertedInfo(
        mangaId: Long,
        titleJson: String,
        origins: List<MergeOrigin>,
    ): ConvertedMergeInfo {
        val parsed = runCatching { Json.parseToJsonElement(titleJson).jsonObject }.getOrNull()
        val sortMode = parsed?.get("sortMode")?.jsonPrimitive?.intOrNull ?: 0
        val infoObj = parsed?.get("infoOrigin")?.jsonObject
        val infoSource = infoObj?.get("source")?.jsonPrimitive?.longOrNull
        val infoUrl = infoObj?.get("url")?.jsonPrimitive?.content
        return ConvertedMergeInfo(
            mangaId = mangaId,
            origins = origins,
            sortMode = sortMode,
            infoOriginSource = infoSource,
            infoOriginUrl = infoUrl,
        )
    }

    private fun mapOrigin(
        id: Long,
        mangaId: Long,
        source: Long,
        url: String,
        role: String,
        title: String?,
        legacyMangaId: Long?,
        sourceDir: String?,
        titleDir: String?,
        priority: Long,
        update: Long,
        download: Long,
        lastFetch: Long?,
    ): MergeOrigin = MergeOrigin(
        id = id,
        mangaId = mangaId,
        source = source,
        url = url,
        role = role,
        title = title,
        legacyMangaId = legacyMangaId,
        sourceDir = sourceDir,
        titleDir = titleDir,
        priority = priority.toInt(),
        update = update != 0L,
        download = download != 0L,
        lastFetch = lastFetch,
    )
}

private const val MAX_MOVES = 8

/** Ids per `IN` list: under the 999 parameters older devices accept. */
private const val QUERY_CHUNK = 500
