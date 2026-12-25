package dev.errnolink.tsuzuki.data.merge.edit

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import dev.errnolink.tsuzuki.data.merge.graph.GraphJson
import dev.errnolink.tsuzuki.data.merge.graph.GraphTitle
import dev.errnolink.tsuzuki.data.merge.graph.OriginKey
import dev.errnolink.tsuzuki.data.merge.graph.Role
import dev.errnolink.tsuzuki.data.merge.store.BackupReceipt
import dev.errnolink.tsuzuki.data.merge.store.Conversion
import dev.errnolink.tsuzuki.data.merge.store.FolderTokens
import dev.errnolink.tsuzuki.data.merge.store.MergeBackup
import dev.errnolink.tsuzuki.data.merge.store.MergeCovers
import dev.errnolink.tsuzuki.data.merge.store.MergeStore
import dev.errnolink.tsuzuki.data.merge.store.MergeStoreSwitch
import dev.errnolink.tsuzuki.extension.MutableTestPreferenceStore
import dev.errnolink.tsuzuki.sync.MergeEditGate
import dev.errnolink.tsuzuki.sync.MergeEditRefusal
import dev.errnolink.tsuzuki.sync.MergeFences
import dev.errnolink.tsuzuki.sync.NekoMergeExchange
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.create.creators.MangaBackupCreator
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import exh.source.MERGED_SOURCE_ID
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.data.AndroidDatabaseHandler
import tachiyomi.data.Chapters
import tachiyomi.data.Database
import tachiyomi.data.DateColumnAdapter
import tachiyomi.data.History
import tachiyomi.data.Mangas
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.StringListColumnAdapter
import tachiyomi.data.UpdateStrategyColumnAdapter
import tachiyomi.data.category.CategoryRepositoryImpl
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.data.manga.MangaMergeRepositoryImpl
import tachiyomi.data.manga.MangaMetadataRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.data.manga.MergeOriginRepositoryImpl
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.interactor.GetMergedChaptersByMangaId
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetConvertedMergeInfo
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetFlatMetadataById
import tachiyomi.domain.manga.interactor.GetMergedReferencesById
import tachiyomi.domain.manga.interactor.SetCustomMangaInfo
import tachiyomi.domain.manga.model.MergeOrigin
import tachiyomi.domain.manga.model.MergedMangaReference
import tachiyomi.domain.manga.repository.CustomMangaRepository
import tachiyomi.domain.merge.MergeUseSwitch
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.io.File
import java.util.Collections
import java.util.Date
import java.util.Properties

/**
 * Domain-level tests for Part 5 ([MergeEdit]) on real SQLite with `PRAGMA foreign_keys = ON`.
 * Covers attach (converted & plain -> converted, library state transfer, live-title refusal),
 * detach + re-attach, change main source, info source & per-origin settings, generation/fence/journal
 * updates, [MergeEditGate.refusal], crash/exception rollback, and backup projection compatibility.
 */
class MergeEditTest {

    private val previousInjekt = Injekt
    private val previousConvertedGen = NekoMergeExchange.convertedGeneration

    @TempDir
    lateinit var dir: File

    private lateinit var rawDriver: JdbcSqliteDriver
    private lateinit var recorder: RecordingSqlDriver
    private lateinit var db: Database
    private lateinit var handler: AndroidDatabaseHandler
    private lateinit var store: MergeStore
    private lateinit var backup: MergeBackup
    private lateinit var creator: MangaBackupCreator
    private lateinit var mangaRepo: MangaRepositoryImpl
    private lateinit var chapterRepo: ChapterRepositoryImpl
    private lateinit var mergeRepo: MangaMergeRepositoryImpl
    private lateinit var originRepo: MergeOriginRepositoryImpl
    private lateinit var getConvertedMergeInfo: GetConvertedMergeInfo
    private lateinit var getMergedChapters: GetMergedChaptersByMangaId
    private lateinit var fences: MergeFences
    private lateinit var edit: MergeEdit
    private lateinit var sourceManager: SourceManager

    private var gateSwitchOn: Boolean = false
    private var gateCaps: String = ""

    @BeforeEach
    fun setUp() {
        Injekt = InjektScope(DefaultRegistrar())
        val prefStore = MutableTestPreferenceStore()
        Injekt.addSingleton<PreferenceStore>(prefStore)
        Injekt.addSingleton(LibraryPreferences(prefStore))
        val customManga = mockk<CustomMangaRepository>()
        every { customManga.get(any()) } returns null
        every { customManga.set(any()) } returns Unit
        Injekt.addSingleton(GetCustomMangaInfo(customManga))

        sourceManager = mockk {
            every { isInitialized } returns MutableStateFlow(true)
            every { getAll() } returns emptyList()
            every { getStubSources() } returns emptyList()
            every { this@mockk.get(any()) } returns null
            every { getOrStub(any()) } answers { StubSource(firstArg(), "en", "Source ${firstArg<Long>()}") }
        }
        Injekt.addSingleton(sourceManager)

        rawDriver = JdbcSqliteDriver(
            "jdbc:sqlite:${File(dir, "merge-edit.db").absolutePath}",
            Properties().apply {
                put("journal_mode", "WAL")
                put("foreign_keys", "true")
            },
        )
        Database.Schema.create(rawDriver)
        recorder = RecordingSqlDriver(rawDriver)
        db = Database(
            recorder,
            Chapters.Adapter(MemoColumnAdapter),
            History.Adapter(DateColumnAdapter),
            Mangas.Adapter(StringListColumnAdapter, UpdateStrategyColumnAdapter, MemoColumnAdapter),
        )
        handler = AndroidDatabaseHandler(db, recorder, Dispatchers.IO)

        mangaRepo = MangaRepositoryImpl(handler)
        chapterRepo = ChapterRepositoryImpl(handler)
        mergeRepo = MangaMergeRepositoryImpl(handler)
        originRepo = MergeOriginRepositoryImpl(handler)

        val categories = GetCategories(CategoryRepositoryImpl(handler))
        val metadata = GetFlatMetadataById(MangaMetadataRepositoryImpl(handler))
        creator = MangaBackupCreator(handler, categories, sourceManager, GetCustomMangaInfo(customManga), metadata)
        val folderTokens = FolderTokens { src, title -> "src-$src" to "dir-$title" }
        store = MergeStore(
            handler = handler,
            creator = creator,
            getCategories = categories,
            setCustomMangaInfo = SetCustomMangaInfo(customManga),
            folders = folderTokens,
            covers = MergeCovers { File(dir, "cover-$it") },
        )
        backup = MergeBackup(handler, store, categories, folderTokens)
        fences = MergeFences(File(dir, "merge_fences"))
        gateSwitchOn = false
        gateCaps = ""
        edit = MergeEdit(
            handler = handler,
            creator = creator,
            folders = folderTokens,
            editGate = { MergeEditGate.refusal(switchOn = gateSwitchOn, cachedCaps = gateCaps) },
            fences = fences,
        )
        NekoMergeExchange.convertedGeneration = { key ->
            if (MergeUseSwitch.enabled) edit.generationForKey(key) else null
        }

        getConvertedMergeInfo = GetConvertedMergeInfo(originRepo)
        getMergedChapters = GetMergedChaptersByMangaId(
            chapterRepository = chapterRepo,
            getMergedReferencesById = GetMergedReferencesById(mergeRepo),
            mergeOriginRepository = originRepo,
        )
    }

