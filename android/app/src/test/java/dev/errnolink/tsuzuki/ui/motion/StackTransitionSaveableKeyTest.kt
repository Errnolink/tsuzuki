package dev.errnolink.tsuzuki.ui.motion

import androidx.compose.runtime.Composable
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.core.screen.ScreenKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

class StackTransitionSaveableKeyTest {

    private class FakeKeyScreen(override val key: ScreenKey) : Screen {
        @Composable
        override fun Content() = Unit
    }

    @Test
    fun `distinctTransitionLayers removes duplicate layers sharing the same screen key`() {
        val back = FakeKeyScreen("Screen#singleton#TsuzukiAboutScreen")
        val frontDuplicate = FakeKeyScreen("Screen#singleton#TsuzukiAboutScreen")
        val distinctFront = FakeKeyScreen("Screen#other#Settings")

        assertEquals(1, distinctTransitionLayers(back, frontDuplicate).size)
        assertEquals(2, distinctTransitionLayers(back, distinctFront).size)
    }

    @Test
    fun `overlapping transition scopes wrapping singleton screen produce distinct SaveableStateHolder keys`() {
        val singletonKey = "Screen#singleton#TsuzukiAboutScreen"
        val scopeA = transitionSaveableStateKey("scope-main", singletonKey)
        val scopeB = transitionSaveableStateKey("scope-nested", singletonKey)

        // Voyager's SaveableStateHolder key format is "${screen.key}:${key}", which threw
        // IllegalArgumentException when both scopes used un-scoped "screen-transition-${screen.key}".
        assertNotEquals("$singletonKey:$scopeA", "$singletonKey:$scopeB")
        assertEquals(scopeA, transitionSaveableStateKey("scope-main", singletonKey))
    }
}
