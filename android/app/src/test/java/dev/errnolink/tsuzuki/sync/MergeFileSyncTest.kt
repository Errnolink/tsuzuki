package dev.errnolink.tsuzuki.sync

import app.cash.sqldelight.db.SqlDriver
import dev.errnolink.tsuzuki.data.merge.graph.OriginKey
import dev.errnolink.tsuzuki.data.merge.store.MergeStore
import dev.errnolink.tsuzuki.polish.RenderApplication
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupMergedMangaReference
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.data.sync.SyncNotifier
import eu.kanade.tachiyomi.data.sync.merge.MergeWire
import eu.kanade.tachiyomi.data.sync.service.SyncData
import eu.kanade.tachiyomi.data.sync.service.WebDavSyncService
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
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.InsertTrack
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.net.InetAddress
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.Socket
import java.util.Date
import kotlin.concurrent.thread

/** A WebDAV file shared by a phone with the new shape and the app he has now. Google Drive goes through the same functions. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = RenderApplication::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class MergeFileSyncTest {
    private val app get() = RuntimeEnvironment.getApplication() as RenderApplication
    private val prefs get() = Injekt.get<SyncPreferences>()
    private val proxy = ProxySelector.getDefault()
    private val server = ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"))
    @Volatile private var file: ByteArray? = null

    @Before
    fun setUp() {
        ProxySelector.setDefault(null)
        File(app.noBackupFilesDir, "merge_fences").delete()
        prefs.webDavUrl().set("http://127.0.0.1:${server.localPort}")
        prefs.webDavFolder().set("")
        prefs.webDavUsername().set("reader")
        prefs.webDavPassword().set("not a real one")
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
        val method = line().substringBefore(' ')
        val headers = generateSequence { line().ifEmpty { null } }.associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        val body = input.readNBytes(headers["content-length"]?.toInt() ?: 0)
        val stored = file
        val (code, answer) = when {
            method == "PUT" -> 201.also { file = body } to ByteArray(0)
            stored == null -> 404 to ByteArray(0)
            else -> 200 to stored
        }
        client.getOutputStream().write("HTTP/1.1 $code x\r\nETag: \"1\"\r\nContent-Length: ${answer.size}\r\nConnection: close\r\n\r\n".toByteArray() + answer)
    }

    /** One sync of a phone that holds [library]. Which copies each phone last agreed on is its own: here none. */
    private fun sync(library: Backup, new: Boolean): Backup = runBlocking {
        File(app.noBackupFilesDir, "synced_titles").delete()
        prefs.lastSyncEtag().set("")
        WebDavSyncService(app, Json { ignoreUnknownKeys = true }, prefs, SyncNotifier(app, visible = false)).also { it.exchangeOn = new }
            .doSync(SyncData(deviceId = "phone", backup = library)).backup
    }

    private fun library(own: BackupChapter, other: BackupChapter, history: BackupHistory? = null) = Backup(
        backupManga = listOf(
            BackupManga(source = 1, url = "/owl", title = "Owl", favorite = false, version = 3, chapters = listOf(own), history = listOfNotNull(history)),
            BackupManga(source = 2, url = "/fern", title = "Fern", favorite = false, version = 3, chapters = listOf(other)),
            BackupManga(
                source = MERGED_SOURCE_ID, url = "/owl", title = "Owl", favorite = true, version = 3,
                mergedMangaReferences = listOf(
                    BackupMergedMangaReference(mangaSourceId = MERGED_SOURCE_ID, mangaUrl = "/owl", mergeUrl = "/owl", chapterPriority = -1),
                    BackupMergedMangaReference(isInfoManga = true, getChapterUpdates = true, mangaSourceId = 1, mangaUrl = "/owl", mergeUrl = "/owl"),
                    BackupMergedMangaReference(getChapterUpdates = true, chapterPriority = 1, mangaSourceId = 2, mangaUrl = "/fern", mergeUrl = "/owl"),
                ),
            ),
            BackupManga(source = 3, url = "/alone", title = "Alone", favorite = true),
        ),
    )

    private fun chapter(page: Long = 0, read: Boolean = false, bookmark: Boolean = false, version: Long = 1) =
        BackupChapter(url = "/1", name = "Chapter 1", chapterNumber = 1f, lastPageRead = page, read = read, bookmark = bookmark, version = version)

    private fun Backup.manga(source: Long) = backupManga.single { it.source == source }
    private fun inFile() = ProtoBuf.decodeFromByteArray(Backup.serializer(), file!!)

    private fun readable(backup: Backup) {
        backup.backupManga.map { it.source to it.favorite }.sortedBy { it.first } shouldBe
            listOf(1L to false, 2L to false, 3L to true, MERGED_SOURCE_ID to true)
        backup.manga(MERGED_SOURCE_ID).mergedMangaReferences.map { it.mangaSourceId to it.mangaUrl } shouldBe
            listOf(MERGED_SOURCE_ID to "/owl", 1L to "/owl", 2L to "/fern")
    }

    @Test
    fun `a file stays readable for the app he has now, and what is read on either phone reaches both`() {
        MergeFences.of(app).bump(OriginKey(1, "/owl"))
        val onNew = library(chapter(page = 9, version = 4), chapter(), BackupHistory("/1", 900, 30))
        sync(onNew, new = true)
        readable(inFile())
        MergeWire.titles(inFile()).single().generation shouldBe 1L

        val onOld = library(chapter(page = 2, bookmark = true, version = 6), chapter(read = true, version = 6), BackupHistory("/1", 400, 120))
        val old = sync(onOld, new = false)
        for (backup in listOf(old, inFile())) {
            readable(backup)
            backup.manga(1).chapters.single().let { it.lastPageRead to it.bookmark } shouldBe (9L to true)
            backup.manga(2).chapters.single().read shouldBe true
            backup.manga(1).history.single().let { it.lastRead to it.readDuration } shouldBe (900L to 120L)
        }

        val toStore = sync(onNew, new = true)
        toStore.backupManga.map { it.source to it.favorite }.sortedBy { it.first } shouldBe listOf(1L to true, 2L to false, 3L to true)
        toStore.manga(1).chapters.single().let { it.lastPageRead to it.bookmark } shouldBe (9L to true)
        toStore.manga(2).chapters.single().read shouldBe true
        toStore.manga(1).history.single().let { it.lastRead to it.readDuration } shouldBe (900L to 120L)
        MergeWire.titles(toStore).single().title.conflicts.map { it.field } shouldBe emptyList()
        readable(inFile())
        readable(sync(old, new = false))
    }

    @Test
    fun `without the switch the file and the answer are those of the app he has now`() {
        val library = library(chapter(page = 9), chapter())
        val first = sync(library, new = false)
        first shouldBe library
        inFile() shouldBe library
    }

    @Test
    fun `a WebDAV file from the present app syncs both ways with this phone, keeping reading, categories and trackers`() = runBlocking<Unit> {
        val driver = Injekt.get<SqlDriver>()
        listOf(
            "history", "chapters", "merge_outbox", "merge_receipt", "merge_journal", "merge_alias", "merge_recovery",
            "merge_conflict", "merge_tracker_parked", "merge_origin", "merged", "manga_sync", "mangas_categories", "mangas",
        ).forEach { driver.execute(null, "DELETE FROM $it", 0) }
        driver.execute(null, "DELETE FROM categories WHERE _id > 0", 0)
        listOf("merge_fences", "synced_titles", "synced_links").forEach { File(app.noBackupFilesDir, it).delete() }
        prefs.syncService().set(SyncManager.SyncService.WEB_DAV.value)
        prefs.lastSyncEtag().set("")

        fun legacyFile(
            own: BackupChapter,
            other: BackupChapter,
            history: BackupHistory,
            catOrder: Long = 1L,
            tracker: Float = 4f,
            parentVersion: Long = 3L,
        ) = Backup(
            backupCategories = listOf(
                BackupCategory("Reading", order = 1, uid = 101, version = 1),
                BackupCategory("Later", order = 2, uid = 102, version = 1),
            ),
            backupManga = listOf(
                BackupManga(source = 1, url = "/owl", title = "Owl", favorite = false, version = 3, chapters = listOf(own), history = listOf(history)),
                BackupManga(source = 2, url = "/fern", title = "Fern", favorite = false, version = 3, chapters = listOf(other)),
                BackupManga(
                    source = MERGED_SOURCE_ID, url = "/merged/owl", title = "Owl", favorite = true, version = parentVersion,
                    categories = listOf(catOrder),
                    tracking = listOf(BackupTracking(syncId = 1, libraryId = 5, mediaId = 7, title = "Owl", lastChapterRead = tracker)),
                    mergedMangaReferences = listOf(
                        BackupMergedMangaReference(mangaSourceId = MERGED_SOURCE_ID, mangaUrl = "/merged/owl", mergeUrl = "/merged/owl", chapterPriority = -1),
                        BackupMergedMangaReference(isInfoManga = true, getChapterUpdates = true, mangaSourceId = 1, mangaUrl = "/owl", mergeUrl = "/merged/owl"),
                        BackupMergedMangaReference(getChapterUpdates = true, chapterPriority = 1, mangaSourceId = 2, mangaUrl = "/fern", mergeUrl = "/merged/owl"),
                    ),
                ),
                BackupManga(source = 3, url = "/alone", title = "Alone", favorite = true, version = 1),
            ),
        )

        // 1. Present app writes a legacy WebDAV file (no manifest).
        val presentStart = legacyFile(
            own = BackupChapter(url = "/owl/1", name = "Chapter 1", chapterNumber = 1f, lastPageRead = 3, version = 2),
            other = BackupChapter(url = "/fern/1", name = "Chapter 1", chapterNumber = 1f, lastPageRead = 0, version = 2),
            history = BackupHistory("/owl/1", 1_700_000_000_000, 60),
        )
        file = ProtoBuf.encodeToByteArray(Backup.serializer(), presentStart)

        // 2. This phone (switches on, real DB + SyncManager) pulls and converts the title cleanly.
        SyncManager(app, userStarted = false).syncData(null)
        val handler = Injekt.get<DatabaseHandler>()
        val ownerId = MergeStore().convertedOwnerIds().single()
        handler.awaitList { mangasQueries.getFavorites() }.none { it.source == MERGED_SOURCE_ID } shouldBe true
        handler.awaitList { categoriesQueries.getCategoriesByMangaId(ownerId) }.map { it.name } shouldBe listOf("Reading")
        Injekt.get<GetTracks>().await(ownerId).single().lastChapterRead shouldBe 4.0
        handler.awaitList { chaptersQueries.getChapterByUrl("/owl/1") }.single().last_page_read shouldBe 3L

        // 3. This phone reads further, moves category to "Later", and raises the tracker, then syncs back to WebDAV.
        val owlCh = handler.awaitList { chaptersQueries.getChapterByUrl("/owl/1") }.single()
        Injekt.get<UpdateChapter>().await(ChapterUpdate(id = owlCh._id, lastPageRead = 9))
        Injekt.get<UpsertHistory>().await(HistoryUpdate(owlCh._id, Date(1_700_000_900_000), 30))
        val laterId = Injekt.get<GetCategories>().await().single { it.name == "Later" }.id
        handler.await(inTransaction = true) {
            mangas_categoriesQueries.deleteMangaCategoryByMangaId(ownerId)
            mangas_categoriesQueries.insert(ownerId, laterId)
        }
        val track = Injekt.get<GetTracks>().await(ownerId).single()
        Injekt.get<InsertTrack>().await(track.copy(lastChapterRead = 8.0))

        prefs.lastSyncEtag().set("")
        SyncManager(app, userStarted = false).syncData(null)
        val afterPhone = inFile()
        afterPhone.backupManga.map { it.source to it.favorite }.sortedBy { it.first } shouldBe
            listOf(1L to false, 2L to false, 3L to true, MERGED_SOURCE_ID to true)
        val fileCatNames = afterPhone.backupCategories.associate { it.order to it.name }
        afterPhone.manga(MERGED_SOURCE_ID).categories.map { fileCatNames[it] } shouldBe listOf("Later")
        afterPhone.manga(MERGED_SOURCE_ID).tracking.single().lastChapterRead shouldBe 8f
        afterPhone.manga(1).chapters.single().lastPageRead shouldBe 9L

        // 4. Present app merges its offline reading with that WebDAV file and writes back.
        val onPresent = legacyFile(
            own = BackupChapter(url = "/owl/1", name = "Chapter 1", chapterNumber = 1f, lastPageRead = 2, bookmark = true, version = 6),
            other = BackupChapter(url = "/fern/1", name = "Chapter 1", chapterNumber = 1f, read = true, version = 6),
            history = BackupHistory("/owl/1", 1_700_000_400_000, 120),
            catOrder = 1L,
            tracker = 4f,
            parentVersion = 3L,
        )
        val presentAfter = sync(onPresent, new = false)
        presentAfter.manga(1).chapters.single().let { it.lastPageRead to it.bookmark } shouldBe (9L to true)
        presentAfter.manga(2).chapters.single().read shouldBe true
        val presentCats = presentAfter.backupCategories.associate { it.order to it.name }
        presentAfter.manga(MERGED_SOURCE_ID).categories.map { presentCats[it] } shouldBe listOf("Later")
        presentAfter.manga(MERGED_SOURCE_ID).tracking.single().lastChapterRead shouldBe 8f

        // 5. This phone syncs back from WebDAV: both sides' reading, bookmark, history, category and tracker hold.
        prefs.lastSyncEtag().set("")
        SyncManager(app, userStarted = false).syncData(null)
        handler.awaitList { mangasQueries.getFavorites() }.none { it.source == MERGED_SOURCE_ID } shouldBe true
        handler.awaitList { chaptersQueries.getChapterByUrl("/owl/1") }.single().let { it.last_page_read to it.bookmark } shouldBe (9L to true)
        handler.awaitList { chaptersQueries.getChapterByUrl("/fern/1") }.single().read shouldBe true
        handler.awaitOneOrNull { historyQueries.getHistoryByChapterUrl(ownerId, "/owl/1") }!!.let { it.last_read?.time to it.time_read } shouldBe (1_700_000_900_000L to 120L)
        handler.awaitList { categoriesQueries.getCategoriesByMangaId(ownerId) }.map { it.name } shouldBe listOf("Later")
        Injekt.get<GetTracks>().await(ownerId).single().lastChapterRead shouldBe 8.0
    }
}
