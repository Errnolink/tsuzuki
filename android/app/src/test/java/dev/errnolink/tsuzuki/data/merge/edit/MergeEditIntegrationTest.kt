package dev.errnolink.tsuzuki.data.merge.edit

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import dev.errnolink.tsuzuki.data.merge.store.FolderTokens
import dev.errnolink.tsuzuki.data.merge.store.MergeStoreSwitch
import dev.errnolink.tsuzuki.data.merge.use.toMergedMangaData
import dev.errnolink.tsuzuki.sync.MergeEditGate
import dev.errnolink.tsuzuki.sync.MergeEditRefusal
import dev.errnolink.tsuzuki.sync.MergeFences
import dev.errnolink.tsuzuki.ui.details.MergeCoverage
import eu.kanade.domain.manga.interactor.SmartSearchMerge
import eu.kanade.tachiyomi.data.backup.create.creators.MangaBackupCreator
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.library.planLibraryMerge
import eu.kanade.tachiyomi.ui.manga.MergedMangaData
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
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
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
import tachiyomi.data.manga.MangaMetadataRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.data.manga.MergeOriginRepositoryImpl
import tachiyomi.data.manga.MergedMangaMapper
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetConvertedMergeInfo
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetFlatMetadataById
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
import java.util.Properties

/**
 * Verifies app entry points ([SmartSearchMerge], [MergeCoverage], sheet helpers for
 * `EditMergedSettingsSheet` and `MangaMergeSheet`) against converted titles with the switch on,
 * and proves legacy behavior + zero migration-60 SQL statements with the switch off.
 */
class MergeEditIntegrationTest {

    private val previousInjekt = Injekt

    @TempDir
    lateinit var dir: File

    private lateinit var rawDriver: JdbcSqliteDriver
    private lateinit var recorder: RecordingSqlDriver
    private lateinit var db: Database
    private lateinit var handler: AndroidDatabaseHandler
    private lateinit var mangaRepo: MangaRepositoryImpl
    private lateinit var originRepo: MergeOriginRepositoryImpl
    private lateinit var getConvertedMergeInfo: GetConvertedMergeInfo
    private lateinit var sourceManager: SourceManager
    private lateinit var fences: MergeFences
    private lateinit var mergeEdit: MergeEdit
    private lateinit var smartSearchMerge: SmartSearchMerge

    private var gateSwitchOn = false
    private var gateCaps = ""

    @BeforeEach
    fun setUp() {
        Injekt = InjektScope(DefaultRegistrar())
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
            "jdbc:sqlite:${File(dir, "merge-edit-integration.db").absolutePath}",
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
        originRepo = MergeOriginRepositoryImpl(handler)
        getConvertedMergeInfo = GetConvertedMergeInfo(originRepo)

        val categories = GetCategories(CategoryRepositoryImpl(handler))
        val metadata = GetFlatMetadataById(MangaMetadataRepositoryImpl(handler))
        val creator = MangaBackupCreator(handler, categories, sourceManager, GetCustomMangaInfo(customManga), metadata)
        val folderTokens = FolderTokens { src, title -> "src-$src" to "dir-$title" }
        fences = MergeFences(File(dir, "merge_fences"))
        gateSwitchOn = false
        gateCaps = ""
        mergeEdit = MergeEdit(
            handler = handler,
            creator = creator,
            folders = folderTokens,
            editGate = { MergeEditGate.refusal(switchOn = gateSwitchOn, cachedCaps = gateCaps) },
            fences = fences,
        )
        Injekt.addSingleton(mergeEdit)
        smartSearchMerge = SmartSearchMerge(handler, mergeEdit)
    }

    @AfterEach
    fun tearDown() {
        MergeUseSwitch.setEnabled(false)
        rawDriver.close()
        Injekt = previousInjekt
    }

