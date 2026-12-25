package dev.errnolink.tsuzuki.data.merge.edit

import dev.errnolink.tsuzuki.data.merge.use.isMergeUseEnabled
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.isLocalOrStub
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.manga.MergedMangaData
import exh.source.MERGED_SOURCE_ID
import tachiyomi.domain.manga.model.ConvertedMergeInfo
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MergedMangaReference
import tachiyomi.domain.source.model.StubSource

/** Resolves the display [Manga] for a [MergedMangaReference] in both legacy and converted [MergedMangaData]. */
internal fun resolveMergedChildManga(
    mergedData: MergedMangaData,
    reference: MergedMangaReference,
): Manga? = reference.mangaId?.let { id -> mergedData.manga[id] }
    ?: mergedData.manga.values.firstOrNull { it.id == reference.mangaId }

/** Initial chapter sort mode for `EditMergedSettingsSheet` across legacy (self-ref) and converted titles. */
internal fun initialMergedSortMode(mergedData: MergedMangaData): Int =
    mergedData.converted?.sortMode
        ?: mergedData.references.firstOrNull { it.mangaSourceId == MERGED_SOURCE_ID }?.chapterSortMode
        ?: MergedMangaReference.CHAPTER_SORT_NONE

/** Builds the list of references emitted by `EditMergedSettingsSheet` on Save. */
internal fun buildSavedMergedReferences(
    mergedData: MergedMangaData,
    mergeReference: MergedMangaReference?,
    children: List<MergedMangaReference>,
    sortMode: Int,
): List<MergedMangaReference> = if (mergedData.converted != null) {
    children.map { it.copy(chapterSortMode = sortMode) }
} else {
    listOfNotNull(mergeReference?.copy(chapterSortMode = sortMode)) + children
}

/** Orders linked references for `MangaMergeSheet`: primary origin first for converted titles, info-first for legacy. */
internal fun orderedMergeSheetReferences(mergedData: MergedMangaData?): List<MergedMangaReference> {
    val refs = mergedData?.references.orEmpty().filterNot { it.mangaSourceId == MERGED_SOURCE_ID }
    val converted = mergedData?.converted
    return if (converted != null && isMergeUseEnabled()) {
        refs.sortedWith(
            compareByDescending<MergedMangaReference> { converted.originById(it.id)?.isPrimary == true }
                .thenBy { it.chapterPriority },
        )
    } else {
        refs.sortedWith(
            compareByDescending<MergedMangaReference> { it.isInfoManga }
                .thenBy { it.chapterPriority },
        )
    }
}

/** Converts saved UI references into per-origin setting updates for [MergeEdit.updateSettings]. */
internal fun toOriginSettingUpdates(references: List<MergedMangaReference>): List<OriginSettingUpdate> =
    references
        .filter { it.mangaSourceId != MERGED_SOURCE_ID }
        .map { ref ->
            OriginSettingUpdate(
                originId = ref.id,
                priority = ref.chapterPriority,
                update = ref.getChapterUpdates,
                download = ref.downloadChapters,
            )
        }

/**
 * Resolves the `LinkedEdition.titleId` for a 1-origin title in `MangaMergeSheet`.
 * For a converted title whose second origin was detached, chapters are keyed by `origin.id`,
 * not `manga.id`, so using the surviving origin's id keeps chapter ranges visible.
 */
internal fun resolveSingleLinkedTitleId(
    mangaId: Long,
    converted: ConvertedMergeInfo?,
): Long = if (converted != null && isMergeUseEnabled()) {
    (converted.activeOrigins.firstOrNull { it.isPrimary } ?: converted.activeOrigins.firstOrNull())?.id ?: mangaId
} else {
    mangaId
}

/** Source-action capabilities across primary and attached active origins on `MangaScreen`. */
internal data class MangaSourceCapabilities(
    val hasHttpSource: Boolean,
    val canDownload: Boolean,
    val hasInstalledSource: Boolean,
)

internal fun resolveMangaSourceCapabilities(
    primarySource: Source,
    mergedData: MergedMangaData?,
): MangaSourceCapabilities {
    val activeSources = mergedData?.sources
        ?.filter { it.id != MERGED_SOURCE_ID }
        ?.takeIf { it.isNotEmpty() }
        ?: listOf(primarySource)
    return MangaSourceCapabilities(
        hasHttpSource = activeSources.any { it is HttpSource },
        canDownload = activeSources.any { !it.isLocalOrStub() },
        hasInstalledSource = activeSources.any { it !is StubSource },
    )
}
