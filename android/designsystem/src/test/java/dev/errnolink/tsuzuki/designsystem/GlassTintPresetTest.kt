package dev.errnolink.tsuzuki.designsystem

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class GlassTintPresetTest {

    @Test
    fun `each preset is its own, and a value between two belongs to the nearest`() {
        GlassTintPreset.entries.forEachIndexed { index, preset -> assertEquals(index, GlassTintPreset.nearestIndex(preset.strength)) }
        for (percent in 0..100) {
            val value = percent / 100f
            val shown = GlassTintPreset.entries[GlassTintPreset.nearestIndex(value)]
            val nearest = GlassTintPreset.entries.minOf { abs(it.strength - value) }
            assertEquals(nearest, abs(shown.strength - value), "$percent %")
        }
        assertEquals(0, GlassTintPreset.nearestIndex(0.2f))
        assertEquals(1, GlassTintPreset.nearestIndex(0.31f))
        assertEquals(2, GlassTintPreset.nearestIndex(0.62f))
        assertEquals(3, GlassTintPreset.nearestIndex(0.9f))
    }

    @Test
    fun `muted liquid glass default gives stronger contrast tint than clear`() {
        val clearDark = GlassMaterial.Thick.kasaneTintAlpha(dark = true, strength = GlassTintPreset.Clear.strength)
        val tintedDark = GlassMaterial.Thick.kasaneTintAlpha(dark = true, strength = GlassTintPreset.Tinted.strength)
        val frostedDark = GlassMaterial.Thick.kasaneTintAlpha(dark = true, strength = GlassTintPreset.Frosted.strength)
        assertTrue(tintedDark > clearDark, "tinted=$tintedDark clear=$clearDark")
        assertTrue(frostedDark > tintedDark, "frosted=$frostedDark tinted=$tintedDark")
    }
}
