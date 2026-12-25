package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import eu.kanade.tachiyomi.ui.home.HomeScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DayHistoryNavigationTest : RenderScenes() {
    @Test fun chapterLineAndReturnFromBothCalendarStates() {
        Window.configure(Look.Light)
        sql("DELETE FROM history", "history")
        sql("INSERT INTO history(chapter_id, last_read, time_read) VALUES(1, ${System.currentTimeMillis()}, 90000)", "history")
        val window = tab(HomeScreen.Tab.History)
        try {
            window.settleImages()
            val art = window.bounds(SampleTitles.first().title)
            val caption = window.bounds("Ch. 1")
            assertTrue("Chapter text belongs below the image", art.height > 0 && caption.top >= art.bottom)
            assertEquals(art.left, caption.left, 1f)

            // The bottom tab also says Feed. Exercise the header action specifically.
            fun returnToFeed() {
                val action = window.nodes().first { node ->
                    node.boundsInWindow.top < 120 * window.density &&
                        node.config.getOrNull(SemanticsActions.OnClick)?.label == "Feed"
                }
                assertTrue(action.config[SemanticsActions.OnClick].action!!.invoke())
                window.settle()
                assertTrue("Feed should offer its History clock again", window.nodes().any {
                    it.config.getOrNull(SemanticsActions.OnClick)?.label == "History"
                })
            }
            returnToFeed()
            assertTrue(window.tap("History"))
            assertTrue(window.tap("Today"))
            assertTrue(window.nodes().any { "Previous month" in it.label() })
            returnToFeed()
        } finally {
            window.close()
        }
    }
}
