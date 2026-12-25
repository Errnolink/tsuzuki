package dev.errnolink.tsuzuki.sync

import androidx.work.ForegroundUpdater
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import androidx.work.impl.utils.futures.SettableFuture
import app.cash.sqldelight.db.SqlDriver
import dev.errnolink.tsuzuki.mangadex.backup.BackupMergeManga
import dev.errnolink.tsuzuki.polish.RenderApplication
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.LibraryUpdateStatus
import eu.kanade.tachiyomi.data.LibraryUpdateStatus.Run
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.data.sync.SyncDataJob
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.source.model.SChapter
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.library.model.LibraryGroup
import tachiyomi.domain.manga.interactor.GetManga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream
import kotlin.concurrent.thread

/** The whole automatic sync against a server on this machine: the real job, database and restore. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = RenderApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class SyncRunTest {
    private val app get() = RuntimeEnvironment.getApplication() as RenderApplication
    private val prefs get() = Injekt.get<SyncPreferences>()
    private val closed = ProxySelector.getDefault()
    private val server = Server()

    @Before
    fun setUp() {
        ProxySelector.setDefault(null)
        prefs.syncService().set(SyncManager.SyncService.SYNCYOMI.value)
        prefs.configureServer("http://127.0.0.1:${server.port}", "key")
    }

    @After
    fun tearDown() {
        server.close()
        ProxySelector.setDefault(closed)
        SyncActivity.idle()
    }

    private fun sync() = runBlocking {
        val params = mockk<WorkerParameters>(relaxed = true) { every { tags } returns setOf("SyncDataJob:auto") }
        assertEquals(ListenableWorker.Result.success(), SyncDataJob(app, params).doWork())
    }

    private val status get() = Injekt.get<LibraryUpdateStatus>()

    /** What a pull starts, for these titles. */
    private fun update(vararg ids: Long) = runBlocking {
        val input = LibraryUpdateJob.manualInputs(null, LibraryUpdateJob.Target.CHAPTERS, LibraryGroup.BY_DEFAULT, null, ids.asList()).single()
        val params = mockk<WorkerParameters>(relaxed = true) {
            every { id } returns UUID.randomUUID()
            every { tags } returns setOf("LibraryUpdate-manual")
            every { inputData } returns input
            every { foregroundUpdater } returns ForegroundUpdater { _, _, _ -> SettableFuture.create<Void>().apply { set(null) } }
        }
        assertEquals(ListenableWorker.Result.success(), LibraryUpdateJob(app, params).doWork())
    }

    private fun await(what: String, ready: () -> Boolean) {
        val end = System.nanoTime() + 15_000_000_000
        while (!ready()) {
            assertTrue("$what: ${status.run.value}", System.nanoTime() < end)
            Thread.sleep(5)
        }
    }

    /** Titles 1 to 4 belong to four sources. Each answers when its gate opens. */
    private fun gates() = List(4) { index ->
        CompletableDeferred<Unit>().also { gate -> app.sources[index].answer = { held -> gate.await(); held } }
    }

    private fun counted() = (status.run.value as? Run.Working)?.let { it.done to it.total }

    @Test
    fun `the count of an update goes up title by title to the end`() {
        val gates = gates()
        val run = thread { update(1, 2, 3, 4) }
        await("the titles") { counted() == 0 to 4 }
        gates.dropLast(1).forEachIndexed { index, gate ->
            gate.complete(Unit)
            await("title ${index + 1}") { counted() == index + 1 to 4 }
        }
        gates.last().complete(Unit)
        run.join()
        val done = status.run.value as Run.Done
        assertEquals(listOf(4, 0), listOf(done.total, done.missed))
    }

    @Test
    fun `with the PC off and one of four sources dead the others are counted at once and the run says what was missed`() {
        server.close()
        sync()
        val gates = gates()
        app.sources[1].answer = { gates[1].await(); throw SocketTimeoutException("timeout") }
        val run = thread { update(1, 2, 3, 4) }
        listOf(0, 2, 3).forEach { gates[it].complete(Unit) }
        await("the three that answer") { counted() == 3 to 4 }
        gates[1].complete(Unit)
        run.join()
        val done = status.run.value as Run.Done
        assertEquals(1, done.missed)
        assertEquals(listOf(2L), done.misses.map { it.cover.mangaId })
    }

    @Test
    fun `an update ends while a slow PC still keeps the sync waiting`() {
        val answer = CountDownLatch(1)
        server.hold = answer
        val beside = thread { sync() }
        try {
            await("the PC to be asked") { server.asked > 0 }
            update(1, 2, 3, 4)
            assertTrue("the sync still waits", beside.isAlive)
            val done = status.run.value as Run.Done
            assertEquals(listOf(4, 0), listOf(done.total, done.missed))
        } finally {
            answer.countDown()
            beside.join()
        }
    }

    @Test
    fun `a reading place that a sync brings into a running update stays, and a chapter that both bring is there once`() {
        fun chapters(id: Long) = runBlocking { Injekt.get<GetChaptersByMangaId>().await(id) }
        val id = (1L..10L).first { title -> chapters(title).any { !it.read } }
        val title = runBlocking { Injekt.get<GetManga>().await(id)!! }
        val next = chapters(id).first { !it.read }
        val source = app.sources.first { it.id == title.source }
        server.answer = Backup(
            backupManga = listOf(
                BackupManga(
                    source = title.source, url = title.url, title = title.title, dateAdded = 1, version = 50,
                    chapters = listOf(
                        BackupChapter(url = next.url, name = next.name, chapterNumber = next.chapterNumber.toFloat(), read = true, version = 50),
                        BackupChapter(url = "/both", name = "Chapter 900", chapterNumber = 900f, lastPageRead = 7, version = 50),
                    ),
                ),
            ),
        )
        source.answer = { held ->
            held.forEach { if (it.url == next.url) it.name = "Chapter with a new name" }
            val new = SChapter.create().apply {
                url = "/both"
                name = "Chapter 900"
                chapter_number = 900f
                date_upload = System.currentTimeMillis()
            }
            listOf(new) + held
        }
        // The whole sync runs after the update has read what the app holds and before it writes.
        val first = AtomicBoolean(true)
        source.beforeWriting = { if (first.compareAndSet(true, false)) sync() }
        update(id)

        assertEquals(0, (status.run.value as Run.Done).missed)
        assertFalse("the sync ran", first.get())
        val after = chapters(id)
        val place = after.single { it.url == next.url }
        assertEquals("the update wrote as well", "Chapter with a new name", place.name)
        assertTrue("read on the PC", place.read)
        assertEquals(listOf(7L), after.filter { it.url == "/both" }.map { it.lastPageRead })
    }

    private fun title(url: String): Long? = runBlocking {
        Injekt.get<DatabaseHandler>().awaitOneOrNull { mangasQueries.getMangaByUrlAndSource(url, app.sources[0].id) }?._id
    }

    private fun sent(url: String) = BackupManga(source = app.sources[0].id, url = url, title = "Title $url", dateAdded = 1, version = 5)

    @Test
    fun `one title that can't be saved is tried twice and then holds nothing up`() {
        // The database itself refuses this one title.
        Injekt.get<SqlDriver>().execute(
            null, "CREATE TRIGGER refuse BEFORE INSERT ON mangas WHEN NEW.url = '/broken' BEGIN SELECT RAISE(ABORT, 'broken'); END", 0,
        )
        server.answer = Backup(backupManga = listOf(sent("/fine"), sent("/broken")))
        sync()
        assertEquals(1, server.merges)
        assertNotNull(title("/fine"))
        assertEquals("the first failure is delivered again", 0L, prefs.syncCursor().get())
        assertFalse(prefs.titlesMissing.get())

        sync()
        assertEquals(2, server.merges)
        assertNull(title("/broken"))
        assertEquals(40L, prefs.syncCursor().get())
        assertTrue(prefs.lastSyncTimestamp().get() > 0)
        assertTrue("Settings says so", prefs.titlesMissing.get())
        assertEquals("", prefs.syncTrouble.get())

        // What was just saved is still within its own second, so one small sync may follow.
        Thread.sleep(1_100)
        sync()
        val settled = server.merges
        assertEquals("the phone does not ask for everything again", 2, server.fullMerges)
        repeat(3) { sync() }
        assertEquals("nothing is uploaded over and over", settled, server.merges)
        assertTrue(prefs.titlesMissing.get())

        // The daily full sync delivers it once more, and this time it fits.
        Injekt.get<SqlDriver>().execute(null, "DROP TRIGGER refuse", 0)
        prefs.lastFullSync().set(1)
        sync()
        assertEquals(3, server.fullMerges)
        assertNotNull(title("/broken"))
        assertFalse(prefs.titlesMissing.get())
    }

    @Test
    fun `a title that only needs an extension is no failure`() {
        server.answer = Backup(
            backupManga = listOf(sent("/merged").apply { mergeMangaList = listOf(BackupMergeManga("https://example.org/1", "Merged", "", 3)) }),
        )
        sync()
        assertNotNull(title("/merged"))
        assertEquals(40L, prefs.syncCursor().get())
        assertFalse(prefs.titlesMissing.get())
        assertEquals(0, prefs.syncFailures.get())
    }

    @Test
    fun `a refused key shows, a server that is off doesn't, and a finished sync clears it`() {
        server.close()
        repeat(4) { sync() }
        assertEquals("", prefs.syncTrouble.get())

        val again = Server(server.port)
        again.refuses = true
        sync()
        assertEquals("", prefs.syncTrouble.get())
        sync()
        assertEquals(SyncTrouble.Refused.name, prefs.syncTrouble.get())

        again.refuses = false
        sync()
        assertEquals("", prefs.syncTrouble.get())
        assertEquals(40L, prefs.syncCursor().get())
        again.close()
    }

    /** The clock ran an hour ahead at the last sync, then it was put right and a chapter was read. */
    private fun readAfterTheClockWasSetBack(): String {
        sync()
        assertEquals(1, server.fullMerges)
        val ahead = System.currentTimeMillis() + 3_600_000
        prefs.lastPushedAt().set(ahead / 1000)
        prefs.lastFullSync().set(ahead)
        val chapter = runBlocking { (1L..10L).firstNotNullOf { id -> Injekt.get<GetChaptersByMangaId>().await(id).firstOrNull { !it.read } } }
        runBlocking { Injekt.get<ChapterRepository>().update(ChapterUpdate(id = chapter.id, read = true)) }
        return chapter.url
    }

    private fun assertSentAsRead(url: String) {
        val sent = server.uploads.last().backupManga.flatMap { it.chapters }.filter { it.url == url }
        assertEquals("the upload has the chapter as read", listOf(true), sent.map { it.read })
        assertEquals("the PC may take none of it for unchanged, or it would drop what was read on both sides", "0", server.since.last())
        assertTrue("later syncs count from the right time", prefs.lastPushedAt().get() <= System.currentTimeMillis() / 1000)
        assertTrue(prefs.lastFullSync().get() <= System.currentTimeMillis())
    }

    @Test
    fun `after the clock was set back a chapter read since goes up although the PC has nothing new`() {
        val url = readAfterTheClockWasSetBack()
        sync()
        assertEquals("one more upload", 2, server.merges)
        assertSentAsRead(url)
    }

    @Test
    fun `after the clock was set back an upload leaves out no changed chapter`() {
        val url = readAfterTheClockWasSetBack()
        server.seq = 41
        sync()
        assertEquals("one more upload", 2, server.merges)
        assertSentAsRead(url)
        assertEquals("everything went up", 2, server.fullMerges)
    }

    @Test
    fun `a category deleted during a sync comes off the list only if this sync sent it`() {
        prefs.categoryState.remember(5)
        // The first is deleted after the library was collected and before the upload, the second while the PC answers.
        server.before = { path ->
            if (path.endsWith("/event") && server.merges == 0) prefs.categoryState.remember(6)
            if (path.endsWith("/merge") && server.merges == 0) prefs.categoryState.remember(7)
        }
        sync()
        assertEquals(listOf(setOf("5", "6")), server.deletedCategories)
        assertEquals(setOf("7"), prefs.categoryState.deleted())
        sync()
        assertEquals(listOf(setOf("5", "6"), setOf("7")), server.deletedCategories)
        assertEquals(emptySet<String>(), prefs.categoryState.deleted())
    }

    private class Server(at: Int = 0) {
        private val socket = ServerSocket(at, 20, InetAddress.getByName("127.0.0.1"))
        val port = socket.localPort
        @Volatile var answer = Backup()
        @Volatile var refuses = false
        @Volatile var merges = 0
        @Volatile var fullMerges = 0
        @Volatile var asked = 0
        @Volatile var seq = 40

        /** Called with the path of a request before it is answered. */
        @Volatile var before: (String) -> Unit = {}
        val uploads = CopyOnWriteArrayList<Backup>()
        val since = CopyOnWriteArrayList<String?>()
        val deletedCategories = CopyOnWriteArrayList<Set<String>>()

        /** No request is answered before this opens. */
        @Volatile var hold: CountDownLatch? = null

        init {
            thread(isDaemon = true) {
                while (true) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    runCatching {
                        client.use {
                            val (path, headers, body) = it.getInputStream().readRequest()
                            asked++
                            hold?.await()
                            before(path)
                            if (path.endsWith("/merge")) {
                                val plain = if (body.size > 1 && body[0] == 0x1f.toByte() && body[1] == 0x8b.toByte()) GZIPInputStream(body.inputStream()).readBytes() else body
                                uploads += ProtoBuf.decodeFromByteArray(Backup.serializer(), plain)
                                since += headers.firstOrNull { line -> line.startsWith("x-sync-since:") }?.substringAfter(':')?.trim()
                                headers.firstOrNull { line -> line.startsWith("x-sync-deleted-categories:") }
                                    ?.let { line -> deletedCategories += line.substringAfter(':').trim().split(',').toSet() }
                            }
                            it.getOutputStream().write(respond(path, headers))
                        }
                    }
                }
            }
        }

        fun close() = socket.close()

        private fun respond(path: String, headers: List<String>): ByteArray = when {
            refuses -> response("401 Unauthorized", ByteArray(0))
            path.endsWith("/capabilities") -> response("200 OK", """{"version":2,"caps":["version-wait"]}""".toByteArray())
            path.endsWith("/version") -> response("200 OK", """{"seq":$seq}""".toByteArray())
            path.endsWith("/merge") -> {
                merges++
                // Like the real server: everything for a full sync or an old cursor, otherwise only what is new.
                val full = "x-sync-full: true" in headers
                if (full) fullMerges++
                val news = if (full || "x-sync-cursor: 40" !in headers) answer else Backup()
                val changed = news.backupManga.isNotEmpty()
                response("200 OK", ProtoBuf.encodeToByteArray(Backup.serializer(), news), "X-Sync-Cursor: 40\r\nX-Sync-Changed: $changed\r\n")
            }
            else -> response("200 OK", ByteArray(0))
        }

        private fun response(status: String, body: ByteArray, headers: String = "") =
            "HTTP/1.1 $status\r\n${headers}Content-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body

        /** Reads the whole request, body included, or the client would see its connection reset. */
        private fun InputStream.readRequest(): Triple<String, List<String>, ByteArray> {
            fun line(): String = buildString {
                while (true) {
                    val c = read()
                    if (c == -1 || c == '\n'.code) break
                    if (c != '\r'.code) append(c.toChar())
                }
            }
            val path = line().split(' ')[1]
            val headers = generateSequence { line().takeIf { it.isNotEmpty() } }.map { it.lowercase() }.toList()
            val length = headers.firstOrNull { it.startsWith("content-length:") }?.substringAfter(':')?.trim()?.toInt()
            val body = ByteArrayOutputStream()
            if (length != null) {
                body.write(readNBytes(length))
            } else if (headers.any { it.startsWith("transfer-encoding:") }) {
                while (true) {
                    val size = line().toInt(16)
                    body.write(readNBytes(size))
                    line()
                    if (size == 0) break
                }
            }
            return Triple(path, headers, body.toByteArray())
        }
    }
}