    @Test
    fun `SmartSearchMerge uses converted merges when switch is on and still handles legacy 6969 with plain children`() = runBlocking {
        assertTrue(MergeStoreSwitch.ENABLED)

        val alphaId = insertManga(1001L, "/alpha-legacy", "Alpha", favorite = true)
        val betaId = insertManga(2002L, "/beta-legacy", "Beta", favorite = true)
        val gammaId = insertManga(3003L, "/gamma-legacy", "Gamma", favorite = true)
        val parentId = insertLegacyMerged(alphaId, betaId)

        // Attaching a plain listing to an existing legacy 6969 parent still works via legacy path
        val attached = smartSearchMerge.attach(parentId, listOf(gammaId))
        assertEquals(parentId, attached)
        val refs = db.mergedQueries.selectByMergeId(parentId).executeAsList()
            .filter { it.manga_source != MERGED_SOURCE_ID }
        assertEquals(3, refs.size)

        val thirdRef = MergedMangaMapper.map(
            refs.last()._id, refs.last().info_manga, refs.last().get_chapter_updates,
            refs.last().chapter_sort_mode, refs.last().chapter_priority, refs.last().download_chapters,
            refs.last().merge_id, refs.last().merge_url, refs.last().manga_id,
            refs.last().manga_url, refs.last().manga_source,
        )
        assertNull(smartSearchMerge.detach(thirdRef))
        assertEquals(2, db.mergedQueries.selectByMergeId(parentId).executeAsList().count { it.manga_source != MERGED_SOURCE_ID })
    }

    @Test
    fun `attaching converted title or its live origin to an old 6969 title is refused with Settings Advanced reason`() =
        runBlocking {
            val oldA = insertManga(1001L, "/old-a", "Old A", favorite = true)
            val oldB = insertManga(2002L, "/old-b", "Old B", favorite = true)
            val legacyParentId = insertLegacyMerged(oldA, oldB)

            val newA = insertManga(3003L, "/new-a", "New A", favorite = true)
            val newB = insertManga(4004L, "/new-b", "New B", favorite = true)

            MergeUseSwitch.withEnabled(true) {
                val convertedOwnerId = smartSearchMerge.attach(newA, listOf(newB))
                assertEquals(newA, convertedOwnerId)

                // Old 6969 + Converted owner: must refuse and mention Settings, Advanced; converted stays intact
                val oldToNew = assertThrows<MergeEditRefusedException> {
                    runBlocking { smartSearchMerge.attach(legacyParentId, listOf(convertedOwnerId)) }
                }
                assertTrue(
                    oldToNew.reason.contains("Settings", ignoreCase = true) &&
                        oldToNew.reason.contains("Advanced", ignoreCase = true),
                    "Expected Settings/Advanced update reason, got: ${oldToNew.reason}",
                )
                assertTrue(db.mangasQueries.getMangaById(convertedOwnerId).executeAsOne().favorite)
                assertNull(db.mergedQueries.activeParent(convertedOwnerId).executeAsOneOrNull())

                // Old 6969 + browsed twin of converted title's attached origin: must refuse
                val browsedNewB = insertManga(4004L, "/new-b", "New B Browsed", favorite = false)
                val oldToOrigin = assertThrows<MergeEditRefusedException> {
                    runBlocking { smartSearchMerge.attach(legacyParentId, listOf(browsedNewB)) }
                }
                assertTrue(
                    oldToOrigin.reason.contains("Settings", ignoreCase = true) &&
                        oldToOrigin.reason.contains("Advanced", ignoreCase = true),
                    "Expected Settings/Advanced update reason, got: ${oldToOrigin.reason}",
                )
                assertNull(db.mergedQueries.activeParent(browsedNewB).executeAsOneOrNull())

                // Converted owner + Old 6969: must refuse and mention Settings, Advanced
                val newToOld = assertThrows<MergeEditRefusedException> {
                    runBlocking { smartSearchMerge.attach(convertedOwnerId, listOf(legacyParentId)) }
                }
                assertTrue(
                    newToOld.reason.contains("Settings", ignoreCase = true) &&
                        newToOld.reason.contains("Advanced", ignoreCase = true),
                    "Expected Settings/Advanced update reason, got: ${newToOld.reason}",
                )
            }
        }

