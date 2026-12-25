package dev.errnolink.tsuzuki.polish

import android.view.MotionEvent
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rows that share their width between a long name and a short number. */
class LargeTextRowsTest : RenderScenes() {
    @After
    fun reset() {
        Window.configure(Look.Light)
    }

    private fun blend(look: Look) {
        Window.configure(look)
    }

    /** One method, because Compose keeps the main dispatcher of the first app a test process starts. */
    @Test
    fun `a count stays whole beside a long name, and the number of picked titles is seen`() {
        app.showSources(12, 6)
        blend(Look.LargestText)
        screen(GlobalSearchScreen("river")).apply {
            settleImages()
            // The source with the long name can be further down.
            repeat(4) {
                val counts = nodes().filter { node -> node.label().any { it.endsWith(" results") && it.first().isDigit() } }.map { it.size }
                println("NOTE counts $counts")
                assertTrue("$counts", counts.isNotEmpty() && counts.all { it.width > it.height })
                scrollPage(300f)
            }
            close()
        }
        for (look in listOf(Look.Light, Look.LargestText)) {
            blend(look)
            Window.home().apply {
                settleImages()
                val at = pictures().filter { it.top > 100 * density }.minBy { it.top + it.left }.center
                touch(MotionEvent.ACTION_DOWN, listOf(at))
                Thread.sleep(600)
                settle(6)
                touch(MotionEvent.ACTION_UP, listOf(at))
                settle(30)
                assertTrue(tap("Select"))
                val number = words { it == "1" || it == "1 selected" }.filter { it.bottom < 110 * density }
                println("NOTE number $number")
                assertTrue("$look: $number", number.any { it.right - it.left > 6 * density })
                val control = bounds("Select all")
                assertTrue("$look: $control", control.width >= 48 * density && number.first().right <= control.left)
                close()
            }
        }
    }
}
