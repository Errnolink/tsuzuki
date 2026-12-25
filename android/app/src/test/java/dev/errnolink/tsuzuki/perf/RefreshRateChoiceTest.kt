package dev.errnolink.tsuzuki.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which way the main window gets its refresh rate, and why. */
class RefreshRateChoiceTest {

    private fun way(maxRate: Float, sdk: Int, supports: () -> Boolean) =
        RefreshRateChoice.of(maxRate, adaptiveAnswer(sdk, supports)).way

    @Test
    fun `a display with adaptive refresh is not forced`() {
        assertEquals(RefreshRateWay.Adaptive, way(120f, 36) { true })
        assertEquals(RefreshRateWay.Adaptive, way(144f, 37) { true })
    }

    @Test
    fun `a display without it is forced as before`() {
        assertEquals(RefreshRateWay.Forced, way(120f, 36) { false })
        assertEquals(RefreshRateWay.Forced, way(90f, 37) { false })
    }

    @Test
    fun `a version that can not answer is not asked and is forced as before`() {
        for (sdk in 26..35) {
            assertEquals(RefreshRateWay.Forced, way(120f, sdk) { error("Android API $sdk was asked") })
            assertEquals(AdaptiveAnswer.CanNotAnswer, adaptiveAnswer(sdk) { true })
        }
    }

    @Test
    fun `a system that fails to answer is forced as before`() {
        assertEquals(RefreshRateWay.Forced, way(120f, 36) { throw NoSuchMethodError("hasArrSupport") })
        assertEquals(RefreshRateWay.Forced, way(120f, 36) { throw IllegalStateException() })
    }

    @Test
    fun `sixty hertz is left alone as before, whatever the system answers`() {
        assertEquals(RefreshRateWay.Untouched, way(60f, 36) { true })
        assertEquals(RefreshRateWay.Untouched, way(60f, 36) { false })
        assertEquals(RefreshRateWay.Untouched, way(60f, 34) { false })
    }

    @Test
    fun `every way has its own reason`() {
        val reasons = AdaptiveAnswer.entries.map { RefreshRateChoice.of(120f, it).reason } + RefreshRateChoice.of(60f, AdaptiveAnswer.Yes).reason
        assertEquals(4, reasons.toSet().size)
        assertTrue(reasons.none { it.isBlank() })
    }
}
