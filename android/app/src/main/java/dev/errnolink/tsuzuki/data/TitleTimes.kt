package dev.errnolink.tsuzuki.data

import android.content.Context

/**
 * One time per title in the preference file [name], under the title's id. Each rule has a file of its own: the
 * same title has a time in both, and they mean different things.
 */
internal class TitleTimes(context: Context, name: String) : DetailsFreshness.Store {
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    override fun get(mangaId: Long) = prefs.getLong(mangaId.toString(), 0L)
    override fun put(mangaId: Long, at: Long) {
        prefs.edit().putLong(mangaId.toString(), at).apply()
    }
}
