package dev.errnolink.tsuzuki.ui.updates

import java.time.LocalDate
import java.time.YearMonth
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ReleaseDaysTest {
    private val today = LocalDate.of(2026, 12, 24)
    private val december = YearMonth.of(2026, 12)
    private val expected = listOf(26, 24, 31).map { LocalDate.of(2026, 12, it) }.toSet() + LocalDate.of(2027, 2, 3)

    @Test
    fun `the page opens on today, or on the next day with a release`() {
        assertEquals(today, releaseDay(december, null, today, expected))
        assertEquals(LocalDate.of(2026, 12, 26), releaseDay(december, null, today, expected - today))
    }

    @Test
    fun `another month opens on its first release and the picked day waits in its own`() {
        val picked = LocalDate.of(2026, 12, 28)
        assertEquals(picked, releaseDay(december, picked, today, expected))
        assertEquals(LocalDate.of(2027, 2, 3), releaseDay(YearMonth.of(2027, 2), picked, today, expected))
        assertNull(releaseDay(YearMonth.of(2027, 1), picked, today, expected))
    }

    @Test
    fun `later days follow in order, over the end of the month and from a month without any`() {
        assertEquals(listOf(LocalDate.of(2026, 12, 31), LocalDate.of(2027, 2, 3)), daysAfter(LocalDate.of(2026, 12, 26), december, expected))
        assertEquals(listOf(LocalDate.of(2027, 2, 3)), daysAfter(null, YearMonth.of(2027, 1), expected))
    }
}
