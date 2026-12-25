package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.NavigationStyle
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.browse.source.feed.SourceFeedScreen
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tachiyomi.domain.library.service.LibraryPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Choosing several items on the real pages over a real database: every action changes the chosen rows and no other. */
class SelectionViewTest : RenderScenes() {
    private val lanterns = "Paper Lanterns for Winter"
    private val apprentice = "The Cartographer's Apprentice"
    private val bus = "Night Bus to Minase"

    @After
    fun reset() {
        Injekt.get<UiPreferences>().navigationStyle().delete()
        forgetDownloads()
        Window.closeAll()
    }

    private fun rows(query: String, columns: Int): List<List<Long>> = Injekt.get<SqlDriver>().executeQuery(null, query, { cursor ->
        val out = mutableListOf<List<Long>>()
        while (cursor.next().value) out += List(columns) { cursor.getLong(it) ?: -1 }
        QueryResult.Value(out.toList())
    }, 0).value

    /** Title, chapter number, read and bookmarked, of every chapter. */
    private fun chapters() = rows("SELECT manga_id, CAST(chapter_number AS INTEGER), read, bookmark FROM chapters ORDER BY 1, 2", 4)
    private fun List<List<Long>>.with(read: Long? = null, bookmark: Long? = null, chosen: (Long, Long) -> Boolean) =
        map { (title, number, r, b) -> if (chosen(title, number)) listOf(title, number, read ?: r, bookmark ?: b) else listOf(title, number, r, b) }
    private fun favorites() = rows("SELECT _id FROM mangas WHERE favorite = 1 ORDER BY 1", 1).flatten()

    private fun Window.names() = nodes().flatMap { it.label() }.distinct()
    private fun Window.shows(label: String) = nodes().any { label in it.label() && it.boundsInWindow.height > 0 }
    private fun Window.must(label: String) = assertTrue("$label can be tapped: ${names()}", tap(label))
    private fun Window.back() { (activity as androidx.activity.ComponentActivity).onBackPressedDispatcher.onBackPressed(); settle(40) }
    private fun Window.tabs() = nodes().filter { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab && it.boundsInWindow.height > 0 }

    private fun Window.button(label: String): SemanticsNode = nodes().first { node ->
        node.config.getOrNull(SemanticsActions.OnClick) != null && node.boundsInWindow.height > 0 &&
            (label in node.label() || node.children.any { label in it.label() })
    }

    /** Every action is named and leaves a finger 48 dp. */
    private fun Window.checkButtons(vararg labels: String) = labels.forEach { label ->
        assertTrue("$label is named: ${names()}", shows(label))
        val size = button(label).let { it.touchBoundsInRoot }
        assertTrue("$label is ${size.width / density} x ${size.height / density} dp", size.width >= 47.5f * density && size.height >= 47.5f * density)
    }

    private fun library(look: Look = Look.Light): Window {
        Window.configure(look)
        return Window.home().apply {
            withPopups = true
            settleImages()
            assertTrue(names().toString(), hold(lanterns))
            must("Select")
        }
    }

    @Test
    fun `Library, the way in, the way out and the names`() {
        val window = library()
        assertTrue(window.names().toString(), window.shows("1 selected"))
        window.checkButtons("Close", "Select all", "Mark read", "Set categories", "Download", "More actions")
        assertTrue("the row has the place of the tab bar", window.tabs().none { "Browse" in it.label() })
        window.must(bus)
        assertTrue(window.shows("2 selected"))
        window.back()
        assertFalse("back ends it", window.shows("2 selected"))
        assertTrue("and brings the tabs back", window.tabs().isNotEmpty())

        assertTrue(window.hold(lanterns))
        window.must("Select")
        window.must("Close")
        assertFalse("close ends it", window.shows("1 selected"))

        assertTrue(window.hold(lanterns))
        window.must("Select")
        window.must(lanterns)
        assertFalse("nothing chosen ends it", window.shows("Select all"))

        assertTrue(window.hold(lanterns))
        window.must("Select")
        window.must("Select all")
        val all = window.names().first { it.endsWith(" selected") }.substringBefore(' ').toInt()
        assertTrue("$all", all > 2)
        window.must("More actions")
        window.checkButtons("Mark as unread", "Migrate", "Remove from library")
        window.must("Invert selection")
        assertFalse("the inverse of all is nothing, which ends it", window.shows("Select all"))
    }

