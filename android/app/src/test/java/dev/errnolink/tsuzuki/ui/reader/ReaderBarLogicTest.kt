package dev.errnolink.tsuzuki.ui.reader

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReaderBarLogicTest {

    // ─────────────────────────────────────────────────────────────────────────
    // 1. Track/fill geometry math
    // ─────────────────────────────────────────────────────────────────────────

    // ─────────────────────────────────────────────────────────────────────────
    // 2. Page-chip and chapter text formatting
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `formatChapterShortName formats integer and decimal chapters`() {
        assertEquals("Ch. 1", formatChapterShortName(1.0, isRecognized = true, name = "First", chapterShortPattern = "Ch. %1\$s"))
        assertEquals("Ch. 12", formatChapterShortName(12.0, isRecognized = true, name = "A Long Night", chapterShortPattern = "Ch. %1\$s"))
        assertEquals("Ch. 12.5", formatChapterShortName(12.5, isRecognized = true, name = "Extra", chapterShortPattern = "Ch. %1\$s"))
        assertEquals("Kap. 12", formatChapterShortName(12.0, isRecognized = true, name = "A Long Night", chapterShortPattern = "Kap. %1\$s"))
    }

    @Test
    fun `formatChapterShortName falls back to name for unrecognized chapters`() {
        assertEquals("Prologue", formatChapterShortName(-1.0, isRecognized = false, name = "Prologue", chapterShortPattern = "Ch. %1\$s"))
        assertEquals("Oneshot", formatChapterShortName(0.0, isRecognized = false, name = "Oneshot", chapterShortPattern = "Ch. %1\$s"))
        assertNull(formatChapterShortName(-1.0, isRecognized = false, name = "   ", chapterShortPattern = "Ch. %1\$s"))
        assertNull(formatChapterShortName(-1.0, isRecognized = false, name = null, chapterShortPattern = "Ch. %1\$s"))
    }

    // ─────────────────────────────────────────────────────────────────────────
    // 3. Carousel neighbour state mapping
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `resolveCarouselNeighbours maps LTR and RTL orders`() {
        val labels = ChapterLabels(previous = "Ch. 11", current = "Ch. 12", next = "Ch. 13")

        val ltr = resolveCarouselNeighbours(labels, isRtl = false)
        assertEquals("Ch. 11", ltr.left.label)
        assertFalse(ltr.left.isNext)
        assertEquals("Ch. 13", ltr.right.label)
        assertTrue(ltr.right.isNext)

        val rtl = resolveCarouselNeighbours(labels, isRtl = true)
        assertEquals("Ch. 13", rtl.left.label)
        assertTrue(rtl.left.isNext)
        assertEquals("Ch. 11", rtl.right.label)
        assertFalse(rtl.right.isNext)
    }

    @Test
    fun `resolveCarouselNeighbours handles absent neighbours`() {
        val labelsNoPrev = ChapterLabels(previous = null, current = "Ch. 1", next = "Ch. 2")
        val ltr = resolveCarouselNeighbours(labelsNoPrev, isRtl = false)
        assertNull(ltr.left.label)
        assertEquals("Ch. 2", ltr.right.label)

        val rtl = resolveCarouselNeighbours(labelsNoPrev, isRtl = true)
        assertEquals("Ch. 2", rtl.left.label)
        assertNull(rtl.right.label)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // 4. Arrow enable and RTL action mapping
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `resolveLeftArrow and resolveRightArrow map correctly in LTR`() {
        // Both enabled
        val left = resolveLeftArrow(isRtl = false, enabledPrevious = true, enabledNext = false, previousLabel = "Previous chapter", nextLabel = "Next chapter")
        assertEquals("Previous chapter", left.contentDescription)
        assertTrue(left.enabled)
        assertFalse(left.isNext)

        val right = resolveRightArrow(isRtl = false, enabledPrevious = false, enabledNext = true, previousLabel = "Previous chapter", nextLabel = "Next chapter")
        assertEquals("Next chapter", right.contentDescription)
        assertTrue(right.enabled)
        assertTrue(right.isNext)

        // Neither enabled
        val leftDisabled = resolveLeftArrow(isRtl = false, enabledPrevious = false, enabledNext = true, previousLabel = "Previous chapter", nextLabel = "Next chapter")
        assertFalse(leftDisabled.enabled)

        val rightDisabled = resolveRightArrow(isRtl = false, enabledPrevious = true, enabledNext = false, previousLabel = "Previous chapter", nextLabel = "Next chapter")
        assertFalse(rightDisabled.enabled)
    }

    @Test
    fun `resolveLeftArrow and resolveRightArrow swap actions and descriptions in RTL`() {
        // In RTL, left arrow triggers next chapter, right arrow triggers previous chapter
        val left = resolveLeftArrow(isRtl = true, enabledPrevious = false, enabledNext = true, previousLabel = "Previous chapter", nextLabel = "Next chapter")
        assertEquals("Next chapter", left.contentDescription)
        assertTrue(left.enabled)
        assertTrue(left.isNext)

        val right = resolveRightArrow(isRtl = true, enabledPrevious = true, enabledNext = false, previousLabel = "Previous chapter", nextLabel = "Next chapter")
        assertEquals("Previous chapter", right.contentDescription)
        assertTrue(right.enabled)
        assertFalse(right.isNext)

        // When opposite is disabled
        val leftDisabled = resolveLeftArrow(isRtl = true, enabledPrevious = true, enabledNext = false, previousLabel = "Previous chapter", nextLabel = "Next chapter")
        assertFalse(leftDisabled.enabled)

        val rightDisabled = resolveRightArrow(isRtl = true, enabledPrevious = false, enabledNext = true, previousLabel = "Previous chapter", nextLabel = "Next chapter")
        assertFalse(rightDisabled.enabled)
    }

    @org.junit.jupiter.api.Test
    fun `chrome shows the page as current over total and nothing before pages load`() {
        org.junit.jupiter.api.Assertions.assertEquals("9 / 30", readerPageCount(9, 30))
        org.junit.jupiter.api.Assertions.assertEquals("30 / 30", readerPageCount(30, 30))
        org.junit.jupiter.api.Assertions.assertEquals(null, readerPageCount(-1, 30))
        org.junit.jupiter.api.Assertions.assertEquals(null, readerPageCount(1, 0))
    }

    @Test
    fun `a jump counts as landed on its page or on the spread showing it`() {
        assertTrue(reportsLanding(23, "23", 23))
        assertTrue(reportsLanding(22, "22-23", 23))
        assertTrue(reportsLanding(23, "23-22", 23))
        assertFalse(reportsLanding(12, "12", 23))
        assertFalse(reportsLanding(22, "22-23", 2))
    }

    @Test
    fun `formatChapterShortName normalizes volume and chapter prefixes when unrecognized`() {
        assertEquals(
            "Vol. 2 · Ch. 10 - Bonus",
            formatChapterShortName(-1.0, isRecognized = false, name = "Volume 02 Chapter 10 - Bonus", chapterShortPattern = "Ch. %1\$s"),
        )
        assertEquals(
            "Vol. 3 · Ch. 4.5",
            formatChapterShortName(-1.0, isRecognized = false, name = "vol. 3 ch. 4.5", chapterShortPattern = "Ch. %1\$s"),
        )
    }
}