    @AfterEach
    fun tearDown() {
        MergeUseSwitch.setEnabled(false)
        NekoMergeExchange.convertedGeneration = previousConvertedGen
        rawDriver.close()
        Injekt = previousInjekt
    }

    @Test
    fun `attach promotes ordinary title to converted and brings along all library state of candidate`() = runBlocking {
        val cat1 = insertCategory("Reading", 1L)
        val cat2 = insertCategory("Action", 2L)

        val alphaId = insertManga(SOURCE_ALPHA, "/alpha", "Alpha Title", favorite = true, dateAdded = 1000L)
        val alphaCh1 = insertChapter(alphaId, "/ch/1", "Ch 1", read = true, bookmark = false, lastPage = 10, number = 1.0, order = 0)
        insertHistory(alphaCh1, lastRead = 5000L, timeRead = 300L)
        db.merge_storeQueries.insertCategoryLink(alphaId, cat1)
        insertTrack(alphaId, syncId = 1L, remoteId = 101L, lastChapterRead = 1.0, status = 1L, remoteUrl = "https://mal/101")

        val betaId = insertManga(SOURCE_BETA, "/beta", "Beta Title", favorite = true, dateAdded = 2000L)
        val betaCh1 = insertChapter(betaId, "/ch/1", "Ch 1", read = false, bookmark = true, lastPage = 4, number = 1.0, order = 1)
        val betaCh2 = insertChapter(betaId, "/ch/2", "Ch 2", read = true, bookmark = false, lastPage = 12, number = 2.0, order = 0)
        insertHistory(betaCh1, lastRead = 7000L, timeRead = 420L)
        insertHistory(betaCh2, lastRead = 8000L, timeRead = 900L)
        db.merge_storeQueries.insertCategoryLink(betaId, cat2)
        // Same syncId=1 same target with further progress, plus a distinct syncId=2 tracker
        insertTrack(betaId, syncId = 1L, remoteId = 101L, lastChapterRead = 2.0, status = 1L, remoteUrl = "https://mal/101")
        insertTrack(betaId, syncId = 2L, remoteId = 202L, lastChapterRead = 2.0, status = 1L, remoteUrl = "https://al/202")

        MergeUseSwitch.withEnabled(true) {
            val result = edit.attach(alphaId, listOf(betaId))
            assertTrue(result is AttachResult.Success, "Expected attach success, got $result")
            val ok = result as AttachResult.Success
            assertEquals(alphaId, ok.ownerId)
            assertTrue(ok.changed)
            assertEquals(1L, ok.generation)

            // Candidate stops being an entry of its own; no 6969 parent created
            assertNull(db.mangasQueries.getMangaById(betaId).executeAsOneOrNull())
            assertTrue(db.mangasQueries.getAll().executeAsList().none { it.source == MERGED_SOURCE_ID })
            assertEquals(listOf(alphaId), db.mangasQueries.getFavorites().executeAsList().map { it._id })

            // Two active origins with folder tokens recorded
            val info = getConvertedMergeInfo.await(alphaId)!!
            assertEquals(2, info.activeOrigins.size)
            val alphaOrigin = info.activeOrigins.single { it.source == SOURCE_ALPHA }
            val betaOrigin = info.activeOrigins.single { it.source == SOURCE_BETA }
            assertTrue(alphaOrigin.isPrimary)
            assertFalse(betaOrigin.isPrimary)
            assertEquals("src-$SOURCE_ALPHA", alphaOrigin.sourceDir)
            assertEquals("dir-Alpha Title", alphaOrigin.titleDir)
            assertEquals("src-$SOURCE_BETA", betaOrigin.sourceDir)
            assertEquals("dir-Beta Title", betaOrigin.titleDir)

            // Chapters kept their exact IDs, read marks, places, bookmarks, and history (even with identical /ch/1 URL!)
            val chAlpha1 = db.chaptersQueries.getChapterById(alphaCh1).executeAsOne()
            val chBeta1 = db.chaptersQueries.getChapterById(betaCh1).executeAsOne()
            val chBeta2 = db.chaptersQueries.getChapterById(betaCh2).executeAsOne()
            assertEquals(alphaId, chAlpha1.manga_id)
            assertEquals(alphaOrigin.id, chAlpha1.origin_id)
            assertEquals(alphaId, chBeta1.manga_id)
            assertEquals(betaOrigin.id, chBeta1.origin_id)
            assertTrue(chBeta1.bookmark)
            assertEquals(4L, chBeta1.last_page_read)
            assertEquals(alphaId, chBeta2.manga_id)
            assertEquals(betaOrigin.id, chBeta2.origin_id)
            assertTrue(chBeta2.read)
            assertEquals(12L, chBeta2.last_page_read)

            val histories = db.merge_storeQueries.historyOfChapters(listOf(alphaCh1, betaCh1, betaCh2)).executeAsList()
                .associateBy { it.chapter_id }
            assertEquals(5000L to 300L, histories[alphaCh1]?.let { it.last_read to it.time_read })
            assertEquals(7000L to 420L, histories[betaCh1]?.let { it.last_read to it.time_read })
            assertEquals(8000L to 900L, histories[betaCh2]?.let { it.last_read to it.time_read })

            // Categories unioned onto owner
            val ownerCats = db.merge_storeQueries.categoryLinksOf(listOf(alphaId)) { _, c -> c }.executeAsList().toSet()
            assertEquals(setOf(cat1, cat2), ownerCats)

            // Trackers merged (syncId=1 raised to 2.0, syncId=2 moved onto owner) and parked
            val tracks = db.merge_storeQueries.tracksWithIdOf(alphaId).executeAsList().associateBy { it.sync_id }
            assertEquals(2.0, tracks[1L]?.last_chapter_read)
            assertEquals(202L, tracks[2L]?.remote_id)
            assertEquals(3, db.merge_storeQueries.parkedTrackersOf(alphaId).executeAsList().size)

            // Journal & fence updated
            val journal = db.merge_editQueries.journalByMangaId(alphaId).executeAsOne()
            assertEquals(1L, journal.generation)
            assertEquals(1L, fences.load()[OriginKey(SOURCE_ALPHA, "/alpha")]?.generation)
            val stored = GraphJson.decodeFromString(GraphTitle.serializer(), journal.title)
            assertEquals(OriginKey(SOURCE_ALPHA, "/alpha"), stored.owner)
            assertEquals(listOf(OriginKey(SOURCE_ALPHA, "/alpha"), OriginKey(SOURCE_BETA, "/beta")), stored.origins.map { it.key })

            // Compatible with MergeStore.title & MergeBackup.project (P6 synthesizes old shape cleanly)
            val ownerManga = mangaRepo.getMangaById(alphaId)
            val rawRecord = creator(listOf(ownerManga), BackupOptions()).single()
            val projected = backup.project(listOf(ownerManga), listOf(rawRecord))
            assertEquals(3, projected.size) // 2 real listings + 1 P6 parent
        }
    }

