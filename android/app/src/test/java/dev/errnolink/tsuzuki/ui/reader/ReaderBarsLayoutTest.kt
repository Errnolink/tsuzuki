package dev.errnolink.tsuzuki.ui.reader

import dev.errnolink.tsuzuki.ui.reader.stage.ReaderStageState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

/** Where the slider stands, for every way of reading, way of holding the screen and choice about it. */
class ReaderBarsLayoutTest {
    private val stage = ReaderStageState()

    /** The ways of reading as the layout sees them. */
    private enum class Way(val strip: Boolean, val vertical: Boolean) {
        Sideways(false, false),
        Vertical(false, true),
        Strip(true, false),
    }

    private val truth = listOf(false, true)
    private val none = ReaderSliderChoice(alwaysBottom = false, sideInLandscape = false, leftHanded = false)

    private fun layout(way: Way, landscape: Boolean = false, choice: ReaderSliderChoice = none) =
        readerBarsLayout(stage, way.strip, way.vertical, landscape, choice)

    private fun everywhere(check: (ReaderBarsLayout, Way, Boolean, ReaderSliderChoice) -> Unit) {
        for (way in Way.entries) for (landscape in truth) for (bottom in truth) for (side in truth) for (left in truth) {
            val choice = ReaderSliderChoice(bottom, side, left)
            check(layout(way, landscape, choice), way, landscape, choice)
        }
    }

    @Test
    fun `the slider stands at the side only beside pages that go down`() = everywhere { found, way, landscape, choice ->
        val expected = when {
            way == Way.Sideways -> NavBarType.Bottom
            choice.alwaysBottom -> NavBarType.Bottom
            landscape && !choice.sideInLandscape -> NavBarType.Bottom
            choice.leftHanded -> NavBarType.VerticalLeft
            else -> NavBarType.VerticalRight
        }
        assertEquals(expected, found.slider, "$way landscape=$landscape $choice")
        assertEquals(expected != NavBarType.Bottom, found.sliderAtSide)
        assertEquals(expected == NavBarType.VerticalLeft, found.sliderOnLeft)
        assertSame(stage, found.stage)
    }

    @Test
    fun `small pages stand beside a slider at the side of a strip`() = everywhere { found, way, _, _ ->
        assertEquals(way == Way.Strip && found.slider != NavBarType.Bottom, found.smallPagesAtSide, "$way ${found.slider}")
    }

    @Test
    fun `what most readers have`() {
        assertEquals(ReaderBarsLayout(stage, NavBarType.Bottom, false), layout(Way.Sideways))
        assertEquals(ReaderBarsLayout(stage, NavBarType.VerticalRight, true), layout(Way.Strip))
        assertEquals(ReaderBarsLayout(stage, NavBarType.Bottom, false), layout(Way.Strip, landscape = true))
    }
}
