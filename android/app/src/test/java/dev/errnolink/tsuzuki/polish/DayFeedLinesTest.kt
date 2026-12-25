package dev.errnolink.tsuzuki.polish

import eu.kanade.tachiyomi.ui.home.HomeScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Days with few titles in Feed, in the real app: three were found today and one or two yesterday. */
class DayFeedLinesTest : RenderScenes() {
    @Before
    fun days() {
        feedDays()
    }

    @After
    fun reset() {
        Window.closeAll()
        Window.configure(Look.Light)
    }

    private fun feed(room: Room): Window {
        Window.configure(Look.Light, room)
        return tab(HomeScreen.Tab.Updates).apply {
            await("the days") { nodes().any { "Today" in it.label() } }
            settleImages()
        }
    }

    private fun Window.at(label: String) = nodes().first { label in it.label() }.boundsInWindow

    @Test
    fun `on a tablet on its side yesterday follows today on the same line, and a title there opens under it`() {
        val window = feed(Room.TabletLandscape)
        val today = window.at("Today")
        val yesterday = window.at("Yesterday")
        assertEquals(today.top, yesterday.top, 1f)
        val last = window.at(SampleTitles[2].title)
        val next = window.at(SampleTitles[3].title)
        assertEquals("beside each other", last.top, next.top, 1f)
        assertTrue("$last $next", next.left > last.right)
        assertEquals("the name stands over its covers", next.left, yesterday.left, 5 * window.density)

        assertTrue(window.tap(SampleTitles[3].title))
        window.settle(40)
        val read = window.nodes().firstOrNull { node -> node.label().any { it.startsWith("Read") || it.startsWith("Continue") } }?.boundsInWindow
        assertNotNull("${window.nodes().flatMap { it.label() }}", read)
        assertTrue("under the line: $read, $next", read!!.top >= next.top && read.left >= 0f && read.right <= window.activity.window.decorView.width)
    }

    @Test
    fun `on every other window a day begins a line of its own`() {
        for (room in listOf(Room.Phone, Room.Landscape, Room.Tablet)) {
            val window = feed(room)
            // On a low screen it is not even in sight.
            val yesterday = window.nodes().firstOrNull { "Yesterday" in it.label() }?.boundsInWindow?.top
            assertTrue("$room", yesterday == null || yesterday > window.at("Today").top + 100 * window.density)
            window.close()
        }
    }
}
