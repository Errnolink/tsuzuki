package dev.errnolink.tsuzuki.data.library

import dev.errnolink.tsuzuki.data.merge.use.isMergeUseEnabled
import kotlinx.serialization.json.JsonObject
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.util.chapter.getNextUnread
import exh.source.isEhBasedManga
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.SelectExcludedScanlatorsDigest
import tachiyomi.data.SelectUnreadStateDigestByMangaIds
import tachiyomi.data.chapter.ChapterMapper
import tachiyomi.domain.chapter.interactor.GetMergedChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetMergedMangaById
import tachiyomi.domain.manga.model.ConvertedMergeInfo
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MergeOriginRepository
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class ContinueTargetsResolver(
    private val handler: DatabaseHandler = Injekt.get(),
    private val downloadManager: DownloadManager = Injekt.get(),
    private val downloadCache: DownloadCache = Injekt.get(),
    private val getMergedChaptersByMangaId: GetMergedChaptersByMangaId = Injekt.get(),
    private val getMergedMangaById: GetMergedMangaById = Injekt.get(),
    private val mergeOriginRepository: MergeOriginRepository? = runCatching { Injekt.get<MergeOriginRepository>() }.getOrNull(),
) {

    data class Candidate(val libraryItemId: Long, val manga: Manga)

    data class TargetRow(
        val chapterId: Long,
        val lastPageRead: Long,
        val chapterNumber: Double,
        val chapterName: String,
    )

    data class CandidateKey(
        val libraryItemId: Long,
        val chapterFlags: Long,
        val version: Long,
        val ogTitle: String,
        val source: Long,
        val downloadCount: Int,
    )

    data class Digest(
        val candidates: List<CandidateKey>,
        val rows: Map<Long, SelectUnreadStateDigestByMangaIds>,
        val excludedScanlators: SelectExcludedScanlatorsDigest,
    )

    suspend fun digest(candidates: List<Candidate>): Digest {
        val downloadCounts = downloadCache.getDownloadCounts(candidates.asSequence().map { it.manga })
        val candidateKeys = candidates.map {
            CandidateKey(
                libraryItemId = it.libraryItemId,
                chapterFlags = it.manga.chapterFlags,
                version = it.manga.version,
                ogTitle = it.manga.ogTitle,
                source = it.manga.source,
                downloadCount = downloadCounts[it.manga.id] ?: 0,
            )
        }
        val rowDigests = HashMap<Long, SelectUnreadStateDigestByMangaIds>(candidates.size)
        for (chunk in candidates.chunked(QUERY_CHUNK)) {
            handler.awaitList {
                tsuzuki_continue_targetsQueries.selectUnreadStateDigestByMangaIds(
                    chunk.map { it.manga.id },
                )
            }.forEach { rowDigests[it.mangaId] = it }
        }
        val excludedScanlatorsDigest = handler.awaitOne {
            tsuzuki_continue_targetsQueries.selectExcludedScanlatorsDigest()
        }
        return Digest(candidateKeys, rowDigests, excludedScanlatorsDigest)
    }

    suspend fun resolve(candidates: List<Candidate>): Map<Long, TargetRow> {
        val result = HashMap<Long, TargetRow>(candidates.size)
        val rowsByManga = HashMap<Long, MutableList<Chapter>>()
        for (chunk in candidates.chunked(QUERY_CHUNK)) {
            handler.awaitList {
                tsuzuki_continue_targetsQueries.selectUnreadChaptersByMangaIds(
                    chunk.map { it.manga.id },
                    Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                    Manga.CHAPTER_SHOW_BOOKMARKED,
                ) { id, mangaId, url, name, scanlator, read, bookmark, lastPageRead, chapterNumber, sourceOrder, dateFetch, dateUpload, lastModifiedAt, version, isSyncing, memo ->
                    Chapter(
                        id = id,
                        mangaId = mangaId,
                        read = read != 0L,
                        bookmark = bookmark != 0L,
                        lastPageRead = lastPageRead,
                        dateFetch = dateFetch,
                        sourceOrder = sourceOrder,
                        url = url,
                        name = name,
                        dateUpload = dateUpload,
                        chapterNumber = chapterNumber,
                        scanlator = scanlator,
                        lastModifiedAt = lastModifiedAt,
                        version = version,
                        memo = runCatching {
                            tachiyomi.data.MemoColumnAdapter.decode(memo)
                        }.getOrDefault(JsonObject(emptyMap())),
                    )
                }
            }.forEach { chapter ->
                rowsByManga.getOrPut(chapter.mangaId) { ArrayList() }.add(chapter)
            }
        }
        for (candidate in candidates) {
            val unread = rowsByManga[candidate.manga.id].orEmpty()
            // The rows hold unread chapters only: without the newest version the gallery is read
            if (candidate.manga.isEhBasedManga() && unread.none { it.sourceOrder == 0L }) continue
            val chapter = unread
                .getNextUnread(candidate.manga, downloadManager, emptyMap())
                ?: continue
            result[candidate.libraryItemId] = TargetRow(chapter.id, chapter.lastPageRead, chapter.chapterNumber, chapter.name)
        }
        return result
    }

    suspend fun resolveMerged(candidates: List<Candidate>): Map<Long, TargetRow> {
        val result = HashMap<Long, TargetRow>(candidates.size)
        // Converted titles are read in one batch: a query per title on every change of the library was too many.
        val repository = if (isMergeUseEnabled()) mergeOriginRepository else null
        val convertedById: Map<Long, ConvertedMergeInfo> =
            repository?.getConvertedInfos(candidates.map { it.manga.id }).orEmpty()
        val chaptersById = if (convertedById.isEmpty() || repository == null) {
            emptyMap<Long, List<Chapter>>()
        } else {
            repository.getChaptersByConvertedMangaIds(convertedById.keys.toList(), applyFilter = true)
        }
        for (candidate in candidates) {
            val converted = convertedById[candidate.manga.id]
            val chapter = if (converted != null) {
                getMergedChaptersByMangaId.transformConvertedChapters(
                    converted,
                    chaptersById[candidate.manga.id].orEmpty(),
                    dedupe = true,
                ).getNextUnread(candidate.manga, downloadManager, emptyMap(), converted)
            } else {
                val mergedManga = getMergedMangaById.await(candidate.manga.id).associateBy { it.id }
                getMergedChaptersByMangaId.await(candidate.manga.id, applyFilter = true)
                    .getNextUnread(candidate.manga, downloadManager, mergedManga)
            } ?: continue
            result[candidate.libraryItemId] = TargetRow(chapter.id, chapter.lastPageRead, chapter.chapterNumber, chapter.name)
        }
        return result
    }

    companion object {
        private const val QUERY_CHUNK = 900
    }
}
