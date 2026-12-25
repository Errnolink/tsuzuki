package dev.errnolink.tsuzuki.ui.feed

import androidx.compose.ui.geometry.Size
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FeedCoverTest {
    private val slot = Size(357f, 536f)

    private fun drawn(width: Int, height: Int): Size {
        val source = Size(width.toFloat(), height.toFloat())
        val scale = FeedCoverScale.computeScaleFactor(source, slot)
        return Size(source.width * scale.scaleX, source.height * scale.scaleY)
    }

    @Test fun `no cover is cut or bent, whatever its shape`() {
        listOf(620 to 1000, 700 to 1000, 707 to 1000, 750 to 1000, 600 to 600, 1600 to 900, 800 to 12_000).forEach { (width, height) ->
            val drawn = drawn(width, height)
            assertTrue(drawn.width <= slot.width + 0.01f && drawn.height <= slot.height + 0.01f, "$width x $height stays inside")
            assertEquals(width / height.toFloat(), drawn.width / drawn.height, 0.001f, "$width x $height keeps its shape")
        }
    }

    @Test fun `a pixel lost to rounding leaves no strip`() {
        listOf(600 to 900, 357 to 535, 356 to 536).forEach { (width, height) ->
            val drawn = drawn(width, height)
            assertEquals(slot.width, drawn.width, 0.01f)
            assertEquals(slot.height, drawn.height, 0.01f)
        }
    }

    @Test fun `thin strips carry on the cover and wide gaps are a backdrop`() {
        listOf(620 to 1000, 700 to 1000, 707 to 1000, 750 to 1000)
            .forEach { (width, height) -> assertEquals(FeedGround.Edges, FeedGround.behind(width, height), "$width x $height") }
        listOf(600 to 600, 1600 to 900, 800 to 12_000)
            .forEach { (width, height) -> assertEquals(FeedGround.Backdrop, FeedGround.behind(width, height), "$width x $height") }
    }

    @Test fun `nothing lies behind a 2 to 3 cover or one of unknown size`() {
        assertNull(FeedGround.behind(400, 600))
        assertNull(FeedGround.behind(0, 0))
        assertNull(FeedGround.behind(-1, 600))
    }
}