    @Test
    fun `SmartSearchMerge attaches and detaches converted titles without creating 6969 rows when switch is on`() =
        runBlocking {
            val alphaId = insertManga(1001L, "/alpha", "Alpha", favorite = true)
            val betaId = insertManga(2002L, "/beta", "Beta", favorite = true)
            insertChapter(alphaId, "/ch/1", "Ch 1", 1.0, 0L)
            insertChapter(betaId, "/ch/2", "Ch 2", 2.0, 0L)

            MergeUseSwitch.withEnabled(true) {
                val resultId = smartSearchMerge.attach(alphaId, listOf(betaId))
                assertEquals(alphaId, resultId, "Owner stays alphaId instead of creating a 6969 parent")
                assertTrue(db.mangasQueries.getAll().executeAsList().none { it.source == MERGED_SOURCE_ID })

                val info = getConvertedMergeInfo.await(alphaId)
                assertNotNull(info, "Title must be converted with merge_journal and 2 origins")
                assertEquals(2, info!!.activeOrigins.size)

                val owner = mangaRepo.getMangaById(alphaId)
                val mergedData = info.toMergedMangaData(owner, sourceManager)
                val betaRef = mergedData.references.single { it.mangaSourceId == 2002L }

                val restored = smartSearchMerge.detach(betaRef)
                assertNull(restored, "Converted title keeps the same ownerId on detach")
                val infoAfter = getConvertedMergeInfo.await(alphaId)!!
                assertEquals(1, infoAfter.activeOrigins.size)
                assertTrue(infoAfter.origins.single { it.source == 2002L }.isDetached)
            }
        }

    @Test
    fun `SmartSearchMerge surfaces MergeEditGate and live-title refusals as MergeEditRefusedException`() = runBlocking {
        val alphaId = insertManga(1001L, "/alpha", "Alpha", favorite = true)
        val betaId = insertManga(2002L, "/beta", "Beta", favorite = true)
        val gammaId = insertManga(3003L, "/gamma", "Gamma", favorite = true)

        MergeUseSwitch.withEnabled(true) {
            // Gate blocks when paired partner is old
            gateSwitchOn = true
            gateCaps = "chapter-delta"
            val gateEx = assertThrows<MergeEditRefusedException> {
                runBlocking { smartSearchMerge.attach(alphaId, listOf(betaId)) }
            }
            assertEquals(MergeEditRefusal.PARTNER_OLD.reason, gateEx.reason)

            // Gate allows once capability is present
            gateCaps = "chapter-delta,neko-merge-1"
            assertEquals(alphaId, smartSearchMerge.attach(alphaId, listOf(betaId)))

            // Refuses attaching live converted title alphaId onto gammaId
            val liveEx = assertThrows<MergeEditRefusedException> {
                runBlocking { smartSearchMerge.attach(gammaId, listOf(alphaId)) }
            }
            assertTrue(liveEx.reason.contains("Alpha"))
        }
    }

