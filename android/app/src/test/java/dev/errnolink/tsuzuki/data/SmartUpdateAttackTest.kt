package dev.errnolink.tsuzuki.data

import dev.errnolink.tsuzuki.domain.ReleaseCadencePredictor
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob.Companion.skipReason
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob.Companion.smartTitle
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_OUTSIDE_RELEASE_PERIOD
import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.domain.manga.model.Manga
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.random.Random

/**
 * Plays the same releases to the smart schedule and to the ordinary one, as it was before
 * predictions, and compares when each finds every chapter.
 */
class SmartUpdateAttackTest {
    private val hour = 3_600_000L
    private val day = 24 * hour
    private val start = Instant.parse("2026-01-05T00:00:00Z").toEpochMilli()
    private val end = start + 90 * day

    private enum class Dates { REAL, MISSING, DATE_ONLY, AHEAD, NONSENSE }

    private class Case(
        val releases: List<List<Long>>,
        val dates: Dates = Dates.REAL,
        val off: LongRange = LongRange.EMPTY,
        val down: LongRange = LongRange.EMPTY,
        val clock: (Long) -> Long = { 0L },
        val zone: (Long) -> ZoneId = { ZoneId.of("Asia/Kolkata") },
        val refreshes: List<Long> = emptyList(),
        val fixedDays: Int = 0,
        /** When the reader adds the titles. */
        val added: Long? = null,
    ) {
        fun shifted(by: Long) =
            Case(releases.map { title -> title.map { it + by } }, dates, off, down, clock, zone, refreshes, fixedDays, added)
    }

    private class Entry(val releases: List<Long>, var manga: Manga) {
        val history = mutableListOf<Chapter>()
        val found = mutableMapOf<Long, Long>()
        var next = 0
    }

    private class Checks : DetailsFreshness.Store {
        val at = mutableMapOf<Long, Long>()
        override fun get(mangaId: Long) = at[mangaId] ?: 0L
        override fun put(mangaId: Long, at: Long) { this.at[mangaId] = at }
    }

    private fun Entry.library() = LibraryManga(
        manga, listOf(0L), history.size.toLong(), 0, 0, 0, 0, history.lastOrNull()?.dateUpload ?: 0, 0, 0,
    )

    private fun entries(case: Case) = case.releases.mapIndexed { i, releases ->
        Entry(releases, Manga.create().copy(id = i + 1L, fetchInterval = -case.fixedDays))
    }

    private fun Entry.discover(case: Case, now: Long, device: Long): Boolean {
        val new = mutableListOf<Long>()
        while (next < releases.size && releases[next] <= now) new += releases[next++]
        new.forEachIndexed { i, published ->
            val upload = when (case.dates) {
                Dates.REAL -> published
                // The app stores the moment of discovery when a source has no dates.
                Dates.MISSING -> device
                Dates.DATE_ONLY -> published / day * day
                Dates.AHEAD -> published + 9 * hour
                Dates.NONSENSE -> Random(published).nextLong(start - 900 * day, start + 900 * day)
            }
            history += Chapter.create().copy(
                chapterNumber = history.size + 1.0, dateUpload = upload, dateFetch = device + i + 1,
            )
            found[published] = now
        }
        return new.isNotEmpty()
    }

    private class Outcome(val entries: List<Entry>, val requests: Int, val runs: Int, val log: List<Triple<Long, Long, Manga>> = emptyList())

