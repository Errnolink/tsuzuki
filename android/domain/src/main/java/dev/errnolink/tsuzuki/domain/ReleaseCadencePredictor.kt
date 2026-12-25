package dev.errnolink.tsuzuki.domain

import tachiyomi.domain.chapter.model.Chapter
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Predicts release intervals from clean upload dates while ignoring future-dated or out-of-order
 * backdated drops, then snaps close cadence medians to weekly/biweekly/monthly schedules.
 */
object ReleaseCadencePredictor {

    private const val ONE_DAY_MILLIS = 86_400_000L
    private const val MINUTES_PER_DAY = 1440.0

    fun predictIntervalDays(
        chapters: List<Chapter>,
        zone: ZoneId,
        maxInterval: Int,
        nowMillis: Long? = null,
    ): Int {
        val chapterWindow = if (chapters.size <= 8) 3 else 10
        val uploadDates = cleanUploadDays(chapters, zone, nowMillis, chapterWindow)
        val fetchDates = distinctRecentDays(chapters.map { it.dateFetch }, zone, chapterWindow)

        val interval = when {
            uploadDates.size >= 3 -> snapCadence(medianGapDays(uploadDates), maxInterval)
            fetchDates.size >= 3 -> snapCadence(medianGapDays(fetchDates), maxInterval)
            else -> 7
        }
        return interval.coerceIn(1, maxInterval)
    }

    data class Window(
        val earliest: Long,
        val latest: Long,
        val confidence: Double,
        val intervalDays: Int,
    ) {
        val expected: Long get() = earliest + (latest - earliest) / 2
    }

    /**
     * Predicts the next release window without changing database state. Upload timestamps are
     * preferred when they carry a meaningful local time; date-only and midnight timestamps use
     * the first-seen times instead.
     */
    fun predictWindow(
        chapters: List<Chapter>,
        zone: ZoneId,
        nowMillis: Long,
        maxInterval: Int = 28,
        finished: Boolean = false,
    ): Window? {
        if (finished || chapters.isEmpty()) return null
        val interval = predictIntervalDays(chapters, zone, maxInterval, nowMillis)
        val recentChapters = chapters.asSequence()
            .filter { it.dateUpload <= nowMillis }
            .sortedByDescending { if (it.dateUpload > 0L) it.dateUpload else it.dateFetch }
            .distinctBy { (if (it.dateUpload > 0L) it.dateUpload else it.dateFetch) / 60_000 }
            .take(10).toList()
        // Sync assigns adjacent milliseconds to all chapters imported together. An import
        // tells us nothing about publication time, but its source timestamps are still valid.
        val fetchCounts = chapters.filter { it.dateFetch > 0 }.groupingBy { it.dateFetch / 60_000 }.eachCount()
        val times = recentChapters.mapNotNull { chapter ->
            meaningfulTime(chapter.dateUpload, zone) ?: chapter.dateFetch
                .takeIf { it in 1..nowMillis && fetchCounts[it / 60_000] == 1 }
                ?.let { firstSeen(chapter, it, zone) }
        }
        val ordered = times.sortedDescending().distinctBy { it.toLocalDate() }.take(8).asReversed()
        if (ordered.size < 3) return null
        val gaps = ordered.zipWithNext().map { (a, b) ->
            java.time.Duration.between(a, b).toMinutes().toDouble() / MINUTES_PER_DAY
        }.filter { it > 0.25 }
        if (gaps.isEmpty()) return null
        val median = gaps.sorted()[gaps.size / 2]
        val spread = gaps.map { kotlin.math.abs(it - median) }.average()
        val latestChapter = ordered.last()
        val next = latestChapter.plusDays(interval.toLong())
        val radians = ordered.map { it.toLocalTime().toSecondOfDay() * (2.0 * Math.PI / 86_400.0) }
        val sin = radians.sumOf(::sin) / radians.size
        val cos = radians.sumOf(::cos) / radians.size
        val seconds = ((atan2(sin, cos) / (2.0 * Math.PI) * 86_400.0) + 86_400.0) % 86_400.0
        val clock = java.time.LocalTime.ofSecondOfDay((seconds.roundToInt() % 86_400).toLong())
        // Resolve wall time on the release date, not elapsed seconds since midnight on a DST day.
        // Around midnight the usual clock can belong to the day before: 23:50 for a 00:10 release.
        val center = listOf(1L, 0L)
            .map { next.toLocalDate().minusDays(it).atTime(clock).atZone(zone) }
            .minBy { java.time.Duration.between(it, next).abs() }
        if (center.plusDays(maxOf(30L, interval * 2L)).toInstant().toEpochMilli() < nowMillis) return null
        val wideHours = (6.0 + spread * 4.0).coerceIn(6.0, 36.0)
        val confidence = (1.0 - spread / 3.0).coerceIn(0.15, 0.95) *
            (if (recentChapters.count { meaningfulTime(it.dateUpload, zone) != null } >= 3) 1.0 else 0.65) *
            (if (gaps.size >= 4) 1.0 else 0.8)
        val half = (wideHours * 3600 / 2).roundToInt().toLong()
        return Window(
            center.minusSeconds(half).toInstant().toEpochMilli(),
            center.plusSeconds(half).toInstant().toEpochMilli(),
            confidence,
            interval,
        )
    }

