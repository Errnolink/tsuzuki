package dev.errnolink.tsuzuki.polish

import android.graphics.BitmapFactory
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.errnolink.tsuzuki.ui.motion.MangaHero
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/** A tablet with a keyboard and a mouse: where the keyboard is can be seen, and it never goes under what is open. */
class KeyboardAndMouseTest : RenderScenes() {
    private var window: Window? = null

    @After
    fun reset() {
        window?.close()
    }

    private fun on(room: Room, open: () -> Window): Window {
        window?.close()
        Window.configure(Look.Light, room)
        return open().apply { window = this; settleImages() }
    }

    private fun SemanticsNode.words() = generateSequence(listOf(this)) { nodes -> nodes.flatMap { it.children }.ifEmpty { null } }.flatten().flatMap { it.label() }.toList()

    private fun Window.at(): SemanticsNode? = nodes().lastOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }

    private fun Window.here(): String = at()?.words()?.joinToString(" ").orEmpty()

    private fun Window.walkTo(name: String, most: Int = 40) {
        if (at() == null) key(KeyEvent.KEYCODE_SHIFT_LEFT)
        repeat(most) { if (name in here()) return; tab() }
        assertTrue("$name is reached, ended at ${here()}", name in here())
    }

    private fun Window.walk(steps: Int) = List(steps) { tab(); here() }

    private fun Window.enter() { key(KeyEvent.KEYCODE_ENTER); settle(30) }

    private fun Window.back() { (activity as ComponentActivity).onBackPressedDispatcher.onBackPressed(); settle(40) }

    /** The colours along a line [out] dp inside the left edge of [node], half way down. */
    private fun Window.edge(node: SemanticsNode, out: Float): Int {
        val file = File.createTempFile("edge", ".png")
        save(file)
        val picture = BitmapFactory.decodeFile(file.path).also { file.delete() }
        val box = node.boundsInWindow
        return picture.getPixel((box.left + out * density).toInt(), box.center.y.toInt()).also { picture.recycle() }
    }

    private fun scrolled(window: Window) = window.nodes().mapNotNull { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.value?.invoke() }

    @Test
    fun `keys reach what is in front and come back to their place`() {
        on(Room.TabletLandscape) { Window.home() }.apply {
            // A page over the library.
            walkTo("Cartographer")
            enter()
            val page = walk(9)
            assertTrue("$page", page.first() == "Back" && "Share" in page && page.any { "Cover" in it } && page.none { "unread" in it })
            back()
            assertTrue("back at ${here()}", "Cartographer" in here() && "unread" in here())

            // A menu over it. It starts at its first row, goes round, and gives the place back.
            walkTo("Filter")
            enter()
            assertTrue("starts at ${here()}", "Compact" in here())
            val rows = walk(14)
            assertTrue("$rows", rows.any { "Unread" in it } && rows.last().contains("Compact") && rows.none { "of" in it.split(" ") || it == "Feed" })
            back()
            assertEquals("Filter", here())
        }
        on(Room.TabletLandscape) { settings() }.apply {
            // Controls with a touch handling of their own.
            walkTo("Frosted")
            assertTrue(at()!!.config.getOrNull(SemanticsProperties.Selected) == false)
            enter()
            assertTrue(at()!!.config.getOrNull(SemanticsProperties.Selected) == true)
        }
    }

    /** Opens the cover [after] the first one, goes [steps] controls into its page and comes back. */
    private fun Window.thereAndBack(steps: Int, after: Int = 2, beforeEnter: () -> Unit = {}) {
        walkTo("unread")
        val first = here()
        repeat(after) { tab() }
        val opened = here()
        assertTrue("$first, then $opened", opened != first && opened.isNotEmpty())
        beforeEnter()
        enter()
        assertEquals("Back", walk(steps).first())
        back()
        assertEquals(opened, here())
    }

    @Test
    fun `Back goes to the cover that opened the title, also when it is not the first one`() {
        on(Room.TabletLandscape) { Window.home() }.thereAndBack(steps = 1)
    }

    @Test
    fun `Back from inside a title goes to the cover that opened it`() {
        on(Room.TabletLandscape) { Window.home() }.thereAndBack(steps = 9, after = 3)
    }

    @Test
    fun `Back goes to the cover also when the title flies back into it`() {
        on(Room.TabletLandscape) { Window.home() }.apply {
            // A finger on the cover just before the key: then the title opens and closes as a flight of its cover.
            thereAndBack(steps = 9) { MangaHero.pointerDown(at()!!.boundsInWindow.center) }
        }
    }

    @Test
    fun `the place of the keyboard and of the mouse can be seen, and the wheel scrolls`() {
        on(Room.TabletLandscape) { settings() }.apply {
            val row = nodes().first { it.label().any { word -> word == "Reader" } }.let { word -> generateSequence(word) { it.parent }.first { it.size.width / density > 300 } }
            val rest = edge(row, 0.5f)
            mouse(row.boundsInWindow.center)
            val hovered = edge(row, 30f)
            mouse(Offset(row.boundsInWindow.center.x, 5f))
            assertTrue("hover is seen", hovered != edge(row, 30f))
            walkTo("Reader")
            val ring = edge(at()!!, 0.5f)
            assertTrue("a ring", ring != rest)
            mouse(Offset(row.boundsInWindow.center.x, 5f))
            tab()
            assertTrue("the ring goes on", ring != edge(row, 0.5f))

            val pane = nodes().first { it.label().any { word -> word == "Liquid glass" } }.boundsInWindow.center
            val before = scrolled(this)
            mouse(pane, wheel = -4f)
            val after = scrolled(this)
            assertEquals("one of the two panes moves", 1, before.zip(after).count { (a, b) -> abs(a - b) > 1f })
        }
        for (room in listOf(Room.Landscape, Room.SplitHalf, Room.SplitThird)) on(room) { Window.home() }.apply {
            val before = scrolled(this)
            mouse(Offset(room.width * density * 0.6f, room.height * density * 0.6f), wheel = -4f)
            assertTrue("$room scrolls", before != scrolled(this))
        }
    }
}