    private fun smart(case: Case, rules: Set<String>, seed: Int): Outcome = runBlocking {
        val random = Random(seed)
        val all = entries(case)
        val chapters = mockk<GetChaptersByMangaId>()
        coEvery { chapters.await(any(), any()) } answers { all[(firstArg<Long>() - 1).toInt()].history }
        val fetchInterval = FetchInterval(chapters) { true }
        val smart = SmartUpdate(Checks())
        val opened = case.added ?: (start - day)
        var requests = 0
        var runs = 0
        fun device(now: Long) = now + case.clock(now)
        suspend fun check(entry: Entry, now: Long) {
            val device = device(now)
            requests++
            if (now in case.down) return smart.markFailed(entry.manga.id, device)
            val time = Instant.ofEpochMilli(device).atZone(case.zone(now))
            val window = fetchInterval.getWindow(time)
            val found = entry.discover(case, now, device)
            if (found || entry.manga.fetchInterval == 0 || entry.manga.nextUpdate < window.first) {
                val update = fetchInterval.toMangaUpdate(entry.manga, time, window)
                entry.manga = entry.manga.copy(
                    nextUpdate = update.nextUpdate!!,
                    fetchInterval = update.fetchInterval!!,
                    lastUpdate = if (found) device else entry.manga.lastUpdate,
                )
            }
            smart.markChecked(entry.manga.id, device)
        }
        // Opening the title page before adding it reads the chapters without a library check.
        val time = Instant.ofEpochMilli(device(opened)).atZone(case.zone(opened))
        all.forEach { entry ->
            entry.discover(case, opened, device(opened))
            val update = fetchInterval.toMangaUpdate(entry.manga, time, fetchInterval.getWindow(time))
            entry.manga = entry.manga.copy(
                nextUpdate = update.nextUpdate!!, fetchInterval = update.fetchInterval!!, lastUpdate = device(opened),
            )
        }
        fun plan(now: Long) = now + smart.nextDelay(
            all.asSequence().map { it.library().smartTitle(rules, case.zone(now)) }, device(now),
            random.nextLong(5, 16) * 60_000L,
        )!!
        var planned = plan(opened)
        var periodic = opened + 6 * hour
        val refreshes = ArrayDeque(case.refreshes)
        var clock = case.clock(opened)
        while (true) {
            var now = minOf(periodic, planned, refreshes.firstOrNull() ?: Long.MAX_VALUE)
            if (now >= end) break
            if (now == refreshes.firstOrNull()) {
                refreshes.removeFirst()
                check(all.first(), now)
                // The planner keeps pending work that is not later than the new plan.
                planned = minOf(planned, plan(now))
                continue
            }
            if (now in case.off) now = case.off.last + 1
            if (case.clock(now) != clock) {
                // TIME_SET replaces the pending work.
                clock = case.clock(now)
                planned = plan(now)
            }
            if (periodic <= now) {
                periodic = now + 6 * hour
                planned = minOf(planned, plan(now))
            }
            if (planned > now) continue
            val at = device(now)
            val due = all.filter { smart.isDue(it.library().smartTitle(rules, case.zone(now)), at) }
            if (due.isNotEmpty()) runs++
            due.forEach { check(it, now) }
            planned = plan(now)
        }
        Outcome(all, requests, runs)
    }

