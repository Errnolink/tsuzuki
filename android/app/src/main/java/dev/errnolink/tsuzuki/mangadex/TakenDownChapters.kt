package dev.errnolink.tsuzuki.mangadex

import dev.errnolink.tsuzuki.mangadex.backup.NekoBackupMapper
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.all.MangaDex
import exh.source.getMainSource
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter

/**
 * MangaDex takes chapters down, mostly when a publisher brings its own. Those the reader has read or bookmarked stay in
 * the list as unavailable, whatever the setting for unavailable chapters says, or the mark would go with the chapter.
 *
 * @param stillThere which of these chapter addresses MangaDex still offers to read; null when the source is another one.
 */
class TakenDownChapters(
    private val stillThere: suspend (Source, List<String>) -> Set<String>? = { source, urls ->
        source.getMainSource<MangaDex>()?.readableChapters(urls)
    },
) {

    /**
     * @param missing the stored chapters the source no longer lists.
     * @param arriving the chapters that are new. One of the same number takes over the mark, so the old one can go.
     * @return those of [missing] that stay, marked as unavailable.
     */
    suspend fun keep(missing: List<Chapter>, arriving: List<Chapter>, source: Source): List<Chapter> {
        val replaced = arriving.filter { it.isRecognizedNumber }.mapTo(hashSetOf()) { it.chapterNumber }
        val marked = missing.filter { (it.read || it.bookmark) && it.chapterNumber !in replaced }
        if (marked.isEmpty()) return emptyList()

        val (known, asked) = marked.partition { NekoBackupMapper.isUnavailable(it.memo) }
        if (asked.isEmpty()) return known
        val readable = try {
            stillThere(source, asked.map { it.url }) ?: return known
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Could not ask about ${asked.size} missing chapters, they stay until the next time" }
            return marked
        }
        // One that can still be read is missing because of the reader's own language or group filter.
        val gone = asked.filterNot { it.url in readable }.mapTo(hashSetOf()) { it.id }
        return marked.mapNotNull {
            when {
                it.id in gone -> it.copy(memo = JsonObject(it.memo + (NekoBackupMapper.UNAVAILABLE to JsonPrimitive(true))))
                NekoBackupMapper.isUnavailable(it.memo) -> it
                else -> null
            }
        }
    }

    companion object {
        /** [listed] is in the order of the source, newest first. [kept] go before the first one with a lower number. */
        fun place(kept: List<Chapter>, listed: List<Chapter>): List<Chapter> {
            if (kept.isEmpty()) return listed
            val all = listed.toMutableList()
            kept.sortedWith(compareBy({ it.chapterNumber }, { -it.sourceOrder })).forEach { chapter ->
                val at = all.indexOfFirst { it.isRecognizedNumber && it.chapterNumber < chapter.chapterNumber }
                all.add(if (at < 0) all.size else at, chapter)
            }
            return all.mapIndexed { index, chapter -> chapter.copy(sourceOrder = index.toLong()) }
        }
    }
}
