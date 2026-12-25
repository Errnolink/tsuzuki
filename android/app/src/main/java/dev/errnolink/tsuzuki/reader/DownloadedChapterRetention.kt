package dev.errnolink.tsuzuki.reader

import tachiyomi.domain.chapter.model.Chapter

/**
 * Keeps [selectedChapter] in a `downloadedOnly`-filtered reader list when an in-memory download
 * cache misses a freshly downloaded (or non-library) chapter that actually exists on disk.
 */
internal fun retainSelectedDownloadedChapter(
    filtered: List<Chapter>,
    selectedChapter: Chapter,
    comparator: Comparator<Chapter>? = null,
    isDownloadedOnDisk: (Chapter) -> Boolean,
): List<Chapter> {
    if (filtered.any { it.id == selectedChapter.id }) return filtered
    if (!isDownloadedOnDisk(selectedChapter)) return filtered
    val combined = filtered + selectedChapter
    return if (comparator != null) combined.sortedWith(comparator) else combined
}
