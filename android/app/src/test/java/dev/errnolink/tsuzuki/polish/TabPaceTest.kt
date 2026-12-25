package dev.errnolink.tsuzuki.polish

import dev.errnolink.tsuzuki.ui.shell.ShellTopControls
import eu.kanade.tachiyomi.ui.home.HomeScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test

/** One tab gives way to another in 400 ms. */
class TabPaceTest : RenderScenes() {
    @After
    fun reset() {
        Window.closeAll()
    }

    @Test
    fun `a tab takes 400 ms to give way`() {
        Window.configure(Look.Light)
        val window = tab(HomeScreen.Tab.Updates).apply { settleImages() }
        CoroutineScope(Dispatchers.Main).launch { HomeScreen.openTab(HomeScreen.Tab.Browse()) }
        val morph = window.trace(40) { ShellTopControls.tabMorph!!.invoke() }.values.dropWhile { it >= 1f }
        val lasts = morph.indexOfFirst { it >= 1f } * 16
        println("NOTE tab lasts $lasts ms")
        assertTrue("$lasts ms", lasts in 384..432)
    }
}
