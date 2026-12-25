package dev.errnolink.tsuzuki.ui.shell

import androidx.compose.ui.geometry.Rect
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class HeaderFieldRectsTest {
    private val row = Rect(16f, 30f, 396f, 78f)

    @Test
    fun `on a phone the field and its close fill the row`() {
        assertEquals(Rect(16f, 30f, 340f, 78f) to Rect(348f, 30f, 396f, 78f), headerFieldRects(row, 600f, centred = true, gap = 8f, mirrored = false))
    }

    @Test
    fun `right to left the close is at the left`() {
        assertEquals(Rect(72f, 30f, 396f, 78f) to Rect(16f, 30f, 64f, 78f), headerFieldRects(row, null, centred = true, gap = 8f, mirrored = true))
    }

    @Test
    fun `beside another pane they keep to the start, and else to the middle`() {
        val wide = Rect(16f, 0f, 1016f, 48f)
        assertEquals(Rect(16f, 0f, 260f, 48f) to Rect(268f, 0f, 316f, 48f), headerFieldRects(wide, 300f, centred = false, gap = 8f, mirrored = false))
        assertEquals(316f, headerFieldRects(wide, 400f, centred = true, gap = 8f, mirrored = false).first.left)
        assertEquals(716f, headerFieldRects(wide, 300f, centred = false, gap = 8f, mirrored = true).second.left)
    }
}
