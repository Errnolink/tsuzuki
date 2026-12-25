package dev.errnolink.tsuzuki.ui.history

import java.time.YearMonth
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The way back to today in the calendar stands only while another month is open. */
class TodayButtonTest {
    private val thisMonth = YearMonth.of(2026, 12)

    @Test
    fun `no button while today is in view`() {
        assertFalse(showsTodayButton(calendarOpen = false, month = thisMonth, thisMonth = thisMonth))
        assertFalse(showsTodayButton(calendarOpen = false, month = thisMonth.minusMonths(3), thisMonth = thisMonth))
        assertFalse(showsTodayButton(calendarOpen = true, month = thisMonth, thisMonth = thisMonth))
    }

    @Test
    fun `a button while another month is open`() {
        assertTrue(showsTodayButton(calendarOpen = true, month = thisMonth.minusMonths(1), thisMonth = thisMonth))
        assertTrue(showsTodayButton(calendarOpen = true, month = thisMonth.plusMonths(1), thisMonth = thisMonth))
        assertTrue(showsTodayButton(calendarOpen = true, month = YearMonth.of(2025, 12), thisMonth = thisMonth))
    }
}
