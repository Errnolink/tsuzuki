package dev.errnolink.tsuzuki.sync

import dev.errnolink.tsuzuki.polish.RenderApplication
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.data.sync.SyncNotifier
import eu.kanade.tachiyomi.data.sync.service.SyncData
import eu.kanade.tachiyomi.data.sync.service.WebDavSyncService
import kotlinx.serialization.json.Json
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
import java.net.InetSocketAddress
import java.net.Proxy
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
    private val collections = java.util.concurrent.ConcurrentLinkedQueue<String>()
    @Volatile private var refuse = false
    @Volatile private var beforePut: (() -> Unit)? = null
    @Volatile private var tag: () -> String? = { "\"$version\"" }
    @Volatile private var afterRead: (() -> Unit)? = null
    @Volatile private var writes = 0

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
        val (method, path) = line().split(' ')
        val headers = generateSequence { line().ifEmpty { null } }.associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        if (method == "MKCOL") {
            collections.add(path)
            val status = if (path.endsWith('/')) "405 Exists" else "301 Moved\r\nLocation: $path/"
            client.getOutputStream().write("HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            return
        }
        val body = ByteArray(headers["content-length"]?.toInt() ?: 0).also { java.io.DataInputStream(input).readFully(it) }
        val stored = file
        var answer = ByteArray(0)
        val code = when {
            method == "PUT" && refuse -> 412
            method == "PUT" && stored != null && headers["if-none-match"] == "*" -> 412
            method == "PUT" && headers["if-match"] == "*" && stored == null -> 412
            method == "PUT" && "if-match" in headers && headers["if-match"] != "*" &&
                (headers["if-match"] != tag() || headers.getValue("if-match").startsWith("W/")) -> 412
            method == "PUT" -> 201.also { beforePut?.invoke(); file = body; version++; writes++ }
            stored == null -> 404
            "if-none-match" in headers && headers["if-none-match"] == tag() -> 304
            else -> 200.also { answer = stored }
        }
        val responseTag = tag()?.let { "ETag: $it\r\n" }.orEmpty()
        if (code == 200) afterRead?.also { afterRead = null }?.invoke()
        val head = "HTTP/1.1 $code x\r\n${responseTag}Content-Length: ${answer.size}\r\nConnection: close\r\n\r\n"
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

    @Test
    fun `after the upload but before restore a restart must not overwrite the only full library`() {
        val app = RuntimeEnvironment.getApplication()
        val extra = BackupManga(source = 333L, url = "/remote-only", title = "Only on the server", favorite = true)
        file = ProtoBuf.encodeToByteArray(Backup.serializer(), Backup(backupManga = listOf(extra)))
        version++
        runBlocking {
            WebDavSyncService(app, Json, prefs, SyncNotifier(app, visible = false))
                .doSync(SyncData(backup = Backup()))
        }
        assertEquals(extra.title, library().backupManga.single().title)
        // No call to apply the result. Start a new manager with only the pre-sync local database.
        sync()
        assertEquals(extra.title, library().backupManga.single { it.url == extra.url }.title)
        val restored = runBlocking { Injekt.get<tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId>().await(extra.url, extra.source) }
        assertEquals(extra.title, restored?.title)
    }

    @Test
    fun `an uploaded setting is not applied back over an edit made during the sync`() {
        val theme = Injekt.get<tachiyomi.core.common.preference.PreferenceStore>().getInt("reader_theme")
        theme.set(1)
        startUnread()
        other { lastPageRead = 3 }
        beforePut = { theme.set(2) }
        sync()
        assertEquals(2, theme.get())
        assertEquals(1, (library().backupPreferences.single { it.key == "reader_theme" }.value as
            eu.kanade.tachiyomi.data.backup.models.IntPreferenceValue).value)
    }

    @Test
    fun `another phone's shelf numbers cannot remap this phone's default shelf`() {
        val shelves = runBlocking {
            eu.kanade.tachiyomi.data.backup.restore.restorers.CategoriesRestorer()(
                listOf(
                    eu.kanade.tachiyomi.data.backup.models.BackupCategory("First shelf", uid = 3211),
                    eu.kanade.tachiyomi.data.backup.models.BackupCategory("Second shelf", uid = 3212),
                ),
            )
            Injekt.get<tachiyomi.domain.category.interactor.GetCategories>().await()
        }
        val first = shelves.single { it.name == "First shelf" }
        val second = shelves.single { it.name == "Second shelf" }
        val shelf = Injekt.get<tachiyomi.domain.library.service.LibraryPreferences>().defaultCategory()
        shelf.set(first.id.toInt())
        startUnread()
        val remote = library()
        remote.backupCategories.single { it.name == first.name }.id = second.id
        remote.backupCategories.single { it.name == second.name }.id = first.id
        file = ProtoBuf.encodeToByteArray(Backup.serializer(), remote)
        version++
        sync()
        assertEquals(first.id.toInt(), shelf.get())
    }

    @Test
    fun `existing Apache collections accept two syncs without following directory redirects`() {
        prefs.webDavFolder().set("komikku/books")
        startUnread()
        other { lastPageRead = 17 }
        sync()
        assertEquals(17L, onPhone().second)
        assertEquals(listOf("/komikku/", "/komikku/books/", "/komikku/", "/komikku/books/"), collections.toList())
    }

    @Test
    fun `existing home HTTP addresses still sync through the configured proxy`() {
        ProxySelector.setDefault(object : ProxySelector() {
            override fun select(uri: java.net.URI) = listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", server.localPort)))
            override fun connectFailed(uri: java.net.URI, address: java.net.SocketAddress, error: java.io.IOException) = throw error
        })
        prefs.webDavUrl().set("http://nas.invalid/dav")
        startUnread()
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
    fun `replaying a superseded file cannot undo an agreed step back`() {
        startUnread()
        phone(read = true, page = 21, bookmark = true)
        sync()
        val old = file!!

        phone(read = false, page = 2, bookmark = false)
        sync()
        file = old
        version++
        sync()

        assertEquals(Triple(false, 2L, false), inFile())
        assertEquals(Triple(false, 2L, false), onPhone())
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
        val before = prefs.lastSyncTimestamp().get()
        org.junit.Assert.assertThrows(Exception::class.java) { sync() }
        assertEquals(before, prefs.lastSyncTimestamp().get())
        refuse = false
        phone(page = 22)
        sync()

        assertEquals(22L, inFile().second)
        assertEquals(22L, onPhone().second)
    }

    @Test
    fun `a server without entity tags keeps remote only titles and new local progress`() {
        tag = { null }
        startUnread()
        val remote = BackupManga(source = 333, url = "/extra", title = "Remote only", favorite = true)
        val base = library()
        file = ProtoBuf.encodeToByteArray(Backup.serializer(), base.copy(backupManga = base.backupManga + remote))
        phone(page = 12)
        sync()
        assertEquals(12L, inFile().second)
        assertEquals(remote.title, library().backupManga.single { it.url == remote.url }.title)
        assertEquals("", prefs.lastSyncEtag().get())
    }

    @Test
    fun `a constant weak tag never hides progress or goes in If-Match`() {
        tag = { "W/\"unchanged\"" }
        startUnread()
        other { lastPageRead = 7 }
        sync()
        assertEquals(7L, onPhone().second)
        other { lastPageRead = 9 }
        sync()
        assertEquals(9L, onPhone().second)
        assertEquals("", prefs.lastSyncEtag().get())
    }

    @Test
    fun `a file replaced before an unversioned write is not overwritten or acknowledged`() {
        for (header in listOf(null, "W/\"same\"")) {
            tag = { header }
            startUnread()
            val other = BackupManga(source = 444, url = "/arrived", title = "Other phone", favorite = true)
            val changed = ProtoBuf.encodeToByteArray(Backup.serializer(), Backup(backupManga = listOf(other)))
            val stamp = prefs.lastSyncTimestamp().get()
            val puts = writes
            afterRead = { file = changed }
            org.junit.Assert.assertThrows(Exception::class.java) { sync() }
            org.junit.Assert.assertArrayEquals(changed, file)
            assertEquals(puts, writes)
            assertEquals(stamp, prefs.lastSyncTimestamp().get())
            sync()
            assertEquals(other.title, library().backupManga.single { it.url == other.url }.title)
        }
    }

    @Test
    fun `a server losing the unversioned file between reads cannot trigger a new upload`() {
        tag = { null }
        startUnread()
        val stamp = prefs.lastSyncTimestamp().get()
        val puts = writes
        afterRead = { file = null }
        org.junit.Assert.assertThrows(Exception::class.java) { sync() }
        assertEquals(null, file)
        assertEquals(puts, writes)
        assertEquals(stamp, prefs.lastSyncTimestamp().get())
    }

    @Test
    fun `an unreadable remote file is never replaced`() {
        val corrupt = byteArrayOf(0x0a, 0x7f, 0x01)
        file = corrupt
        version++
        org.junit.Assert.assertThrows(Exception::class.java) { sync() }
        org.junit.Assert.assertArrayEquals(corrupt, file)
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
