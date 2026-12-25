package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.manga.interactor.GetManga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The menu of the Library button on a title page. */
class LibraryMenuTest : RenderScenes() {
    @After
    fun close() = Window.closeAll()

    private fun categories(id: Long) = runBlocking { Injekt.get<GetCategories>().await(id).map { it.name }.toSet() }

    @Test
    fun `a tick is written at once and the menu stays`() {
        val before = categories(2)
        val window = titlePage()
        window.menu("Library")
        assertEquals(listOf("Reading", "Plan to read", "Finished", "New category", "Remove from library"), window.rows("Library"))
        before.forEach { assertEquals(ToggleableState.On, window.ticked(it)) }
        val other = (setOf("Reading", "Plan to read", "Finished") - before).toList()
        other.forEach { window.menu(it) }
        assertTrue(window.isOpen("Library"))
        assertEquals(before + other, categories(2))
        (before + other).forEach { assertEquals(ToggleableState.On, window.ticked(it)) }
        (before + other).forEach { window.menu(it) }
        assertTrue(window.isOpen("Library"))
        assertEquals(emptySet<String>(), categories(2).filter { it in before + other }.toSet())
        assertEquals(ToggleableState.Off, window.ticked("Reading"))
    }

    @Test
    fun `a new category is made and ticked`() {
        val before = categories(2)
        val window = titlePage()
        window.menu("Library")
        window.menu("New category")
        window.settle(20)
        fun name(text: String) = window.nodes().last { it.config.getOrNull(SemanticsActions.SetText) != null }.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(text)).also { window.settle(5) }
        name("Reading")
        assertTrue("a name that exists is refused", window.nodes().any { node -> node.label().any { "already exists" in it } })
        name("Rainy days")
        window.menu("Add")
        window.settle(30)
        assertEquals(before + "Rainy days", categories(2))
        assertEquals(ToggleableState.On, window.ticked("Rainy days"))
    }

    @Test
    fun `a row has the icon of its category, at once, and the tag for one it does not know`() {
        val window = titlePage()
        window.menu("Library")
        window.settle(30)
        fun icon(name: String): List<Int> {
            val word = window.words { it == name }.last()
            val side = (20 * window.density).toInt()
            val picture = window.shot()
            val pixels = IntArray(side * side)
            picture.getPixels(pixels, 0, side, (word.left - 32 * window.density).toInt(), (word.bottom - 22 * window.density).toInt(), side, side)
            picture.recycle()
            return pixels.toList()
        }
        fun changed(a: List<Int>, b: List<Int>) = a.indices.count { a[it] != b[it] }
        try {
            val tag = icon("Reading")
            val other = icon("Plan to read")
            assertTrue("no icon there", tag.distinct().size > 4)
            sql("UPDATE categories SET icon = 'crown' WHERE name = 'Reading'", "categories")
            window.settle(20)
            assertTrue("still the tag: ${changed(tag, icon("Reading"))}", changed(tag, icon("Reading")) > 100)
            assertEquals(0, changed(other, icon("Plan to read")))
            sql("UPDATE categories SET icon = 'an_icon_of_a_newer_version' WHERE name = 'Reading'", "categories")
            window.settle(20)
            assertEquals(0, changed(tag, icon("Reading")))
        } finally {
            sql("UPDATE categories SET icon = NULL", "categories")
        }
    }

    @Test
    fun `remove from library takes the title out and closes the menu`() {
        val window = titlePage()
        window.menu("Library")
        window.menu("Remove from library")
        window.settle(30)
        assertFalse(runBlocking { Injekt.get<GetManga>().await(2)!!.favorite })
        assertFalse(window.isOpen("Library"))
    }
}