    @Test
    fun `Library, each action touches only the chosen titles`() {
        val window = library()
        window.must(bus)
        var expected = chapters()
        val library = favorites()
        window.must("Mark read")
        window.settle(40)
        expected = expected.with(read = 1) { title, _ -> title == 1L || title == 3L }
        assertEquals(expected, chapters())
        assertFalse(window.shows("Select all"))

        // All of it is read now, so the main action is the other one.
        assertTrue(window.hold(bus))
        window.must("Select")
        window.checkButtons("Mark unread")
        window.must("Mark unread")
        window.settle(40)
        expected = expected.with(read = 0) { title, _ -> title == 3L }
        assertEquals(expected, chapters())

        assertTrue(window.hold(apprentice))
        window.must("Select")
        window.must("Download")
        window.must("Next chapter")
        window.settle(40)
        assertEquals(listOf(2L), Injekt.get<DownloadManager>().queueState.value.map { it.manga.id }.distinct())

        if (!window.shows("Select all")) { assertTrue(window.hold(apprentice)); window.must("Select") }
        window.must("More actions")
        window.must("Remove from library")
        window.must("From library")
        val button = window.nodes().last { "Remove" in it.label() }
        generateSequence(button) { it.parent }.first { it.config.getOrNull(SemanticsActions.OnClick) != null }.config[SemanticsActions.OnClick].action!!.invoke()
        window.settle(40)
        assertEquals(library - 2L, favorites())
        assertEquals(expected, chapters())
    }

    @Test
    fun `chapters of a title, each action touches only the chosen ones`() {
        Window.configure(Look.Light)
        // Newest first; 10 to 27 are unread. After one push of the finger 20 to 24 are in sight.
        val window = screen(MangaScreen(3)).apply { withPopups = true; settleImages(); scroll(); settle(20) }
        fun named(number: Int) = checkNotNull(window.names().firstOrNull { it.startsWith("Ch. $number") }) { "$number: ${window.names()}" }
        fun choose(vararg numbers: Int) {
            assertTrue(window.names().toString(), window.hold(named(numbers.first())))
            numbers.drop(1).forEach { window.must(named(it)) }
            assertTrue(window.names().toString(), window.shows("${numbers.size} selected"))
        }
        var expected = chapters()
        choose(24, 22)
        window.checkButtons("Close", "Select all", "Mark read", "Bookmark", "Download", "More actions")
        window.must("Mark read")
        window.settle(40)
        expected = expected.with(read = 1) { title, number -> title == 3L && number in listOf(24L, 22L) }
        assertEquals(expected, chapters())

        choose(24)
        window.must("Mark unread")
        window.settle(40)
        expected = expected.with(read = 0) { title, number -> title == 3L && number == 24L }
        assertEquals(expected, chapters())

        choose(23, 22)
        window.must("Bookmark")
        window.settle(40)
        expected = expected.with(bookmark = 1) { title, number -> title == 3L && number in listOf(23L, 22L) }
        assertEquals(expected, chapters())

        choose(23)
        window.must("Unbookmark")
        window.settle(40)
        expected = expected.with(bookmark = 0) { title, number -> title == 3L && number == 23L }
        assertEquals(expected, chapters())

        choose(23)
        window.must("Download")
        window.settle(40)
        assertEquals(listOf(3L to 23.0), Injekt.get<DownloadManager>().queueState.value.map { it.manga.id to it.chapter.chapterNumber })

        if (!window.shows("Select all")) choose(23)
        window.must("More actions")
        window.must("Mark previous as read")
        window.settle(40)
        expected = expected.with(read = 1) { title, number -> title == 3L && number < 23 }
        assertEquals(expected, chapters())
        assertFalse(window.shows("Select all"))
    }