    @Test
    fun `attach to converted title adds third origin and refuses listing belonging to another live title`() = runBlocking {
        val ownerId = createConvertedTitle(SOURCE_ALPHA, "/alpha", SOURCE_BETA, "/beta", "Alpha", "Beta")
        val otherOwnerId = createConvertedTitle(SOURCE_GAMMA, "/gamma", SOURCE_DELTA, "/delta", "Gamma", "Delta")

        // A third standalone title attaches cleanly and bumps generation 1 -> 2
        val epsilonId = insertManga(SOURCE_EPSILON, "/epsilon", "Epsilon Title", favorite = true, dateAdded = 3000L)
        val epsCh = insertChapter(epsilonId, "/ch/10", "Ch 10", read = true, bookmark = true, lastPage = 9, number = 10.0, order = 0)
        insertHistory(epsCh, lastRead = 9999L, timeRead = 123L)

        MergeUseSwitch.withEnabled(true) {
            val attached = edit.attach(ownerId, listOf(epsilonId))
            assertTrue(attached is AttachResult.Success)
            assertEquals(2L, (attached as AttachResult.Success).generation)
            assertEquals(3, getConvertedMergeInfo.await(ownerId)!!.activeOrigins.size)
            assertEquals(2L, db.merge_editQueries.journalByMangaId(ownerId).executeAsOne().generation)
            assertEquals(2L, fences.load()[OriginKey(SOURCE_ALPHA, "/alpha")]?.generation)

            // Refuses attaching another live converted title's owner
            val refusedOwner = edit.attach(ownerId, listOf(otherOwnerId))
            assertTrue(refusedOwner is AttachResult.Refused, "Expected refusal for live converted title, got $refusedOwner")
            assertTrue((refusedOwner as AttachResult.Refused).reason.isNotBlank())

            // Refuses attaching a stray row whose (source, url) belongs to another live converted title's origin
            val duplicateDelta = insertManga(SOURCE_DELTA, "/delta", "Delta Clone", favorite = false, dateAdded = 0L)
            val refusedOrigin = edit.attach(ownerId, listOf(duplicateDelta))
            assertTrue(refusedOrigin is AttachResult.Refused, "Expected refusal for live origin key, got $refusedOrigin")
            assertTrue((refusedOrigin as AttachResult.Refused).reason.contains("Gamma", ignoreCase = true))

            // Refuses attaching a listing belonging to an active legacy 6969 merge
            val legacyParent = insertManga(MERGED_SOURCE_ID, "/legacy", "Legacy Merge", favorite = true, dateAdded = 4000L)
            val legacyChild = insertManga(9999L, "/legacy-child", "Legacy Child", favorite = false, dateAdded = 0L)
            db.merge_storeQueries.insertMergedRow(true, true, 0L, 0L, true, legacyParent, "/legacy", legacyChild, "/legacy-child", 9999L)
            val refusedLegacy = edit.attach(ownerId, listOf(legacyChild))
            assertTrue(refusedLegacy is AttachResult.Refused, "Expected refusal for active legacy merge child, got $refusedLegacy")

            // Generation did NOT bump on refused edits
            assertEquals(2L, db.merge_editQueries.journalByMangaId(ownerId).executeAsOne().generation)
            assertEquals(2L, fences.load()[OriginKey(SOURCE_ALPHA, "/alpha")]?.generation)
        }
    }