    /** `b813efac` FetchInterval and queue, or with [app] the ones of today with smart updates off. */
    private fun ordinary(case: Case, rules: Set<String>, every: Long, phase: Long, app: Boolean = false): Outcome {
        val all = entries(case)
        val chapters = mockk<GetChaptersByMangaId>()
        coEvery { chapters.await(any(), any()) } answers { all[(firstArg<Long>() - 1).toInt()].history }
        val fetchInterval = FetchInterval(chapters)
        val log = mutableListOf<Triple<Long, Long, Manga>>()
        val opened = case.added ?: (start - day)
        var requests = 0
        fun Entry.recalculate(device: Long, zone: ZoneId) {
            val now = Instant.ofEpochMilli(device).atZone(zone)
            if (app) {
                val update = runBlocking { fetchInterval.toMangaUpdate(manga, now, fetchInterval.getWindow(now)) }
                manga = manga.copy(nextUpdate = update.nextUpdate!!, fetchInterval = update.fetchInterval!!)
                return
            }
            val today = now.toLocalDate().atStartOfDay(zone)
            val interval = manga.fetchInterval.takeIf { it < 0 }
                ?: ReleaseCadencePredictor.predictIntervalDays(history, zone, 28, device)
            val window = today.minusDays(1).toInstant().toEpochMilli()..today.plusDays(1).toInstant().toEpochMilli()
            if (manga.nextUpdate !in window) {
                val latest = Instant.ofEpochMilli(manga.lastUpdate).atZone(zone).toLocalDate()
                val since = ChronoUnit.DAYS.between(latest, now.toLocalDate()).toInt()
                var gap = kotlin.math.abs(interval)
                if (interval > 0) while (gap < 28 && since.floorDiv(gap) + 1 > 10) gap = minOf(28, gap * 2)
                manga = manga.copy(
                    nextUpdate = latest.plusDays((since.floorDiv(gap) + 1) * gap.toLong()).atStartOfDay()
                        .toEpochSecond(now.offset) * 1000,
                )
            }
            manga = manga.copy(fetchInterval = interval)
        }
        all.forEach {
            it.discover(case, opened, opened + case.clock(opened))
            it.manga = it.manga.copy(lastUpdate = opened + case.clock(opened))
            it.recalculate(opened + case.clock(opened), case.zone(opened))
        }
        var tick = opened + phase
        while (tick < end) {
            val now = if (tick in case.off) case.off.last + 1 else tick
            val device = now + case.clock(now)
            val zone = case.zone(now)
            val today = Instant.ofEpochMilli(device).atZone(zone).toLocalDate().atStartOfDay(zone)
            val windowEnd = today.plusDays(1).toInstant().toEpochMilli() - 1
            val windowStart = today.minusDays(1).toInstant().toEpochMilli()
            for (entry in all) {
                val skipped = if (app) {
                    entry.library().skipReason(rules, windowEnd) != null
                } else {
                    MANGA_OUTSIDE_RELEASE_PERIOD in rules && entry.manga.nextUpdate > windowEnd
                }
                if (skipped) continue
                requests++
                log += Triple(now, entry.manga.id, entry.manga)
                if (now in case.down) continue
                val found = entry.discover(case, now, device)
                if (found || entry.manga.nextUpdate < windowStart) {
                    if (found) entry.manga = entry.manga.copy(lastUpdate = device)
                    entry.recalculate(device, zone)
                }
            }
            tick = if (now > tick) now + every else tick + every
        }
        return Outcome(all, requests, 0, log)
    }

    private fun every(from: Long, step: Long, until: Long = end) = generateSequence(from) { it + step }.takeWhile { it < until }.toList()

    private val history = start - 100 * day
    private val weekly = every(history + 13 * hour, 7 * day)

    private fun cases(): Map<String, Case> = linkedMapOf(
        "weekly, on time" to Case(listOf(weekly)),
        "long break, then a return" to Case(
            listOf(every(history, 7 * day, start - 40 * day) + every(start + 20 * day + 5 * hour, 7 * day)),
        ),
        "two chapters in a day" to Case(listOf(weekly.flatMap { listOf(it, it + 4 * hour) })),
        "a surprise between two releases" to Case(
            listOf((weekly + listOf(start + 24 * day, start + 52 * day)).sorted()),
        ),
        "monthly, then weekly" to Case(
            listOf(every(start - 300 * day, 30 * day, start) + every(start + 3 * day, 7 * day)),
        ),
        "source without dates" to Case(listOf(weekly), Dates.MISSING),
        "source with dates only" to Case(listOf(weekly), Dates.DATE_ONLY),
        "source nine hours ahead" to Case(listOf(weekly), Dates.AHEAD),
        "source with nonsense dates" to Case(listOf(weekly), Dates.NONSENSE),
        "new title, one chapter" to Case(
            listOf(listOf(start) + every(start + 5 * day, 3 * day)), added = start + hour,
        ),
        "clock a year ahead, then corrected" to Case(
            listOf(weekly), clock = { if (it < start + 10 * day) 365 * day else 0L },
        ),
        "clock a year behind, then corrected" to Case(
            listOf(weekly), clock = { if (it < start + 10 * day) -365 * day else 0L },
        ),
        "flight from India to New York" to Case(
            listOf(weekly), zone = { ZoneId.of(if (it < start + 30 * day) "Asia/Kolkata" else "America/New_York") },
        ),
        "release around midnight" to Case(
            listOf(
                every(history, 7 * day).mapIndexed { i, at ->
                    // India midnight is 18:30 UTC.
                    at + 18 * hour + 30 * 60_000L + (if (i % 3 == 0) 10 else -20) * 60_000L
                },
            ),
        ),
        "phone off for a week" to Case(listOf(weekly), off = start + 20 * day..start + 27 * day),
        "phone off, dates only" to Case(
            listOf(weekly), Dates.DATE_ONLY, off = start + 20 * day..start + 27 * day,
        ),
        "source down for three days" to Case(listOf(weekly), down = start + 19 * day..start + 22 * day),
        "one title refreshed every two hours" to Case(
            List(20) { i -> weekly.map { it + i * hour } }, refreshes = every(start, 2 * hour),
        ),
        "irregular" to Case(
            List(40) { i ->
                val random = Random(i)
                generateSequence(history) { it + random.nextLong(hour, 17 * day) }.takeWhile { it < end }.toList()
            },
        ),
    )

