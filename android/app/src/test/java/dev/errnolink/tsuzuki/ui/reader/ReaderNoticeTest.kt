package dev.errnolink.tsuzuki.ui.reader

import androidx.compose.ui.platform.AccessibilityManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReaderNoticeTest {
    private fun system(answer: (Long) -> Long) = object : AccessibilityManager {
        override fun calculateRecommendedTimeoutMillis(originalTimeoutMillis: Long, containsIcons: Boolean, containsText: Boolean, containsControls: Boolean): Long {
            assertTrue(containsText && !containsControls, "a notice is only read")
            return answer(originalTimeoutMillis)
        }
    }

    @Test
    fun `the system says how long a notice stays`() {
        assertEquals(1_600L, noticeHoldMillis(null), "no answer")
        assertEquals(1_600L, noticeHoldMillis(system { it }), "nothing set, or a phone before Android 10")
        assertEquals(30_000L, noticeHoldMillis(system { 30_000L }))
        assertEquals(1_600L, noticeHoldMillis(system { 200L }), "never shorter than before")
    }
}