    @Test
    fun `detach sets role detached without deleting, restores ordinary title with chapters and history, and re-attach brings everything back`() =
        runBlocking {
            val ownerId = createConvertedTitle(SOURCE_ALPHA, "/alpha", SOURCE_BETA, "/beta")
            MergeUseSwitch.withEnabled(true) {
                val beforeInfo = getConvertedMergeInfo.await(ownerId)!!
                val betaOrigin = beforeInfo.activeOrigins.single { it.source == SOURCE_BETA }
                val betaChaptersBefore = db.merge_editQueries.chaptersByOrigin(ownerId, betaOrigin.id).executeAsList()
                assertEquals(2, betaChaptersBefore.size)
                val betaCh1Id = betaChaptersBefore.first()._id
                val betaCh2Id = betaChaptersBefore.last()._id
                insertHistory(betaCh1Id, lastRead = 6000L, timeRead = 250L)
                val ownerVersionBefore = db.mangasQueries.getMangaById(ownerId).executeAsOne().version

                // Detach Beta
                val detachRes = edit.detach(ownerId, betaOrigin.id)
                assertTrue(detachRes is DetachResult.Success, "Expected detach success, got $detachRes")
                val detached = detachRes as DetachResult.Success
                assertEquals(ownerId, detached.ownerId)
                assertEquals(1, detached.activeCount)
                assertEquals(2L, detached.generation)

                // Origin row is NOT deleted; its role is 'detached' and folder tokens survive
                val afterInfo = getConvertedMergeInfo.await(ownerId)!!
                assertEquals(1, afterInfo.activeOrigins.size)
                val detachedOriginRow = afterInfo.origins.single { it.id == betaOrigin.id }
                assertTrue(detachedOriginRow.isDetached)
                assertEquals("src-$SOURCE_BETA", detachedOriginRow.sourceDir)
                assertEquals("dir-Beta", detachedOriginRow.titleDir)

                // Journal & fence bumped once; journal records Beta as detached; owner marked changed
                val journalAfterDetach = db.merge_editQueries.journalByMangaId(ownerId).executeAsOne()
                assertEquals(2L, journalAfterDetach.generation)
                assertEquals(2L, fences.load()[OriginKey(SOURCE_ALPHA, "/alpha")]?.generation)
                val storedAfterDetach = GraphJson.decodeFromString(GraphTitle.serializer(), journalAfterDetach.title)
                assertEquals(Role.detached, storedAfterDetach.origins.single { it.key == OriginKey(SOURCE_BETA, "/beta") }.role)
                assertTrue(db.mangasQueries.getMangaById(ownerId).executeAsOne().version > ownerVersionBefore)

                // Beta is now an ordinary title again with its chapters, read marks, and history intact
                val ordinaryBeta = db.mangasQueries.getMangaById(detached.detachedMangaId).executeAsOne()
                assertEquals(SOURCE_BETA, ordinaryBeta.source)
                assertEquals("/beta", ordinaryBeta.url)
                val movedCh1 = db.chaptersQueries.getChapterById(betaCh1Id).executeAsOne()
                val movedCh2 = db.chaptersQueries.getChapterById(betaCh2Id).executeAsOne()
                assertEquals(detached.detachedMangaId, movedCh1.manga_id)
                assertNull(movedCh1.origin_id)
                assertEquals(detached.detachedMangaId, movedCh2.manga_id)
                assertNull(movedCh2.origin_id)
                val historyOnOrdinary = db.merge_storeQueries.historyOfChapters(listOf(betaCh1Id)).executeAsList().single()
                assertEquals(6000L, historyOnOrdinary.last_read)
                assertEquals(250L, historyOnOrdinary.time_read)

                // Cannot detach the last remaining active origin
                val alphaOrigin = afterInfo.activeOrigins.single()
                val refuseLast = edit.detach(ownerId, alphaOrigin.id)
                assertTrue(refuseLast is DetachResult.Refused)

                // Simulate reader progressing while detached (reading betaCh2 and adding history)
                rawDriver.execute(null, "UPDATE chapters SET read = 1, bookmark = 1, last_page_read = 17 WHERE _id = $betaCh2Id", 0)
                insertHistory(betaCh2Id, lastRead = 9500L, timeRead = 610L)

                // Re-attach Beta -> brings everything back into the same origin row, bumps generation 2 -> 3
                val reattachRes = edit.attach(ownerId, listOf(detached.detachedMangaId))
                assertTrue(reattachRes is AttachResult.Success, "Expected re-attach success, got $reattachRes")
                val reattached = reattachRes as AttachResult.Success
                assertEquals(3L, reattached.generation)
                assertEquals(listOf(betaOrigin.id), reattached.attachedOriginIds)

                // Ordinary row gone again; chapters & new reading progress & history are back on owner under betaOrigin
                assertNull(db.mangasQueries.getMangaById(detached.detachedMangaId).executeAsOneOrNull())
                val restoredInfo = getConvertedMergeInfo.await(ownerId)!!
                assertEquals(2, restoredInfo.activeOrigins.size)
                assertFalse(restoredInfo.originById(betaOrigin.id)!!.isDetached)
                val backCh1 = db.chaptersQueries.getChapterById(betaCh1Id).executeAsOne()
                val backCh2 = db.chaptersQueries.getChapterById(betaCh2Id).executeAsOne()
                assertEquals(ownerId, backCh1.manga_id)
                assertEquals(betaOrigin.id, backCh1.origin_id)
                assertEquals(ownerId, backCh2.manga_id)
                assertEquals(betaOrigin.id, backCh2.origin_id)
                assertTrue(backCh2.read)
                assertTrue(backCh2.bookmark)
                assertEquals(17L, backCh2.last_page_read)
                val backHist = db.merge_storeQueries.historyOfChapters(listOf(betaCh1Id, betaCh2Id)).executeAsList()
                    .associateBy { it.chapter_id }
                assertEquals(6000L to 250L, backHist[betaCh1Id]?.let { it.last_read to it.time_read })
                assertEquals(9500L to 610L, backHist[betaCh2Id]?.let { it.last_read to it.time_read })
                assertEquals(3L, fences.load()[OriginKey(SOURCE_ALPHA, "/alpha")]?.generation)
            }
        }

    @Test
    fun `a listing opened in Browse is taken in when it becomes the main source, one in the library is refused`() = runBlocking {
        for (byDetach in listOf(false, true)) {
            val (alpha, beta) = if (byDetach) "/alpha2" to "/beta2" else "/alpha" to "/beta"
            val ownerId = createConvertedTitle(SOURCE_ALPHA, alpha, SOURCE_BETA, beta)
            val browsed = insertManga(SOURCE_BETA, beta, "Beta", favorite = false, dateAdded = 0L)
            val again = insertChapter(browsed, "/ch/2", "Ch 2", read = true, bookmark = false, lastPage = 0, number = 2.0, order = 1)
            insertHistory(again, lastRead = 9000L, timeRead = 50L)
            insertChapter(browsed, "/ch/4", "Ch 4", read = true, bookmark = false, lastPage = 0, number = 4.0, order = 0)
            MergeUseSwitch.withEnabled(true) {
                val info = getConvertedMergeInfo.await(ownerId)!!
                val alphaId = info.activeOrigins.single { it.source == SOURCE_ALPHA }.id
                val betaId = info.activeOrigins.single { it.source == SOURCE_BETA }.id
                suspend fun move() = if (byDetach) edit.detach(ownerId, alphaId) is DetachResult.Success else edit.changeMainSource(ownerId, betaId) is ChangeMainSourceResult.Success

                rawDriver.execute(null, "UPDATE mangas SET favorite = 1 WHERE _id = $browsed", 0)
                val before = dbSnapshot(ownerId)
                assertFalse(move(), "it is a title of its own in the library")
                assertEquals(before, dbSnapshot(ownerId))
                rawDriver.execute(null, "UPDATE mangas SET favorite = 0 WHERE _id = $browsed", 0)

                assertTrue(move())
                assertEquals(listOf(ownerId), db.mangasQueries.getAll().executeAsList().filter { it.source == SOURCE_BETA && it.url == beta }.map { it._id })
                val beta2 = db.merge_editQueries.chaptersByOrigin(ownerId, betaId).executeAsList()
                assertEquals(listOf("/ch/2", "/ch/3", "/ch/4"), beta2.map { it.url }.sorted())
                val second = beta2.single { it.url == "/ch/2" }
                assertTrue(second.read && second.bookmark, "read in Browse, bookmarked in the title")
                assertEquals(9000L, db.merge_storeQueries.historyOfChapters(listOf(second._id)).executeAsList().single().last_read)
                assertTrue(beta2.single { it.url == "/ch/4" }.read)
            }
        }
    }

