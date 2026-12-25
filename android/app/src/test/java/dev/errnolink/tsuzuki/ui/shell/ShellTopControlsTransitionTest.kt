package dev.errnolink.tsuzuki.ui.shell

import dev.errnolink.tsuzuki.designsystem.M3Motion
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ShellTopControlsTransitionTest {

    @Test
    fun `push or pop settle drops stale origin immediately on settle frame`() {
        // Before LaunchedEffect(moving) runs, shown != to and armed == null; without justSettled
        // the bar would render 1 frame at morph = 0 (showing the old screen's top bar).
        val state = resolveTopRowMorph(
            moving = false,
            justSettled = true,
            tabJustSettled = false,
            progress = 1f,
            tabMorph = 1f,
            hasDiff = true,
            reduced = false,
            armedMatches = false,
            swapValue = 1f,
        )
        assertFalse(state.showFrom)
        assertEquals(1f, state.morph, 0.0001f)
    }

    @Test
    fun `tab switch settle drops stale origin immediately without 1-frame flash`() {
        val state = resolveTopRowMorph(
            moving = false,
            justSettled = false,
            tabJustSettled = true,
            progress = 1f,
            tabMorph = 1f,
            hasDiff = true,
            reduced = false,
            armedMatches = false,
            swapValue = 1f,
        )
        assertFalse(state.showFrom)
        assertEquals(1f, state.morph, 0.0001f)
    }

    @Test
    fun `in-place declaration swap while settled still animates smoothly from zero to swapValue`() {
        val armedPending = resolveTopRowMorph(
            moving = false,
            justSettled = false,
            tabJustSettled = false,
            progress = 1f,
            tabMorph = 1f,
            hasDiff = true,
            reduced = false,
            armedMatches = false,
            swapValue = 1f,
        )
        assertTrue(armedPending.showFrom)
        assertEquals(0f, armedPending.morph, 0.0001f)

        val animating = resolveTopRowMorph(
            moving = false,
            justSettled = false,
            tabJustSettled = false,
            progress = 1f,
            tabMorph = 1f,
            hasDiff = true,
            reduced = false,
            armedMatches = true,
            swapValue = 0.45f,
        )
        assertTrue(animating.showFrom)
        assertEquals(0.45f, animating.morph, 0.0001f)
    }

    @Test
    fun `navigation motion drives morph directly from progress`() {
        val state = resolveTopRowMorph(
            moving = true,
            justSettled = false,
            tabJustSettled = false,
            progress = 0.62f,
            tabMorph = 1f,
            hasDiff = true,
            reduced = false,
            armedMatches = false,
            swapValue = 1f,
        )
        assertTrue(state.showFrom)
        assertEquals(0.62f, state.morph, 0.0001f)
    }

    @Test
    fun `inlineTitleNow reads live lambda without caching stale value`() {
        val declaration = ShellTopDeclaration()
        assertEquals(1f, declaration.inlineTitleNow(), 0.0001f)

        var fraction = 0.25f
        declaration.inlineTitleFraction = { fraction }
        assertEquals(0.25f, declaration.inlineTitleNow(), 0.0001f)

        fraction = 0.9f
        assertEquals(0.9f, declaration.inlineTitleNow(), 0.0001f)
    }

    @Test
    fun `words called back look the same in the frame they turn`() {
        for (step in 0..100) {
            val there = step / 100f
            val back = turnedBack(there)
            assertEquals(M3Motion.fadeThroughIn(there), M3Motion.fadeThroughOut(back), 1e-3f, "what was coming, at $there")
            assertEquals(M3Motion.fadeThroughOut(there), M3Motion.fadeThroughIn(back), 1e-3f, "what was leaving, at $there")
        }
        val turn = WordsTurn(clock = 0.4f, share = 0.2f)
        assertEquals(0.2f, turn.at(0.4f), 1e-6f)
        assertEquals(1f, turn.at(1f), 1e-6f)
    }
}
