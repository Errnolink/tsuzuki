package dev.errnolink.tsuzuki.data

import android.content.Context

class DetailsFreshness(private val store: Store) {

    interface Store {
        fun get(mangaId: Long): Long
        fun put(mangaId: Long, at: Long)
    }

    fun chaptersDue(mangaId: Long, hasChapters: Boolean, lastUpdate: Long, now: Long = System.currentTimeMillis()): Boolean {
        if (!hasChapters) return true
        val newest = maxOf(lastUpdate, store.get(mangaId))
        return now - newest >= RECHECK_AFTER_MILLIS
    }

    fun markChecked(mangaId: Long, now: Long = System.currentTimeMillis()) {
        store.put(mangaId, now)
    }

    companion object {
        const val RECHECK_AFTER_MILLIS = 6 * 60 * 60_000L

        fun of(context: Context) = DetailsFreshness(TitleTimes(context, "details_checked"))
    }
}
