package dev.errnolink.tsuzuki.data.download

import dev.errnolink.tsuzuki.data.merge.use.asOriginManga
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.model.Download
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.ConvertedMergeInfo
import tachiyomi.domain.manga.model.Manga
import tachiyomi.source.local.isLocal

/**
 * One queued download as a title page last saw it. Two are the same only when they are the same download in the same
 * state, so a list of them tells whether a change of the queue says anything new about a title.
 */
internal class SeenDownload(private val download: Download) {
    private val status = download.status

    override fun equals(other: Any?) = other is SeenDownload && other.download === download && other.status == status

    override fun hashCode() = System.identityHashCode(download) * 31 + status.hashCode()
}

/** The part of the queue that belongs to these titles. */
internal fun List<Download>.seenOf(mangaIds: Set<Long>): List<SeenDownload> =
    mapNotNull { download -> download.takeIf { it.manga.id in mangaIds }?.let(::SeenDownload) }

/** Which of [chapters] are on the phone. [ownerOf] names the title a chapter is stored under. */
internal fun DownloadCache.downloadedIn(chapters: List<Chapter>, ownerOf: (mangaId: Long) -> Manga): Set<Long> =
    chapters.groupBy { it.mangaId }.flatMapTo(HashSet()) { (mangaId, owned) ->
        val owner = ownerOf(mangaId)
        if (owner.isLocal()) {
            owned.map { it.id }
        } else {
            getDownloadedChapterIds(owned, owner.ogTitle, owner.source)
        }
    }

/** Origin-aware download lookup for a converted merged title. */
internal fun DownloadCache.downloadedInOrigins(
    chapters: List<Chapter>,
    owner: Manga,
    converted: ConvertedMergeInfo,
): Set<Long> = chapters.groupBy { it.originId }.flatMapTo(HashSet()) { (originId, owned) ->
    val origin = converted.originById(originId)
    val originManga = origin?.asOriginManga(owner) ?: owner
    if (originManga.isLocal()) {
        owned.map { it.id }
    } else {
        getDownloadedChapterIds(owned, originManga.ogTitle, originManga.source, origin?.sourceDir, origin?.titleDir)
    }
}
