// Adapted from Neko (nekomangaorg/Neko, Apache-2.0): app/src/test/java/eu/kanade/tachiyomi/ui/reader/model/ReaderNavigationStateTest.kt
package dev.errnolink.tsuzuki.reader.engine.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReaderNavigationStateTest {

    @Test
    fun `ReaderNavCommand ScrollToPage holds page index and animation flag`() {
        val cmdAnimated = ReaderNavCommand.ScrollToPage(pageIndex = 5, animated = true)
        assertEquals(5, cmdAnimated.pageIndex)
        assertTrue(cmdAnimated.animated)

        val cmdNonAnimated = ReaderNavCommand.ScrollToPage(pageIndex = 5, animated = false)
        assertFalse(cmdNonAnimated.animated)

        val cmdWithChapter =
            ReaderNavCommand.ScrollToPage(pageIndex = 5, animated = true, chapterId = 100L)
        assertEquals(100L, cmdWithChapter.chapterId)
    }

    @Test
    fun `ReaderNavCommand SnapToPage holds target page index and chapter id`() {
        val cmd = ReaderNavCommand.SnapToPage(pageIndex = 12)
        assertEquals(12, cmd.pageIndex)
        assertEquals(null, cmd.chapterId)

        val cmdWithChapter = ReaderNavCommand.SnapToPage(pageIndex = 0, chapterId = 200L)
        assertEquals(0, cmdWithChapter.pageIndex)
        assertEquals(200L, cmdWithChapter.chapterId)
    }

    @Test
    fun `ReaderNavCommand ScrollToItem holds item index and animation flag`() {
        val cmd = ReaderNavCommand.ScrollToItem(itemIndex = 7, animated = false)
        assertEquals(7, cmd.itemIndex)
        assertFalse(cmd.animated)
    }

    @Test
    fun `ReaderNavCommand StepPage holds forward direction`() {
        val cmdForward = ReaderNavCommand.StepPage(forward = true)
        assertTrue(cmdForward.forward)

        val cmdBackward = ReaderNavCommand.StepPage(forward = false)
        assertFalse(cmdBackward.forward)
    }

    @Test
    fun `ReaderNavCommand ScrollByDelta holds delta amount`() {
        val cmd = ReaderNavCommand.ScrollByDelta(delta = 150.5f)
        assertEquals(150.5f, cmd.delta, 0.001f)
    }
}
