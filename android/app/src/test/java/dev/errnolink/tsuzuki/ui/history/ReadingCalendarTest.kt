package dev.errnolink.tsuzuki.ui.history

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ReadingCalendarTest {
    @Test fun ranges() {
        assertEquals("1188 to 1193", chapterRanges((1193 downTo 1188).map(Int::toDouble), "to"))
        assertEquals("6", chapterRanges(listOf(6.0), "to"))
        assertEquals("1 to 2, 4, 4.5, 7 to 8", chapterRanges(listOf(8.0, 1.0, 7.0, 2.0, 4.5, 2.0, 4.0), "to"))
    }

    @Test fun localMidnight() {
        val midnight = Instant.parse("2026-12-21T18:30:00Z").toEpochMilli()
        val zone = ZoneId.of("Asia/Kolkata")
        assertEquals(LocalDate.of(2026, 12, 21), readingDate(midnight - 1, zone))
        assertEquals(LocalDate.of(2026, 12, 22), readingDate(midnight, zone))
        assertEquals(LocalDate.of(2026, 12, 21), readingDate(midnight, ZoneId.of("UTC")))
    }

    @Test fun newestReadingNotFutureClockSkew() {
        val today = LocalDate.of(2026, 1, 1)
        val recorded = setOf(today.minusDays(12), today.plusDays(1), today.minusDays(3))
        assertEquals(today.minusDays(3), openingDay(today, recorded))
        assertEquals(today, openingDay(today, recorded + today))
        assertEquals(today, openingDay(today, emptySet()))
    }

    @Test fun aMonthShowsItsOwnNewestDay() {
        val november = YearMonth.of(2026, 11)
        val recorded = setOf(LocalDate.of(2026, 12, 2), LocalDate.of(2026, 11, 3), LocalDate.of(2026, 11, 30), LocalDate.of(2025, 11, 30))
        assertEquals(LocalDate.of(2026, 11, 30), newestDayOf(november, recorded))
        assertEquals(null, newestDayOf(november.minusMonths(1), recorded))
        assertEquals(null, newestDayOf(november, emptySet()))
    }

    @Test fun quickTapsWhereTheArrowStoodGoOnPaging() {
        val run = PagingRun(pause = 400)
        assertEquals(false, run.goesOn(0))
        run.paged(1_000, moves = true)
        assertEquals(true, run.goesOn(1_250))
        assertEquals(true, run.goesOn(1_600))
        assertEquals(false, run.goesOn(2_100))
        assertEquals(false, run.goesOn(2_200))
        run.paged(3_000, moves = true)
        run.paged(3_100, moves = false)
        assertEquals(false, run.goesOn(3_200))
    }

    @Test fun localeWeek() {
        assertEquals(DayOfWeek.SUNDAY, firstWeekday(Locale.US))
        assertEquals(DayOfWeek.MONDAY, firstWeekday(Locale.FRANCE))
    }

    @Test fun heatSteps() {
        assertEquals(listOf(0, 1, 1, 2, 2, 3, 3, 4, 4), listOf(0, 1, 2, 3, 5, 6, 9, 10, 500).map(::heatLevel))
    }
}