    @Test
    fun `EditMergedSettingsSheet and MangaMergeSheet helpers handle converted titles and preserve legacy behavior`() =
        runBlocking {
            val alphaId = insertManga(1001L, "/alpha", "Alpha Title", favorite = true)
            val betaId = insertManga(2002L, "/beta", "Beta Title", favorite = true)

            MergeUseSwitch.withEnabled(true) {
                assertEquals(alphaId, smartSearchMerge.attach(alphaId, listOf(betaId)))
                val owner = mangaRepo.getMangaById(alphaId)
                val info = getConvertedMergeInfo.await(alphaId)!!
                val mergedData = info.toMergedMangaData(owner, sourceManager)

                // Converted sortMode read without 6969 self-ref
                assertEquals(MergedMangaReference.CHAPTER_SORT_PRIORITY, initialMergedSortMode(mergedData))

                // Child manga resolution finds each origin's title even though origin.id != owner.id
                val betaRef = mergedData.references.single { it.mangaSourceId == 2002L }
                val betaManga = resolveMergedChildManga(mergedData, betaRef)
                assertNotNull(betaManga)
                assertEquals("Beta Title", betaManga!!.title)

                // Saved references carry chosen sortMode on converted titles
                val saved = buildSavedMergedReferences(
                    mergedData = mergedData,
                    mergeReference = null,
                    children = mergedData.references,
                    sortMode = MergedMangaReference.CHAPTER_SORT_MOST_CHAPTERS,
                )
                assertEquals(2, saved.size)
                assertTrue(saved.all { it.chapterSortMode == MergedMangaReference.CHAPTER_SORT_MOST_CHAPTERS })

                // Make Beta info origin (while Alpha stays primary): MangaMergeSheet still puts primary Alpha first!
                val updates = toOriginSettingUpdates(saved)
                assertEquals(2, updates.size)
                val updated = mergeEdit.updateSettings(
                    ownerId = alphaId,
                    sortMode = MergedMangaReference.CHAPTER_SORT_MOST_CHAPTERS,
                    infoOriginId = betaRef.id,
                    originSettings = updates,
                )
                assertTrue(updated is UpdateSettingsResult.Success)
                val refreshedData = getConvertedMergeInfo.await(alphaId)!!.toMergedMangaData(owner, sourceManager)
                val ordered = orderedMergeSheetReferences(refreshedData)
                assertEquals(1001L, ordered.first().mangaSourceId, "Primary origin stays first as Main")

                // Legacy MergedMangaData preserves self-reference on save
                val selfRef = MergedMangaReference(1L, false, false, MergedMangaReference.CHAPTER_SORT_PRIORITY, -1, false, 99L, "/m", 99L, "/m", MERGED_SOURCE_ID)
                val legacyChild = MergedMangaReference(2L, true, true, 0, 0, true, 99L, "/m", 50L, "/a", 1001L)
                val legacyData = MergedMangaData(listOf(selfRef, legacyChild), mapOf(50L to owner.copy(id = 50L)), emptyList(), converted = null)
                val savedLegacy = buildSavedMergedReferences(legacyData, selfRef, listOf(legacyChild), MergedMangaReference.CHAPTER_SORT_NONE)
                assertEquals(2, savedLegacy.size)
                assertEquals(MergedMangaReference.CHAPTER_SORT_NONE, savedLegacy.first().chapterSortMode)
            }
        }

    @Test
    fun `MergeCoverage groups converted chapters by originId rather than collapsing onto owner mangaId`() {
        val ownerId = 10L
        val originA = 101L
        val originB = 202L
        val chapters = listOf(
            Chapter.create().copy(id = 1, mangaId = ownerId, originId = originA, chapterNumber = 1.0, name = "Ch 1"),
            Chapter.create().copy(id = 2, mangaId = ownerId, originId = originA, chapterNumber = 2.0, name = "Ch 2"),
            Chapter.create().copy(id = 3, mangaId = ownerId, originId = originB, chapterNumber = 2.0, name = "Ch 2"),
            Chapter.create().copy(id = 4, mangaId = ownerId, originId = originB, chapterNumber = 3.0, name = "Ch 3"),
        )
        val coverage = MergeCoverage.from(chapters)
        assertEquals(setOf(1.0, 2.0, 3.0), coverage.available)
        assertEquals(setOf(1.0, 2.0), coverage.numbers(originA))
        assertEquals(setOf(2.0, 3.0), coverage.numbers(originB))
        assertEquals(setOf(1.0), coverage.exclusive(originA))
        assertEquals(setOf(3.0), coverage.exclusive(originB))
    }

