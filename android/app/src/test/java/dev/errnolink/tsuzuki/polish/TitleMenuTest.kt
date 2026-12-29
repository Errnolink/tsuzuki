package dev.errnolink.tsuzuki.polish

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tachiyomi.domain.manga.interactor.GetManga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The menu behind the dots of a title page. */
class TitleMenuTest : RenderScenes() {
    @After
    fun close() = Window.closeAll()

    private fun title(id: Long) = runBlocking { Injekt.get<GetManga>().await(id)!!.title }

    @Test
    fun `the menu behind the dots has its groups and nothing that is in the Library menu`() {
        val window = titlePage()
        window.menu("More title actions")
        assertEquals(
            listOf("Notes", "Title options", "Migrate", "Related titles", "Recommendations", "Open in browser", "Copy link", "Clear title data"),
            window.rows(title(2)),
        )
        window.menu("Title options")
        assertTrue(window.nodes().any { "Edit title information" in it.label() })
    }

    @Test
    fun `a title outside the library keeps every row it had and is added with one tap`() {
        sql("UPDATE mangas SET favorite = 0 WHERE _id = 2", "mangas")
        val window = titlePage()
        window.menu("More title actions")
        val rows = window.rows(title(2))
        assertEquals(listOf("Notes"), rows.take(1))
        assertEquals(listOf("Related titles", "Recommendations", "Open in browser", "Copy link", "Clear title data"), rows.takeLast(5))
        assertFalse("Migrate" in rows)
        window.back()
        window.menu("Library")
        window.settle(30)
        assertFalse("no menu for a title that is not in the library", window.rowsOrNull("Library")?.contains("Remove from library") == true)
    }

    @Test
    fun `chapter sort and show offer choices and return to a readable filter menu`() {
        val window = titlePage()
        window.menu("Filter and sort chapters")
        val sort = if (window.words { it == "By upload date" }.isEmpty()) "By upload date" else "By source"
        val show = if (window.words { it == "Chapter number" }.isEmpty()) "Chapter number" else "Title"
        for ((row, choice) in listOf("Sort" to sort, "Show" to show)) {
            window.press(window.bounds(row).center)
            window.settle(20)
            assertTrue("$row offers $choice", window.words { it == choice }.any { it.alpha > 0.95f })
            window.press(window.bounds(choice).center)
            window.await("$choice on $row") {
                words { it == choice }.any { it.alpha > 0.95f } &&
                    words { it == row }.singleOrNull()?.let { it.alpha > 0.95f } == true
            }
        }
    }

    private fun Window.rowsOrNull(title: String) = runCatching { rows(title) }.getOrNull()
}