    @Test
    fun `multiple twins refuse changeMainSource and primary detach when any higher-id twin is favorite, converted, or in any legacy merge`() =
        runBlocking {
            val catId = insertCategory("KeepCat", 1L)
            val ownerId = createConvertedTitle(SOURCE_ALPHA, "/alpha-multi", SOURCE_BETA, "/beta-multi")
            // Lower-_id browsed twin (non-favorite) + higher-_id LIVE favorite twin with same (source, url)
            val browsedTwin = insertManga(SOURCE_BETA, "/beta-multi", "Beta Browsed", favorite = false, dateAdded = 0L)
            val favoriteTwin = insertManga(SOURCE_BETA, "/beta-multi", "Beta Live Favorite", favorite = true, dateAdded = 5000L)
            db.merge_storeQueries.insertCategoryLink(favoriteTwin, catId)
            insertTrack(favoriteTwin, syncId = 1L, remoteId = 909L, lastChapterRead = 5.0, status = 1L, remoteUrl = "https://mal/909")

            MergeUseSwitch.withEnabled(true) {
                val info = getConvertedMergeInfo.await(ownerId)!!
                val alphaOriginId = info.activeOrigins.single { it.source == SOURCE_ALPHA }.id
                val betaOriginId = info.activeOrigins.single { it.source == SOURCE_BETA }.id

                val changeResult = edit.changeMainSource(ownerId, betaOriginId)
                assertTrue(changeResult is ChangeMainSourceResult.Refused, "Expected refusal with live favorite higher-id twin, got $changeResult")
                assertNotNull(db.mangasQueries.getMangaById(favoriteTwin).executeAsOneOrNull(), "Higher-id favorite twin must not be deleted")
                assertTrue(db.mangasQueries.getMangaById(favoriteTwin).executeAsOne().favorite)
                assertEquals(1, db.merge_storeQueries.tracksWithIdOf(favoriteTwin).executeAsList().size)
                assertEquals(listOf(catId), db.merge_storeQueries.categoryLinksOf(listOf(favoriteTwin)) { _, c -> c }.executeAsList())

                val detachResult = edit.detach(ownerId, alphaOriginId)
                assertTrue(detachResult is DetachResult.Refused, "Expected primary detach refusal with live favorite higher-id twin, got $detachResult")
                assertNotNull(db.mangasQueries.getMangaById(favoriteTwin).executeAsOneOrNull(), "Higher-id favorite twin must survive detach attempt")

                // Unfavorite favoriteTwin, instead attach it to an UNFAVORITED legacy 6969 parent: must still refuse!
                rawDriver.execute(null, "UPDATE mangas SET favorite = 0 WHERE _id = $favoriteTwin", 0)
                val legacyParent = insertManga(MERGED_SOURCE_ID, "/legacy-unfav", "Old Unfav Merge", favorite = false, dateAdded = 0L)
                db.mergedQueries.insert(
                    infoManga = true, getChapterUpdates = true, chapterSortMode = 0L, chapterPriority = 0L,
                    downloadChapters = true, mergeId = legacyParent, mergeUrl = "/legacy-unfav",
                    mangaId = favoriteTwin, mangaUrl = "/beta-multi", mangaSource = SOURCE_BETA,
                )
                val legacyRefused = edit.changeMainSource(ownerId, betaOriginId)
                assertTrue(legacyRefused is ChangeMainSourceResult.Refused, "Expected refusal when twin is in an unfavorited legacy merge, got $legacyRefused")
                assertNotNull(db.mangasQueries.getMangaById(favoriteTwin).executeAsOneOrNull())
                assertNotNull(db.mangasQueries.getMangaById(browsedTwin).executeAsOneOrNull())
            }
        }

    @Test
    fun `takeInTwins preserves trackers, categories, and excluded scanlators on non-favorite browsed twin`() =
        runBlocking {
            val catId = insertCategory("TwinCat", 3L)
            val ownerId = createConvertedTitle(SOURCE_ALPHA, "/alpha-twin-meta", SOURCE_BETA, "/beta-twin-meta")
            val browsedTwin = insertManga(SOURCE_BETA, "/beta-twin-meta", "Beta Browsed", favorite = false, dateAdded = 0L)
            db.merge_storeQueries.insertCategoryLink(browsedTwin, catId)
            db.excluded_scanlatorsQueries.insert(browsedTwin, "BlockedGroup")
            insertTrack(browsedTwin, syncId = 2L, remoteId = 777L, lastChapterRead = 9.0, status = 1L, remoteUrl = "https://al/777")

            MergeUseSwitch.withEnabled(true) {
                val info = getConvertedMergeInfo.await(ownerId)!!
                val betaOriginId = info.activeOrigins.single { it.source == SOURCE_BETA }.id

                val result = edit.changeMainSource(ownerId, betaOriginId)
                assertTrue(result is ChangeMainSourceResult.Success, "Expected success taking in non-favorite twin, got $result")
                assertNull(db.mangasQueries.getMangaById(browsedTwin).executeAsOneOrNull())
                assertTrue(
                    db.merge_storeQueries.tracksWithIdOf(ownerId).executeAsList().any { it.sync_id == 2L && it.remote_id == 777L },
                    "Tracker on browsed twin must be moved onto owner",
                )
                assertTrue(
                    catId in db.merge_storeQueries.categoryLinksOf(listOf(ownerId)) { _, c -> c }.executeAsList(),
                    "Category on browsed twin must be preserved on owner",
                )
                assertTrue(
                    "BlockedGroup" in db.excluded_scanlatorsQueries.getExcludedScanlatorsByMangaId(ownerId).executeAsList(),
                    "Excluded scanlator on browsed twin must be preserved on owner",
                )
            }
        }

