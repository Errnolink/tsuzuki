package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import eu.kanade.tachiyomi.ui.home.HomeScreen
import kotlinx.coroutines.runBlocking
import exh.source.MERGED_SOURCE_ID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tachiyomi.domain.manga.model.MergedMangaReference
import tachiyomi.domain.manga.repository.MangaMergeRepository
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The Feed hides chapters of blocked scanlators, directly and through a merged title; nothing counts or marks them. */
class FeedBlockedScanlatorsTest : RenderScenes() {
    private val lanterns = SampleTitles[0].title
    private val bus = SampleTitles[2].title

    @After
    fun reset() = Window.closeAll()

    private fun rows(query: String, columns: Int): List<List<Long>> = Injekt.get<SqlDriver>().executeQuery(null, query, { cursor ->
        val out = mutableListOf<List<Long>>()
        while (cursor.next().value) out += List(columns) { cursor.getLong(it) ?: -1 }
        QueryResult.Value(out.toList())
    }, 0).value

    private fun chapters() = rows("SELECT manga_id, CAST(chapter_number AS INTEGER), read FROM chapters ORDER BY 1, 2", 3)
    private fun Window.names() = nodes().flatMap { it.label() }.distinct()
    private fun Window.shows(label: String) = nodes().any { label in it.label() }
    private fun Window.must(label: String) = assertTrue("$label can be tapped: ${names()}", tap(label))
    private fun Window.count() = names().first { it.endsWith(" selected") }.substringBefore(' ').toInt()
    private fun Window.header(label: String): Boolean = nodes().firstOrNull { node ->
        node.boundsInWindow.top < 140 * density && node.config.getOrNull(SemanticsActions.OnClick)?.label == label
    }?.config?.get(SemanticsActions.OnClick)?.action?.invoke()?.let { settle(30); true } ?: false

    /** The third title becomes a merged one that holds the fourth; the first title's scanlator is blocked outright, in the merged one only the fourth's. */
    private fun block() {
        feedDays()
        sql("UPDATE chapters SET scanlator = 'Other Press' WHERE manga_id = 4 AND chapter_number = 60", "chapters")
        sql("UPDATE mangas SET source = $MERGED_SOURCE_ID WHERE _id = 3", "mangas")
        runBlocking {
            Injekt.get<MangaMergeRepository>().insertAll(listOf(3L to MERGED_SOURCE_ID, 4L to app.sources[1].id).map { (id, source) ->
                MergedMangaReference(
                    id = -1, isInfoManga = id == 4L, getChapterUpdates = true, chapterSortMode = 0, chapterPriority = 0,
                    downloadChapters = true, mergeId = 3, mergeUrl = "/more/3", mangaId = id, mangaUrl = "/more/$id", mangaSourceId = source,
                )
            })
        }
        sql("INSERT INTO excluded_scanlators(manga_id, scanlator) VALUES (1, 'Sample Press'), (3, 'Other Press')", "excluded_scanlators", "merged", "mangas", "chapters")
    }

    private fun feed() = tab(HomeScreen.Tab.Updates).apply {
        await("the days") { nodes().any { "Today" in it.label() } }
        withPopups = true
        settleImages()
    }

    @Test
    fun `a blocked scanlator's chapter is neither shown nor counted nor marked, also through a merged title, and comes back when unblocked`() {
        block()
        val window = feed()
        window.await("the block") { shows(bus) && !shows(lanterns) }
        assertFalse("the merged title's blocked chapter is gone too", window.names().any { it.startsWith("Ch. 60") })
        val before = chapters()
        // What the page shows: every unread chapter of the last days except the two blocked ones.
        val expectedShown = rows("SELECT manga_id, CAST(chapter_number AS INTEGER) FROM chapters WHERE date_fetch > 0 AND read = 0 AND NOT (manga_id = 1 OR (manga_id = 4 AND chapter_number = 60))", 2)
        assertTrue(window.hold(bus))
        window.must("Select all")
        // The fourth title is in the library by itself too, where nothing blocks its chapter, which is read already.
        val readShown = rows("SELECT _id FROM chapters WHERE date_fetch > 0 AND read = 1 AND manga_id = 4", 1).size
        assertEquals("$expectedShown: ${window.names()}", expectedShown.size + readShown, window.count())
        window.must("Mark read")
        window.settle(40)
        val after = chapters()
        assertEquals("$after", before.map { (title, number, read) -> if (expectedShown.any { it[0] == title && it[1] == number }) listOf(title, number, 1L) else listOf(title, number, read) }, after)
        assertEquals("the blocked title is untouched", before.filter { it[0] == 1L }, after.filter { it[0] == 1L })
        assertEquals("the merged title's blocked chapter is untouched", before.filter { it[0] == 4L }, after.filter { it[0] == 4L })

        // Mark all read asks first, and does not reach the blocked chapters either.
        assertTrue(window.header("Filter"))
        assertTrue(window.names().toString(), window.tap("Mark all read"))
        window.inDialog = true
        window.await("the question") { nodes().count { "Mark all read" in it.label() } > 1 }
        val confirm = window.nodes().filter { "Mark all read" in it.label() }
            .mapNotNull { words -> generateSequence(words) { it.parent }.firstOrNull { it.config.getOrNull(SemanticsActions.OnClick) != null } }.last()
        confirm.config[SemanticsActions.OnClick].action!!.invoke()
        window.inDialog = false
        window.settle(60)
        assertEquals("Mark all read changes nothing more: everything shown is read", after, chapters())

        sql("DELETE FROM excluded_scanlators", "excluded_scanlators", "merged", "mangas", "chapters")
        window.await("unblocked") { shows(lanterns) }
        val stillBlocked = chapters()
        assertTrue(window.hold(lanterns))
        assertTrue("the title is back with its chapters: ${window.names()}", window.count() > 0)
        window.must("Mark read")
        window.settle(40)
        assertEquals("now its chapters are marked", stillBlocked.map { (title, number, read) -> if (title == 1L) listOf(title, number, 1L) else listOf(title, number, read) }, chapters())
    }
}
