package dev.errnolink.tsuzuki.ui.details.covers

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CoverTravelTest {
    private fun at(step: CoverStep, gallery: Boolean = true) = CoverTravel(step).apply { hasGallery = gallery; height = 1000f; rise = 1000f; flingSpeed = 1000f }

    @Test
    fun `the covers follow the finger up, and back down before it lets go`() {
        val travel = at(CoverStep.Big)
        assertTrue(travel.grab())
        assertEquals(-400f, travel.drag(-400f))
        assertEquals(1.4f, travel.position, 1e-4f)
        travel.drag(300f)
        assertEquals(1.1f, travel.position, 1e-4f)
        assertEquals(CoverStep.Big, travel.letGo(0f))
        assertFalse(travel.held)
    }

    @Test
    fun `one finger can go past the big cover towards the title page`() {
        val travel = at(CoverStep.Big)
        travel.grab()
        travel.drag(-100f)
        travel.drag(350f)
        assertEquals(1f, travel.position)
        assertEquals(250f, travel.pull, 1e-3f)
        assertEquals(CoverStep.Page, travel.letGo(0f))
    }

    @Test
    fun `a slow finger decides by the way it went`() {
        fun after(step: CoverStep, dy: Float, speed: Float = 0f) = at(step).run { grab(); drag(dy); letGo(speed) }
        assertEquals(CoverStep.Big, after(CoverStep.Big, -200f))
        assertEquals(CoverStep.Gallery, after(CoverStep.Big, -350f))
        assertEquals(CoverStep.Gallery, after(CoverStep.Gallery, 200f))
        assertEquals(CoverStep.Big, after(CoverStep.Gallery, 350f))
        assertEquals(CoverStep.Big, after(CoverStep.Big, 80f))
        assertEquals(CoverStep.Page, after(CoverStep.Big, 200f))
        assertEquals(CoverStep.Gallery, after(CoverStep.Gallery, 0f))
    }

    @Test
    fun `a quick finger decides by where it goes`() {
        fun after(step: CoverStep, dy: Float, speed: Float) = at(step).run { grab(); drag(dy); letGo(speed) }
        assertEquals(CoverStep.Gallery, after(CoverStep.Big, -60f, -2000f))
        assertEquals(CoverStep.Big, after(CoverStep.Big, -600f, 2000f))
        assertEquals(CoverStep.Big, after(CoverStep.Gallery, 60f, 2000f))
        assertEquals(CoverStep.Page, after(CoverStep.Big, 40f, 2000f))
        assertEquals(CoverStep.Big, after(CoverStep.Big, 300f, -2000f))
    }

    @Test
    fun `from the gallery a swipe down stops at the big cover`() {
        val travel = at(CoverStep.Gallery)
        travel.grab()
        assertEquals(1000f, travel.drag(5000f))
        assertEquals(1f, travel.position)
        assertEquals(0f, travel.pull)
        assertEquals(CoverStep.Big, travel.letGo(5000f))
    }

    @Test
    fun `without other covers there is nothing above`() {
        val travel = at(CoverStep.Big, gallery = false)
        travel.grab()
        assertEquals(0f, travel.drag(-500f), 0f + 1e-6f)
        assertEquals(1f, travel.position)
        assertEquals(CoverStep.Big, travel.letGo(-3000f))
    }

    @Test
    fun `a finger can't hold the cover while it flies from the title page`() {
        val travel = at(CoverStep.Page)
        assertFalse(travel.grab())
        assertEquals(0f, travel.drag(-100f))
    }

    @Test
    fun `back takes the steps in order`() {
        val travel = at(CoverStep.Gallery)
        assertEquals(CoverStep.Big, travel.back())
        travel.jumpTo(CoverStep.Big)
        assertEquals(CoverStep.Page, travel.back())
        travel.jumpTo(CoverStep.Page)
        assertNull(travel.back())
    }

    @Test
    fun `the system's back shows where it leads`() {
        val gallery = at(CoverStep.Gallery).apply { peekBack(1f) }
        assertTrue(gallery.position in 1.8f..1.95f)
        // The lifted cover starts on the way it came.
        val big = at(CoverStep.Big).apply { peekBack(0.5f) }
        assertTrue(big.position in 0.9f..0.99f)
        assertEquals(0f, big.pull)
        big.jumpTo(CoverStep.Big)
        assertEquals(1f, big.position)
    }

    @Test
    fun `the grid stays under the finger, whatever the height of the screen`() {
        val travel = at(CoverStep.Big).apply { rise = 200f }
        travel.grab()
        assertEquals(-100f, travel.drag(-100f))
        assertEquals(1.5f, travel.position, 1e-4f)
        // What is left over scrolls the covers.
        assertEquals(-100f, travel.drag(-250f))
        assertEquals(2f, travel.position)
    }

    @Test
    fun `the way up can be turned round half way`() = kotlinx.coroutines.test.runTest {
        val clock = androidx.compose.runtime.BroadcastFrameClock()
        val scope = kotlinx.coroutines.CoroutineScope(coroutineContext + clock)
        val travel = at(CoverStep.Page)
        var arrived: String? = null
        fun frames(count: Int, from: Int) = repeat(count) { testScheduler.runCurrent(); clock.sendFrame((from + it) * 16_000_000L); testScheduler.runCurrent() }
        val spec = androidx.compose.animation.core.spring<Float>(1f, 224f)
        travel.moveTo(CoverStep.Big, scope, spec) { arrived = "big" }
        frames(8, 0)
        val half = travel.position
        assertTrue(half in 0.1f..0.95f, "half way: $half")
        travel.moveTo(CoverStep.Page, scope, spec) { arrived = "page" }
        frames(3, 8)
        assertTrue(travel.position < half + 0.15f && travel.position > 0f, "no jump: ${travel.position}")
        frames(120, 11)
        assertEquals(0f, travel.position)
        assertEquals("page", arrived)
    }

    @Test
    fun `a cover is as large as fits, whole, on its lower edge`() {
        val area = androidx.compose.ui.geometry.Rect(0f, 100f, 300f, 700f)
        assertEquals(androidx.compose.ui.geometry.Rect(0f, 250f, 300f, 700f), fitted(area, 2f / 3f))
        assertEquals(androidx.compose.ui.geometry.Rect(0f, 550f, 300f, 700f), fitted(area, 2f))
        assertEquals(androidx.compose.ui.geometry.Rect(75f, 100f, 225f, 700f), fitted(area, 0.25f))
    }
}
