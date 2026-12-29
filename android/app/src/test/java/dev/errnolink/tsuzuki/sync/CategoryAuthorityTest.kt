package dev.errnolink.tsuzuki.sync

import dev.errnolink.tsuzuki.data.backup.WholeApplication
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.sync.SyncManager
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.net.InetAddress
import java.net.ProxySelector
import java.net.ServerSocket
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = WholeApplication::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class CategoryAuthorityTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val prefs get() = Injekt.get<SyncPreferences>()
    private val proxy = ProxySelector.getDefault()
    private val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
    @Volatile private var categoryHeader = ""
    @Volatile private var requests = 0L
    @Volatile private var replyBody = byteArrayOf()

    @Before
    fun setUp() {
        ProxySelector.setDefault(null)
        prefs.syncService().set(SyncManager.SyncService.SYNCYOMI.value)
        prefs.configureServer("http://127.0.0.1:${server.localPort}", "key")
        prefs.capabilitiesProbedAt().set(System.currentTimeMillis())
        prefs.capabilities().set(2)
        prefs.syncCaps().set("chapter-delta")
        thread(isDaemon = true) {
            while (true) {
                val client = runCatching { server.accept() }.getOrNull() ?: return@thread
                client.use {
                    val input = it.getInputStream().buffered()
                    fun line() = generateSequence { input.read().takeIf { c -> c != -1 && c != 10 } }
                        .map { c -> c.toChar() }.joinToString("").trim()
                    val path = line().split(' ')[1]
                    val headers = generateSequence { line().ifEmpty { null } }.associate { h -> h.substringBefore(':').lowercase() to h.substringAfter(':').trim() }
                    if (headers["transfer-encoding"] == "chunked") {
                        while (true) {
                            val size = line().toInt(16)
                            input.readNBytes(size)
                            line()
                            if (size == 0) break
                        }
                    } else input.readNBytes(headers["content-length"]?.toInt() ?: 0)
                    val merge = path.endsWith("/merge")
                    val full = headers["x-sync-full"] == "true"
                    if (merge) requests += if (full) 1L else 0L
                    val body = when {
                        path.endsWith("/version") -> """{"seq":999}""".toByteArray()
                        path.endsWith("/capabilities") -> """{"version":2,"caps":["chapter-delta"]}""".toByteArray()
                        merge -> replyBody
                        else -> byteArrayOf()
                    }
                    val head = "HTTP/1.1 200 OK\r\nX-Sync-Cursor: 7\r\nX-Sync-Changed: true\r\n${if (merge) categoryHeader else ""}Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                    it.getOutputStream().write(head.toByteArray() + body)
                }
            }
        }
    }

    @After
    fun tearDown() {
        server.close()
        ProxySelector.setDefault(proxy)
    }

    @Test
    fun `a rolled back PC asking for a full upload cannot delete a shelf it forgot`() = runBlocking {
        val local = BackupCategory("Saved", order = 1, uid = 1, version = 1, lastModifiedAt = 10)
        BackupRestorer(app, null, false).restore(Backup(backupCategories = listOf(local)), RestoreOptions())
        prefs.lastSyncTimestamp().set(100_000L)
        categoryHeader = "X-Sync-Full-Requested: true\r\n"
        val pc = BackupCategory("On PC", order = 2, uid = 2, version = 1, lastModifiedAt = 10)
        replyBody = ProtoBuf.encodeToByteArray(Backup.serializer(), Backup(backupCategories = listOf(pc)))
        SyncManager(app, userStarted = false).syncData(null)
        val saved = Injekt.get<GetCategories>().await().filterNot { it.isSystemCategory }
        assertEquals(setOf("Saved", "On PC"), saved.map { it.name }.toSet())
        assertTrue(prefs.fullSyncRequested().get())
    }

    @Test
    fun `a same name shelf adopts the PC identity on the first pairing`() = runBlocking {
        val local = BackupCategory("Reading", order = 1, uid = 11, version = 1, lastModifiedAt = 10)
        BackupRestorer(app, null, false).restore(Backup(backupCategories = listOf(local)), RestoreOptions())
        val pc = BackupCategory("Reading", order = 1, uid = 22, version = 1, lastModifiedAt = 10)
        replyBody = ProtoBuf.encodeToByteArray(Backup.serializer(), Backup(backupCategories = listOf(pc)))
        SyncManager(app, userStarted = false).syncData(null)
        assertEquals(22L, Injekt.get<GetCategories>().await().single { it.name == "Reading" }.uid)
    }

    @Test
    fun `only an explicit complete empty list removes the last shelf but never its books`() = runBlocking {
        val book = BackupManga(source = 433, url = "/shelf", title = "One", categories = listOf(1))
        val old = BackupCategory("Old shelf", order = 1, uid = 12345, version = 1, lastModifiedAt = 10)
        BackupRestorer(app, null, false).restore(Backup(backupCategories = listOf(old), backupManga = listOf(book)), RestoreOptions())
        val manager = SyncManager(app, userStarted = false)
        suspend fun shelves() = Injekt.get<GetCategories>().await().filterNot { it.isSystemCategory }.map { it.name }
        suspend fun reply(value: String?) {
            prefs.lastSyncTimestamp().set(100_000L)
            categoryHeader = if (value == null) "" else "X-Sync-Categories: $value\r\n"
            manager.syncData(null)
        }
        // An older hub, or one that has not looked at categories: its empty list says nothing, on a full sync or a delta.
        reply(null)
        assertEquals(listOf(old.name), shelves())
        assertEquals(1L, requests)
        reply(null)
        assertEquals(listOf(old.name), shelves())
        assertEquals(1L, requests)
        reply("TRUE")
        assertEquals(listOf(old.name), shelves())
        assertEquals(1L, requests)
        // The hub's answer to this one says the list is whole and empty: the shelf goes, the books stay.
        reply("true")
        assertTrue(shelves().isEmpty())
        val kept = Injekt.get<GetMangaByUrlAndSourceId>().await(book.url, book.source)!!
        assertTrue(kept.favorite)
        assertEquals(book.version, kept.version)
        // A shelf made here since the last sync is not known to the hub yet, so it stays.
        val recent = BackupCategory("New shelf", order = 2, uid = 12346, version = 1, lastModifiedAt = 150)
        BackupRestorer(app, null, false).restore(Backup(backupCategories = listOf(recent)), RestoreOptions())
        reply("true")
        assertEquals(listOf(recent.name), shelves())
        // A 0.4.2 PC includes the complete list without a header. It must not erase the local edit.
        val edited = BackupCategory("Edited here", order = 3, uid = 12347, version = 2, lastModifiedAt = 180)
        BackupRestorer(app, null, false).restore(Backup(backupCategories = listOf(edited)), RestoreOptions())
        replyBody = ProtoBuf.encodeToByteArray(Backup.serializer(), Backup(backupCategories = listOf(old)))
        reply(null)
        assertEquals(setOf(old.name, recent.name, edited.name), shelves().toSet())
    }
}