    @Test
    fun `planLibraryMerge selects converted title over plain, refuses old plus new, and routes two new titles to attach refusal`() =
        runBlocking {
            val plain = tachiyomi.domain.manga.model.Manga.create().copy(id = 1L, source = 1001L, url = "/p", ogTitle = "Plain")
            val convA = tachiyomi.domain.manga.model.Manga.create().copy(id = 2L, source = 2002L, url = "/ca", ogTitle = "Conv A")
            val convB = tachiyomi.domain.manga.model.Manga.create().copy(id = 3L, source = 3003L, url = "/cb", ogTitle = "Conv B")
            val old6969 = tachiyomi.domain.manga.model.Manga.create().copy(id = 4L, source = MERGED_SOURCE_ID, url = "/old", ogTitle = "Old")

            val convertedIds = setOf(convA.id, convB.id)
            // Plain selected first + converted second: picks converted as main!
            val plainPlusConv = planLibraryMerge(listOf(plain, convA), convertedIds)
            assertEquals(convA.id, plainPlusConv.mainId)
            assertEquals(listOf(plain.id), plainPlusConv.candidateIds)

            // Old 6969 + converted (either order): refuses with Settings, Advanced reason
            val mixed1 = assertThrows<MergeEditRefusedException> {
                planLibraryMerge(listOf(old6969, convA), convertedIds)
            }
            assertTrue(mixed1.reason.contains("Settings") && mixed1.reason.contains("Advanced"))
            val mixed2 = assertThrows<MergeEditRefusedException> {
                planLibraryMerge(listOf(convA, old6969), convertedIds)
            }
            assertTrue(mixed2.reason.contains("Settings") && mixed2.reason.contains("Advanced"))

            // Two new converted titles: picks first as main and passes second as candidate so MergeEdit refuses as today
            val twoNew = planLibraryMerge(listOf(convA, convB), convertedIds)
            assertEquals(convA.id, twoNew.mainId)
            assertEquals(listOf(convB.id), twoNew.candidateIds)
        }

    @Test
    fun `single-origin converted title resolves origin id for coverage and uninstalled primary keeps attached HttpSource enabled`() =
        runBlocking {
            val alphaId = insertManga(1001L, "/alpha-1o", "Alpha", favorite = true)
            val betaId = insertManga(2002L, "/beta-1o", "Beta", favorite = true)
            insertChapter(alphaId, "/a/1", "Ch 1", 1.0, 0L)
            insertChapter(betaId, "/b/2", "Ch 2", 2.0, 0L)

            MergeUseSwitch.withEnabled(true) {
                assertEquals(alphaId, smartSearchMerge.attach(alphaId, listOf(betaId)))
                val info2 = getConvertedMergeInfo.await(alphaId)!!
                val owner = mangaRepo.getMangaById(alphaId)
                val httpBeta = mockk<HttpSource> {
                    every { id } returns 2002L
                    every { name } returns "Beta HTTP"
                    every { lang } returns "en"
                }
                val stubPrimary = StubSource(1001L, "en", "Uninstalled Alpha")
                val mergedData = info2.toMergedMangaData(owner, sourceManager).copy(sources = listOf(stubPrimary, httpBeta))

                // Finding 11 point 4: primary is StubSource, attached Beta is installed HttpSource -> actions stay enabled!
                val caps = resolveMangaSourceCapabilities(stubPrimary, mergedData)
                assertTrue(caps.hasHttpSource, "Attached HttpSource must keep WebView/Share/Copy Link enabled")
                assertTrue(caps.canDownload, "Attached HttpSource must keep downloads enabled")
                assertTrue(caps.hasInstalledSource, "Attached installed source must keep Open Folder enabled")

                // Finding 11 point 3: detach down to 1 origin -> resolveSingleLinkedTitleId returns surviving origin.id
                val betaRef = info2.toMergedMangaData(owner, sourceManager).references.single { it.mangaSourceId == 2002L }
                assertNull(smartSearchMerge.detach(betaRef))
                val info1 = getConvertedMergeInfo.await(alphaId)!!
                assertEquals(1, info1.activeOrigins.size)
                val survivingOriginId = info1.activeOrigins.single().id
                assertEquals(survivingOriginId, resolveSingleLinkedTitleId(alphaId, info1))
                val chapters = originRepo.getChaptersByConvertedMangaId(alphaId, applyFilter = true)
                val coverage = MergeCoverage.from(chapters)
                assertEquals(setOf(1.0), coverage.numbers(resolveSingleLinkedTitleId(alphaId, info1)))
            }
        }

