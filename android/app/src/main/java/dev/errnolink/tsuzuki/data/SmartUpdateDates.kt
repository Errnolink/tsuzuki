package dev.errnolink.tsuzuki.data

import dev.errnolink.tsuzuki.preference.TsuzukiPreferences
import eu.kanade.domain.manga.interactor.UpdateManga
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.domain.manga.interactor.GetFavorites
import java.time.ZonedDateTime

/**
 * The stored release dates mean different things to smart and to ordinary updates. After the switch
 * turned, by hand or from a backup, the dates in the library are worked out again.
 */
class SmartUpdateDates(
    private val preferences: TsuzukiPreferences,
    private val getFavorites: GetFavorites,
    private val fetchInterval: FetchInterval,
    private val updateManga: UpdateManga,
) {
    fun areCurrent() = preferences.smartDates().get() == preferences.smartUpdate().get()

    suspend fun refresh(now: ZonedDateTime = ZonedDateTime.now()) = lock.withLock {
        while (!areCurrent()) {
            val smart = preferences.smartUpdate().get()
            // A title without an interval was never worked out. Its first check does that.
            val updates = getFavorites.await().filter { it.fetchInterval > 0 }.mapNotNull { manga ->
                fetchInterval.afterSwitch(manga, now)
                    .takeIf { it.nextUpdate != manga.nextUpdate || it.fetchInterval != manga.fetchInterval }
            }
            if (updates.isNotEmpty() && !updateManga.awaitAll(updates)) return@withLock
            preferences.smartDates().set(smart)
        }
    }

    private companion object {
        val lock = Mutex()
    }
}
