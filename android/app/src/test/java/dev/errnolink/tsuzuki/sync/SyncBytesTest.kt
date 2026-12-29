package dev.errnolink.tsuzuki.sync

import app.cash.sqldelight.db.SqlDriver
import dev.errnolink.tsuzuki.data.merge.graph.carriedManifest
import dev.errnolink.tsuzuki.polish.RenderApplication
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.data.sync.SyncNotifier
import eu.kanade.tachiyomi.data.sync.merge.MergeWire
import eu.kanade.tachiyomi.data.sync.service.SyncData
import eu.kanade.tachiyomi.data.sync.service.SyncYomiSyncService
import eu.kanade.tachiyomi.data.sync.service.WebDavSyncService
import exh.source.MERGED_SOURCE_ID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import kotlin.concurrent.thread

/**
 * What the phone sends as long as merged titles are the old ones, as fingerprints of whole requests. The expected ones in
 * docs/neko-merge/sync-bytes-1226-(part).txt were written by this same class on blend/next-1226, which knows nothing of the new
 * shape. With TSUZUKI_WRITE_BYTES=1 it writes them instead.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = RenderApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class SyncBytesTest {
    private val app get() = RuntimeEnvironment.getApplication() as RenderApplication
    private val prefs get() = Injekt.get<SyncPreferences>()
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
    private val proxy = ProxySelector.getDefault()
    private val server = ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"))
    private val docs = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "docs/neko-merge") }.first { it.isDirectory }

    /** The last request with a body: its x-sync headers and the plain body. */
    @Volatile private var sent: Pair<List<String>, ByteArray>? = null
    @Volatile private var file: ByteArray? = null
    @Volatile private var hubAnswer = ByteArray(0)
    @Volatile private var hubCaps = """["chapter-delta","neko-merge-1"]"""
    @Volatile private var hubForm: String? = null

    @Before
    fun setUp() {
        ProxySelector.setDefault(null)
        thread(isDaemon = true) {
            while (true) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                runCatching { client.use(::respond) }
            }
        }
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
        val headers = generateSequence { line().ifEmpty { null } }.toList()
        fun header(name: String) = headers.firstOrNull { it.startsWith("$name:", true) }?.substringAfter(':')?.trim()
        val body = ByteArrayOutputStream()
        header("content-length")?.let { body.write(input.readNBytes(it.toInt())) }
        if (header("transfer-encoding") != null) {
            while (true) {
                val size = line().toInt(16)
                body.write(input.readNBytes(size))
                line()
                if (size == 0) break
            }
        }
        val named = headers.filter { it.startsWith("x-sync", true) }.map { it.lowercase() }.sorted()
        val (code, bytes) = when {
            path.endsWith("/capabilities") -> 200 to """{"version":2,"caps":$hubCaps}""".toByteArray()
            path.endsWith("/merge") -> {
                sent = named to GZIPInputStream(body.toByteArray().inputStream()).readBytes()
                200 to hubAnswer
            }
            method == "PUT" -> {
                sent = named to body.toByteArray()
                file = body.toByteArray()
                201 to ByteArray(0)
            }
            method == "GET" && "/api/" !in path -> file?.let { 200 to it } ?: (404 to ByteArray(0))
            else -> 404 to ByteArray(0)
        }
        val extra = buildString {
            hubForm?.let { append("X-Sync-Form: $it\r\n") }
            header("x-sync-request-id")?.let { append("X-Sync-Request-ID: $it\r\n") }
            header("x-sync-cursor")?.let { append("X-Sync-Base: $it\r\n") }
        }
        val head = "HTTP/1.1 $code x\r\nETag: \"1\"\r\nX-Sync-Cursor: 7\r\nX-Sync-Changed: ${bytes.isNotEmpty()}\r\n${extra}Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        client.getOutputStream().write(head.toByteArray() + bytes)
    }

    private fun print(bytes: ByteArray, size: Int = bytes.size) = MessageDigest.getInstance("SHA-256").run {
        update(bytes, 0, size)
        digest().joinToString("") { "%02x".format(it) }
    }

    private fun library(case: File) = GZIPInputStream(File(case, "legacy.tachibk").inputStream()).use {
        ProtoBuf.decodeFromByteArray(Backup.serializer(), it.readBytes())
    }

    private fun data(library: Backup, full: Boolean = true) = SyncData(
        deviceId = "phone-1",
        backup = library,
        snapshotStartedAt = 1000L,
        identity = prefs.prepareSyncIdentity(),
        fullUpload = full,
    )

    private fun hub(library: Backup, full: Boolean): Pair<List<String>, ByteArray> = runBlocking {
        prefs.syncService().set(SyncManager.SyncService.SYNCYOMI.value)
        prefs.configureServer("http://127.0.0.1:${server.localPort}", "key")
        SyncYomiSyncService(app, json, prefs, SyncNotifier(app, visible = false))
            .also { it.exchangeOn = false }
            .doSync(data(library, full))
        sent!!
    }

    private fun webDav(library: Backup): ByteArray = runBlocking {
        prefs.webDavUrl().set("http://127.0.0.1:${server.localPort}")
        prefs.webDavFolder().set("")
        prefs.webDavUsername().set("reader")
        prefs.webDavPassword().set("not a real one")
        prefs.lastSyncEtag().set("")
        File(app.noBackupFilesDir, "synced_titles").delete()
        WebDavSyncService(app, json, prefs, SyncNotifier(app, visible = false))
            .also { it.exchangeOn = false }
            .doSync(data(library))
        sent!!.second
    }

    /** Another device was further in every second chapter. */
    private fun further(library: Backup): Backup = ProtoBuf.decodeFromByteArray(Backup.serializer(), ProtoBuf.encodeToByteArray(Backup.serializer(), library)).also { copy ->
        copy.backupManga.forEach { manga ->
            manga.version += 1
            manga.chapters.filterIndexed { index, _ -> index % 2 == 0 }.forEach { it.version += 1; it.lastPageRead += 5; it.bookmark = true }
        }
    }

    @Test
    fun `only the shared source records missing from the old file merge are added to its request bytes`() {
        val lines = docs.resolve("fixtures").listFiles()!!.filter { it.isDirectory }.sorted().flatMap { case ->
            fun entry(name: String, value: ByteArray) = "${case.name} $name ${print(value)}"
            fun request(name: String, value: Pair<List<String>, ByteArray>) =
                entry(name, value.first.joinToString("\n").toByteArray() + value.second)
            val full = request("hub-full", hub(library(case), full = true))
            val delta = request("hub-delta", hub(library(case), full = false))
            file = null
            val first = entry("webdav-first", webDav(library(case)))
            val local = library(case)
            file = ProtoBuf.encodeToByteArray(Backup.serializer(), further(local))
            // The old merge dropped every source listed on both sides. In these files sources
            // are the last section. Require their exact bytes, then check every preceding byte
            // against the untouched 1226 fingerprint, including unknowns and field ordering.
            val sources = ProtoBuf.encodeToByteArray(Backup.serializer(), Backup(backupSources = local.backupSources))
            val written = webDav(local)
            val prefix = written.size - sources.size
            assertTrue("${case.name}: shared sources", prefix >= 0 && sources.indices.all { written[prefix + it] == sources[it] })
            val merged = "${case.name} webdav-merged ${print(written, prefix)}"
            listOf(full, delta, first, merged)
        }
        compare("fixtures", lines)
    }

    /** The whole way with the new shape switched on: database -> native hub & old hub -> database -> out again. */
    @Test
    fun `what leaves the database with the new shape on goes natively to a new hub and in the old shape to an old hub`() = runBlocking<Unit> {
        prefs.syncService().set(SyncManager.SyncService.SYNCYOMI.value)
        // Case 02 is a merged title with two listings, 12 one with trackers.
        for (name in listOf("02-no-mangadex", "12-trackers")) {
            val library = library(docs.resolve("fixtures/$name"))
            val listingKeys = library.backupManga.filter { it.source != MERGED_SOURCE_ID }.map { it.source to it.url }.toSet()

            // 1. New hub: native form out (no 6969, owner carries native manifest), answer absorbed, raised progress sent back.
            clearDb()
            File(app.noBackupFilesDir, "merge_fences").delete()
            hubCaps = """["chapter-delta","neko-merge-1"]"""
            hubForm = "native"
            prefs.configureServer("http://127.0.0.1:${server.localPort}", "new-key-$name")
            BackupRestorer(app, null, isSync = true).restore(library, RestoreOptions(libraryEntries = true))
            hubAnswer = ByteArray(0)
            prefs.fullSyncRequested().set(true)
            SyncManager(app, userStarted = false).syncData(null)
            val firstNative = ProtoBuf.decodeFromByteArray(Backup.serializer(), sent!!.second)
            val firstRows = firstNative.backupManga.filter { it.source to it.url in listingKeys }
            assertEquals("native upload carries every listing for $name", listingKeys, firstRows.map { it.source to it.url }.toSet())
            assertFalse("native upload carries no 6969 for $name", firstNative.backupManga.any { it.source == MERGED_SOURCE_ID })
            val owner = firstRows.single { it.favorite }
            assertEquals(true, carriedManifest(MergeWire.record(owner))?.native)
            val expectedTrackers = library.backupManga.flatMap { it.tracking }.map { it.syncId }.toSet()
            assertEquals(expectedTrackers, owner.tracking.map { it.syncId }.toSet())

            val raisedNative = further(firstNative).also { copy ->
                copy.backupManga.forEach { manga -> manga.tracking.forEach { it.lastChapterRead += 3f } }
            }
            hubAnswer = ProtoBuf.encodeToByteArray(Backup.serializer(), raisedNative)
            prefs.fullSyncRequested().set(true)
            SyncManager(app, userStarted = false).syncData(null)
            hubAnswer = ByteArray(0)
            prefs.fullSyncRequested().set(true)
            SyncManager(app, userStarted = false).syncData(null)
            val afterNative = ProtoBuf.decodeFromByteArray(Backup.serializer(), sent!!.second)
            assertFalse(afterNative.backupManga.any { it.source == MERGED_SOURCE_ID })
            for (expected in raisedNative.backupManga.filter { it.source to it.url in listingKeys }) {
                val actual = afterNative.backupManga.single { it.source == expected.source && it.url == expected.url }
                for (ch in expected.chapters) {
                    val got = actual.chapters.single { it.url == ch.url }
                    assertTrue("page kept for $name ${ch.url}", got.lastPageRead >= ch.lastPageRead)
                    if (ch.bookmark) assertTrue("bookmark kept for $name ${ch.url}", got.bookmark)
                }
                for (tr in expected.tracking) {
                    val got = actual.tracking.single { it.syncId == tr.syncId }
                    if (tr.mediaId != 0L || tr.mediaIdInt != 0 || tr.trackingUrl.isNotEmpty()) {
                        assertTrue("tracker kept for $name ${tr.syncId}", got.lastChapterRead >= tr.lastChapterRead)
                    } else {
                        // Contract T3/T4: a tracker with zero remote id and empty URL never matches another target, but is never dropped.
                        assertTrue("unidentified tracker retained for $name ${tr.syncId}", got.lastChapterRead > 0f)
                    }
                }
            }

            // 2. Old hub: legacy projection out (6969 + listings), legacy answer absorbed without creating a 6969 row.
            hubCaps = """["chapter-delta"]"""
            hubForm = null
            prefs.configureServer("http://127.0.0.1:${server.localPort}", "old-key-$name")
            hubAnswer = ByteArray(0)
            prefs.fullSyncRequested().set(true)
            SyncManager(app, userStarted = false).syncData(null)
            val legacyOut = ProtoBuf.decodeFromByteArray(Backup.serializer(), sent!!.second)
            val allKeys = library.backupManga.map { it.source to it.url }.toSet()
            assertTrue("old hub gets 6969 + listings for $name", legacyOut.backupManga.map { it.source to it.url }.toSet().containsAll(allKeys))
            val raisedLegacy = further(legacyOut)
            hubAnswer = ProtoBuf.encodeToByteArray(Backup.serializer(), raisedLegacy)
            prefs.fullSyncRequested().set(true)
            SyncManager(app, userStarted = false).syncData(null)
            hubAnswer = ByteArray(0)
            prefs.fullSyncRequested().set(true)
            SyncManager(app, userStarted = false).syncData(null)
            val afterLegacy = ProtoBuf.decodeFromByteArray(Backup.serializer(), sent!!.second)
            for (expected in raisedLegacy.backupManga.filter { it.source to it.url in listingKeys }) {
                val actual = afterLegacy.backupManga.single { it.source == expected.source && it.url == expected.url }
                for (ch in expected.chapters) {
                    val got = actual.chapters.single { it.url == ch.url }
                    assertTrue("legacy answer page kept for $name ${ch.url}", got.lastPageRead >= ch.lastPageRead)
                }
            }
        }
    }

    private fun clearDb() {
        val database = Injekt.get<SqlDriver>()
        listOf(
            "history", "chapters", "merge_outbox", "merge_receipt", "merge_journal", "merge_alias", "merge_recovery",
            "merge_conflict", "merge_tracker_parked", "merge_origin", "merged", "manga_sync", "mangas_categories", "mangas",
        ).forEach { database.execute(null, "DELETE FROM $it", 0) }
    }

    private fun compare(part: String, lines: List<String>) {
        val expected = docs.resolve("sync-bytes-1226-$part.txt")
        if (System.getenv("TSUZUKI_WRITE_BYTES") == "1") expected.writeText(lines.joinToString("\n") + "\n")
        assertEquals(expected.readText().trim(), lines.joinToString("\n"))
    }
}
