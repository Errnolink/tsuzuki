package dev.errnolink.tsuzuki.polish

import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings > Appearance > Glass tint has its four presets and no slider. */
class GlassTintRowTest : RenderScenes() {
    private val glass get() = app.getSharedPreferences("tsuzuki_glass", Context.MODE_PRIVATE)
    private val presets = listOf("Clear", "Tinted", "Frosted", "Opaque")

    @After
    fun reset() {
        Window.closeAll()
        glass.edit().remove("tint_strength").commit()
    }

    private fun Window.chosen() = presets.filter { name ->
        nodes().any { it.config.getOrNull(SemanticsProperties.Selected) == true && name in it.words() }
    }

    private fun SemanticsNode.words(): List<String> = label() + children.flatMap { it.words() }

    private fun appearance(saved: Float): Window {
        Window.configure(Look.Light)
        glass.edit().putFloat("tint_strength", saved).commit()
        val window = screen(eu.kanade.tachiyomi.ui.setting.SettingsScreen())
        window.settle(20)
        assertTrue(window.tap("Appearance", opensScreen = true))
        assertTrue("the row is there", window.reveal("Glass tint"))
        window.settle(20)
        return window
    }

    @Test
    fun `a value between two presets shows the nearest and stays until somebody picks`() {
        for ((saved, shown) in listOf(0.2f to "Clear", 0.31f to "Tinted", 0.62f to "Frosted", 0.9f to "Opaque")) {
            val window = appearance(saved)
            assertEquals("saved $saved", listOf(shown), window.chosen())
            assertEquals("opening the page writes nothing", saved, glass.getFloat("tint_strength", -1f), 0f)
            assertTrue("no slider", window.nodes().none { it.config.getOrNull(SemanticsActions.SetProgress) != null })
            window.close()
        }
        val window = appearance(0.31f)
        assertTrue(window.tap("Frosted"))
        window.settle(20)
        assertEquals(listOf("Frosted"), window.chosen())
        assertEquals("a pick is kept", 0.75f, glass.getFloat("tint_strength", -1f), 0f)
        window.close()
    }
}
