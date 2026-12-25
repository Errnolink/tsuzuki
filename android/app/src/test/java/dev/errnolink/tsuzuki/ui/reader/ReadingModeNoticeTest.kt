package dev.errnolink.tsuzuki.ui.reader

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ReadingModeNoticeTest {
    @Test
    fun `opening and changing mode respect the toggle including automatic webtoon`() {
        assertEquals(ReadingModeNotice.Mode, resolveReadingModeNotice(modeChanged = true, autoWebtoon = false, showMode = true))
        assertEquals(ReadingModeNotice.AutoWebtoon, resolveReadingModeNotice(modeChanged = true, autoWebtoon = true, showMode = true))
        for (automatic in listOf(false, true)) {
            assertEquals(ReadingModeNotice.None, resolveReadingModeNotice(modeChanged = true, autoWebtoon = automatic, showMode = false))
            assertEquals(ReadingModeNotice.None, resolveReadingModeNotice(modeChanged = false, autoWebtoon = automatic, showMode = true))
        }
    }
}
