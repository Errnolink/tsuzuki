package eu.kanade.tachiyomi.util.chapter

import dev.errnolink.tsuzuki.domain.newestVersion
import eu.kanade.domain.chapter.model.applyFilters
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.ui.manga.ChapterList
import exh.source.isEhBasedManga
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.ConvertedMergeInfo
import tachiyomi.domain.manga.model.Manga

/**
 * Gets next unread chapter with filters and sorting applied
 */
fun List<Chapter>.getNextUnread(
    manga: Manga,
    downloadManager: DownloadManager,
    // SY -->
    mergedManga: Map<Long, Manga>,
    // SY <--
    convertedMerge: ConvertedMergeInfo? = null,
): Chapter? {
    // SY -->
    if (manga.isEhBasedManga() && newestVersion()?.read == true) return null
    // SY <--
    return applyFilters(manga, downloadManager/* SY --> */, mergedManga/* SY <-- */, convertedMerge).let { chapters ->
        // SY -->
        if (manga.isEhBasedManga()) return chapters.newestVersion()?.takeUnless { it.read }
        // SY <--
        if (manga.sortDescending()) {
            chapters.findLast { !it.read }
        } else {
            chapters.find { !it.read }
        }
    }
}

/**
 * Gets next unread chapter with filters and sorting applied
 */
fun List<ChapterList.Item>.getNextUnread(manga: Manga): Chapter? {
    // SY -->
    if (manga.isEhBasedManga()) {
        if (map { it.chapter }.newestVersion()?.read == true) return null
        return applyFilters(manga).map { it.chapter }.toList().newestVersion()?.takeUnless { it.read }
    }
    // SY <--
    return applyFilters(manga).let { chapters ->
        if (manga.sortDescending()) {
            chapters.findLast { !it.chapter.read }
        } else {
            chapters.find { !it.chapter.read }
        }
    }?.chapter
}
