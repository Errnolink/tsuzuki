package dev.errnolink.tsuzuki.designsystem

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GlassBackdropGatingTest {

    @Test
    fun `backdrop is skipped when glass is off or below api 33`() {
        assertFalse(shouldAllocateLayerBackdrop(enabled = false, sdkInt = 34, liquidGlass = true, enableHeroLens = true))
        assertFalse(shouldAllocateLayerBackdrop(enabled = true, sdkInt = 32, liquidGlass = true, enableHeroLens = true))
    }

    @Test
    fun `the tab magnifier still sees the page without liquid surfaces unless opaque`() {
        assertTrue(shouldAllocateLayerBackdrop(true, 34, liquidGlass = false, enableHeroLens = false, enableTabLens = true))
        assertFalse(shouldAllocateLayerBackdrop(false, 34, liquidGlass = false, enableHeroLens = false, enableTabLens = true))
    }

    @Test
    fun `an ordinary screen needs no second recording unless liquid glass or the hero lens needs it`() {
        assertFalse(shouldAllocateLayerBackdrop(enabled = true, sdkInt = 33, liquidGlass = false, enableHeroLens = false))
        assertTrue(shouldAllocateLayerBackdrop(enabled = true, sdkInt = 33, liquidGlass = true, enableHeroLens = false))
        assertTrue(shouldAllocateLayerBackdrop(enabled = true, sdkInt = 33, liquidGlass = false, enableHeroLens = true))
    }
}