    @Test
    fun `change main source and update info source and per-origin settings update DB, journal and generation properly`() =
        runBlocking {
            val ownerId = createConvertedTitle(SOURCE_ALPHA, "/alpha", SOURCE_BETA, "/beta")
            MergeUseSwitch.withEnabled(true) {
                val info0 = getConvertedMergeInfo.await(ownerId)!!
                val alphaOrigin = info0.activeOrigins.single { it.source == SOURCE_ALPHA }
                val betaOrigin = info0.activeOrigins.single { it.source == SOURCE_BETA }

                // 1. Update info source to Beta, sortMode to PRIORITY, flip order/priority & per-origin update/download
                val settingsRes = edit.updateSettings(
                    ownerId = ownerId,
                    sortMode = MergedMangaReference.CHAPTER_SORT_PRIORITY,
                    infoOriginId = betaOrigin.id,
                    originSettings = listOf(
                        OriginSettingUpdate(betaOrigin.id, priority = 0, update = false, download = false),
                        OriginSettingUpdate(alphaOrigin.id, priority = 1, update = true, download = false),
                    ),
                )
                assertTrue(settingsRes is UpdateSettingsResult.Success)
                val info1 = getConvertedMergeInfo.await(ownerId)!!
                assertEquals(MergedMangaReference.CHAPTER_SORT_PRIORITY, info1.sortMode)
                assertTrue(info1.isInfoOrigin(info1.originById(betaOrigin.id)!!))
                assertEquals(0, info1.originById(betaOrigin.id)!!.priority)
                assertFalse(info1.originById(betaOrigin.id)!!.update)
                assertFalse(info1.originById(betaOrigin.id)!!.download)
                assertEquals(1, info1.originById(alphaOrigin.id)!!.priority)
                assertTrue(info1.originById(alphaOrigin.id)!!.update)
                assertFalse(info1.originById(alphaOrigin.id)!!.download)
                // Settings are NOT a topology change: generation stays 1
                assertEquals(1L, db.merge_editQueries.journalByMangaId(ownerId).executeAsOne().generation)
                // Dedupe priority now favors Beta over Alpha on overlapping Ch 2
                val deduped = getMergedChapters.await(ownerId, dedupe = true, applyFilter = true)
                assertEquals(betaOrigin.id, deduped.first { it.chapterNumber == 2.0 }.originId)

                // 2. Change main source (primary origin) from Alpha -> Beta: bumps generation 1 -> 2
                val mainRes = edit.changeMainSource(ownerId, betaOrigin.id)
                assertTrue(mainRes is ChangeMainSourceResult.Success, "Expected changeMainSource success, got $mainRes")
                val mainOk = mainRes as ChangeMainSourceResult.Success
                assertEquals(2L, mainOk.generation)

                val ownerAfter = db.mangasQueries.getMangaById(ownerId).executeAsOne()
                assertEquals(SOURCE_BETA, ownerAfter.source)
                assertEquals("/beta", ownerAfter.url)
                val info2 = getConvertedMergeInfo.await(ownerId)!!
                assertTrue(info2.originById(betaOrigin.id)!!.isPrimary)
                assertFalse(info2.originById(alphaOrigin.id)!!.isPrimary)
                val journal2 = db.merge_editQueries.journalByMangaId(ownerId).executeAsOne()
                assertEquals(2L, journal2.generation)
                val stored2 = GraphJson.decodeFromString(GraphTitle.serializer(), journal2.title)
                assertEquals(OriginKey(SOURCE_BETA, "/beta"), stored2.owner)
                assertEquals(OriginKey(SOURCE_BETA, "/beta"), stored2.origins.first().key)
                assertEquals(Role.primary, stored2.origins.first().role)
                assertEquals(2L, fences.load()[OriginKey(SOURCE_BETA, "/beta")]?.generation)
            }
        }

    @Test
    fun `detaching the current primary origin promotes a surviving origin and preserves all reading and history`() =
        runBlocking {
            val ownerId = createConvertedTitle(SOURCE_ALPHA, "/alpha", SOURCE_BETA, "/beta")
            MergeUseSwitch.withEnabled(true) {
                val info0 = getConvertedMergeInfo.await(ownerId)!!
                val alphaOrigin = info0.activeOrigins.single { it.source == SOURCE_ALPHA }
                val betaOrigin = info0.activeOrigins.single { it.source == SOURCE_BETA }
                val alphaCh1Id = db.merge_editQueries.chaptersByOrigin(ownerId, alphaOrigin.id).executeAsList()
                    .first { it.url == "/ch/1" }._id
                insertHistory(alphaCh1Id, lastRead = 7777L, timeRead = 333L)

                val res = edit.detach(ownerId, alphaOrigin.id)
                assertTrue(res is DetachResult.Success, "Expected primary detach success, got $res")
                val ok = res as DetachResult.Success
                assertEquals(1, ok.activeCount)
                assertEquals(2L, ok.generation)

                // Beta was promoted to primary on ownerId
                val ownerRow = db.mangasQueries.getMangaById(ownerId).executeAsOne()
                assertEquals(SOURCE_BETA, ownerRow.source)
                assertEquals("/beta", ownerRow.url)
                val info1 = getConvertedMergeInfo.await(ownerId)!!
                assertTrue(info1.originById(betaOrigin.id)!!.isPrimary)
                assertTrue(info1.originById(alphaOrigin.id)!!.isDetached)

                // Alpha became an ordinary title with its chapters and history preserved
                val ordinaryAlpha = db.mangasQueries.getMangaById(ok.detachedMangaId).executeAsOne()
                assertEquals(SOURCE_ALPHA, ordinaryAlpha.source)
                assertEquals("/alpha", ordinaryAlpha.url)
                val movedCh1 = db.chaptersQueries.getChapterById(alphaCh1Id).executeAsOne()
                assertEquals(ok.detachedMangaId, movedCh1.manga_id)
                assertNull(movedCh1.origin_id)
                assertTrue(movedCh1.read)
                val hist = db.merge_storeQueries.historyOfChapters(listOf(alphaCh1Id)).executeAsList().single()
                assertEquals(7777L, hist.last_read)
                assertEquals(333L, hist.time_read)
                assertEquals(2L, fences.load()[OriginKey(SOURCE_BETA, "/beta")]?.generation)
            }
        }

