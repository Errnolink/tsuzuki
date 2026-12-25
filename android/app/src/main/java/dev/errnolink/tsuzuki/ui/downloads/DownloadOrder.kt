package dev.errnolink.tsuzuki.ui.downloads

import eu.kanade.tachiyomi.data.download.model.Download

internal fun <T : Comparable<T>> List<Download>.sortedWithinSources(selector: (Download) -> T): List<Download> =
    groupBy { it.source.id }.values.flatMap { it.sortedBy(selector) }

internal fun List<Download>.reversedWithinSources(): List<Download> = groupBy { it.source.id }.values.flatMap { it.reversed() }

internal fun List<Download>.moveDownload(download: Download, first: Boolean): List<Download> = groupBy { it.source.id }.values.flatMap { group ->
    if (group.first().source.id != download.source.id) group
    else group.filterNot { it.chapter.id == download.chapter.id }.let { if (first) listOf(download) + it else it + download }
}

internal fun List<Download>.moveBy(download: Download, delta: Int): List<Download> = groupBy { it.source.id }.values.flatMap { group ->
    val index = group.indexOfFirst { it.chapter.id == download.chapter.id }
    if (index < 0) {
        group
    } else {
        val target = (index + delta).coerceIn(0, group.lastIndex)
        if (target == index) group else group.toMutableList().apply { add(target, removeAt(index)) }
    }
}

/** The queue with the chapters of one source in the order of [ids]. The others keep their places, new ones go last. */
internal fun List<Download>.inOrder(sourceId: Long, ids: List<Long>): List<Download> {
    val rank = ids.withIndex().associate { it.value to it.index }
    val ordered = filter { it.source.id == sourceId }.sortedBy { rank[it.chapter.id] ?: Int.MAX_VALUE }.iterator()
    return map { if (it.source.id == sourceId) ordered.next() else it }
}

/**
 * The queue with [removed] back where they stood in [before], the ids of the whole queue at the time: in front of the
 * first chapter that followed and is still there. Null when they are all back already.
 */
internal fun List<Download>.withRestored(removed: List<Download>, before: List<Long>): List<Download>? =
    withRestored(removed, before) { it.chapter.id }

private fun <T> List<T>.withRestored(removed: List<T>, before: List<Long>, id: (T) -> Long): List<T>? {
    val present = mapTo(HashSet(), id)
    val missing = removed.filter { id(it) !in present }
    if (missing.isEmpty()) return null
    val queue = toMutableList()
    // From the end, so a run that was taken out together finds its own next chapter.
    missing.sortedByDescending { before.indexOf(id(it)) }.forEach { item ->
        val following = before.drop(before.indexOf(id(item)) + 1)
        val next = following.firstNotNullOfOrNull { later -> queue.indexOfFirst { id(it) == later }.takeIf { it >= 0 } }
        queue.add(next ?: queue.size, item)
    }
    return queue
}

/** What one Undo brings back: every chapter cancelled while its message was up, and where each of them stood. */
internal class CancelledDownloads(val downloads: List<Download>, private val before: List<Long>, val wasRunning: Boolean) {
    /** These and [more], cancelled from the queue [now]. */
    fun and(more: List<Download>, now: List<Long>, running: Boolean): CancelledDownloads {
        val known = downloads.mapTo(HashSet()) { it.chapter.id }
        return CancelledDownloads(
            downloads + more.filterNot { it.chapter.id in known },
            now.withRestored(downloads.map { it.chapter.id }, before) { it } ?: now,
            // Cancelling the last chapter of a queue ends its run, so the first cancel knows best.
            wasRunning || running,
        )
    }

    fun restoredTo(queue: List<Download>): List<Download>? = queue.withRestored(downloads, before)
}
