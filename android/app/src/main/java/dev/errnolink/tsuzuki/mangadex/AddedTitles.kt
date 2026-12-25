package dev.errnolink.tsuzuki.mangadex

import dev.errnolink.tsuzuki.data.track.TrackerTrouble
import exh.md.handlers.AutoTrackResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.logcat

/** The titles the reader added that still have to be linked. They are kept until that is done, also when the app is killed. */
class AddedTitles(
    store: PreferenceStore,
    private val bind: suspend (Long) -> AutoTrackResult,
) {
    /** App state, so not in backups: another phone has other ids. */
    private val entries = store.getStringSet(Preference.appStateKey("tsuzuki_auto_track_added"), emptySet())

    private data class Entry(val mangaId: Long, val failures: Int = 0, val outages: Int = 0) {
        override fun toString() = "$mangaId|$failures|$outages"
    }

    private fun waiting(): List<Entry> = entries.get().mapNotNull { text ->
        val parts = text.split('|').map { it.toLongOrNull() ?: return@mapNotNull null }
        if (parts.size == 3) Entry(parts[0], parts[1].toInt(), parts[2].toInt()) else null
    }.sortedBy { it.mangaId }

    private fun put(mangaId: Long, entry: Entry?) = synchronized(lock) {
        entries.set((waiting().filter { it.mangaId != mangaId } + listOfNotNull(entry)).map { it.toString() }.toSet())
    }

    fun add(mangaId: Long) = put(mangaId, Entry(mangaId))

    fun isEmpty() = entries.get().isEmpty()

    /** Links what is waiting. False when some of it has to be tried again later. */
    suspend fun link(): Boolean = oneAtATime.withLock {
        for (entry in waiting()) {
            val result = try {
                bind(entry.mangaId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "Could not link a title that was added" }
                AutoTrackResult.Failed(mapOf("" to TrackerTrouble.Title))
            }
            // A tracker that wants a new sign-in gets the whole library after it
            val troubles = result.failed.values - TrackerTrouble.SignIn
            val next = when {
                // Without MangaDex the others have no chance either, and this one is not to blame
                result is AutoTrackResult.Failed && result.mangaDex && TrackerTrouble.Title !in troubles -> return@withLock false
                troubles.isEmpty() -> null
                TrackerTrouble.Title in troubles -> entry.copy(failures = entry.failures + 1)
                else -> entry.copy(outages = entry.outages + 1)
            }
            // After the last try the title is still one that "Link MangaDex titles automatically" looks at
            put(entry.mangaId, next?.takeIf { it.failures < MOST_FAILURES && it.outages < MOST_OUTAGES })
        }
        isEmpty()
    }

    private companion object {
        const val MOST_FAILURES = 3
        const val MOST_OUTAGES = 20
        val lock = Any()
        val oneAtATime = Mutex()
    }
}
