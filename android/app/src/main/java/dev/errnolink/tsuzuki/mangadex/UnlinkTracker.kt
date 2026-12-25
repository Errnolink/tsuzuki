package dev.errnolink.tsuzuki.mangadex

import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.track.interactor.DeleteTrack
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * The trackers that the reader took off a title. Automatic linking leaves them alone until the reader links them by hand.
 * Titles go by source and address, so that this is still right after a backup came to another phone.
 */
class UnlinkedTrackers(store: PreferenceStore = Injekt.get()) {
    private val entries = store.getStringSet("tsuzuki_unlinked_trackers", emptySet())

    fun add(manga: Manga, trackerId: Long) = synchronized(lock) { entries.set(entries.get() + entry(manga, trackerId)) }

    fun remove(manga: Manga, trackerId: Long) = synchronized(lock) {
        val entry = entry(manga, trackerId)
        if (entry in entries.get()) entries.set(entries.get() - entry)
    }

    /** Reads the store once, for many titles. */
    fun lookup(): (Manga) -> Set<Long> {
        val trackers = entries.get().mapNotNull { entry ->
            val id = entry.substringBefore('|').toLongOrNull() ?: return@mapNotNull null
            entry.substringAfter('|') to id
        }.groupBy({ it.first }, { it.second })
        return { trackers[title(it)].orEmpty().toSet() }
    }

    private fun entry(manga: Manga, trackerId: Long) = "$trackerId|${title(manga)}"

    private fun title(manga: Manga) = "${manga.source}|${manga.url}"

    private companion object {
        val lock = Any()
    }
}

/** The reader takes a title off a tracker by hand. */
class UnlinkTracker(
    private val mangaRepository: MangaRepository = Injekt.get(),
    private val deleteTrack: DeleteTrack = Injekt.get(),
    private val store: PreferenceStore = Injekt.get(),
) {
    suspend fun await(mangaId: Long, trackerId: Long) {
        // First, or a run that is going could link it again in between
        UnlinkedTrackers(store).add(mangaRepository.getMangaById(mangaId), trackerId)
        deleteTrack.await(mangaId, trackerId)
    }
}
