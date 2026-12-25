package eu.kanade.tachiyomi.data.library

import tachiyomi.domain.manga.model.Manga

internal data class ProgressNotice(
    val manga: List<Manga>,
    val current: Int,
    val total: Int,
)

internal class ProgressNoticeLimiter(
    private val intervalMillis: Long = 1_000L,
) {
    private var lastPublishedAt = Long.MIN_VALUE
    private var pending: ProgressNotice? = null

    @Synchronized
    fun offer(
        manga: List<Manga>,
        current: Int,
        total: Int,
        now: Long,
    ): ProgressNotice? {
        val notice = ProgressNotice(manga, current, total)
        pending = notice
        val terminal = total > 0 && current >= total
        if (lastPublishedAt == Long.MIN_VALUE || terminal || now - lastPublishedAt >= intervalMillis) {
            lastPublishedAt = now
            pending = null
            return notice
        }
        return null
    }

    @Synchronized
    fun clear() {
        pending = null
    }
}
