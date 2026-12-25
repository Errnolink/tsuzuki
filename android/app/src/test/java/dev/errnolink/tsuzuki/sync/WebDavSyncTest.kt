package dev.errnolink.tsuzuki.sync

import dev.errnolink.tsuzuki.polish.RenderApplication
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.sync.SyncManager
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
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
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.InsertTrack
import tachiyomi.domain.track.model.Track
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.net.InetAddress
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** Several syncs in a row over a WebDAV file on this machine, with another device writing to it in between. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = RenderApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class WebDavSyncTest {
    private val prefs get() = Injekt.get<SyncPreferences>()
    private val proxy = ProxySelector.getDefault()
    private val server = ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"))
    @Volatile private var file: ByteArray? = null
    @Volatile private var version = 0
    @Volatile private var refuse = false

    @Before
    fun setUp() {
        ProxySelector.setDefault(null)
        File(RuntimeEnvironment.getApplication().noBackupFilesDir, "synced_titles").delete()
        thread(isDaemon = true) {
            while (true) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                runCatching { client.use(::respond) }
            }
        }
        prefs.syncService().set(SyncManager.SyncService.WEB_DAV.value)
        prefs.webDavUrl().set("http://127.0.0.1:${server.localPort}")
        prefs.webDavFolder().set("")
        prefs.webDavUsername().set("reader")
        prefs.webDavPassword().set("not a real one")
    }

    @After
    fun tearDown() {
        server.close()
        ProxySelector.setDefault(proxy)
    }

    private fun respond(client: Socket) {
        val input = client.getInputStream().buffered()
        fun line() = generateSequence { input.read().takeIf { it != -1 && it != '\n'.code } }.map { it.toChar() }.joinToString("").trim()
        val method = line().substringBefore(' ')
        val headers = generateSequence { line().ifEmpty { null } }.associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        val body = ByteArray(headers["content-length"]?.toInt() ?: 0).also { java.io.DataInputStream(input).readFully(it) }
        val stored = file
        var answer = ByteArray(0)
        val code = when {
            method == "PUT" && refuse -> 412
            method == "PUT" -> 201.also { file = body; version++ }
            stored == null -> 404
            headers["if-none-match"]?.trim('"') == "$version" -> 304
            else -> 200.also { answer = stored }
        }
        val head = "HTTP/1.1 $code x\r\nETag: \"$version\"\r\nContent-Length: ${answer.size}\r\nConnection: close\r\n\r\n"
        client.getOutputStream().write(head.toByteArray() + answer)
    }

    private fun sync() = runBlocking { SyncManager(RuntimeEnvironment.getApplication(), userStarted = false).syncData(null) }

    private val url by lazy { runBlocking { Injekt.get<GetManga>().await(1)!!.url } }
    private fun chapters() = runBlocking { Injekt.get<GetChaptersByMangaId>().await(1) }.sortedBy { it.url }
    private fun onPhone() = chapters().first().let { Triple(it.read, it.lastPageRead, it.bookmark) }
    private fun inFile() = title(library()).chapters.minBy { it.url }.let { Triple(it.read, it.lastPageRead, it.bookmark) }
    private fun library() = ProtoBuf.decodeFromByteArray(Backup.serializer(), file!!)
    private fun title(backup: Backup) = backup.backupManga.single { it.url == url }

    private fun phone(read: Boolean? = null, page: Long? = null, bookmark: Boolean? = null) = runBlocking {
        Injekt.get<ChapterRepository>().update(ChapterUpdate(id = chapters().first().id, read = read, lastPageRead = page, bookmark = bookmark))
    }

    /** The other device takes the file, changes the first chapter in that many steps and writes the file back. */
    private fun other(steps: Int = 1, change: BackupChapter.() -> Unit) {
        val library = library()
        title(library).apply {
            version += steps
            chapters.minBy { it.url }.apply { this.version += steps; change() }
        }
        file = ProtoBuf.encodeToByteArray(Backup.serializer(), library)
        version++
    }

    private fun startUnread() {
        runBlocking { Injekt.get<DatabaseHandler>().await { mangasQueries.resetIsSyncing(); chaptersQueries.resetIsSyncing() } }
        phone(read = false, page = 0, bookmark = false)
        sync()
        assertEquals(Triple(false, 0L, false), inFile())
    }

    @Test
    fun `the further place stays on both sides, and going back on one side alone still counts`() {
        startUnread()

        phone(page = 21)
        other(steps = 9) { lastPageRead = 5; bookmark = true }
        sync()
        assertEquals(Triple(false, 21L, true), inFile())
        assertEquals(Triple(false, 21L, true), onPhone())

        other { lastPageRead = 2; bookmark = false }
        sync()
        assertEquals(Triple(false, 2L, false), onPhone())

        phone(page = 1)
        other(steps = 0) { }
        sync()
        assertEquals(Triple(false, 1L, false), inFile())
        assertEquals(Triple(false, 1L, false), onPhone())
    }

    @Test
    fun `a chapter read on both sides to the same page can be marked as unread afterwards`() {
        startUnread()

        phone(read = true)
        other(steps = 6) { read = true }
        sync()
        phone(read = false)
        other(steps = 0) { }
        sync()

        assertEquals(Triple(false, 0L, false), inFile())
        assertEquals(Triple(false, 0L, false), onPhone())
    }

    @Test
    fun `what was read elsewhere before this phone's last sync and arrives later isn't lost`() {
        startUnread()
        val before = file!!

        phone(page = 3)
        sync()
        phone(page = 4)
        file = before
        other { lastPageRead = 21; lastModifiedAt = 1 }
        sync()

        assertEquals(21L, inFile().second)
        assertEquals(21L, onPhone().second)
    }

    @Test
    fun `a file that another device wrote first isn't taken for the one this phone wrote`() {
        startUnread()

        phone(page = 21)
        other(steps = 4) { lastPageRead = 5 }
        refuse = true
        sync()
        refuse = false
        phone(page = 22)
        sync()

        assertEquals(22L, inFile().second)
        assertEquals(22L, onPhone().second)
    }

    @Test
    fun `without the memory of the last sync the further place stays`() {
        startUnread()
        File(RuntimeEnvironment.getApplication().noBackupFilesDir, "synced_titles").writeText("x")

        phone(page = 21)
        other(steps = 9) { lastPageRead = 5 }
        sync()

        assertEquals(21L, inFile().second)
        assertEquals(21L, onPhone().second)
    }

    @Test
    fun `status and rating from the other side arrive, but not over a rating given on this phone`() {
        fun link() = runBlocking { Injekt.get<GetTracks>().await(1) }.single { it.trackerId == 2L }.let { it.status to it.score }
        fun BackupManga.link() = tracking.single { it.syncId == 2 }
        runBlocking {
            Injekt.get<InsertTrack>().await(
                Track(
                    id = 0, mangaId = 1, trackerId = 2, remoteId = 104, libraryId = null, title = "One", lastChapterRead = 7.0,
                    totalChapters = 0, status = 1, score = 5.0, remoteUrl = "", startDate = 0, finishDate = 0, private = false,
                ),
            )
        }
        startUnread()

        other { }
        file = library().also { title(it).link().apply { status = 3; score = 9f } }.let { ProtoBuf.encodeToByteArray(Backup.serializer(), it) }
        sync()
        assertEquals(3L to 9.0, link())

        runBlocking {
            val track = Injekt.get<GetTracks>().await(1).single { it.trackerId == 2L }
            Injekt.get<InsertTrack>().await(track.copy(score = 6.0))
        }
        other { lastPageRead = 4 }
        sync()
        assertEquals(3L to 6.0, link())
        assertEquals(6f, title(library()).link().score)
    }
}