    @Test
    fun `with smart updates off every case checks the same titles at the same time as before the branch`() {
        val never = Case(listOf(weekly), fixedDays = FetchInterval.MANUAL_DISABLE)
        val short = Case(listOf(listOf(start - 20 * day, start - 13 * day)))
        val more = mapOf(
            "disabled" to never, "two chapters, then a break" to short,
            "fixed interval" to Case(listOf(every(history, 5 * day)), fixedDays = 3),
        )
        val failures = mutableListOf<String>()
        for ((name, original) in cases() + more) {
            for ((label, rules) in listOf("off" to switchOff, "on" to switchOn)) {
                var before = 0
                var now = 0
                var different = 0
                for (gap in listOf(12, 24, 48)) for (phase in 0..3) {
                    val case = original.shifted(phase * 5 * hour)
                    val base = ordinary(case, rules, gap * hour, phase * 7 * hour)
                    val app = ordinary(case, rules, gap * hour, phase * 7 * hour, app = true)
                    before += base.requests
                    now += app.requests
                    // The stored dates are part of the entry, so a date that only differs counts too.
                    if (base.log != app.log) different++
                }
                val line = String.format(
                    Locale.ROOT, "%-38s predict %-3s checks before %6d, smart updates off %6d, schedules that differ %d of 12",
                    name, label, before, now, different,
                )
                println(line)
                if (different > 0) failures += line
            }
        }
        assertEquals("", failures.joinToString("\n"))
    }

    /**
     * A fixed interval counts from the day a chapter was found, so the ordinary schedule finds the
     * same chapter on different days depending on the hour it runs. Compare the worst of both.
     */
    @Test
    fun `a fixed interval is kept and finds nothing a day later than the ordinary schedule at its worst`() {
        val original = Case(listOf(every(history, 5 * day)), fixedDays = 3)
        for (rules in listOf(switchOff, switchOn)) {
            fun worst(outcome: Outcome, case: Case) = case.releases.single().filter { it > start && it < end - 4 * day }
                .maxOf { (outcome.entries.single().found[it] ?: end) - it }
            var smart = 0L
            var ordinary = 0L
            for (seed in 0..7) {
                val case = original.shifted(seed * 3 * hour)
                smart = maxOf(smart, worst(smart(case, rules, seed), case))
                for (phase in 0..23) ordinary = maxOf(ordinary, worst(ordinary(case, rules, day, phase * hour), case))
            }
            println("fixed interval of three days, $rules: worst ${smart / hour} h, ordinary ${ordinary / hour} h")
            assertTrue(smart <= ordinary + day)
        }
    }

    private val switchOff = emptySet<String>()
    private val switchOn = setOf(MANGA_OUTSIDE_RELEASE_PERIOD)