    @Test
    fun `Updates, each action touches only the chosen chapters`() {
        Window.configure(Look.Light)
        Injekt.get<UiPreferences>().navigationStyle().set(NavigationStyle.Classic)
        sql("UPDATE chapters SET date_fetch = 0", "chapters")
        sql("UPDATE mangas SET date_added = 1", "mangas")
        sql("UPDATE chapters SET date_fetch = ${System.currentTimeMillis()}, read = 0, bookmark = 0 WHERE (manga_id = 1 AND chapter_number IN (43, 44)) OR (manga_id = 2 AND chapter_number IN (99, 100)) OR (manga_id = 3 AND chapter_number IN (20, 21))", "chapters")
        val window = tab(HomeScreen.Tab.Updates).apply { withPopups = true; settleImages() }
        fun rowsOf(title: String) = window.nodes().filter { node -> node.label().any { it == title } }
            .mapNotNull { node -> generateSequence(node) { it.parent }.firstOrNull { it.config.getOrNull(SemanticsActions.OnLongClick) != null } }.distinctBy { it.id }
        var expected = chapters()
        assertTrue("${window.names()}", rowsOf(bus).isNotEmpty())
        fun choose(title: String) {
            assertTrue("$title: ${window.names()}", rowsOf(title).isNotEmpty())
            rowsOf(title).last().config[SemanticsActions.OnLongClick].action!!.invoke()
            window.settle(30)
            assertTrue(window.names().toString(), window.shows("Select all"))
        }
        fun changed(): List<List<Long>> = chapters().filter { it !in expected }
        choose(bus)
        window.checkButtons("Close", "Select all", "Mark read", "Bookmark", "Download", "More actions")
        val count = window.names().first { it.endsWith(" selected") }.substringBefore(' ').toInt()
        window.must("Bookmark")
        window.settle(40)
        assertEquals("$count: ${changed()}", count, changed().size)
        assertTrue("${changed()}", changed().all { (title, number, read, bookmark) -> title == 3L && number in 20L..21L && read == 0L && bookmark == 1L })
        expected = chapters()

        choose(lanterns)
        window.must("Mark read")
        window.settle(40)
        assertTrue("${changed()}", changed().isNotEmpty() && changed().all { (title, number, read, bookmark) -> title == 1L && number in 43L..44L && read == 1L && bookmark == 0L })

        choose(apprentice)
        window.must("More actions")
        window.checkButtons("Mark as unread", "Unbookmark", "Download next", "Delete downloads", "Invert selection")
        window.must("Download next")
        window.settle(40)
        assertEquals(listOf(2L), Injekt.get<DownloadManager>().queueState.value.map { it.manga.id }.distinct())
    }

    /** The three pages that add to the library, with titles that are not in it yet. */
    private fun adds(page: String, open: () -> Window, begin: Window.() -> Unit) {
        // The first covers of a source are titles of the library; two of them leave it.
        sql("UPDATE mangas SET favorite = 0 WHERE _id IN (19, 21)", "mangas")
        Window.configure(Look.Light)
        // Otherwise the app asks for the category first.
        Injekt.get<LibraryPreferences>().defaultCategory().set(0)
        val window = open().apply { withPopups = true; settleImages() }
        val library = favorites().size
        val before = favorites()
        window.begin()
        assertTrue("$page: ${window.names()}", window.shows("Select all"))
        val outside = (SampleTitles.drop(LibrarySize) + SampleTitles[18] + SampleTitles[20]).map { it.title }.filter { window.shows(it) }.take(2)
        assertEquals("$page: ${window.names()}", 2, outside.size)
        outside.forEach { window.must(it) }
        assertTrue("$page: ${window.names()}", window.shows("2 selected"))
        window.checkButtons("Close", "Select all", "Add to library", "More actions")
        window.must("Add to library")
        repeat(80) { if (favorites().size < library + 2) window.settle(1) }
        window.settle(40)
        val added = favorites() - before.toSet()
        assertEquals("$page: ${window.names()}", 2, added.size)
        assertEquals(
            page, outside.toSet(),
            added.map { id -> SampleTitles[rows("SELECT CAST(substr(url, 8) AS INTEGER) FROM mangas WHERE _id = $id", 1).single()[0].toInt()].title }.toSet(),
        )
    }

    @Test
    fun `Browse adds the chosen titles and no other`() =
        adds("source", { screen(BrowseSourceScreen(app.sources[1].id, null)) }) { must("More"); must("Select manga") }

    @Test
    fun `global search adds the chosen titles and no other`() =
        adds("search", { screen(GlobalSearchScreen("river")) }) { must("Select results") }

    @Test
    fun `a source's feed adds the chosen titles and no other`() =
        adds("feed", { screen(SourceFeedScreen(app.sources[1].id)) }) { must("More"); must("Select manga") }
}
