package eu.kanade.tachiyomi.ui.reader

import androidx.lifecycle.SavedStateHandle
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ReaderPositionTest {
    @Test fun pageSelectionStaysWithItsChapterAfterProcessDeath() {
        val saved = SavedStateHandle()
        val reader = ReaderPosition(saved)
        assertEquals(3, reader.initialPage(11, 11, 3))
        reader.save(11, 27)
        assertNull(reader.initialPage(12, 11, 3))
        assertEquals(27, ReaderPosition(saved).initialPage(11, 11, 3))
        reader.save(12, 5)
        val restored = ReaderPosition(saved)
        assertEquals(12L, restored.chapterId)
        assertEquals(5, restored.initialPage(12, 11, 3))
        assertNull(restored.initialPage(13, 11, 3))
    }
}