    @Test
    fun `no case finds a chapter more than a day after the ordinary schedule`() {
        val failures = mutableListOf<String>()
        for ((name, original) in cases()) {
            for ((label, rules) in listOf("off" to switchOff, "on" to switchOn)) {
                var delay = 0L
                var behind = Long.MIN_VALUE
                var missed = 0
                for (seed in 0..7) {
                    // The hour of a release decides how long it waits, so go around the clock.
                    val case = original.shifted(seed * 3 * hour)
                    val smart = smart(case, rules, seed)
                    val schedules = listOf(12, 24, 48).flatMap { gap ->
                        (0 until gap step 5).map { ordinary(case, rules, gap * hour, it * hour) }
                    }
                    smart.entries.forEachIndexed { i, entry ->
                        // Nothing published in the last two days has to be found before the end.
                        for (published in entry.releases.filter { it > (case.added ?: start) && it < end - 2 * day }) {
                            val reachable = listOf(case.off, case.down)
                                .firstOrNull { published in it }?.let { it.last + 1 } ?: published
                            val found = entry.found[published]
                            if (found == null) missed++
                            delay = maxOf(delay, (found ?: end) - reachable)
                            val best = schedules.minOf { it.entries[i].found[published] ?: end }
                            behind = maxOf(behind, (found ?: end) - best)
                        }
                    }
                }
                val line = String.format(
                    Locale.ROOT, "%-38s switch %-3s worst delay %7.1f h, behind ordinary %7.1f h, never found %d",
                    name, label, delay.toDouble() / hour, behind.toDouble() / hour, missed,
                )
                println(line)
                if (behind > day || missed > 0) failures += line
            }
        }
        assertEquals("", failures.joinToString("\n"))
    }

    @Test
    fun `two thousand titles stay within a day and ask at most a third more than a daily schedule`() {
        val case = Case(
            List(2_000) { i ->
                val random = Random(i)
                val step = listOf(1, 3, 7, 7, 7, 14, 30)[i % 7]
                // Every tenth title is asleep.
                val until = if (i % 10 == 0) start - 60 * day else end
                every(history + random.nextLong(step * day), step * day, until)
                    .map { it + random.nextLong(6 * hour) }.sorted()
            },
        )
        val smart = smart(case, switchOff, 1)
        val worst = smart.entries.maxOf { entry ->
            entry.releases.filter { it > start && it < end - 2 * day }.maxOfOrNull { (entry.found[it] ?: end) - it } ?: 0L
        }
        val delays = smart.entries.flatMap { entry ->
            entry.releases.filter { it > start && it < end - 2 * day }.map { (entry.found[it] ?: end) - it }
        }.sorted()
        fun outcome(name: String, delays: List<Long>, outcome: Outcome) = println(
            String.format(
                Locale.ROOT, "%-32s requests/day %6.0f, median delay %5.1f h, p90 %5.1f h, worst %6.1f h",
                name, outcome.requests / 91.0, delays[delays.size / 2].toDouble() / hour,
                delays[delays.size * 9 / 10].toDouble() / hour, delays.last().toDouble() / hour,
            ),
        )
        outcome("2000 titles, smart", delays, smart)
        println("runs/day ${smart.runs / 91.0}")
        assertTrue(smart.requests / 91 <= 2_000 * 4 / 3, "requests per day ${smart.requests / 91}")
        for ((label, rules) in listOf("daily, switch off" to switchOff, "daily, switch on" to switchOn)) {
            val ordinary = ordinary(case, rules, day, 7 * hour)
            outcome(
                "2000 titles, $label",
                ordinary.entries.flatMap { entry ->
                    entry.releases.filter { it > start && it < end - 2 * day }.map { (entry.found[it] ?: end) - it }
                }.sorted(),
                ordinary,
            )
        }
        assertTrue(worst <= day, "worst delay ${worst.toDouble() / hour} h")
        assertTrue(smart.runs / 91.0 <= 9.0, "runs per day ${smart.runs / 91.0}")
    }
}
