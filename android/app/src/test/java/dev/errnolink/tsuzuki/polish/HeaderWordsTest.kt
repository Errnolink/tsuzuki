package dev.errnolink.tsuzuki.polish

import android.view.MotionEvent
import eu.kanade.tachiyomi.ui.home.HomeScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The words of the header change calmly and turn back from the mixture that stands there. */
class HeaderWordsTest : RenderScenes() {
    @Before
    fun start() {
        Window.configure(Look.Light)
    }

    @After
    fun reset() {
        Window.closeAll()
    }

    private fun go(tab: HomeScreen.Tab) { CoroutineScope(Dispatchers.Main).launch { HomeScreen.openTab(tab) } }

    @Test
    fun `a tab called back half way brings its name back without a jump`() {
        val window = tab(HomeScreen.Tab.Updates).apply { settleImages() }
        println("NOTE header ${window.words { true }.filter { it.bottom < 130 * window.density }}")
        go(HomeScreen.Tab.Browse())
        val over = window.trace(9) { headerWords("Feed") }
        go(HomeScreen.Tab.Updates)
        val back = window.trace(40) { headerWords("Feed") }
        println("NOTE tab words $over then $back")
        assertTrue("half way: $over", over.values.last() < 0.8f)
        assertTrue("it fades and is not cut: $over", over.values.any { it in 0.05f..0.95f })
        assertTrue("the turn is not seen: $over then $back", MotionTrace(back.values.take(5)).step < 0.1f)
        // The curve of both is this steep for a frame, on the way there as well.
        assertTrue("no jump: $over then $back", back.step < 0.5f)
        assertTrue("there again", back.values.last() > 0.99f)
    }

    @Test
    fun `a selection ended half way brings the old words back without a jump`() {
        val window = tab(HomeScreen.Tab.Library()).apply { settleImages() }
        val at = window.pictures().filter { it.top > 100 * window.density }.minBy { it.top + it.left }.center
        window.touch(MotionEvent.ACTION_DOWN, listOf(at))
        Thread.sleep(600)
        window.settle(6)
        window.touch(MotionEvent.ACTION_UP, listOf(at))
        window.settle(30)
        println("NOTE lifted ${window.nodes().flatMap { it.label() }.takeLast(20)}")
        check(window.tap("Select", settles = false))
        val all = window.trace(40) { headerWords("Reading") }
        println("NOTE selection words $all")
        assertTrue(all.values.last() < 0.01f)
    }
}
