package dev.errnolink.tsuzuki.data

import dev.errnolink.tsuzuki.data.SmartUpdate.Title
import dev.errnolink.tsuzuki.preference.TsuzukiPreferences
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference

class SmartUpdateTest {
    private val hour = 3_600_000L
    private val day = 24 * hour
    private val now = 1_800_000_000_000L
    private val store = object : DetailsFreshness.Store {
        val checked = mutableMapOf<Long, Long>()
        override fun get(mangaId: Long) = checked[mangaId] ?: 0L
        override fun put(mangaId: Long, at: Long) { checked[mangaId] = at }
    }
    private val smart = SmartUpdate(store)

    @Test
    fun `only an explicit opt in enables predictions`() {
        fun enabled(interval: Int?, smart: Boolean?): Boolean {
            val prefs = InMemoryPreferenceStore(sequenceOf(
                interval?.let { InMemoryPreference("pref_library_update_interval_key", it, 0) },
                smart?.let { InMemoryPreference("pref_library_smart_update", it, false) },
            ).filterNotNull())
            return TsuzukiPreferences(prefs).smartUpdate().get()
        }
        assertFalse(enabled(null, null))
        assertTrue(enabled(null, true))
        assertFalse(enabled(null, false))
        for (interval in listOf(0, 12, 24, 48, 72, 168)) {
            assertFalse(enabled(interval, null))
            assertFalse(enabled(interval, false))
            assertTrue(enabled(interval, true))
        }
    }

    @Test
    fun `a reboot preserves late retries and daily checks never spin after day one`() {
        val title = Title(7, now)
        var checked = now
        for (hours in listOf(1, 3, 6, 12, 32, 52, 72)) {
            smart.markChecked(title.id, checked)
            val restarted = SmartUpdate(store)
            val due = now + hours * hour
            assertEquals(due - checked, restarted.nextDelay(sequenceOf(title), checked, 0))
            assertFalse(restarted.isDue(title, due - 1))
            assertTrue(restarted.isDue(title, due))
            checked = due
        }
    }

    @Test
    fun `the earliest eligible title groups nearby releases but respects manual checks`() {
        val titles = List(8) { Title(it.toLong(), now + if (it < 2) it * hour else it * day) }
        titles.drop(1).forEach { smart.markChecked(it.id, now - hour) }
        assertNull(smart.nextDelay(emptySequence(), now, 0))
        assertEquals(SmartUpdate.MIN_RUN_GAP_MILLIS, smart.nextDelay(titles.asSequence(), now, 0))
        smart.markChecked(0, now)
        val delay = smart.nextDelay(titles.asSequence(), now, 300_000)!!
        assertEquals(hour + 300_000, delay)
        assertTrue(smart.isDue(Title(501, now + hour + 120_000), now + delay))
        assertFalse(smart.isDue(Title(0, now + 7 * day), now + delay))
    }

    @Test
    fun `busy libraries batch without checking ahead or delaying on a replan`() {
        val titles = List(500) { Title(it.toLong(), now + it * 60_000L) }
        titles.forEach { smart.markChecked(it.id, now - hour) }
        smart.markChecked(0, now)
        val delay = smart.nextDelay(titles.asSequence(), now, 0)
        assertEquals(3 * hour, delay)
        val replanned = SmartUpdate(store).nextDelay(titles.asSequence(), now + hour, 0)
        assertEquals(2 * hour, replanned)
        val batch = titles.filter { smart.isDue(it, now + 3 * hour) }
        assertEquals((0L..180L).toList(), batch.map { it.id })
        assertFalse(smart.isDue(titles[181], now + 3 * hour))
    }

    @Test
    fun `evenly spaced releases fit eight batches plus four repairs in a day`() {
        val titles = List(96) { Title(it.toLong(), now + it * day / 96) }
        var clock = now
        var runs = 0
        while (clock < now + day) {
            clock += smart.nextDelay(titles.asSequence(), clock, 0)!!
            if (clock >= now + day) break
            val batch = titles.filter { smart.isDue(it, clock) }
            assertTrue(batch.isNotEmpty())
            batch.forEach { smart.markChecked(it.id, clock) }
            runs++
        }
        assertTrue(runs + 24 / SmartUpdate.RUN_EVERY_HOURS <= 12)
        assertTrue(store.get(0) >= now)
    }

    private val quiet = SmartUpdate.QUIET_RECHECK_MILLIS

    @Test
    fun `a prediction adds checks but never holds a title for longer than the daily floor`() {
        smart.markChecked(1, now)
        for (expected in listOf(0L, now + 6 * day, now + 28 * day, now - 20 * day)) {
            val title = Title(1, expected)
            assertFalse(smart.isDue(title, now + quiet - 1), "$expected")
            assertTrue(smart.isDue(title, now + quiet), "$expected")
        }
        assertTrue(smart.isDue(Title(1, now + hour), now + hour))
    }

    @Test
    fun `the floor, a batch gap and the jitter together stay within a day`() {
        val titles = List(500) { Title(it.toLong(), now + 9 * day) }
        titles.forEach { smart.markChecked(it.id, now) }
        // Another title was refreshed a moment before the batch was due.
        smart.markChecked(499, now + quiet - 1)
        val planned = now + quiet + smart.nextDelay(titles.asSequence(), now + quiet, 15 * 60_000L)!!
        assertTrue(planned + SmartUpdate.MIN_RUN_GAP_MILLIS <= now + day)
    }

    @Test
    fun `refreshing one title by hand again and again does not hold the others`() {
        val titles = List(20) { Title(it.toLong(), now) }
        var clock = now
        repeat(24) {
            smart.markChecked(0, clock)
            clock += hour
        }
        assertEquals(SmartUpdate.MIN_RUN_GAP_MILLIS, smart.nextDelay(titles.asSequence(), clock, 0))
    }

    @Test
    fun `a check stamped by a clock that ran ahead does not hold the title`() {
        smart.markChecked(1, now + 365 * day)
        smart.markFailed(2, now + 365 * day)
        for (id in 1L..2L) {
            assertTrue(smart.isDue(Title(id, 0), now))
            assertTrue(smart.isDue(Title(id, now - day), now))
        }
    }

    @Test
    fun `a failed check is tried again after six hours even when no release is expected`() {
        smart.markFailed(1, now)
        val title = Title(1, now + 9 * day)
        assertFalse(smart.isDue(title, now + 6 * hour - 1))
        assertTrue(smart.isDue(title, now + 6 * hour))
    }

    @Test
    fun `a fixed interval holds until its own day`() {
        smart.markChecked(1, now)
        val title = Title(1, now + 9 * day, notBefore = now + 9 * day)
        assertFalse(smart.isDue(title, now + 9 * day - 1))
        assertTrue(smart.isDue(title, now + 9 * day))
        // Written while the clock ran ahead: no interval is this long.
        val stray = Title(1, now + 365 * day, notBefore = now + 365 * day)
        assertTrue(smart.isDue(stray, now + quiet))
    }
}