    /**
     * The clock of the first sighting on the day the source gives. A phone that was off finds the
     * chapter days later, and counting from there would push the next release back as well.
     */
    private fun firstSeen(chapter: Chapter, fetched: Long, zone: ZoneId): ZonedDateTime {
        val seen = Instant.ofEpochMilli(fetched).atZone(zone)
        if (chapter.dateUpload <= 0L) return seen
        val dateZone = if (chapter.dateUpload % ONE_DAY_MILLIS == 0L) java.time.ZoneOffset.UTC else zone
        val released = Instant.ofEpochMilli(chapter.dateUpload).atZone(dateZone).toLocalDate()
            .atTime(seen.toLocalTime()).atZone(zone)
        return if (released.isBefore(seen)) released else seen
    }

    private fun meaningfulTime(timestamp: Long, zone: ZoneId): ZonedDateTime? {
        if (timestamp <= 0L || timestamp % ONE_DAY_MILLIS == 0L) return null
        val dateTime = ZonedDateTime.ofInstant(Instant.ofEpochMilli(timestamp), zone)
        return dateTime.takeUnless { it.toLocalTime() == java.time.LocalTime.MIDNIGHT }
    }

    private fun cleanUploadDays(
        chapters: List<Chapter>,
        zone: ZoneId,
        nowMillis: Long?,
        limit: Int,
    ): List<LocalDateTime> {
        val validUploads = chapters.filter { ch ->
            ch.dateUpload > 0L && (nowMillis == null || ch.dateUpload <= nowMillis + ONE_DAY_MILLIS)
        }
        val numbered = validUploads.filter { it.chapterNumber > 0.0 }
        val filtered = if (numbered.map { it.chapterNumber }.distinct().size >= 3) {
            var oldestAcceptable = Long.MAX_VALUE
            val kept = ArrayList<Chapter>(validUploads.size)
            for (ch in numbered.sortedByDescending { it.chapterNumber }) {
                if (oldestAcceptable == Long.MAX_VALUE || ch.dateUpload <= oldestAcceptable + ONE_DAY_MILLIS) {
                    kept += ch
                    if (ch.dateUpload < oldestAcceptable) oldestAcceptable = ch.dateUpload
                }
            }
            kept
        } else {
            validUploads
        }
        return distinctRecentDays(filtered.map { it.dateUpload }, zone, limit)
    }

    private fun distinctRecentDays(timestamps: List<Long>, zone: ZoneId, limit: Int): List<LocalDateTime> =
        timestamps.asSequence()
            .filter { it > 0L }
            .sortedDescending()
            .map { ZonedDateTime.ofInstant(Instant.ofEpochMilli(it), zone).toLocalDate().atStartOfDay() }
            .distinct()
            .take(limit)
            .toList()

    private fun medianGapDays(days: List<LocalDateTime>): Int {
        val ranges = days.windowed(2) { (newer, older) ->
            java.time.temporal.ChronoUnit.DAYS.between(older, newer).toInt()
        }.sorted()
        return ranges[(ranges.size - 1) / 2]
    }

    private fun snapCadence(median: Int, maxInterval: Int): Int {
        val candidate = when {
            abs(median - 7) <= 1 -> 7
            abs(median - 14) <= 1 -> 14
            median in 27..32 -> 30
            else -> median
        }
        return candidate.coerceAtMost(maxInterval)
    }
}
