package dev.errnolink.tsuzuki.designsystem

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertAll

class ColorsTest {
    @Test
    fun `words stay readable, light and dark`() {
        val checks = listOf(false, true).flatMap { dark ->
            val c = tsuzukiColors(dark)
            listOf("page" to c.background, "group" to c.grouped, "sheet" to c.elevated).flatMap { (ground, fill) ->
                listOf("text" to c.text, "secondary" to c.secondary, "accent" to c.accent).map { (ink, colour) ->
                    val ratio = contrastRatio(colour, fill);
                    { assertTrue(ratio >= 4.5f, "dark=$dark: $ink on $ground reads $ratio") }
                }
            }
        }
        assertAll(checks)
    }
}
