package dev.errnolink.tsuzuki.data.library

import eu.kanade.tachiyomi.data.track.TrackStatus
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.library.model.LibraryGroup
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.Manga

/** Dynamic category IDs come from LibraryScreenModel, not the position of a tab. */
internal fun List<LibraryManga>.forUpdateGroup(
    group: Int,
    groupExtra: String?,
    trackStatuses: Map<Long, Set<TrackStatus>> = emptyMap(),
): List<LibraryManga> {
    val key = groupExtra?.toLongOrNull()
    return when (group) {
        LibraryGroup.BY_SOURCE -> filter { it.manga.source == key }
        LibraryGroup.BY_STATUS -> filter { it.manga.status == key }
        LibraryGroup.BY_TRACK_STATUS -> {
            val requested = TrackStatus.entries.firstOrNull { it.int.toLong() == key } ?: return emptyList()
            filter { entry ->
                val statuses = trackStatuses[entry.id].orEmpty()
                requested in statuses || (requested == TrackStatus.OTHER && statuses.isEmpty())
            }
        }
        else -> this
    }
}

/** A merged update may have new chapters but none from a child with downloads enabled. */
internal suspend fun queueMergedDownloads(
    enabled: List<Manga>,
    chapters: List<Chapter>,
    enqueue: suspend (Manga, List<Chapter>) -> Unit,
): Boolean {
    if (enabled.isEmpty()) return false
    val byOwner = enabled.associateBy { it.id }
    var queued = false
    for ((id, batch) in chapters.groupBy { it.mangaId }) {
        val owner = byOwner[id] ?: continue
        enqueue(owner, batch)
        queued = true
    }
    return queued
}