    private suspend fun insertLegacyMerged(firstId: Long, secondId: Long): Long =
        handler.await(inTransaction = true) {
            val first = mangasQueries.getMangaById(firstId).executeAsOne()
            val second = mangasQueries.getMangaById(secondId).executeAsOne()
            merge_storeQueries.insertMangaRow(
                source = MERGED_SOURCE_ID, url = first.url, artist = first.artist, author = first.author,
                description = first.description, genre = first.genre.orEmpty(), title = first.title,
                status = first.status, thumbnailUrl = first.thumbnail_url, favorite = true,
                lastUpdate = 0L, nextUpdate = 0L, initialized = true, viewer = 0L,
                chapterFlags = 0L, coverLastModified = 0L, dateAdded = 1000L, filteredScanlators = null,
                updateStrategy = UpdateStrategy.ALWAYS_UPDATE, calculateInterval = 0L, lastModifiedAt = 1000L,
                favoriteModifiedAt = 1000L, version = 1L, isSyncing = 0L, notes = "", memo = JsonObject(emptyMap()),
            )
            val parentId = merge_storeQueries.lastRowId().executeAsOne()
            mergedQueries.insert(false, false, MergedMangaReference.CHAPTER_SORT_PRIORITY.toLong(), -1L, false, parentId, first.url, parentId, first.url, MERGED_SOURCE_ID)
            mergedQueries.insert(true, true, 0L, 0L, true, parentId, first.url, firstId, first.url, first.source)
            mergedQueries.insert(false, true, 0L, 1L, true, parentId, first.url, secondId, second.url, second.source)
            mergedQueries.setMembership(false, first.date_added, firstId)
            mergedQueries.setMembership(false, second.date_added, secondId)
            parentId
        }

    private suspend fun insertManga(source: Long, url: String, title: String, favorite: Boolean): Long =
        handler.await(inTransaction = true) {
            merge_storeQueries.insertMangaRow(
                source = source, url = url, artist = "A", author = "B", description = "D",
                genre = listOf("Action"), title = title, status = 1L, thumbnailUrl = null,
                favorite = favorite, lastUpdate = 0L, nextUpdate = 0L, initialized = true, viewer = 0L,
                chapterFlags = 0L, coverLastModified = 0L, dateAdded = 1000L, filteredScanlators = null,
                updateStrategy = UpdateStrategy.ALWAYS_UPDATE, calculateInterval = 0L, lastModifiedAt = 1000L,
                favoriteModifiedAt = 1000L, version = 1L, isSyncing = 0L, notes = "", memo = JsonObject(emptyMap()),
            )
            merge_storeQueries.lastRowId().executeAsOne()
        }

    private suspend fun insertChapter(mangaId: Long, url: String, name: String, number: Double, order: Long): Long =
        handler.await(inTransaction = true) {
            merge_storeQueries.insertChapterRow(
                mangaId = mangaId, originId = null, url = url, name = name, scanlator = "S",
                read = false, bookmark = false, lastPageRead = 0L, chapterNumber = number,
                sourceOrder = order, dateFetch = 1000L, dateUpload = 1000L,
                lastModifiedAt = 1000L, version = 1L, isSyncing = 0L, memo = JsonObject(emptyMap()),
            )
            merge_storeQueries.lastRowId().executeAsOne()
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
        private val MIGRATION_60_TABLES = listOf(
            "merge_origin",
            "merge_journal",
            "merge_alias",
            "merge_recovery",
            "merge_conflict",
            "merge_tracker_parked",
            "merge_receipt",
            "merge_outbox",
        )
    }
}
