package dev.errnolink.tsuzuki.data.library

import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.manga.model.Manga

/** What the update before this one found, and when it was through. */
data class EarlierFinds(val finishedAt: Long, val finds: List<UpdateFind>)

/**
 * The finds of the last update that ran to its end. An update that starts right after it finds nothing in the same titles, so
 * these are what its reader is looking for. They are kept on the phone, also when the app is closed in between.
 */
class RecentFinds(
    store: PreferenceStore,
    /** The titles that are in the library now. */
    private val library: suspend () -> List<Manga>,
    private val now: () -> Long = System::currentTimeMillis,
    private val libraryByIds: (suspend (List<Long>) -> List<Manga>)? = null,
) {
    /** App state, so not in backups or the sync: another phone has other ids and ran no such update. */
    private val entry = store.getString(Key, "")

    @Volatile
    private var known: EarlierFinds? = null

    /** An update is through. Without [finds] there is nothing of it to show, nor of the one before. */
    fun keep(finds: List<UpdateFind>) {
        val run = EarlierFinds(now(), finds)
        known = run
        entry.set("${run.finishedAt}|${finds.joinToString(",") { "${it.cover.mangaId}:${it.chapters}" }}")
    }

    /** Reads them again, without the titles that have left the library. */
    suspend fun load(): EarlierFinds? {
        val text = entry.get()
        val finishedAt = text.substringBefore('|').toLongOrNull()
        if (finishedAt == null) {
            known = null
            return null
        }
        val chapters = text.substringAfter('|').split(',').mapNotNull { title ->
            val (id, count) = title.split(':').map { it.toLongOrNull() ?: return@mapNotNull null }.takeIf { it.size == 2 } ?: return@mapNotNull null
            id to count.toInt()
        }
        val run = EarlierFinds(finishedAt, emptyList())
        val read = if (chapters.isEmpty() || !run.isRecent()) {
            run
        } else {
            val mangas = (libraryByIds?.invoke(chapters.map { it.first }) ?: library()).associateBy { it.id }
            run.copy(finds = chapters.mapNotNull { (id, count) -> mangas[id]?.let { UpdateFind(it, count) } })
        }
        // Another update may have ended meanwhile.
        if (entry.get() == text) known = read
        return current()
    }

    /** As they were read last; null when there are none, or none that are recent. */
    fun current(): EarlierFinds? = known?.takeIf { it.finds.isNotEmpty() && it.isRecent() }

    /** A clock that was set back says nothing about how long ago it was. */
    private fun EarlierFinds.isRecent() = now() - finishedAt in 0..RecentMillis

    internal companion object {
        val Key = Preference.appStateKey("tsuzuki_last_update_finds")
        private const val RecentMillis = 10 * 60_000L
    }
}
