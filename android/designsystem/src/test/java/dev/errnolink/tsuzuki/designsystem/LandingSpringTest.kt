package dev.errnolink.tsuzuki.designsystem

import androidx.compose.animation.core.FloatAnimationSpec
import androidx.compose.animation.core.FloatSpringSpec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class LandingSpringTest {
    private val specs = mapOf(
        "open" to KasaneSprings.zoomOpen(),
        "back" to KasaneSprings.zoomBack(),
        "commit" to KasaneSprings.zoomCommit(),
        "snap" to KasaneSprings.zoomSnap(),
    )

    private fun FloatAnimationSpec.at(nanos: Long, from: Float, to: Float) = getValueFromNanos(nanos, from, to, 0f)

    @Test
    fun `the last frame moves less than a pixel of a tall phone`() = specs.forEach { (name, spec) ->
        val end = spec.getDurationNanos(0f, 1f, 0f)
        val lastFrame = spec.at(end - 8_333_333L, 0f, 1f)
        assertEquals(1f, spec.at(end, 0f, 1f), 1e-5f, name)
        assertTrue((1f - lastFrame) * 2400f < 1f, "$name ends with a step of ${(1f - lastFrame) * 2400f} px")
    }

    @Test
    fun `it is never behind the spring it replaces, takes as long and never turns back`() = specs.forEach { (name, spec) ->
        val plain = when (name) {
            "open" -> 0.36f to 1f
            "back" -> 0.30f to 1f
            "commit" -> 0.28f to 0.9f
            else -> 0.26f to 1f
        }.let { (response, damping) -> FloatSpringSpec(damping, KasaneSprings.kasaneStiffness(response), 0.01f) }
        val end = spec.getDurationNanos(0f, 1f, 0f)
        assertEquals(plain.getDurationNanos(0f, 1f, 0f), end, name)
        var before = 0f
        for (nanos in 0..end step 1_000_000L) {
            val now = spec.at(nanos, 0f, 1f)
            assertTrue(now >= plain.at(nanos, 0f, 1f).coerceAtMost(1f) - 1e-5f, "$name is behind at $nanos")
            assertTrue(now >= before - 1e-5f, "$name turns back at $nanos")
            before = now
        }
    }

    @Test
    fun `an interrupted flight carries on at the speed it had`() = specs.forEach { (name, spec) ->
        val end = spec.getDurationNanos(1f, 0f, 0f)
        for (nanos in 20_000_000L until end - 2_000_000L step 7_000_000L) {
            // Springs count whole milliseconds.
            val step = 1_000_000L
            val measured = (spec.at(nanos + step, 1f, 0f) - spec.at(nanos - step, 1f, 0f)) / 0.002f
            assertEquals(measured, spec.getVelocityFromNanos(nanos, 1f, 0f, 0f), 0.05f + abs(measured) * 0.02f, "$name at $nanos")
        }
    }
}
