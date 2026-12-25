package dev.errnolink.tsuzuki.ui.feed

import android.app.Application
import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tachiyomi.core.common.i18n.stringResource

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-rUS")
@ConscryptMode(ConscryptMode.Mode.OFF)
class ReadingLabelsTest {
    @Test fun earlierUnreadProgressIsNotPresentedAsANewChapter() {
        val updates = listOf(111, 112).map { number ->
            FeedChapterItem("$number", 1, number.toLong(), "Title", "Chapter", number.toDouble(), 0, null, true, false)
        }
        fun label(number: Int) = RuntimeEnvironment.getApplication().stringResource(feedReadAction(number.toDouble(), updates))
        assertEquals("Continue", label(98))
        assertEquals("Read", label(111))
        assertEquals("Read", label(112))
    }

    @Test fun olderDaysUseLocalOrderAndOnlyShowOtherYears() {
        val today = LocalDate.of(2026, 12, 25)
        val day = LocalDate.of(2026, 12, 21)
        val uk = ReadingDates(Locale.UK).day(day, today)
        val us = ReadingDates(Locale.US).day(day, today)
        assertTrue(uk, uk.contains("Mon") && uk.contains("21 Dec"))
        assertTrue(us, us.contains("Mon") && us.contains("Dec 21"))
        assertFalse(uk.contains("2026"))
        assertFalse(us.contains("2026"))
        val past = ReadingDates(Locale.UK).day(day.minusYears(1), today)
        assertTrue(past, past.contains("21 Dec 2025"))
    }
}
