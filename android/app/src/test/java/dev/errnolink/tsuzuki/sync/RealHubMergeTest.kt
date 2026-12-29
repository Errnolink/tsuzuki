package dev.errnolink.tsuzuki.sync

import app.cash.sqldelight.db.SqlDriver
import dev.errnolink.tsuzuki.data.merge.graph.OriginKey
import dev.errnolink.tsuzuki.data.merge.graph.Role
import dev.errnolink.tsuzuki.data.merge.graph.oldRecords
import dev.errnolink.tsuzuki.data.merge.store.BackupReceipt
import dev.errnolink.tsuzuki.data.merge.store.Conversion
import dev.errnolink.tsuzuki.data.merge.store.MergeStore
import dev.errnolink.tsuzuki.mangadex.PlainMangaDexUrlMigration
import dev.errnolink.tsuzuki.polish.RenderApplication
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupMergedMangaReference
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.backup.restore.restorers.CategoriesRestorer
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.data.sync.SyncNotifier
import eu.kanade.tachiyomi.data.sync.merge.MergeWire
import eu.kanade.tachiyomi.data.sync.service.SyncData
import eu.kanade.tachiyomi.data.sync.service.SyncYomiSyncService
import exh.source.MERGED_SOURCE_ID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import mihon.core.migration.MigrationContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.manga.MangaMapper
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
import java.net.ProxySelector
import java.util.Date

