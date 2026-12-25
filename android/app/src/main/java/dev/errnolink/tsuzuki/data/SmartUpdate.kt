package dev.errnolink.tsuzuki.data

import android.content.Context

class SmartUpdate(private val store: DetailsFreshness.Store) {

    /** [notBefore] is the first moment a title with its own fixed interval may be checked. */
    data class Title(val id: Long, val expected: Long, val notBefore: Long = 0L)

    private fun nextCheckAt(title: Title, stored: Long, now: Long): Long {
        val attempted = kotlin.math.abs(stored)
        // The clock was set back. Such a stamp would hold the title until the old date returns.
        if (attempted > now + HOUR) return now
        val checked = minOf(attempted, now)
        // Negative values are failed attempts, not successful checks.
        if (stored < 0) return checked + RUN_EVERY_HOURS * HOUR
        // A prediction may only add checks. Without this floor a surprise release waits for the
        // next expected date, and a title that came back from a break waits a week.
        // No interval is longer than 28 days, so a later date was written while the clock was ahead.
        val notBefore = title.notBefore.takeIf { it <= now + 29 * DAY } ?: 0L
        val quiet = maxOf(notBefore, checked) + QUIET_RECHECK_MILLIS
        val expected = title.expected
        if (expected <= 0L) return quiet
        if (checked < expected) return minOf(expected, quiet)
        val retry = retries.firstOrNull { expected + it > checked } ?: return quiet
        return minOf(expected + retry, quiet)
    }

    fun isDue(title: Title, now: Long) = nextCheckAt(title, store.get(title.id), now) <= now

    // Four periodic repairs leave eight network batches per day. Only space them out
    // when more titles than that are due. Anchor to the last attempt, not the planning
    // time: library edits and process restarts must not slide a pending batch forward.
    fun nextDelay(titles: Sequence<Title>, now: Long, jitter: Long): Long? {
        var earliest = Long.MAX_VALUE
        var lastAttempt = 0L
        var dueToday = 0
        for (title in titles) {
            val checked = store.get(title.id)
            val attempted = kotlin.math.abs(checked)
            if (attempted <= now) lastAttempt = maxOf(lastAttempt, attempted)
            val due = nextCheckAt(title, checked, now)
            earliest = minOf(earliest, due)
            if (due <= now + DAY) dueToday++
        }
        if (earliest == Long.MAX_VALUE) return null
        val batchAt = if (dueToday > BATCHES_PER_DAY) {
            // Refreshing one title by hand counts as an attempt, so it must not hold the others
            // for longer than one gap.
            val gap = DAY / BATCHES_PER_DAY
            maxOf(earliest, minOf(lastAttempt, earliest) + gap)
        } else {
            earliest
        }
        return (batchAt - now + jitter).coerceAtLeast(MIN_RUN_GAP_MILLIS)
    }

    fun markFailed(mangaId: Long, now: Long = System.currentTimeMillis()) = store.put(mangaId, -now)

    fun markChecked(mangaId: Long, now: Long = System.currentTimeMillis()) {
        store.put(mangaId, now)
    }

    companion object {
        const val RUN_EVERY_HOURS = 6
        private const val BATCHES_PER_DAY = 8
        const val MIN_RUN_GAP_MILLIS = 30 * 60_000L
        const val DAY = 86_400_000L
        private const val HOUR = 3_600_000L

        /** One batch gap, the jitter and the shortest run gap still fit into the day after this. */
        const val QUIET_RECHECK_MILLIS = 20 * HOUR
        private val retries = longArrayOf(1, 3, 6, 12).map { it * HOUR }.toLongArray()

        fun of(context: Context) = SmartUpdate(TitleTimes(context, "smart_update_checked"))
    }
}
