package dev.errnolink.tsuzuki.polish

import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.errnolink.tsuzuki.designsystem.CategoryIcons
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tachiyomi.domain.category.interactor.GetCategories
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The picker of a category's icon in the running app. */
class CategoryIconPickerTest : RenderScenes() {
    @After
    fun reset() {
        Window.closeAll()
        removeCategoriesPage()
        Window.configure(Look.Light)
    }

    private fun configure(look: Look, room: Room = Room.Phone) {
        Window.configure(look, room)
    }

    private fun icon(category: String) = runBlocking { Injekt.get<GetCategories>().await().single { it.name == category }.icon }

    private fun Window.picker() = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.PaneTitle)?.startsWith("Icon of ") == true }

    private fun Window.panel() = picker()?.boundsInWindow

    /** The icons laid out in the picker, in their order. */
    private fun Window.cells(): List<SemanticsNode> {
        fun inside(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::inside)
        return picker()?.let(::inside).orEmpty().filter { it.config.getOrNull(SemanticsProperties.Selected) != null && it.layoutInfo.isPlaced }
    }

    private fun Window.icons() = cells().flatMap { it.label() }

    private fun Window.chosen() = cells().filter { it.config[SemanticsProperties.Selected] }.flatMap { it.label() }

    private fun Window.row(name: String) = bounds("Icon of $name")

    /** One method, because Compose keeps the main dispatcher of the first app a test process starts. */
    @Test
    fun `choosing, searching and the room above the keyboard`() {
        choosing()
        keepsRoom()
        reorders()
    }

    private fun choosing() {
        configure(Look.Light)
        categoriesPage().apply {
            // The name that only a newer version knows shows the tag and stays.
            openIcons("Webtoons")
            assertEquals(listOf("Tag"), chosen())
            assertFalse("the keyboard comes only with a touch on the field", focused())
            assertTrue(tap("Tag"))
            settle(20)
            assertNull(panel())
            assertEquals("an_icon_of_a_newer_version", icon("Webtoons"))

            openIcons("PTR")
            assertEquals("Tag", icons().first())
            searchIcons("HEART")
            assertEquals(CategoryIcons.search("heart").map { it.label }, icons())
            assertEquals(7, icons().size)
            searchIcons("vampire")
            assertEquals(emptyList<String>(), icons())
            assertEquals(1, words { it == "No icon for \"vampire\"" }.size)
            assertTrue(tap("Clear search"))
            settle(12)
            assertEquals("Tag", icons().first())
            assertTrue("${icons().size}", icons().size >= 30)
            searchIcons("crown")
            assertTrue(tap("Crown"))
            keyboard = 0
            settle(20)
            assertNull("a tap picks and closes", panel())
            assertEquals("crown", icon("PTR"))

            openIcons("PTR")
            assertEquals(listOf("Crown"), chosen())
            // Beside the picker: only the picker closes.
            press(Offset(20 * density, 20 * density))
            settle(20)
            assertNull(panel())
            assertEquals("crown", icon("PTR"))
            openIcons("PTR")
            assertTrue(tap("Tag"))
            settle(20)
            assertNull(icon("PTR"))
            close()
        }
        removeCategoriesPage()
    }

    private fun Window.focused() = nodes().any { it.config.getOrNull(SemanticsProperties.Focused) == true && it.config.getOrNull(SemanticsProperties.EditableText) != null }

    private fun keepsRoom() {
        for (room in listOf(Room.Phone, Room.Tablet, Room.TabletLandscape, Room.Landscape)) {
            for (look in listOf(Look.Light, Look.LargestText, Look.HugeText)) for (rtl in listOf(false, true)) {
                val at = "${room.folder} ${look.suffix} rtl $rtl"
                configure(look, room)
                categoriesPage(count = 14, rtl = rtl).apply {
                    scrollToEnd()
                    val before = row("Shelf 9")
                    openIcons("Shelf 9")
                    for (height in listOf(0, if (room.height < 500) 200 else KEYBOARD, 0)) {
                        keyboard = height
                        settle(20)
                        val panel = checkNotNull(panel()) { at }
                        val row = row("Shelf 9")
                        val end = (room.height - maxOf(height, 0)) * density
                        println("NOTE $at keyboard $height row $row panel $panel")
                        assertTrue("$at keyboard $height: $panel reaches under $end", panel.bottom <= end + 1)
                        assertTrue("$at: $panel leaves the window", panel.left >= 0 && panel.right <= room.width * density && panel.top >= 0)
                        assertTrue("$at: $panel is too low to use", panel.height >= 128 * density)
                        if (room.height > 500) {
                            assertTrue("$at keyboard $height: $panel covers its row $row", panel.top >= row.bottom)
                            assertTrue("$at keyboard $height: the row left the page: $row", row.top >= 60 * density)
                        }
                        assertEquals("$at: at the edge of the circle", if (rtl) row.right else row.left, if (rtl) panel.right else panel.left, 3 * density)
                    }
                    press(Offset(5 * density, 5 * density))
                    settle(40)
                    assertNull(at, panel())
                    assertEquals("$at: the page went back", before.top, row("Shelf 9").top, 2f)
                    close()
                }
                removeCategoriesPage()
            }
        }
    }

    private fun reorders() {
        configure(Look.Light)
        categoriesPage().apply {
            fun names() = runBlocking { Injekt.get<GetCategories>().await().filterNot { it.isSystemCategory }.map { it.name } }
            assertEquals(listOf("Reading", "Plan to read", "Finished"), names().take(3))
            val from = words { it == "Reading" }.single().let { Offset((it.left + it.right) / 2, it.bottom - 8 * density) }
            touch(MotionEvent.ACTION_DOWN, listOf(from))
            Thread.sleep(600)
            settle(12)
            (1..10).forEach { touch(MotionEvent.ACTION_MOVE, listOf(from.copy(y = from.y + it * 7.5f * density))) }
            hold(from.copy(y = from.y + 75 * density))
            lift(from.copy(y = from.y + 75 * density))
            settle(30)
            assertEquals("a long press lifts the row", listOf("Plan to read", "Reading", "Finished"), names().take(3))
            nodes().first { it.label() == listOf("Category actions") }.config[SemanticsActions.OnClick].action?.invoke()
            settle(25)
            assertTrue(tap("Move down"))
            settle(30)
            assertEquals(listOf("Reading", "Plan to read", "Finished"), names().take(3))
            close()
        }
    }
}
