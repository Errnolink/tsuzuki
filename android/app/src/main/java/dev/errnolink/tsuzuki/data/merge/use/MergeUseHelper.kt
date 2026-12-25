package dev.errnolink.tsuzuki.data.merge.use

import dev.errnolink.tsuzuki.data.merge.store.MergeStoreSwitch
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.ui.manga.MergedMangaData
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.ConvertedMergeInfo
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MergeOrigin
import tachiyomi.domain.manga.model.MergedMangaReference
import tachiyomi.domain.merge.MergeUseSwitch
import tachiyomi.domain.source.service.SourceManager

/**
 * How far a title of several sources is read without a gap, as trackers count it for an ordinary title. A chapter
 * number counts as read when one source has it read. Null when its first chapter is not.
 */
internal fun List<Chapter>.readWithoutGap(): Double? = filter { it.isRecognizedNumber }
    .groupBy { it.chapterNumber }
    .toSortedMap()
    .entries
    .takeWhile { (_, releases) -> releases.any { it.read } }
    .lastOrNull()
    ?.key

/** True when converted Neko-style merges are active (either at build time or in a test). */
fun isMergeUseEnabled(): Boolean = MergeStoreSwitch.ENABLED || MergeUseSwitch.enabled

/** A lightweight view of [owner] carrying an origin's source, url and listing title for source/folder calls. */
fun MergeOrigin.asOriginManga(owner: Manga): Manga = owner.copy(
    source = source,
    url = url,
    ogTitle = title?.takeIf { it.isNotBlank() } ?: owner.ogTitle,
)

/** Builds [MergedMangaData] for a converted title so UI components see all active origins and sources. */
fun ConvertedMergeInfo.toMergedMangaData(
    owner: Manga,
    sourceManager: SourceManager,
): MergedMangaData {
    val active = activeOrigins
    val references = active.map { origin ->
        MergedMangaReference(
            id = origin.id,
            isInfoManga = isInfoOrigin(origin),
            getChapterUpdates = origin.update,
            chapterSortMode = sortMode,
            chapterPriority = origin.priority,
            downloadChapters = origin.download,
            mergeId = owner.id,
            mergeUrl = owner.url,
            mangaId = origin.id,
            mangaUrl = origin.url,
            mangaSourceId = origin.source,
        )
    }
    val originMangas = active.associate { origin -> origin.id to origin.asOriginManga(owner) }
    val sources = active.map { it.source }.distinct().map { sourceManager.getOrStub(it) }
    return MergedMangaData(
        references = references,
        manga = originMangas,
        sources = sources,
        converted = this,
    )
}

/** Resolves the source for [chapter] on a converted title, falling back to [fallback] if unmapped. */
fun ConvertedMergeInfo.sourceForChapter(
    chapter: Chapter,
    fallback: Source,
    sourceManager: SourceManager,
): Source = originFor(chapter)?.let { sourceManager.getOrStub(it.source) } ?: fallback
