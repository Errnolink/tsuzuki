package dev.errnolink.tsuzuki.ui.reader

import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode.CONTINUOUS_VERTICAL
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode.DEFAULT
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode.LEFT_TO_RIGHT
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode.RIGHT_TO_LEFT
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode.VERTICAL
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode.WEBTOON
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReadingWayTest {
    @Test
    fun `a series follows its own choice, then its kind, then everyone's`() {
        assertEquals(VERTICAL, ReadingWay(VERTICAL, WEBTOON, LEFT_TO_RIGHT).mode)
        assertEquals(WEBTOON, ReadingWay(DEFAULT, WEBTOON, LEFT_TO_RIGHT).mode)
        assertEquals(LEFT_TO_RIGHT, ReadingWay(DEFAULT, null, LEFT_TO_RIGHT).mode)
        assertEquals(RIGHT_TO_LEFT, ReadingWay(DEFAULT, null, DEFAULT).mode)
    }

    @Test
    fun `a detected strip can only be left for the series itself`() {
        assertTrue(ReadingWay(DEFAULT, WEBTOON, RIGHT_TO_LEFT).keepsHere(onlyHere = false))
        assertFalse(ReadingWay(DEFAULT, null, RIGHT_TO_LEFT).keepsHere(onlyHere = false))
        assertTrue(ReadingWay(DEFAULT, null, RIGHT_TO_LEFT).keepsHere(onlyHere = true))
    }

    @Test
    fun `turning to pages or a strip and back stays within the five stored values`() {
        val pages = ReadingWay(DEFAULT, null, LEFT_TO_RIGHT)
        assertEquals(LEFT_TO_RIGHT, pages.turnedTo(strip = false))
        assertEquals(WEBTOON, pages.turnedTo(strip = true))
        assertEquals(LEFT_TO_RIGHT, ReadingWay(WEBTOON, null, LEFT_TO_RIGHT).turnedTo(strip = false))
        assertEquals(RIGHT_TO_LEFT, ReadingWay(WEBTOON, null, WEBTOON).turnedTo(strip = false))
        assertEquals(CONTINUOUS_VERTICAL, ReadingWay(RIGHT_TO_LEFT, null, CONTINUOUS_VERTICAL).turnedTo(strip = true))
        assertTrue(ReadingMode.entries.none { ReadingWay(it, null, DEFAULT).turnedTo(true) == DEFAULT })
    }
}
