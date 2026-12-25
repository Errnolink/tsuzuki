package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.ui.home.HomeScreen
import java.time.LocalDate
import java.time.ZoneId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Choosing several items in Blend's Feed and History over a real database: every action changes the chosen rows and no other. */
class BlendSelectionTest : RenderScenes() {
    private val lanterns = SampleTitles[0].title
    private val apprentice = SampleTitles[1].title
    private val bus = SampleTitles[2].title
    private val today = LocalDate.now()

    @After
    fun reset() {
        animations(1f)
        Window.closeAll()
    }

    /** An emptied page turns its picture for ever, and the clock of the test, which runs from frame to frame, never comes back. */
    private fun Window.still() {
        animations(0f)
        settle(2)
    }

    private fun animations(scale: Float) {
        android.provider.Settings.Global.putFloat(
            org.robolectric.RuntimeEnvironment.getApplication().contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, scale,
        )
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
    /** What History shows: a removed entry keeps its row without a time. */
    private fun history() = rows("SELECT _id, chapter_id FROM history WHERE last_read > 0 ORDER BY 1", 2)
    private fun List<List<Long>>.without(vararg chapters: Long) = filter { it.last() !in chapters }
    private fun nameOf(chapter: Long): String = Injekt.get<SqlDriver>().executeQuery(null, "SELECT name FROM chapters WHERE _id = $chapter", { cursor ->
        cursor.next(); QueryResult.Value(cursor.getString(0)!!)
    }, 0).value
    private fun newest(title: Long, back: Int = 0): Long = rows("SELECT _id FROM chapters WHERE manga_id = $title ORDER BY chapter_number DESC LIMIT 1 OFFSET $back", 1).single().single()

    private fun Window.names() = nodes().flatMap { it.label() }.distinct()
    private fun Window.shows(label: String) = nodes().any { label in it.label() && it.boundsInWindow.height > 0 }
    private fun Window.must(label: String) = assertTrue("$label can be tapped: ${names()}", tap(label))
    private fun Window.count() = names().first { it.endsWith(" selected") }.substringBefore(' ').toInt()

    /** Every action is named and leaves a finger 48 dp. */
    private fun Window.checkButtons(vararg labels: String) = labels.forEach { label ->
        // A row of the menu carries its words in a text inside the control.
        val node = nodes().filter { label in it.label() && it.boundsInWindow.height > 0 }
            .firstNotNullOfOrNull { words -> generateSequence(words) { it.parent }.firstOrNull { it.config.getOrNull(SemanticsActions.OnClick) != null } }
        assertTrue("$label is named: ${names()}", node != null)
        val size = node!!.touchBoundsInRoot
        assertTrue("$label is ${size.width / density} x ${size.height / density} dp", size.width >= 47.5f * density && size.height >= 47.5f * density)
    }

    /** The header's control with this spoken name, where the page's name stands. */
    private fun Window.header(label: String): Boolean = nodes().firstOrNull { node ->
        node.boundsInWindow.top < 140 * density && node.config.getOrNull(SemanticsActions.OnClick)?.label == label
    }?.config?.get(SemanticsActions.OnClick)?.action?.invoke()?.let { settle(30); true } ?: false

    /** The last thing called [label] that can be tapped: in a question, not the row behind it. */
    private fun Window.confirm(label: String) {
        val node = nodes().last { label in it.label() && it.boundsInWindow.height > 0 && generateSequence(it) { p -> p.parent }.any { it.config.getOrNull(SemanticsActions.OnClick) != null } }
        generateSequence(node) { it.parent }.first { it.config.getOrNull(SemanticsActions.OnClick) != null }.config[SemanticsActions.OnClick].action!!.invoke()
        settle(40)
    }

    private fun feed() = tab(HomeScreen.Tab.Updates).apply {
        still()
        await("the days") { nodes().any { "Today" in it.label() } }
        withPopups = true
        settleImages()
    }

    private fun Window.row(number: Int) = checkNotNull(names().firstOrNull { it == "Ch. $number" || it.startsWith("Ch. $number  ") }) { number.toString() + " " + names() }

    /** Today: two chapters of the first title and one of the second. Ten days ago and last month: one each of the first and the third title. */
    private val lastMonth = today.minusMonths(1)
    private fun seedHistory(earlier: LocalDate = today.minusDays(10)): List<Long> {
        val zone = ZoneId.systemDefault()
        val entries = listOf(today to newest(1L, 1), today to newest(1L), earlier to newest(1L, 2), today to newest(2L), lastMonth to newest(3L))
        sql("DELETE FROM history", "history")
        sql(entries.joinToString(prefix = "INSERT INTO history(chapter_id, last_read, time_read) VALUES ", separator = ",") { (day, id) ->
            "($id, ${day.atStartOfDay(zone).toInstant().toEpochMilli() + id}, 90000)"
        }, "history")
        return entries.map { it.second }
    }

    private fun historyPage() = tab(HomeScreen.Tab.History).apply { still(); withPopups = true; settleImages() }
    private fun Window.question() {
        inDialog = true
        await("the question") { shows("Reset all chapters for this entry") }
    }

    @Test
    fun `Feed - a hold on a title chooses it and marks nothing until Mark read, which is undone as before`() {
        feedDays()
        val window = feed()
        val before = chapters()
        assertTrue(window.hold(lanterns))
        assertTrue(window.names().toString(), window.shows("Select all"))
        assertEquals("a hold marks nothing", before, chapters())
        assertEquals("a title stands for every chapter it shows", 7, window.count())
        window.checkButtons("Close", "Select all", "Mark read", "Bookmark", "Download", "More actions")
        assertTrue("the tabs made way", window.nodes().none { it.config.getOrNull(SemanticsActions.OnClick)?.label == "Browse" })
        window.must("Mark read")
        window.settle(40)
        assertEquals(before.with(read = 1L) { title, number -> title == 1L && number in 42L..48L }, chapters())
        assertFalse("the action ends it", window.shows("Select all"))
        window.must("Undo")
        window.settle(40)
        assertEquals(before, chapters())
    }

    @Test
    fun `Feed - a chapter row is that chapter alone, download, the other read mark and the bookmark touch only the chosen`() {
        feedDays()
        val window = feed()
        var expected = chapters()
        assertTrue(window.tap(lanterns))
        window.settle(40)
        assertTrue(window.names().toString(), window.hold(window.row(44)))
        assertEquals(1, window.count())
        assertEquals(expected, chapters())
        window.must("Mark read")
        window.settle(40)
        expected = expected.with(read = 1L) { title, number -> title == 1L && number == 44L }
        assertEquals(expected, chapters())

        assertTrue(window.hold(window.row(44)))
        window.checkButtons("Mark unread")
        window.must("Mark unread")
        window.settle(40)
        expected = expected.with(read = 0L) { title, number -> title == 1L && number == 44L }
        assertEquals(expected, chapters())

        assertTrue(window.hold(window.row(43)))
        window.must("Download")
        window.settle(40)
        assertEquals(listOf(1L to 43.0), Injekt.get<DownloadManager>().queueState.value.map { it.manga.id to it.chapter.chapterNumber })

        assertTrue(window.hold(window.row(43)))
        window.must("More actions")
        window.checkButtons("Mark as unread", "Bookmark", "Download next", "Delete downloads", "Invert selection")
        window.must("Bookmark")
        window.settle(40)
        expected = expected.with(bookmark = 1L) { title, number -> title == 1L && number == 43L }
        assertEquals(expected, chapters())
    }

    @Test
    fun `Feed - Select all takes what the chip shows, and a chapter read elsewhere leaves the choice`() {
        feedDays()
        val window = feed()
        assertTrue(window.header("Filter"))
        assertTrue(window.names().toString(), window.tap("Unread"))
        // The fourth title is read whole, so its cover leaves with the chip.
        window.await("the chip") { names().none { it == SampleTitles[3].title } }
        val before = chapters()
        val shown = rows("SELECT manga_id, CAST(chapter_number AS INTEGER), read FROM chapters WHERE date_fetch > 0 AND read = 0", 3)
        assertTrue("$shown", shown.size > 3)
        assertTrue(window.hold(lanterns))
        window.must("Select all")
        assertEquals(shown.size, window.count())
        val gone = shown.first { it[0] == 2L }
        sql("UPDATE chapters SET read = 1 WHERE manga_id = ${gone[0]} AND chapter_number = ${gone[1]}", "chapters")
        window.await("one less") { count() == shown.size - 1 }
        window.must("Mark read")
        window.settle(40)
        assertEquals(before.with(read = 1L) { title, number -> shown.any { it[0] == title && it[1] == number } }, chapters())
    }

    @Test
    fun `History - a hold chooses and removes nothing, Remove takes the chosen entries and no other`() {
        val (first, second, earlier, other, last) = seedHistory()
        val window = historyPage()
        val before = history()
        assertTrue(window.hold(lanterns))
        assertTrue(window.names().toString(), window.shows("Select all"))
        assertEquals(before, history())
        assertEquals(2, window.count())
        window.must("More actions")
        window.checkButtons("Invert selection")
        window.must("Invert selection")
        assertEquals("the other cover of the day is chosen now", 1, window.count())
        assertEquals("inverting chooses and removes nothing", before, history())
        assertTrue(window.tap(lanterns))
        assertEquals(3, window.count())
        window.checkButtons("Close", "Select all", "Remove", "More actions")
        window.must("Remove")
        window.question()
        window.confirm("Remove")
        assertEquals(before.without(first, second, other), history())
        assertEquals(setOf(earlier, last), history().map { it.last() }.toSet())
        assertFalse(window.shows("Select all"))
    }

    @Test
    fun `History - one entry against all of its title`() {
        val (first, second, earlier) = seedHistory()
        val window = historyPage()
        val before = history()
        assertTrue(window.hold(lanterns))
        window.must("Remove")
        window.question()
        window.must(nameOf(second))
        window.confirm("Remove")
        assertEquals(before.without(first), history())

        assertTrue(window.hold(lanterns))
        assertEquals(1, window.count())
        window.must("Remove")
        window.question()
        window.must("Reset all chapters for this entry")
        window.confirm("Remove")
        assertEquals(before.without(first, second, earlier), history())
    }

    @Test
    fun `History - Select all takes the month shown`() {
        val last = seedHistory(earlier = if (today.dayOfMonth > 1) today.minusDays(1) else today).last()
        val window = historyPage()
        val before = history()
        assertTrue(window.header("Show month"))
        assertTrue(window.header("Previous month"))
        window.await("that month") { shows(bus) }
        assertTrue(window.hold(bus))
        window.must("Select all")
        assertEquals("nothing of this month is left out", 1, window.count())
        assertFalse("the calendar rests while choosing", window.header("Next month") || window.header("Show month"))
        window.must("Remove")
        window.question()
        window.confirm("Remove")
        assertEquals(before.without(last), history())

        assertTrue(window.header("Next month"))
        assertTrue(window.hold(lanterns))
        window.must("Select all")
        assertEquals("the whole month that is open is taken", 4, window.count())
        window.must("Remove")
        window.question()
        window.confirm("Remove")
        assertEquals("nothing of the month is left", emptyList<List<Long>>(), history())
    }
}
