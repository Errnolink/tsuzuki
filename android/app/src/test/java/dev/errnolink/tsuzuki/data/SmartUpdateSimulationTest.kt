package dev.errnolink.tsuzuki.data

import dev.errnolink.tsuzuki.domain.ReleaseCadencePredictor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import kotlin.random.Random

class SmartUpdateSimulationTest {
    private val hour = 3_600_000L
    private val day = 24 * hour
    private val start = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli()
    private val end = start + 60 * day
    private val period = 6 * hour

    private enum class Kind { WEEKLY, BIWEEKLY, IRREGULAR, LATE, DATE_ONLY, FINISHED, DAILY, MISSING }
    private data class Series(val id: Int, val kind: Kind, val releases: List<Long>)

    private fun generate(id: Int): Series {
        val random = Random(8123 + id)
        val kind = Kind.entries[id % Kind.entries.size]
        var slot = start - 120 * day + random.nextLong(day)
        val releases = mutableListOf<Long>()
        while (slot < end) {
            val actual = slot + when (kind) {
                Kind.LATE -> random.nextLong(18 * hour)
                Kind.IRREGULAR -> random.nextLong(day)
                else -> 0L
            }
            if (actual < end && !(kind == Kind.FINISHED && actual >= start) &&
                !(kind == Kind.MISSING && random.nextInt(4) == 0)
            ) releases.add(actual)
            slot += day * when (kind) {
                Kind.BIWEEKLY -> 14
                Kind.IRREGULAR -> random.nextInt(2, 17)
                Kind.DAILY -> 1
                else -> 7
            }
        }
        return Series(id, kind, releases)
    }

    private class Checks : DetailsFreshness.Store {
        val last = LongArray(500)
        override fun get(mangaId: Long) = last[mangaId.toInt()]
        override fun put(mangaId: Long, at: Long) { last[mangaId.toInt()] = at }
    }

    private inner class Reader(val series: Series) {
        val history = mutableListOf<Chapter>()
        var lastDiscovery = 0L
        var title = SmartUpdate.Title(series.id.toLong(), 0L)
        var checks = 0

        // Only this routine sees publication events. The predictor sees discovered chapters only.
        fun discover(now: Long, delays: MutableList<Long>?): Boolean {
            val before = history.size
            while (history.size < series.releases.size) {
                val published = series.releases[history.size]
                if (published > now) break
                val upload = if (series.kind == Kind.DATE_ONLY) published / day * day else published
                history += Chapter.create().copy(
                    chapterNumber = history.size + 1.0, dateUpload = upload, dateFetch = now,
                )
                if (published >= start) delays?.add(now - published)
            }
            return history.size != before
        }

        // b813efac FetchInterval: keep the two-day grace window, otherwise advance
        // from the previous discovery's UTC midnight, doubling stale intervals.
        fun legacyPrediction(now: Long): Long {
            val today = now / day * day
            if (title.expected in (today - day)..(today + day)) return title.expected
            var gap = ReleaseCadencePredictor.predictIntervalDays(history, ZoneOffset.UTC, 28, now)
            val anchor = (lastDiscovery.takeIf { it > 0 } ?: now) / day * day
            val age = (today - anchor) / day
            while (gap < 28 && age / gap + 1 > 10) gap = minOf(28, gap * 2)
            return anchor + (age / gap + 1) * gap * day
        }

        fun update(now: Long, predicted: Boolean, found: Boolean) {
            val expected = if (predicted) {
                ReleaseCadencePredictor.predictWindow(history, ZoneOffset.UTC, now,
                    finished = series.kind == Kind.FINISHED)?.expected ?: 0L
            } else legacyPrediction(now)
            if (found) lastDiscovery = now
            title = SmartUpdate.Title(title.id, expected)
        }

        fun legacyDue(now: Long, checked: Long): Boolean = when {
            title.expected <= 0 -> now - checked >= 7 * day
            now < title.expected -> false
            checked < title.expected -> true
            else -> now - checked >= 12 * hour
        }
    }

    private fun simulate(inputs: List<Series>, predicted: Boolean): Int {
        val random = Random(9841)
        val checks = Checks()
        val smart = SmartUpdate(checks)
        val readers = inputs.map { series ->
            val reader = Reader(series)
            // Common prehistory: discover on the first six-hour observation after publication.
            for (published in series.releases) {
                if (published >= start) break
                val observed = minOf(((published + period - 1) / period) * period, start - 1)
                if (reader.discover(observed, null)) {
                    reader.update(observed, predicted, true)
                    smart.markChecked(reader.title.id, observed)
                }
            }
            reader
        }
        val active = readers.filter { it.series.kind != Kind.FINISHED }
        val delays = mutableListOf<Long>()
        val requests = IntArray(5)
        var periodic = start
        var planned = Long.MAX_VALUE
        var wakes = 0
        var runs = 0
        var now = start
        fun plan() = now + requireNotNull(smart.nextDelay(
            active.asSequence().map { it.title }, now, random.nextLong(5, 16) * 60_000L,
        ))
        if (predicted) planned = plan()
        while (minOf(periodic, planned) < end) {
            now = minOf(periodic, planned)
            wakes++
            if (now == periodic) periodic += period
            // The new periodic job only repairs a missing one-time request.
            if (predicted && now != planned) {
                if (planned == Long.MAX_VALUE) planned = plan()
                continue
            }
            var checkedAny = false
            for (reader in active) {
                val title = reader.title
                val checked = checks.get(title.id)
                val due = if (predicted) smart.isDue(title, now) else reader.legacyDue(now, checked)
                if (!due) continue
                check(checked < now)
                requests[reader.series.id % requests.size]++
                reader.checks++
                checkedAny = true
                val found = reader.discover(now, delays)
                if (found || title.expected < now / day * day - day) reader.update(now, predicted, found)
                smart.markChecked(title.id, now)
                if (predicted) check(!smart.isDue(reader.title, now))
            }
            if (checkedAny) runs++
            if (predicted) planned = plan()
        }
        val unseen = readers.sumOf { it.series.releases.size - it.history.size }
        val releases = inputs.sumOf { series -> series.releases.count { it >= start } }
        assertEquals(releases, delays.size + unseen)
        assertTrue(delays.all { it >= 0L })
        assertTrue(readers.filter { it.series.kind == Kind.FINISHED }.all { it.checks == 0 })
        assertEquals(readers.sumOf { it.checks }, requests.sum())
        assertTrue(delays.isNotEmpty() && requests.all { it > 0 })
        delays.sort()
        fun fmt(value: Double) = String.format(Locale.ROOT, "%.3f", value)
        fun percentile(percent: Int) = fmt(delays[(delays.size - 1) * percent / 100].toDouble() / hour)
        val name = if (predicted) "predicted" else "b813efac"
        println("$name wakes=$wakes runs=$runs requests=${requests.sum()} requests/day=${fmt(requests.sum() / 60.0)} " +
            "requests/source/day=${requests.map { fmt(it / 60.0) }} discovered=${delays.size} undiscovered=$unseen " +
            "delay_hours mean=${fmt(delays.average() / hour)} median=${percentile(50)} p90=${percentile(90)}")
        return requests.sum()
    }

    @Test
    fun `compare sixty days on five sources using the same five hundred release histories`() {
        val inputs = List(500, ::generate)
        val old = simulate(inputs, false)
        val new = simulate(inputs, true)
        println("request delta=${new - old} (${"%.2f".format(Locale.ROOT, 100.0 * (new - old) / old)}%)")
    }
}