    @Test
    fun `MergeEditGate refusal blocks attach, detach and changeMainSource with user-facing reason and zero writes`() =
        runBlocking {
            val ownerId = createConvertedTitle(SOURCE_ALPHA, "/alpha", SOURCE_BETA, "/beta")
            val gammaId = insertManga(SOURCE_GAMMA, "/gamma", "Gamma", favorite = true, dateAdded = 3000L)

            MergeUseSwitch.withEnabled(true) {
                val betaOrigin = getConvertedMergeInfo.await(ownerId)!!.activeOrigins.single { it.source == SOURCE_BETA }

                // Simulate old paired partner (switch on, cachedCaps lacks neko-merge-1)
                gateSwitchOn = true
                gateCaps = "chapter-delta"

                val attachRefused = edit.attach(ownerId, listOf(gammaId))
                assertTrue(attachRefused is AttachResult.Refused)
                assertEquals(MergeEditRefusal.PARTNER_OLD.reason, (attachRefused as AttachResult.Refused).reason)

                val detachRefused = edit.detach(ownerId, betaOrigin.id)
                assertTrue(detachRefused is DetachResult.Refused)
                assertEquals(MergeEditRefusal.PARTNER_OLD.reason, (detachRefused as DetachResult.Refused).reason)

                val mainRefused = edit.changeMainSource(ownerId, betaOrigin.id)
                assertTrue(mainRefused is ChangeMainSourceResult.Refused)
                assertEquals(MergeEditRefusal.PARTNER_OLD.reason, (mainRefused as ChangeMainSourceResult.Refused).reason)

                // Nothing changed in DB or fences
                assertNotNull(db.mangasQueries.getMangaById(gammaId).executeAsOneOrNull())
                assertEquals(2, getConvertedMergeInfo.await(ownerId)!!.activeOrigins.size)
                assertEquals(1L, db.merge_editQueries.journalByMangaId(ownerId).executeAsOne().generation)
                assertTrue(fences.load().isEmpty())

                // Once partner announces neko-merge-1, edits proceed!
                gateCaps = "chapter-delta,neko-merge-1"
                val attachAllowed = edit.attach(ownerId, listOf(gammaId))
                assertTrue(attachAllowed is AttachResult.Success)
                assertEquals(3, getConvertedMergeInfo.await(ownerId)!!.activeOrigins.size)
            }
        }

    @Test
    fun `crash or exception mid-operation rolls back attach, detach, changeMainSource and updateSettings completely`() =
        runBlocking {
            val ownerId = createConvertedTitle(SOURCE_ALPHA, "/alpha", SOURCE_BETA, "/beta")
            val gammaId = insertManga(SOURCE_GAMMA, "/gamma", "Gamma", favorite = true, dateAdded = 5000L)
            val gammaCh = insertChapter(gammaId, "/ch/9", "Ch 9", read = true, bookmark = false, lastPage = 3, number = 9.0, order = 0)
            insertHistory(gammaCh, lastRead = 4000L, timeRead = 100L)

            MergeUseSwitch.withEnabled(true) {
                val betaOrigin = getConvertedMergeInfo.await(ownerId)!!.activeOrigins.single { it.source == SOURCE_BETA }
                val snapshotBefore = dbSnapshot(ownerId)

                for (stage in listOf(MergeEdit.STAGE_PREPARE, MergeEdit.STAGE_CHAPTERS, MergeEdit.STAGE_MEMBERSHIP, MergeEdit.STAGE_JOURNAL)) {
                    val attachErr = runCatching { edit.attach(ownerId, listOf(gammaId), stopAfterStage = stage) }.exceptionOrNull()
                    assertTrue(attachErr is StoppedAfterEditStage, "attach stage $stage should throw")
                    assertEquals(snapshotBefore, dbSnapshot(ownerId), "attach rollback failed at stage $stage")
                    assertNotNull(db.mangasQueries.getMangaById(gammaId).executeAsOneOrNull())
                    assertEquals(gammaId, db.chaptersQueries.getChapterById(gammaCh).executeAsOne().manga_id)
                    assertTrue(fences.load().isEmpty())

                    val detachErr = runCatching { edit.detach(ownerId, betaOrigin.id, stopAfterStage = stage) }.exceptionOrNull()
                    assertTrue(detachErr is StoppedAfterEditStage, "detach stage $stage should throw")
                    assertEquals(snapshotBefore, dbSnapshot(ownerId), "detach rollback failed at stage $stage")
                    assertTrue(fences.load().isEmpty())

                    val mainErr = runCatching { edit.changeMainSource(ownerId, betaOrigin.id, stopAfterStage = stage) }.exceptionOrNull()
                    assertTrue(mainErr is StoppedAfterEditStage, "changeMainSource stage $stage should throw")
                    assertEquals(snapshotBefore, dbSnapshot(ownerId), "changeMainSource rollback failed at stage $stage")
                    assertTrue(fences.load().isEmpty())

                    val settingsErr = runCatching {
                        edit.updateSettings(
                            ownerId,
                            MergedMangaReference.CHAPTER_SORT_MOST_CHAPTERS,
                            betaOrigin.id,
                            listOf(OriginSettingUpdate(betaOrigin.id, 0, update = false, download = false)),
                            stopAfterStage = stage,
                        )
                    }.exceptionOrNull()
                    assertTrue(settingsErr is StoppedAfterEditStage, "updateSettings stage $stage should throw")
                    assertEquals(snapshotBefore, dbSnapshot(ownerId), "updateSettings rollback failed at stage $stage")
                }
            }
        }

    // ---- helpers -------------------------------------------------------------------------------

    private data class Snapshot(
        val ownerSource: Long,
        val ownerUrl: String,
        val mangaCount: Int,
        val origins: List<String>,
        val chapters: List<String>,
        val journalGen: Long,
        val journalTitle: String,
    )

