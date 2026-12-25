package dev.errnolink.tsuzuki.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import java.time.ZoneOffset
import java.time.ZonedDateTime

class ReleaseCadencePredictorTest {

    private val zone = ZoneOffset.UTC
    private val base = ZonedDateTime.parse("2026-06-01T00:00:00Z")
    private val nowMillis = base.plusDays(120).toInstant().toEpochMilli()
    @Test
    fun `keeps the usual hour and returns confidence`() {
        val chapters = (0..3).map { i ->
            Chapter.create().copy(
                chapterNumber = i.toDouble(),
                dateUpload = base.plusDays(i * 7L).withHour(21).toInstant().toEpochMilli(),
            )
        }
        val prediction = ReleaseCadencePredictor.predictWindow(chapters, zone, base.plusDays(25).toInstant().toEpochMilli())
        val centerHour = java.time.Instant.ofEpochMilli((prediction!!.earliest + prediction.latest) / 2).atZone(zone).hour
        assertEquals(21, centerHour)
        assert(prediction.confidence > 0.5)
    }

    @Test
    fun `uses first seen time when uploads are date only`() {
        val chapters = (0..3).map { i ->
            Chapter.create().copy(
                chapterNumber = i.toDouble(),
                dateUpload = base.plusDays(i * 7L).toInstant().toEpochMilli(),
                dateFetch = base.plusDays(i * 7L).withHour(19).toInstant().toEpochMilli(),
            )
        }
        val prediction = ReleaseCadencePredictor.predictWindow(chapters, zone, base.plusDays(25).toInstant().toEpochMilli())
        val centerHour = java.time.Instant.ofEpochMilli((prediction!!.earliest + prediction.latest) / 2).atZone(zone).hour
        assertEquals(19, centerHour)
    }

    @Test
    fun `does not predict finished series`() {
        val chapters = (0..3).map { Chapter.create().copy(dateUpload = base.plusDays(it * 7L).toInstant().toEpochMilli()) }
        assertEquals(null, ReleaseCadencePredictor.predictWindow(chapters, zone, nowMillis, finished = true))
    }

    @Test
    fun `uses circular time around midnight`() {
        val chapters = listOf(1410, 30, 1410, 30).mapIndexed { i, minutes ->
            Chapter.create().copy(
                chapterNumber = i.toDouble(),
                dateUpload = base.plusDays(i * 7L).plusMinutes(minutes.toLong()).toInstant().toEpochMilli(),
            )
        }
        val prediction = ReleaseCadencePredictor.predictWindow(chapters, zone, base.plusDays(25).toInstant().toEpochMilli())!!
        val hour = java.time.Instant.ofEpochMilli((prediction.earliest + prediction.latest) / 2).atZone(zone).hour
        assertEquals(0, hour)
    }

    @Test
    fun `a release just after midnight is not expected a day late`() {
        // The usual clock is 23:50, the last release came at 00:10.
        val minutes = listOf(1430, 1420, 1430, 10)
        val chapters = minutes.mapIndexed { i, minute ->
            val day = base.plusDays(i * 7L + if (minute < 720) 1 else 0)
            Chapter.create().copy(chapterNumber = i + 1.0, dateUpload = day.plusMinutes(minute.toLong()).toInstant().toEpochMilli())
        }
        val last = java.time.Instant.ofEpochMilli(chapters.last().dateUpload).atZone(zone)
        val prediction = ReleaseCadencePredictor.predictWindow(chapters, zone, last.plusHours(1).toInstant().toEpochMilli())!!
        val late = prediction.expected - last.plusDays(7).toInstant().toEpochMilli()
        assert(late in -3 * 3_600_000L..0L) { "expected ${late / 3_600_000.0} h after the weekly time" }
    }

    @Test
    fun `finding a dated chapter late does not push back the next release`() {
        val chapters = (0..3).map { i ->
            val released = base.plusDays(i * 7L)
            Chapter.create().copy(
                chapterNumber = i + 1.0,
                dateUpload = released.toInstant().toEpochMilli(),
                dateFetch = released.plusDays(if (i == 3) 6 else 0).withHour(19).toInstant().toEpochMilli(),
            )
        }
        val prediction = ReleaseCadencePredictor.predictWindow(
            chapters, zone, base.plusDays(28).toInstant().toEpochMilli(),
        )!!
        assertEquals(base.plusDays(28).withHour(19).toInstant().toEpochMilli(), prediction.expected)
    }

    @Test
    fun `date-only history imported together has no release clock`() {
        val chapters = (1..7).map {
            Chapter.create().copy(dateUpload = base.plusDays(it.toLong()).toInstant().toEpochMilli(), dateFetch = nowMillis - it)
        }
        assertEquals(null, ReleaseCadencePredictor.predictWindow(chapters, zone, nowMillis))
    }

    @Test
    fun `daily wall time survives spring forward`() {
        val next = ZonedDateTime.parse("2026-03-08T21:00:00-04:00[America/New_York]")
        val chapters = (1..6).map { Chapter.create().copy(dateUpload = next.minusDays(it.toLong()).toInstant().toEpochMilli()) }
        val prediction = ReleaseCadencePredictor.predictWindow(chapters, next.zone, next.minusHours(5).toInstant().toEpochMilli())
        assertEquals(next.toInstant().toEpochMilli(), prediction?.expected)
    }

    @Test
    fun `recognizes near-weekly release drift and snaps to 7 days`() {
        val chapters = listOf(0L, 6L, 14L, 21L, 28L, 35L).mapIndexed { i, dayOffset ->
            Chapter.create().copy(
                chapterNumber = (i + 1).toDouble(),
                dateUpload = base.plusDays(dayOffset).toInstant().toEpochMilli(),
            )
        }
        assertEquals(7, ReleaseCadencePredictor.predictIntervalDays(chapters, zone, maxInterval = 28, nowMillis))
    }

    @Test
    fun `ignores backdated reupload noise and future upload dates`() {
        val chapters = listOf(
            Chapter.create().copy(chapterNumber = 1.0, dateUpload = base.plusDays(40).toInstant().toEpochMilli()),
            Chapter.create().copy(chapterNumber = 2.0, dateUpload = base.plusDays(2).toInstant().toEpochMilli()),
            Chapter.create().copy(chapterNumber = 3.0, dateUpload = base.plusDays(4).toInstant().toEpochMilli()),
            Chapter.create().copy(chapterNumber = 4.0, dateUpload = base.plusDays(6).toInstant().toEpochMilli()),
            Chapter.create().copy(chapterNumber = 5.0, dateUpload = base.plusDays(8).toInstant().toEpochMilli()),
            Chapter.create().copy(chapterNumber = 6.0, dateUpload = base.plusDays(200).toInstant().toEpochMilli()),
        )
        assertEquals(2, ReleaseCadencePredictor.predictIntervalDays(chapters, zone, maxInterval = 28, nowMillis))
    }
}