/**
 * Phones with and without the new shape at the Windows app's own hub, with the exchange on. Skipped where there is no hub:
 * `merge` in [RealHub]'s folder is the Windows repository's tests/Tsuzuki.HubRig built with `MergeSync.Enabled` set to true.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = RenderApplication::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class RealHubMergeTest {
    private val app get() = RuntimeEnvironment.getApplication() as RenderApplication
    private val prefs get() = Injekt.get<SyncPreferences>()
    private val closed = ProxySelector.getDefault()
    private val extraHubs = mutableListOf<RealHub>()
    private lateinit var hub: RealHub
    private var clock = 1_800_000_000L

    @Before
    fun setUp() {
        ProxySelector.setDefault(null)
        hub = RealHub("merge")
    }

    @After
    fun tearDown() {
        extraHubs.forEach(RealHub::close)
        extraHubs.clear()
        if (::hub.isInitialized) hub.close()
        ProxySelector.setDefault(closed)
    }

    /** One phone: its library, its cursor and its own fence file. The preferences are this process's, so they are set for each sync. */
    private inner class Phone(val name: String, var library: Backup, val new: Boolean) {
        private var cursor = 0L
        private val kept = File(app.cacheDir, "fences-$name").apply { delete() }
        val fences = MergeFences(kept)
        private val live = File(app.noBackupFilesDir, "merge_fences")

        fun sync(): Backup = runBlocking {
            clock += 10
            prefs.syncService().set(1)
            prefs.configureServer(hub.address, hub.key)
            prefs.capabilitiesProbedAt().set(0L)
            prefs.syncCursor().set(cursor)
            prefs.lastPushedAt().set(0L)
            live.delete()
            if (kept.exists()) kept.copyTo(live)
            val service = SyncYomiSyncService(app, Json { encodeDefaults = true; ignoreUnknownKeys = true }, prefs, SyncNotifier(app, visible = false))
                .also { it.exchangeOn = new }
            val result = service.doSync(
                SyncData(deviceId = name, backup = library, snapshotStartedAt = clock, identity = prefs.prepareSyncIdentity(), fullUpload = true),
            )
            cursor = result.acknowledgement!!.cursor
            if (new && result.changed) {
                service.rememberFences()
                val titles = MergeWire.titles(result.backup)
                val placed = titles.flatMap { MergeWire.keysOf(it.title) }.toSet()
                library = library.copy(
                    backupManga = library.backupManga.filter { OriginKey(it.source, it.url) !in placed } +
                        titles.flatMap { oldRecords(it.title, it.generation) }.map(MergeWire::manga),
                    backupCategories = result.backup.backupCategories.ifEmpty { library.backupCategories },
                )
            }
            if (live.exists()) live.copyTo(kept, overwrite = true)
            result.backup
        }

        val title get() = MergeWire.titles(library).single().title
        fun row(source: Long) = library.backupManga.single { it.source == source }
        fun chapter(source: Long) = row(source).chapters.single()
        fun edit(source: Long, change: BackupManga.() -> Unit) = row(source).change()
    }

    private fun library(tracker: Float = 4f) = Backup(
        backupManga = listOf(
            BackupManga(source = 1, url = "/owl", title = "Owl", favorite = false, version = 3, chapters = listOf(chapter(3)), history = listOf(BackupHistory("/1", 1_700_000_000_000, 60))),
            BackupManga(source = 2, url = "/fern", title = "Fern", favorite = false, version = 3, chapters = listOf(chapter(0))),
            BackupManga(
                source = MERGED_SOURCE_ID, url = "/owl", title = "Owl", favorite = true, version = 3, categories = listOf(1),
                tracking = listOf(BackupTracking(syncId = 1, libraryId = 5, mediaId = 7, title = "Owl", lastChapterRead = tracker)),
                mergedMangaReferences = listOf(
                    BackupMergedMangaReference(mangaSourceId = MERGED_SOURCE_ID, mangaUrl = "/owl", mergeUrl = "/owl", chapterPriority = -1),
                    BackupMergedMangaReference(isInfoManga = true, getChapterUpdates = true, mangaSourceId = 1, mangaUrl = "/owl", mergeUrl = "/owl"),
                    BackupMergedMangaReference(getChapterUpdates = true, chapterPriority = 1, mangaSourceId = 2, mangaUrl = "/fern", mergeUrl = "/owl"),
                ),
            ),
        ),
        backupCategories = listOf(BackupCategory("Reading", 1), BackupCategory("Later", 2)),
    )

    private fun chapter(page: Long) = BackupChapter(url = "/1", name = "Chapter 1", chapterNumber = 1f, lastPageRead = page, version = 1, lastModifiedAt = 1_700_000_000)

    private fun BackupManga.read(page: Long, bookmark: Boolean, at: Long, duration: Long) {
        version += 1
        chapters.single().apply { lastPageRead = page; this.bookmark = bookmark; version += 1; lastModifiedAt = clock }
        history = listOf(BackupHistory("/1", at, duration))
    }

    private fun newPhones(): Pair<Phone, Phone> {
        val first = Phone("first", library(), new = true)
        first.fences.bump(OriginKey(1, "/owl"))
        first.sync()
        val second = Phone("second", Backup(), new = true)
        second.sync()
        return first to second
    }

    @Test
    fun `a second new phone gets the whole title, and what both read while apart meets after two rounds`() {
        val (first, second) = newPhones()
        assertEquals(listOf(1L, 2L), second.title.origins.map { it.key.source })
        assertEquals(3L, second.chapter(1).lastPageRead)
        assertEquals(4f, second.row(MERGED_SOURCE_ID).tracking.single().lastChapterRead)

        first.edit(1) { read(page = 9, bookmark = false, at = 1_700_000_900_000, duration = 30) }
        second.edit(1) { read(page = 5, bookmark = true, at = 1_700_000_400_000, duration = 120) }
        second.edit(2) { read(page = 7, bookmark = false, at = 1_700_000_500_000, duration = 10) }
        repeat(2) {
            first.sync()
            second.sync()
        }
        for (phone in listOf(first, second)) {
            assertEquals(9L to true, phone.chapter(1).let { it.lastPageRead to it.bookmark })
            assertEquals(1_700_000_900_000 to 120L, phone.row(1).history.single().let { it.lastRead to it.readDuration })
            assertEquals(7L, phone.chapter(2).lastPageRead)
            assertEquals(4f, phone.row(MERGED_SOURCE_ID).tracking.single().lastChapterRead)
        }
    }

    @Test
    fun `what one phone detached stays detached when the other comes with its older state`() {
        val (first, second) = newPhones()
        val title = first.title
        first.library = first.library.copy(
            backupManga = oldRecords(
                title.copy(origins = title.origins.map { if (it.key.source == 2L) it.copy(role = Role.detached) else it }), 1,
            ).map(MergeWire::manga),
        )
        first.fences.bump(OriginKey(1, "/owl"))
        first.sync()
        second.edit(2) { read(page = 7, bookmark = false, at = 1_700_000_500_000, duration = 10) }
        second.sync()
        first.sync()
        for (phone in listOf(first, second)) {
            assertEquals(listOf(Role.primary, Role.detached), phone.title.origins.map { it.role })
            assertEquals(7L, phone.title.origins[1].releases.single().chapter["lastPageRead"].toString().toLong())
        }
    }

    @Test
    fun `the app he has now still gets its merged title from the new hub, and its reading reaches the new phone`() {
        val (first, _) = newPhones()
        val old = Phone("old", library(), new = false)
        old.edit(2) { read(page = 11, bookmark = true, at = 1_700_000_800_000, duration = 40) }
        val answer = old.sync()
        val parent = answer.backupManga.firstOrNull { it.source == MERGED_SOURCE_ID }
        if (parent != null) assertEquals(listOf(MERGED_SOURCE_ID, 1L, 2L), parent.mergedMangaReferences.map { it.mangaSourceId })
        first.sync()
        assertEquals(11L to true, first.chapter(2).let { it.lastPageRead to it.bookmark })
        assertEquals(1_700_000_800_000, first.row(2).history.single().lastRead)
        assertEquals(listOf(1L, 2L), first.title.origins.map { it.key.source })
    }

    @Test
    fun `paired again with a full state from cursor 0 nothing goes back`() {
        val (first, second) = newPhones()
        first.edit(1) { read(page = 9, bookmark = true, at = 1_700_000_900_000, duration = 30) }
        first.sync()
        val again = Phone("second-again", second.library, new = true)
        again.sync()
        assertEquals(9L to true, again.chapter(1).let { it.lastPageRead to it.bookmark })
        assertEquals(listOf(1L, 2L), again.title.origins.map { it.key.source })
    }

    @Test
    fun `a category, the favourite and a tracker changed on one phone reach the other`() {
        val (first, second) = newPhones()
        first.edit(MERGED_SOURCE_ID) { version += 1; categories = listOf(2); tracking.single().lastChapterRead = 9f }
        first.edit(1) { version += 1 }
        first.sync()
        second.sync()
        assertEquals(9f, second.row(MERGED_SOURCE_ID).tracking.single().lastChapterRead)
        assertEquals(listOf(2L), second.row(MERGED_SOURCE_ID).categories)
    }

    private fun clearPhoneDb() {
        val driver = Injekt.get<SqlDriver>()
        listOf(
            "history", "chapters", "merge_outbox", "merge_receipt", "merge_journal", "merge_alias", "merge_recovery",
            "merge_conflict", "merge_tracker_parked", "merge_origin", "merged", "manga_sync", "mangas_categories", "mangas",
        ).forEach { driver.execute(null, "DELETE FROM $it", 0) }
        driver.execute(null, "DELETE FROM categories WHERE _id > 0", 0)
        listOf("merge_fences", "synced_titles", "synced_links").forEach { File(app.noBackupFilesDir, it).delete() }
    }

    private fun setDeviceId(id: String) {
        Injekt.get<PreferenceStore>().getString(Preference.appStateKey("unique_device_id"), "").set(id)
    }

    private fun snapshotOf(target: RealHub): Backup {
        val client = OkHttpClient()
        val req = Request.Builder().url("${target.address}/api/sync/v2/snapshot").header("X-API-Token", target.key).build()
        return client.newCall(req).execute().use { res ->
            assertTrue("snapshot failed: ${res.code}", res.isSuccessful)
            ProtoBuf.decodeFromByteArray(Backup.serializer(), res.body.bytes())
        }
    }

    private fun pushLegacyPeer(target: RealHub, deviceId: String, backup: Backup) {
        val client = OkHttpClient()
        val body = ProtoBuf.encodeToByteArray(Backup.serializer(), backup).toRequestBody("application/octet-stream".toMediaType())
        val req = Request.Builder()
            .url("${target.address}/api/sync/v2/merge")
            .header("X-API-Token", target.key)
            .header("X-Device-ID", deviceId)
            .header("X-Sync-Cursor", "0")
            .header("X-Sync-Full", "false")
            .post(body)
            .build()
        client.newCall(req).execute().use { res ->
            assertTrue("peer merge failed: ${res.code}", res.isSuccessful)
        }
    }

    @Test
    fun `a Neko merge stays one title through upgrade and two full syncs with PC 0_4_1`() =
        nekoUpgrade(RealHub("0.4.1").also(extraHubs::add))

    @Test
    fun `a Neko merge stays one title through upgrade and two full syncs with the current PC`() = nekoUpgrade(hub)

    private fun nekoUpgrade(pc: RealHub) = runBlocking<Unit> {
        clearPhoneDb()
        val dex = 2499283573021220255L
        val child = "/manga/f9cc3607-9180-4ba6-b85c-e45b7aee7192"
        val parent = "$child/"
        val initial = Backup(
            backupManga = listOf(
                BackupManga(source = dex, url = child, title = "Owl", favorite = false, version = 3, chapters = listOf(chapter(3))),
                BackupManga(source = 2, url = "/fern", title = "Fern", favorite = false, version = 3, chapters = listOf(chapter(0).copy(url = "/2"))),
                BackupManga(
                    source = MERGED_SOURCE_ID, url = parent, title = "Owl", favorite = true, version = 3,
                    mergedMangaReferences = listOf(
                        BackupMergedMangaReference(mangaSourceId = MERGED_SOURCE_ID, mangaUrl = parent, mergeUrl = parent, chapterPriority = -1),
                        BackupMergedMangaReference(isInfoManga = true, getChapterUpdates = true, mangaSourceId = dex, mangaUrl = child, mergeUrl = parent),
                        BackupMergedMangaReference(getChapterUpdates = true, chapterPriority = 1, mangaSourceId = 2, mangaUrl = "/fern", mergeUrl = parent),
                    ),
                ),
            ),
        )
        pushLegacyPeer(pc, "before-upgrade", initial)
        assertEquals(parent, snapshotOf(pc).backupManga.single { it.favorite }.url)
        val restore = BackupRestorer(app, null, isSync = true, mergeStoreOn = false)
        assertEquals(emptyList<Any>(), restore.restore(initial, RestoreOptions(libraryEntries = true)))
        assertTrue(PlainMangaDexUrlMigration().invoke(MigrationContext(dryrun = false)))

        val handler = Injekt.get<DatabaseHandler>()
        val chapter = handler.awaitList { chaptersQueries.getChapterByUrl("/1") }.single()
        Injekt.get<UpdateChapter>().await(ChapterUpdate(id = chapter._id, lastPageRead = 11, bookmark = true))
        pc.read("/fern", "/2", 7)
        prefs.syncService().set(SyncManager.SyncService.SYNCYOMI.value)
        prefs.configureServer(pc.address, pc.key)
        prefs.capabilitiesProbedAt().set(0L)
        val creator = BackupCreator(app, isAutoBackup = false)
        repeat(2) {
            prefs.fullSyncRequested().set(true)
            SyncManager(app, userStarted = false).syncData(null)
        }
        val phone = creator.backupMangas(handler.awaitList { mangasQueries.getAllManga(MangaMapper::mapManga) }, BackupOptions())
        for ((side, rows) in listOf("PC" to snapshotOf(pc).backupManga, "phone" to phone)) {
            assertEquals(side, listOf(parent), rows.filter { it.favorite }.map { it.url })
            assertEquals(side, listOf(parent), rows.filter { it.source == MERGED_SOURCE_ID }.map { it.url })
            val refs = rows.single { it.source == MERGED_SOURCE_ID }.mergedMangaReferences
            assertEquals(side, child, refs.single { it.isInfoManga }.mangaUrl)
            assertEquals(side, "/fern", refs.single { it.mangaSourceId == 2L }.mangaUrl)
            val primary = rows.single { it.source == dex && it.url == child }.chapters.single()
            assertEquals(side, 11L, primary.lastPageRead)
            assertTrue(side, primary.bookmark)
            assertEquals(side, 7L, rows.single { it.source == 2L && it.url == "/fern" }.chapters.single().lastPageRead)
        }
    }

    private fun distinctLibrary(tracker: Float = 4f) = Backup(
        backupCategories = listOf(
            BackupCategory("Reading", order = 0, uid = 101, version = 1),
            BackupCategory("Later", order = 1, uid = 102, version = 1),
        ),
        backupManga = listOf(
            // An ordinary title goes through the same steps, to tell the merged one's faults from those of the old PC.
            BackupManga(
                source = 3, url = "/kite", title = "Kite", favorite = true, version = 2, categories = listOf(0),
                chapters = listOf(BackupChapter(url = "/kite/1", name = "Chapter 1", chapterNumber = 1f, version = 2, lastModifiedAt = 1_700_000_000)),
            ),
            BackupManga(
                source = 1, url = "/owl", title = "Owl", favorite = false, version = 2,
                chapters = listOf(BackupChapter(url = "/owl/1", name = "Chapter 1", chapterNumber = 1f, lastPageRead = 3, version = 2, lastModifiedAt = 1_700_000_000)),
                history = listOf(BackupHistory("/owl/1", 1_700_000_000_000, 60)),
            ),
            BackupManga(
                source = 2, url = "/fern", title = "Fern", favorite = false, version = 2,
                chapters = listOf(BackupChapter(url = "/fern/1", name = "Chapter 1", chapterNumber = 1f, lastPageRead = 0, version = 2, lastModifiedAt = 1_700_000_000)),
            ),
            BackupManga(
                source = MERGED_SOURCE_ID, url = "/merged/owl", title = "Owl", favorite = true, version = 2, categories = listOf(0),
                tracking = listOf(BackupTracking(syncId = 1, libraryId = 5, mediaId = 7, title = "Owl", lastChapterRead = tracker)),
                mergedMangaReferences = listOf(
                    BackupMergedMangaReference(mangaSourceId = MERGED_SOURCE_ID, mangaUrl = "/merged/owl", mergeUrl = "/merged/owl", chapterPriority = -1),
                    BackupMergedMangaReference(isInfoManga = true, getChapterUpdates = true, mangaSourceId = 1, mangaUrl = "/owl", mergeUrl = "/merged/owl"),
                    BackupMergedMangaReference(getChapterUpdates = true, chapterPriority = 1, mangaSourceId = 2, mangaUrl = "/fern", mergeUrl = "/merged/owl"),
                ),
            ),
        ),
    )

    @Test
    fun `the released 0_2_1 PC and this phone agree before and after the update of merged titles`() = runBlocking<Unit> {
        val oldPc = RealHub("old").also(extraHubs::add)
        clearPhoneDb()
        setDeviceId("phone-vs-021")
        val initial = distinctLibrary(tracker = 4f)
        CategoriesRestorer().applySync(initial.backupCategories, emptyList())
        val restoreErrors = BackupRestorer(app, null, isSync = true, mergeStoreOn = false)
            .restore(initial, RestoreOptions(libraryEntries = true))
        assertEquals(emptyList<Any>(), restoreErrors)

        val handler = Injekt.get<DatabaseHandler>()
        prefs.syncService().set(SyncManager.SyncService.SYNCYOMI.value)
        prefs.configureServer(oldPc.address, oldPc.key, "Old PC")
        prefs.capabilitiesProbedAt().set(0L)
        SyncManager(app, userStarted = false).syncData(null)

        assertEquals(MergeEditRefusal.PARTNER_OLD, MergeEditGate.refusal(prefs))
        assertEquals(listOf("Reading"), oldPc.categories("/merged/owl"))
        assertEquals(3L, oldPc.chapter("/owl", "/owl/1").long("page"))
        assertEquals(4f, snapshotOf(oldPc).backupManga.single { it.source == MERGED_SOURCE_ID }.tracking.single().lastChapterRead)

        val (parentId, weekendUid) = editsBeforeTheUpdate(oldPc, handler)

        // 2. Phone updates (converts) its merged title into the new store.
        val converted = MergeStore().convert(parentId, BackupReceipt("pre-convert.tachibk", verified = true, dbGeneration = 1L))
        assertTrue("expected Converted, got $converted", converted is Conversion.Converted)
        val ownerId = (converted as Conversion.Converted).ownerId
        assertTrue(handler.awaitList { mangasQueries.getFavorites() }.none { it.source == MERGED_SOURCE_ID })
        assertEquals(MergeEditRefusal.PARTNER_OLD, MergeEditGate.refusal(prefs))

        phoneEditsAfterTheUpdate(oldPc, handler, ownerId)
        pcEditsAfterTheUpdate(oldPc, handler, ownerId, weekendUid)
    }

    /** The merged title of [pc] after a further chapter on the tracker. Not inside a suspend function: the compiler's class for it does not load. */
    private fun editedKite(pc: Backup): BackupManga = pc.backupManga.single { it.url == "/kite" }.also { k ->
        k.version += 1
        k.lastModifiedAt = System.currentTimeMillis() / 1000
    }

    private fun editedParent(pc: Backup, tracker: Float): BackupManga = pc.backupManga.single { it.source == MERGED_SOURCE_ID }.also { p ->
        p.version += 1
        p.lastModifiedAt = System.currentTimeMillis() / 1000
        p.tracking.single().lastChapterRead = tracker
    }

    /** Edits on both sides reach each other while the title has its old form. The parent's id and the uid of "Weekend". */
    private suspend fun editsBeforeTheUpdate(oldPc: RealHub, handler: DatabaseHandler): Pair<Long, Long> {
        Thread.sleep(1_100)
        val owlChBefore = handler.awaitList { chaptersQueries.getChapterByUrl("/owl/1") }.single()
        Injekt.get<UpdateChapter>().await(ChapterUpdate(id = owlChBefore._id, lastPageRead = 8))
        Injekt.get<UpsertHistory>().await(HistoryUpdate(owlChBefore._id, Date(), 60_000))
        oldPc.read("/fern", "/fern/1", 11)
        val weekendUid = oldPc.ask("category", "Weekend").long("uid")
        oldPc.ask("categories", "/merged/owl", weekendUid)
        val snapBefore = snapshotOf(oldPc)
        val updatedParentBefore = editedParent(snapBefore, 6f)
        pushLegacyPeer(oldPc, "peer-old-1", Backup(backupCategories = snapBefore.backupCategories, backupManga = listOf(updatedParentBefore)))

        SyncManager(app, userStarted = false).syncData(null)
        val parentRowBefore = handler.awaitList { mangasQueries.getFavorites() }.single { it.source == MERGED_SOURCE_ID }
        assertEquals(8L, oldPc.chapter("/owl", "/owl/1").long("page"))
        assertEquals(11L, handler.awaitList { chaptersQueries.getChapterByUrl("/fern/1") }.single().last_page_read)
        assertEquals(listOf("Weekend"), handler.awaitList { categoriesQueries.getCategoriesByMangaId(parentRowBefore._id) }.map { it.name })
        assertEquals(6.0, Injekt.get<GetTracks>().await(parentRowBefore._id).single().lastChapterRead, 0.001)
        return parentRowBefore._id to weekendUid
    }

    /** The old PC receives reading in both parts, the category and the tracker of a title in its new form. */
    private suspend fun phoneEditsAfterTheUpdate(oldPc: RealHub, handler: DatabaseHandler, ownerId: Long) {
        Thread.sleep(1_100)
        val owlChAfter = handler.awaitList { chaptersQueries.getChapterByUrl("/owl/1") }.single()
        val fernChAfter = handler.awaitList { chaptersQueries.getChapterByUrl("/fern/1") }.single()
        Injekt.get<UpdateChapter>().await(ChapterUpdate(id = owlChAfter._id, lastPageRead = 14))
        Injekt.get<UpsertHistory>().await(HistoryUpdate(owlChAfter._id, Date(), 60_000))
        Injekt.get<UpdateChapter>().await(ChapterUpdate(id = fernChAfter._id, lastPageRead = 15))
        Injekt.get<UpsertHistory>().await(HistoryUpdate(fernChAfter._id, Date(), 60_000))
        val laterId = Injekt.get<GetCategories>().await().single { it.name == "Later" }.id
        handler.await(inTransaction = true) {
            mangas_categoriesQueries.deleteMangaCategoryByMangaId(ownerId)
            mangas_categoriesQueries.insert(ownerId, laterId)
            val kite = mangasQueries.getFavorites().executeAsList().single { it.url == "/kite" }._id
            mangas_categoriesQueries.deleteMangaCategoryByMangaId(kite)
            mangas_categoriesQueries.insert(kite, laterId)
        }
        val track = Injekt.get<GetTracks>().await(ownerId).single()
        Injekt.get<InsertTrack>().await(track.copy(lastChapterRead = 9.0))
        SyncManager(app, userStarted = false).syncData(null)

        assertEquals(14L, oldPc.chapter("/owl", "/owl/1").long("page"))
        assertEquals(15L, oldPc.chapter("/fern", "/fern/1").long("page"))
        assertEquals(listOf("Later"), oldPc.categories("/merged/owl"))
        val snapAfterPhone = snapshotOf(oldPc)
        val pcParent = snapAfterPhone.backupManga.single { it.source == MERGED_SOURCE_ID }
        assertEquals(9f, pcParent.tracking.single().lastChapterRead)
        assertEquals(listOf(MERGED_SOURCE_ID, 1L, 2L), pcParent.mergedMangaReferences.map { it.mangaSourceId })
    }

    /** The phone receives the old PC's edits, and no old merged title comes back. */
    private suspend fun pcEditsAfterTheUpdate(oldPc: RealHub, handler: DatabaseHandler, ownerId: Long, weekendUid: Long) {
        Thread.sleep(1_100)
        oldPc.read("/fern", "/fern/1", 22, done = true)
        oldPc.ask("categories", "/merged/owl", weekendUid)
        oldPc.ask("categories", "/kite", weekendUid)
        val snapForPcEdit = snapshotOf(oldPc)
        val updatedParentAfter = editedParent(snapForPcEdit, 12f)
        val kite = editedKite(snapForPcEdit)
        pushLegacyPeer(oldPc, "peer-old-2", Backup(backupCategories = snapForPcEdit.backupCategories, backupManga = listOf(updatedParentAfter, kite)))

        // Delta from 0.2.1 carries the reading and tracker without wiping categories (0.2.1 drops quiet categories in chapter-delta).
        SyncManager(app, userStarted = false).syncData(null)
        assertTrue(handler.awaitList { mangasQueries.getFavorites() }.none { it.source == MERGED_SOURCE_ID })
        val fernNow = handler.awaitList { chaptersQueries.getChapterByUrl("/fern/1") }.single()
        assertEquals(22L to true, fernNow.last_page_read to fernNow.read)
        assertEquals(14L, handler.awaitList { chaptersQueries.getChapterByUrl("/owl/1") }.single().last_page_read)
        assertEquals(12.0, Injekt.get<GetTracks>().await(ownerId).single().lastChapterRead, 0.001)
        assertEquals(listOf("Later"), handler.awaitList { categoriesQueries.getCategoriesByMangaId(ownerId) }.map { it.name })

        // On a full sync (or when 0.2.1 also has category activity), 0.2.1 sends the category list and "Weekend" arrives cleanly.
        prefs.lastFullSync().set(1)
        SyncManager(app, userStarted = false).syncData(null)
        assertTrue(handler.awaitList { mangasQueries.getFavorites() }.none { it.source == MERGED_SOURCE_ID })
        assertEquals(listOf("Weekend"), handler.awaitList { categoriesQueries.getCategoriesByMangaId(ownerId) }.map { it.name })
        assertEquals(12.0, Injekt.get<GetTracks>().await(ownerId).single().lastChapterRead, 0.001)
    }

    @Test
    fun `two new phones with real databases sync a converted title both ways through one new PC`() = runBlocking<Unit> {
        val handler = Injekt.get<DatabaseHandler>()
        val fencesFile = File(app.noBackupFilesDir, "merge_fences")

        // Phone 1 starts with a converted merged title and syncs to the new PC (switches on).
        clearPhoneDb()
        setDeviceId("real-phone-1")
        val initial = distinctLibrary(tracker = 4f)
        CategoriesRestorer().applySync(initial.backupCategories, emptyList())
        assertEquals(emptyList<Any>(), BackupRestorer(app, null, isSync = true).restore(initial, RestoreOptions(libraryEntries = true)))
        assertEquals(1, MergeStore().convertedOwnerIds().size)

        prefs.syncService().set(SyncManager.SyncService.SYNCYOMI.value)
        prefs.configureServer(hub.address, hub.key, "New PC")
        prefs.capabilitiesProbedAt().set(0L)
        SyncManager(app, userStarted = false).syncData(null)
        assertNull(MergeEditGate.refusal(prefs))

        // Snapshot Phone 1's state so Phone 2 can run in the same process against the same PC.
        val creator = BackupCreator(app, isAutoBackup = false)
        val p1Mangas = handler.awaitList { mangasQueries.getAllManga(MangaMapper::mapManga) }
        val p1Backup = Backup(
            backupManga = creator.backupMangas(p1Mangas, BackupOptions()),
            backupCategories = creator.backupCategories(BackupOptions()),
        )
        val p1Cursor = prefs.syncCursor().get()
        val p1LastPushed = prefs.lastPushedAt().get()
        val p1PushedManga = prefs.pushedManga().get()
        val p1Digests = prefs.sectionDigests().get()
        val p1Fences = if (fencesFile.exists()) fencesFile.readBytes() else null

        // Phone 2 starts empty, syncs from the same new PC, and receives the converted title natively.
        clearPhoneDb()
        setDeviceId("real-phone-2")
        prefs.configureServer(hub.address, hub.key, "New PC")
        prefs.capabilitiesProbedAt().set(0L)
        SyncManager(app, userStarted = false).syncData(null)

        val p2OwnerId = MergeStore().convertedOwnerIds().single()
        assertTrue(handler.awaitList { mangasQueries.getFavorites() }.none { it.source == MERGED_SOURCE_ID })
        assertEquals(3L, handler.awaitList { chaptersQueries.getChapterByUrl("/owl/1") }.single().last_page_read)
        assertEquals(listOf("Reading"), handler.awaitList { categoriesQueries.getCategoriesByMangaId(p2OwnerId) }.map { it.name })
        assertEquals(4.0, Injekt.get<GetTracks>().await(p2OwnerId).single().lastChapterRead, 0.001)

        // Phone 2 edits offline: bookmarks /owl/1 (page 5, duration 120), reads /fern/1 (page 13), moves to "Later", raises tracker to 9.
        Thread.sleep(1_100)
        val p2OwlCh = handler.awaitList { chaptersQueries.getChapterByUrl("/owl/1") }.single()
        val p2FernCh = handler.awaitList { chaptersQueries.getChapterByUrl("/fern/1") }.single()
        Injekt.get<UpdateChapter>().await(ChapterUpdate(id = p2OwlCh._id, lastPageRead = 5, bookmark = true))
        Injekt.get<UpsertHistory>().await(HistoryUpdate(p2OwlCh._id, Date(1_700_000_400_000), 120))
        Injekt.get<UpdateChapter>().await(ChapterUpdate(id = p2FernCh._id, lastPageRead = 13))
        Injekt.get<UpsertHistory>().await(HistoryUpdate(p2FernCh._id, Date(1_700_000_500_000), 20))
        val p2LaterId = Injekt.get<GetCategories>().await().single { it.name == "Later" }.id
        handler.await(inTransaction = true) {
            mangas_categoriesQueries.deleteMangaCategoryByMangaId(p2OwnerId)
            mangas_categoriesQueries.insert(p2OwnerId, p2LaterId)
        }
        val p2Track = Injekt.get<GetTracks>().await(p2OwnerId).single()
        Injekt.get<InsertTrack>().await(p2Track.copy(lastChapterRead = 9.0))
        SyncManager(app, userStarted = false).syncData(null)

        // Phone 1 resumes from its pre-Phone-2 state, reads /owl/1 further to page 11 while apart, and syncs.
        clearPhoneDb()
        setDeviceId("real-phone-1")
        CategoriesRestorer().applySync(p1Backup.backupCategories, emptyList())
        assertEquals(emptyList<Any>(), BackupRestorer(app, null, isSync = true).restore(p1Backup, RestoreOptions(libraryEntries = true)))
        val p1OwnerId = MergeStore().convertedOwnerIds().single()
        prefs.configureServer(hub.address, hub.key, "New PC")
        prefs.syncCursor().set(p1Cursor)
        prefs.lastPushedAt().set(p1LastPushed)
        prefs.pushedManga().set(p1PushedManga)
        prefs.sectionDigests().set(p1Digests)
        prefs.lastFullSync().set(System.currentTimeMillis())
        prefs.capabilitiesProbedAt().set(0L)
        if (p1Fences != null) fencesFile.writeBytes(p1Fences)

        Thread.sleep(1_100)
        val p1OwlCh = handler.awaitList { chaptersQueries.getChapterByUrl("/owl/1") }.single()
        Injekt.get<UpdateChapter>().await(ChapterUpdate(id = p1OwlCh._id, lastPageRead = 11))
        Injekt.get<UpsertHistory>().await(HistoryUpdate(p1OwlCh._id, Date(1_700_000_900_000), 30))
        SyncManager(app, userStarted = false).syncData(null)

        assertTrue(handler.awaitList { mangasQueries.getFavorites() }.none { it.source == MERGED_SOURCE_ID })
        assertEquals(11L to true, handler.awaitList { chaptersQueries.getChapterByUrl("/owl/1") }.single().let { it.last_page_read to it.bookmark })
        assertEquals(13L, handler.awaitList { chaptersQueries.getChapterByUrl("/fern/1") }.single().last_page_read)
        assertEquals(
            1_700_000_900_000L to 180L,
            handler.awaitOneOrNull { historyQueries.getHistoryByChapterUrl(p1OwnerId, "/owl/1") }!!.let { it.last_read?.time to it.time_read },
        )
        assertEquals(listOf("Later"), handler.awaitList { categoriesQueries.getCategoriesByMangaId(p1OwnerId) }.map { it.name })
        assertEquals(9.0, Injekt.get<GetTracks>().await(p1OwnerId).single().lastChapterRead, 0.001)
    }
}
