package dev.errnolink.tsuzuki.sync

import dev.errnolink.tsuzuki.data.merge.graph.carriedManifest
import dev.errnolink.tsuzuki.polish.RenderApplication
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.data.sync.SyncNotifier
import eu.kanade.tachiyomi.data.sync.service.SyncData
import eu.kanade.tachiyomi.data.sync.service.SyncYomiSyncService
import eu.kanade.tachiyomi.data.sync.merge.MergeWire
import exh.source.MERGED_SOURCE_ID
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ProxySelector
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.GZIPInputStream
import kotlin.concurrent.thread

/** The hub service against a made-up partner on this machine: headers, held answers, the bytes with the switch off. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = RenderApplication::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class SyncYomiMergeTest {
    private val app get() = RuntimeEnvironment.getApplication() as RenderApplication
    private val prefs get() = Injekt.get<SyncPreferences>()
    private val proto: ProtoBuf = Injekt.get()
    private val proxy = ProxySelector.getDefault()
    private val server = ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"))

    @Volatile private var caps = "neko-merge-1"
    @Volatile private var answerHeaders = "X-Sync-Cursor: 7\r\n"
    @Volatile private var answered: () -> ByteArray = { ByteArray(0) }
    val asks = CopyOnWriteArrayList<List<String>>()
    val bodies = CopyOnWriteArrayList<ByteArray>()

    /** A library without converted titles: shared case 02, an old merged group. */
    private val library: Backup by lazy {
        val folder = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "docs/neko-merge/fixtures") }.first { it.isDirectory }
        GZIPInputStream(File(folder, "02-no-mangadex/legacy.tachibk").inputStream()).use { ProtoBuf.decodeFromByteArray(Backup.serializer(), it.readBytes()) }
    }

    @Before
    fun setUp() {
        ProxySelector.setDefault(null)
        prefs.syncService().set(1)
        pair("key")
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

    private fun pair(key: String) {
        prefs.configureServer("http://127.0.0.1:${server.localPort}", key)
        // The capabilities were probed a moment ago.
        prefs.capabilitiesProbedAt().set(System.currentTimeMillis())
        prefs.capabilities().set(2)
    }

    private fun respond(client: java.net.Socket) {
        val input = client.getInputStream().buffered()
        fun line() = buildString {
            while (true) {
                val c = input.read()
                if (c == -1 || c == '\n'.code) break
                if (c != '\r'.code) append(c.toChar())
            }
        }
        val path = line().split(' ')[1]
        val headers = generateSequence { line().takeIf { it.isNotEmpty() } }.toList()
        val body = ByteArrayOutputStream()
        val length = headers.firstOrNull { it.startsWith("Content-Length:", true) }?.substringAfter(':')?.trim()?.toInt()
        if (length != null) {
            body.write(input.readNBytes(length))
        } else if (headers.any { it.startsWith("Transfer-Encoding:", true) }) {
            while (true) {
                val size = line().toInt(16)
                body.write(input.readNBytes(size))
                line()
                if (size == 0) break
            }
        }
        asks += headers
        val bytes = when {
            path.endsWith("/capabilities") -> """{"version":2,"caps":["$caps"]}""".toByteArray()
            path.endsWith("/merge") -> answered().also { bodies += body.toByteArray() }
            else -> ByteArray(0)
        }
        client.getOutputStream().write(
            "HTTP/1.1 200 OK\r\n${answerHeaders}Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray() + bytes,
        )
        client.getOutputStream().flush()
    }

    private fun service(on: Boolean) = SyncYomiSyncService(
        app,
        Json { encodeDefaults = true; ignoreUnknownKeys = true },
        prefs,
        SyncNotifier(app, visible = false),
    ).also { it.exchangeOn = on }

    private fun data() = SyncData(
        deviceId = "phone-1",
        backup = library,
        snapshotStartedAt = 1000L,
        identity = prefs.prepareSyncIdentity(),
        fullUpload = true,
    )

    /** A header of the last merge request. */
    private fun header(name: String) = asks.last { list -> list.any { it.startsWith("x-sync-full:", true) } }
        .firstOrNull { it.startsWith("$name:", true) }?.substringAfter(':')?.trim()

    /** What went up: each manga as a record of its own, then the other sections. */
    private fun sent(): Pair<List<ByteArray>, ByteArray> {
        val plain = GZIPInputStream(bodies.last().inputStream()).readBytes()
        val whole = ProtoBuf.decodeFromByteArray(Backup.serializer(), plain)
        val chunks = whole.backupManga.map { ProtoBuf.encodeToByteArray(Backup.serializer(), Backup(backupManga = listOf(it))) }
        return chunks to ProtoBuf.encodeToByteArray(Backup.serializer(), whole.copy(backupManga = emptyList()))
    }

    private val nativeAnswer = "X-Sync-Form: native\r\nX-Sync-Cursor: 7\r\nX-Sync-Base: 0\r\nX-Sync-Request-ID: phone-1:1000\r\n"

    @Test
    fun `with the switch off the bytes sent are what the service sent before`() = runBlocking<Unit> {
        prefs.syncCaps().set("chapter-delta,neko-merge-1")
        service(on = false).doSync(data())
        header("X-Sync-Caps") shouldBe "chapter-delta"
        header("X-Sync-Request-ID") shouldBe null
        val (chunks, sections) = sent()
        val expected = library.backupManga.map { ProtoBuf.encodeToByteArray(Backup.serializer(), Backup(backupManga = listOf(it))) } to
            ProtoBuf.encodeToByteArray(Backup.serializer(), library.copy(backupManga = emptyList()))
        chunks.zip(expected.first).forEach { (a, b) -> a.contentEquals(b) shouldBe true }
        sections.contentEquals(expected.second) shouldBe true
        chunks.size shouldBe expected.first.size
    }

    @Test
    fun `an old hub is asked for nothing new and its legacy answer is staged`() = runBlocking<Unit> {
        prefs.syncCaps().set("chapter-delta")
        answered = { ProtoBuf.encodeToByteArray(Backup.serializer(), library) }
        val result = service(on = true).doSync(data())
        header("X-Sync-Caps") shouldBe "chapter-delta"
        header("X-Sync-Request-ID") shouldBe null
        result.backup.backupManga.none { it.source == MERGED_SOURCE_ID } shouldBe true
        result.backup.backupManga.map { it.url }.toSet() shouldBe library.backupManga.filter { it.source != MERGED_SOURCE_ID }.map { it.url }.toSet()
    }

    @Test
    fun `a new hub gets the capability, the request id and the native body, and its answer is applied`() = runBlocking<Unit> {
        prefs.syncCaps().set("neko-merge-1")
        answerHeaders = nativeAnswer
        val result = service(on = true).doSync(data())
        header("X-Sync-Caps") shouldBe "neko-merge-1"
        header("X-Sync-Request-ID") shouldBe "phone-1:1000"
        result.acknowledgement!!.cursor shouldBe 7L
        val up = ProtoBuf.decodeFromByteArray(Backup.serializer(), GZIPInputStream(bodies.single().inputStream()).readBytes())
        up.backupManga.none { it.source == MERGED_SOURCE_ID } shouldBe true
        up.backupManga.map { it.url }.toSet() shouldBe library.backupManga.filter { it.source != MERGED_SOURCE_ID }.map { it.url }.toSet()
        // The owner carries the manifest in its memo, in the native form.
        val owner = up.backupManga.first { it.favorite && it.memo.isNotEmpty() }
        carriedManifest(MergeWire.record(owner))!!.native shouldBe true
    }

    @Test
    fun `a held or replayed answer is dropped whole`() = runBlocking<Unit> {
        prefs.syncCaps().set("neko-merge-1")
        answered = { ProtoBuf.encodeToByteArray(Backup.serializer(), library) }
        answerHeaders = "X-Sync-Form: native\r\nX-Sync-Cursor: 8\r\nX-Sync-Base: 0\r\nX-Sync-Request-ID: phone-1:999\r\n"
        runCatching { service(on = true).doSync(data()) }.isFailure shouldBe true
        prefs.syncCursor().get() shouldBe 0L
    }

    @Test
    fun `an answer built on another cursor is dropped`() = runBlocking<Unit> {
        prefs.syncCaps().set("neko-merge-1")
        answerHeaders = "X-Sync-Form: native\r\nX-Sync-Cursor: 9\r\nX-Sync-Base: 5\r\nX-Sync-Request-ID: phone-1:1000\r\n"
        runCatching { service(on = true).doSync(data()) }.isFailure shouldBe true
        prefs.syncCursor().get() shouldBe 0L
    }

    @Test
    fun `a hub that starts over takes the cursor back with it, or its next changes would be skipped`() = runBlocking<Unit> {
        prefs.syncCaps().set("neko-merge-1")
        prefs.syncCursor().set(20L)
        answerHeaders = "X-Sync-Form: native\r\nX-Sync-Cursor: 4\r\nX-Sync-Base: 20\r\nX-Sync-Request-ID: phone-1:1000\r\n"
        service(on = true).doSync(data()).acknowledgement!!.cursor shouldBe 4L
    }

    @Test
    fun `a repeated request carries the same request id and is answered again`() = runBlocking<Unit> {
        prefs.syncCaps().set("neko-merge-1")
        answerHeaders = nativeAnswer
        val service = service(on = true)
        val first = service.doSync(data())
        val second = service.doSync(data())
        first.acknowledgement!!.cursor shouldBe second.acknowledgement!!.cursor
        asks.filter { it.any { h -> h.startsWith("x-sync-request-id:", true) } }.map { header ->
            header.first { it.startsWith("x-sync-request-id:", true) }
        }.distinct().size shouldBe 1
        bodies.size shouldBe 2
    }

    @Test
    fun `paired again the device starts at cursor 0 and takes the full from the hub`() = runBlocking<Unit> {
        prefs.syncCursor().set(20L)
        pair("another key")
        prefs.syncCaps().set("neko-merge-1")
        answered = { ByteArray(0) }
        answerHeaders = "X-Sync-Form: native\r\nX-Sync-Cursor: 3\r\nX-Sync-Base: 0\r\nX-Sync-Request-ID: phone-1:1000\r\n"
        val result = service(on = true).doSync(data())
        header("X-Sync-Cursor") shouldBe "0"
        header("X-Sync-Request-ID") shouldBe "phone-1:1000"
        result.acknowledgement!!.cursor shouldBe 3L
    }

    @Test
    fun `a hub that went back to an older version is asked again and gets everything in the form it reads`() = runBlocking<Unit> {
        prefs.syncCaps().set("neko-merge-1")
        caps = "chapter-delta"
        answerHeaders = "X-Sync-Cursor: 3\r\n"
        service(on = true).doSync(data()).acknowledgement!!.fullRequested shouldBe true
        service(on = true).doSync(data())
        header("X-Sync-Caps") shouldBe "chapter-delta"
        ProtoBuf.decodeFromByteArray(Backup.serializer(), GZIPInputStream(bodies.last().inputStream()).readBytes()).backupManga shouldBe library.backupManga
    }

    @Test
    fun `a small upload knows every record of the merged titles in the database, and only of those`() = runBlocking<Unit> {
        BackupRestorer(app, null, isSync = true).restore(library, RestoreOptions(libraryEntries = true))
        val merged = SyncManager(app, userStarted = false).mergedTitles(service(on = true), BackupOptions())
        val wanted = library.backupManga.map { it.source to it.url }
        merged.backupManga.map { it.source to it.url }.containsAll(wanted) shouldBe true
        val parts = merged.backupManga.flatMap { it.mergedMangaReferences }.map { it.mangaSourceId to it.mangaUrl }.toSet()
        merged.backupManga.filter { it.source != MERGED_SOURCE_ID }.all { it.source to it.url in parts } shouldBe true
        merged.backupManga.first { it.url == library.backupManga.first { row -> row.chapters.isNotEmpty() }.url && it.source != MERGED_SOURCE_ID }.chapters.isEmpty() shouldBe false
    }
}