    private fun dbSnapshot(ownerId: Long): Snapshot {
        val owner = db.mangasQueries.getMangaById(ownerId).executeAsOne()
        val journal = db.merge_editQueries.journalByMangaId(ownerId).executeAsOne()
        return Snapshot(
            ownerSource = owner.source,
            ownerUrl = owner.url,
            mangaCount = db.mangasQueries.getAll().executeAsList().size,
            origins = db.merge_storeQueries.originsOf(ownerId).executeAsList()
                .map { "${it._id}:${it.source}:${it.url}:${it.role}:${it.priority}:${it.update}:${it.download}" },
            chapters = db.merge_storeQueries.chapterRows(ownerId).executeAsList()
                .map { "${it._id}:${it.origin_id}:${it.url}:${it.read}:${it.last_page_read}:${it.bookmark}" },
            journalGen = journal.generation,
            journalTitle = journal.title,
        )
    }

    private suspend fun createConvertedTitle(
        srcA: Long,
        urlA: String,
        srcB: Long,
        urlB: String,
        titleA: String = "Alpha",
        titleB: String = "Beta",
    ): Long {
        val parentId = handler.await(inTransaction = true) {
            val pId = insertMangaRow(MERGED_SOURCE_ID, urlA, titleA, favorite = true, dateAdded = 1000L)
            val aId = insertMangaRow(srcA, urlA, titleA, favorite = false, dateAdded = 1000L)
            val bId = insertMangaRow(srcB, urlB, titleB, favorite = false, dateAdded = 1000L)
            merge_storeQueries.insertMergedRow(false, false, 1L, -1L, false, pId, urlA, pId, urlA, MERGED_SOURCE_ID)
            merge_storeQueries.insertMergedRow(true, true, 0L, 0L, true, pId, urlA, aId, urlA, srcA)
            merge_storeQueries.insertMergedRow(false, true, 0L, 1L, true, pId, urlA, bId, urlB, srcB)

            insertChapterRow(aId, "/ch/1", "Ch 1", read = true, bookmark = false, lastPage = 5, number = 1.0, order = 1)
            insertChapterRow(aId, "/ch/2", "Ch 2", read = false, bookmark = false, lastPage = 0, number = 2.0, order = 0)
            insertChapterRow(bId, "/ch/2", "Ch 2", read = false, bookmark = true, lastPage = 2, number = 2.0, order = 1)
            insertChapterRow(bId, "/ch/3", "Ch 3", read = false, bookmark = false, lastPage = 0, number = 3.0, order = 0)
            pId
        }

        val conv = store.convert(parentId, BackupReceipt("b", verified = true, dbGeneration = 1L))
        assertTrue(conv is Conversion.Converted, "Expected conversion success, got $conv")
        return (conv as Conversion.Converted).ownerId
    }

    private suspend fun insertCategory(name: String, order: Long): Long = handler.await(inTransaction = true) {
        categoriesQueries.insert(name, order, 0L, 0L)
        merge_storeQueries.lastRowId().executeAsOne()
    }

    private suspend fun insertManga(source: Long, url: String, title: String, favorite: Boolean, dateAdded: Long): Long =
        handler.await(inTransaction = true) {
            insertMangaRow(source, url, title, favorite, dateAdded)
        }

    private fun Database.insertMangaRow(source: Long, url: String, title: String, favorite: Boolean, dateAdded: Long): Long {
        merge_storeQueries.insertMangaRow(
            source = source, url = url, artist = "Artist", author = "Author", description = "Desc $title",
            genre = listOf("Action"), title = title, status = 1L, thumbnailUrl = "https://img.test/$source.jpg",
            favorite = favorite, lastUpdate = 0L, nextUpdate = 0L, initialized = true, viewer = 0L,
            chapterFlags = 0L, coverLastModified = 0L, dateAdded = dateAdded, filteredScanlators = null,
            updateStrategy = UpdateStrategy.ALWAYS_UPDATE, calculateInterval = 0L, lastModifiedAt = 1000L,
            favoriteModifiedAt = 1000L, version = 1L, isSyncing = 0L, notes = "", memo = JsonObject(emptyMap()),
        )
        return merge_storeQueries.lastRowId().executeAsOne()
    }

    private suspend fun insertChapter(
        mangaId: Long,
        url: String,
        name: String,
        read: Boolean,
        bookmark: Boolean,
        lastPage: Long,
        number: Double,
        order: Long,
    ): Long = handler.await(inTransaction = true) {
        insertChapterRow(mangaId, url, name, read, bookmark, lastPage, number, order)
    }

    private fun Database.insertChapterRow(
        mangaId: Long,
        url: String,
        name: String,
        read: Boolean,
        bookmark: Boolean,
        lastPage: Long,
        number: Double,
        order: Long,
    ): Long {
        merge_storeQueries.insertChapterRow(
            mangaId = mangaId, originId = null, url = url, name = name, scanlator = "Scan",
            read = read, bookmark = bookmark, lastPageRead = lastPage, chapterNumber = number,
            sourceOrder = order, dateFetch = 10_000L + order, dateUpload = (number * 1000).toLong(),
            lastModifiedAt = 1000L, version = 1L, isSyncing = 0L, memo = JsonObject(emptyMap()),
        )
        return merge_storeQueries.lastRowId().executeAsOne()
    }

    private fun insertHistory(chapterId: Long, lastRead: Long, timeRead: Long) {
        db.merge_storeQueries.upsertHistoryMax(chapterId, Date(lastRead), timeRead)
    }

    private fun insertTrack(
        mangaId: Long,
        syncId: Long,
        remoteId: Long,
        lastChapterRead: Double,
        status: Long,
        remoteUrl: String,
    ) {
        db.merge_storeQueries.insertTrackRow(
            mangaId = mangaId, syncId = syncId, remoteId = remoteId, libraryId = null, title = "Track $remoteId",
            lastChapterRead = lastChapterRead, totalChapters = 10L, status = status, score = 0.0,
            remoteUrl = remoteUrl, startDate = 0L, finishDate = 0L, private = false,
        )
    }

    private class RecordingSqlDriver(private val delegate: SqlDriver) : SqlDriver by delegate {
        private val log = Collections.synchronizedList(mutableListOf<String>())
        val statements: List<String> get() = synchronized(log) { log.toList() }
        fun clear() = synchronized(log) { log.clear() }

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            log += sql
            return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
        }

        override fun execute(
            identifier: Int?,
            sql: String,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<Long> {
            log += sql
            return delegate.execute(identifier, sql, parameters, binders)
        }
    }

    companion object {
        private const val SOURCE_ALPHA = 1001L
        private const val SOURCE_BETA = 2002L
        private const val SOURCE_GAMMA = 3003L
        private const val SOURCE_DELTA = 4004L
        private const val SOURCE_EPSILON = 5005L
    }
}
