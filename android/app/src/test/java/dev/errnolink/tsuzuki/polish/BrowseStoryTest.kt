package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.ui.home.HomeScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File

/** The story under the front cover of Browse opens where it stands, and its "more" goes to the title. */
class BrowseStoryTest : RenderScenes() {

    @After
    fun reset() {
        app.installSources()
        Injekt.get<SourcePreferences>().lastUsedSource().delete()
    }

    private fun Window.story(start: String) = nodes().first { node -> node.label().any { it.startsWith(start) } }

    private fun Window.lines(start: String): Int = mutableListOf<TextLayoutResult>().also {
        story(start).config[SemanticsActions.GetTextLayoutResult].action!!.invoke(it)
    }.single().lineCount

    private fun Window.sources() = bounds("Sources").top

    @Test
    fun `a tap opens the story, more goes to the title, and a tap or another cover closes it`() {
        Window.configure(Look.Light)
        val long = "Twelve years ago"
        val front = SampleTitles.indexOfFirst { it.story.startsWith(long) }
        app.installSources(listOf(SampleSource("Quiet Press", "en", SampleTitles.lastIndex - front, app.art)))
        File(app.cacheDir, "listings").deleteRecursively()
        val window = tab(HomeScreen.Tab.Browse())
        try {
            window.settleImages()
            val closed = window.sources()
            assertEquals(3, window.lines(long))
            assertTrue("no more while it is closed", window.nodes().none { "more" in it.label() })

            window.press(window.story(long).boundsInWindow.center)
            val heights = List(24) { window.frame(); window.sources() }
            assertTrue("the page moves down in steps: $heights", heights.zipWithNext().all { (a, b) -> b >= a - 0.5f } && heights.distinct().size >= 6)
            window.settle(20)
            assertEquals(6, window.lines(long))
            val open = window.sources()
            assertEquals("three lines more", 3 * 18f, (open - closed) / window.density, 2f)
            val more = window.nodes().first { "more" in it.label() }
            assertTrue("a finger's room", more.boundsInWindow.width >= 47.5f * window.density && more.boundsInWindow.height >= 47.5f * window.density)

            window.press(window.story(long).boundsInWindow.let { Offset(it.left + 40, it.top + 20) }); window.settle(20)
            assertEquals("closed again", closed, window.sources(), 1f)
            assertEquals(3, window.lines(long))

            // Another cover in front, and back again: it is closed.
            window.press(window.story(long).boundsInWindow.center); window.settle(20)
            assertEquals(6, window.lines(long))
            val y = window.activity.window.decorView.height * 0.3f
            val width = window.activity.window.decorView.width.toFloat()
            window.drag(Offset(width * 0.6f, y), Offset(width * 0.1f, y), steps = 6); window.settle(30)
            val next = SampleTitles[front - 1].story
            assertTrue("another cover is in front", window.nodes().any { node -> next in node.label() })
            window.drag(Offset(width * 0.2f, y), Offset(width * 0.8f, y), steps = 6); window.settle(30)
            assertEquals(3, window.lines(long))
            assertEquals(closed, window.sources(), 1f)

            window.press(window.story(long).boundsInWindow.center); window.settle(20)
            val before = window.navigator().lastItem
            window.press(window.nodes().first { "more" in it.label() }.boundsInWindow.center); window.settle(30)
            assertNotEquals("more opens the title", before, window.navigator().lastItem)
        } finally {
            window.close()
        }

        // Beside the stack on a tablet the story stands open; a tap on it leaves the covers alone, a swipe turns them.
        Window.configure(Look.Light, Room.Tablet)
        val wide = tab(HomeScreen.Tab.Browse())
        try {
            wide.settleImages()
            assertTrue("open from the start", wide.lines(long) >= 6 && wide.nodes().any { "more" in it.label() })
            val words = wide.story(long).boundsInWindow
            wide.press(Offset(words.left + words.width / 4, words.top + 20)); wide.settle(30)
            assertTrue("the same cover", wide.nodes().any { node -> node.label().any { it.startsWith(long) } })
            wide.drag(Offset(words.right - 10, words.top + 20), Offset(words.left - 200, words.top + 20), steps = 6); wide.settle(30)
            assertTrue("the next cover", wide.nodes().none { node -> node.label().any { it.startsWith(long) } })
        } finally {
            wide.close()
        }
    }
}
