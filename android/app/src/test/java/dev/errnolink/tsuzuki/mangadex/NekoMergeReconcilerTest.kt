package dev.errnolink.tsuzuki.mangadex

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import dev.errnolink.tsuzuki.mangadex.backup.BackupMergeManga
import dev.errnolink.tsuzuki.mangadex.backup.NekoBackupMapper
import dev.errnolink.tsuzuki.mangadex.backup.NekoMergeReconciler
import dev.errnolink.tsuzuki.polish.RenderApplication
import dev.errnolink.tsuzuki.polish.SampleSource
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import tachiyomi.data.Database
import tachiyomi.data.manga.MangaMapper
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.Date

/**
 * A Neko title from MangaDex, Comix and Weeb Central, imported while the Weeb Central extension was missing.
 * Its chapters wait on the MangaDex title until the extension is there.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = RenderApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class NekoMergeReconcilerTest {
    private val app get() = RuntimeEnvironment.getApplication() as RenderApplication
    private val db get() = Injekt.get<Database>()
    private val sql get() = Injekt.get<SqlDriver>()

    /** What a reader would miss. */
    private data class Progress(val read: Boolean, val bookmark: Boolean, val page: Long, val readAt: Long, val time: Long)

    private val dexId get() = app.sources[0].id
    private val comixId get() = app.sources[1].id
    private val weeb by lazy { SampleSource("Weeb Central", "en", 0, app.art) }
    private val waiting = listOf("/w/1", "/w/2", "/w/3", "/w/4")

    @Before
    fun setUp() = import("/manga/one")

    private fun import(url: String) = runBlocking {
        fun chapter(url: String, number: Float, scanlator: String, read: Boolean = false) =
            BackupChapter(url = url, name = "Chapter $number", chapterNumber = number, scanlator = scanlator, read = read, version = 1)
        val title = BackupManga(
            source = dexId, url = url, title = "One", favorite = true, dateAdded = 1,
            chapters = listOf(chapter("/dex/1", 1f, "Group", true), chapter("/c/2", 2f, "Comix")) +
                waiting.mapIndexed { i, it -> chapter(it, 3f + i, "Weeb Central", read = i == 0) },
            history = listOf(BackupHistory("/w/1", 5_000, 60)),
            mergeMangaList = listOf(
                BackupMergeManga("https://sample.invalid/comix", "One", "", 10),
                BackupMergeManga("https://sample.invalid/weeb", "One", "", 3),
            ),
        )
        val atImport = listOf(NekoBackupMapper.SourceIdentity(comixId, "Comix", "en", "https://sample.invalid"))
        NekoBackupMapper.migrate(listOf(title), atImport).manga.forEach { MangaRestorer().restore(it, emptyList()) }
        // Read after the import, on the rows that wait.
        progress(dex(url), "/w/2", read = true, bookmark = true, page = 0, readAt = 9_000, time = 300)
        progress(dex(url), "/w/3", read = false, bookmark = false, page = 7, readAt = 9_500, time = 40)
    }

    private fun install() = runBlocking {
        app.installSources(app.sources + weeb)
        val manager = Injekt.get<SourceManager>()
        manager.isInitialized.first { it }
        val end = System.nanoTime() + 10_000_000_000
        while (manager.getAll().none { it.name == weeb.name }) {
            check(System.nanoTime() < end)
            Thread.sleep(5)
        }
    }

    private fun repair() = runBlocking { NekoMergeReconciler.reconcileOnce() }

    private fun titles(url: String = "/manga/one") = db.mangasQueries.getAll(MangaMapper::mapManga).executeAsList().let { all ->
        val linked = db.mergedQueries.selectAll().executeAsList().filter { it.merge_url == url }
        all.filter { it.url == url || linked.any { ref -> ref.manga_url == it.url && ref.manga_source == it.source } }
    }

    private fun dex(url: String = "/manga/one") = titles(url).single { it.source == dexId }
    private fun child() = titles().single { it.source == weeb.id }
    private fun chapters(manga: Manga) = db.chaptersQueries.getChaptersByMangaId(manga.id, 0, 0, 0).executeAsList()
    private fun notes() = titles().filter { NekoBackupMapper.UNRESOLVED_CHAPTERS in it.memo }

    private fun progress(manga: Manga, url: String, read: Boolean, bookmark: Boolean, page: Long, readAt: Long = 0, time: Long = 0) {
        val id = chapters(manga).single { it.url == url }._id
        db.chaptersQueries.update(null, null, null, null, read, bookmark, page, null, null, null, null, null, 0, null, id)
        if (readAt > 0) db.historyQueries.upsert(id, Date(readAt), time)
    }

    /** Every chapter of the title, wherever it is, with the most that is known of its progress. */
    private fun held(): Map<String, Progress> = titles().flatMap { manga ->
        val history = db.historyQueries.getRestoreHistoryTargets(manga.id).executeAsList().associateBy { it.chapterId }
        chapters(manga).map {
            it.url to Progress(it.read, it.bookmark, it.last_page_read, history[it._id]?.last_read?.time ?: 0, history[it._id]?.time_read ?: 0)
        }
    }.groupBy({ it.first }, { it.second }).mapValues { (_, all) ->
        Progress(all.any { it.read }, all.any { it.bookmark }, all.maxOf { it.page }, all.maxOf { it.readAt }, all.maxOf { it.time })
    }

    private fun assertFinished(before: Map<String, Progress>) {
        assertEquals(before, held())
        assertEquals("no note is left", emptyList<Manga>(), notes())
        assertEquals(listOf("/dex/1"), chapters(dex()).map { it.url })
        assertEquals(waiting, chapters(child()).map { it.url }.sorted())
        assertEquals("one link", 1, db.mergedQueries.selectAll().executeAsList().count { it.manga_source == weeb.id })
        assertTrue(chapters(child()).none { NekoBackupMapper.UNRESOLVED_SOURCE in it.memo })
    }

    // Counts the writes to every table that the repair touches and refuses number [at] and what follows it.
    private fun stopAt(at: Int) {
        sql.execute(null, "CREATE TABLE stop(seen INTEGER NOT NULL)", 0)
        sql.execute(null, "INSERT INTO stop VALUES (0)", 0)
        for (table in tables) for (event in listOf("INSERT", "UPDATE", "DELETE")) {
            sql.execute(
                null,
                "CREATE TRIGGER stop_${table}_$event BEFORE $event ON $table BEGIN " +
                    "UPDATE stop SET seen = seen + 1; SELECT RAISE(ABORT, 'stopped') WHERE (SELECT seen FROM stop) >= $at; END",
                0,
            )
        }
    }

    private fun goOn(): Long {
        val seen = sql.executeQuery(null, "SELECT seen FROM stop", { QueryResult.Value(it.apply { next() }.getLong(0)!!) }, 0).value
        for (table in tables) for (event in listOf("INSERT", "UPDATE", "DELETE")) sql.execute(null, "DROP TRIGGER stop_${table}_$event", 0)
        sql.execute(null, "DROP TABLE stop", 0)
        return seen
    }

    private val tables = listOf("mangas", "chapters", "history", "merged")

    @Test
    fun `the child normalized on upgrade still supplies its actual reading place and history`() {
        val before = held()
        sql.execute(null, "UPDATE mangas SET url = url || '/' WHERE url = '/manga/one'", 0)
        sql.execute(null, "UPDATE merged SET merge_url = '/manga/one/' WHERE merge_url = '/manga/one'", 0)
        sql.execute(null, "UPDATE merged SET manga_url = '/manga/one/' WHERE manga_url = '/manga/one'", 0)
        db.mangasQueries.plainMangaUrls(listOf(dexId))
        db.mergedQueries.plainMangaUrls(listOf(dexId))
        install()
        assertEquals(4, repair().linkedChapters)
        val after = db.mangasQueries.getAll(MangaMapper::mapManga).executeAsList()
        val imported = after.single { it.source == dexId && it.url == "/manga/one" }
        assertEquals(listOf("/dex/1"), chapters(imported).map { it.url })
        assertTrue(after.none { NekoBackupMapper.UNRESOLVED_CHAPTERS in it.memo })
        val target = after.single { it.source == weeb.id }
        val history = db.historyQueries.getRestoreHistoryTargets(target.id).executeAsList().associateBy { it.chapterId }
        chapters(target).forEach {
            val row = history[it._id]
            assertEquals(before[it.url], Progress(it.read, it.bookmark, it.last_page_read, row?.last_read?.time ?: 0L, row?.time_read ?: 0L))
        }
    }

    @Test
    fun `the chapters move to the extension that is there now, with all their progress`() {
        val before = held()
        assertEquals(Progress(true, true, 0, 9_000, 300), before["/w/2"])
        install()
        assertEquals(4, repair().linkedChapters)
        assertFinished(before)
        assertEquals("a second run has nothing to do", NekoMergeReconciler.Summary(0, 0), repair())
    }

    @Test
    fun `stopped before any of its writes the repair loses nothing and the next run finishes`() {
        install()
        var stops = 0
        while (true) {
            db.mangasQueries.getAll(MangaMapper::mapManga).executeAsList()
                .filter { it.url == "/manga/one" || it.source == weeb.id }.forEach { db.mangasQueries.deleteById(it.id) }
            import("/manga/one")
            val before = held()
            stopAt(stops + 1)
            repair()
            val finished = goOn() > 0 && notes().isEmpty()
            assertEquals("after a stop at write ${stops + 1}", before, held())
            repair()
            assertFinished(before)
            if (finished) break
            stops++
        }
        println("Stopped at $stops writes")
        assertTrue("$stops stops", stops > 10)
    }

    @Test
    fun `a chapter that the linked title has without progress gets it before the old row goes`() {
        install()
        // The reader linked Weeb Central by hand; one chapter is missing there and one was read further.
        val before = held()
        runBlocking {
            MangaRestorer().restore(
                BackupManga(
                    source = weeb.id, url = "/weeb", title = "One", favorite = false,
                    chapters = listOf("/w/1", "/w/2", "/w/3").map { BackupChapter(url = it, name = it, version = 1) },
                ),
                emptyList(),
            )
        }
        link()
        progress(child(), "/w/3", read = false, bookmark = false, page = 12, readAt = 1_000, time = 10)
        repair()
        assertFinished(before + ("/w/3" to before.getValue("/w/3").copy(page = 12)))
    }

    @Test
    fun `rows that an update of the MangaDex title removed come back from the note`() {
        install()
        db.chaptersQueries.removeChaptersWithIds(chapters(dex()).filter { it.url in waiting }.map { it._id })
        repair()
        assertEquals(emptyList<Manga>(), notes())
        assertEquals(waiting.map { it to (it == "/w/1") }, chapters(child()).map { it.url to it.read }.sortedBy { it.first })
    }

    @Test
    fun `a note that an earlier version forgot on the merged title goes without touching a chapter`() {
        install()
        val merged = notes().single { it.source != dexId }
        repair()
        db.mangasQueries.updateMemoById(merged.memo, merged.id)
        progress(child(), "/w/1", read = false, bookmark = false, page = 0)
        val before = held()
        repair()
        assertFinished(before)
    }

    private fun link() {
        val parent = db.mergedQueries.selectAll().executeAsList().first { it.merge_url == "/manga/one" }
        val id = db.mangasQueries.getMangaByUrlAndSource("/weeb", weeb.id).executeAsOne()._id
        db.mergedQueries.insert(false, true, 0, 0, true, parent.merge_id, parent.merge_url, id, "/weeb", weeb.id)
    }
}
