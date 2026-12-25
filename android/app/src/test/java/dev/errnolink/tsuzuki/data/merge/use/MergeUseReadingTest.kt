package dev.errnolink.tsuzuki.data.merge.use

import android.content.Context
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import dev.errnolink.tsuzuki.data.library.ContinueTargetsResolver
import dev.errnolink.tsuzuki.data.merge.store.BackupReceipt
import dev.errnolink.tsuzuki.data.merge.store.Conversion
import dev.errnolink.tsuzuki.data.merge.store.FolderTokens
import dev.errnolink.tsuzuki.data.merge.store.MergeCovers
import dev.errnolink.tsuzuki.data.merge.store.MergeStore
import dev.errnolink.tsuzuki.data.merge.store.MergeStoreSwitch
import dev.errnolink.tsuzuki.extension.MutableTestPreferenceStore
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.chapter.interactor.GetAvailableScanlators
import eu.kanade.domain.chapter.model.toDbChapter
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.backup.create.creators.MangaBackupCreator
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.getNameForMangaInfo
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.loader.ChapterLoader
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import exh.source.MERGED_SOURCE_ID
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
import tachiyomi.data.history.HistoryRepositoryImpl
import tachiyomi.data.manga.MangaMergeRepositoryImpl
import tachiyomi.data.manga.MangaMetadataRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.data.manga.MergeOriginRepositoryImpl
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.GetMergedChaptersByMangaId
import tachiyomi.domain.chapter.service.getChapterSort
import tachiyomi.domain.chapter.service.resolveMergedChapter
import tachiyomi.domain.history.interactor.GetNextChapters
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetConvertedMergeInfo
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetFlatMetadataById
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.GetMergedMangaById
import tachiyomi.domain.manga.interactor.GetMergedReferencesById
import tachiyomi.domain.manga.interactor.SetCustomMangaInfo
import tachiyomi.domain.manga.model.CustomMangaInfo
import tachiyomi.domain.manga.model.Manga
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
import java.io.IOException
import java.util.Collections
import java.util.Properties

/**
 * End-to-end Part 1 (Reading) verification on real SQLite with foreign keys enabled:
 * converts a made-up merged title with [MergeStore.convert] and verifies chapter list, source names,
 * filters, sorting, deduplication per origin, reader loading per origin, missing/offline source isolation,
 * resume and Continue — and proves zero migration-60 SQL statements when the switch is off.
 */
class MergeUseReadingTest {

    private val previousInjekt = Injekt

    @TempDir
    lateinit var dir: File

    private lateinit var rawDriver: JdbcSqliteDriver
    private lateinit var recorder: RecordingSqlDriver
    private lateinit var db: Database
    private lateinit var handler: AndroidDatabaseHandler
    private lateinit var store: MergeStore
    private lateinit var mangaRepo: MangaRepositoryImpl
    private lateinit var chapterRepo: ChapterRepositoryImpl
    private lateinit var mergeRepo: MangaMergeRepositoryImpl
    private lateinit var originRepo: MergeOriginRepositoryImpl
    private lateinit var historyRepo: HistoryRepositoryImpl
    private lateinit var getMergedChapters: GetMergedChaptersByMangaId
    private lateinit var getConvertedMergeInfo: GetConvertedMergeInfo
    private lateinit var getNextChapters: GetNextChapters
    private lateinit var getAvailableScanlators: GetAvailableScanlators
    private lateinit var sourceManager: SourceManager
    private lateinit var alphaSource: FakeHttpSource
    private lateinit var betaSource: FakeHttpSource
    private lateinit var prefStore: MutableTestPreferenceStore

    private val sourcesById = mutableMapOf<Long, Source>()

    @BeforeEach
    fun setUp() {
        Injekt = InjektScope(DefaultRegistrar())
        prefStore = MutableTestPreferenceStore()
        val customManga = mockk<CustomMangaRepository>()
        every { customManga.get(any()) } returns null
        every { customManga.set(any()) } returns Unit
        Injekt.addSingleton(GetCustomMangaInfo(customManga))
        Injekt.addSingleton<PreferenceStore>(prefStore)
        Injekt.addSingleton(BasePreferences(mockk(relaxed = true), prefStore))
        Injekt.addSingleton(LibraryPreferences(prefStore))
        Injekt.addSingleton(SourcePreferences(prefStore))
        Injekt.addSingleton(ReaderPreferences(prefStore))
        Injekt.addSingleton(
            mockk<ChapterCache>(relaxed = true) {
                every { getPageListFromCache(any()) } throws Exception("cache miss")
            },
        )

        alphaSource = FakeHttpSource(SOURCE_ALPHA, "Alpha Scans", "en") { ch ->
            listOf(Page(0, imageUrl = "https://alpha.test${ch.url}/p1.jpg"))
        }
        betaSource = FakeHttpSource(SOURCE_BETA, "Beta Manga", "en") { ch ->
            listOf(Page(0, imageUrl = "https://beta.test${ch.url}/p1.jpg"))
        }
        sourcesById[SOURCE_ALPHA] = alphaSource
        sourcesById[SOURCE_BETA] = betaSource

        sourceManager = mockk {
            every { isInitialized } returns MutableStateFlow(true)
            every { getAll() } answers { sourcesById.values.toList() }
            every { getStubSources() } returns emptyList()
            every { this@mockk.get(any()) } answers { sourcesById[firstArg()] }
            every { getOrStub(any()) } answers {
                val id = firstArg<Long>()
                sourcesById[id] ?: StubSource(id, "", "")
            }
        }
        Injekt.addSingleton(sourceManager)

        rawDriver = JdbcSqliteDriver(
            "jdbc:sqlite:${File(dir, "merge-use-reading.db").absolutePath}",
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
        historyRepo = HistoryRepositoryImpl(handler)

        val categories = GetCategories(CategoryRepositoryImpl(handler))
        val metadata = GetFlatMetadataById(MangaMetadataRepositoryImpl(handler))
        val creator = MangaBackupCreator(handler, categories, sourceManager, GetCustomMangaInfo(customManga), metadata)
        store = MergeStore(
            handler = handler,
            creator = creator,
            getCategories = categories,
            setCustomMangaInfo = SetCustomMangaInfo(customManga),
            folders = FolderTokens { src, title -> "src-$src" to "dir-$title" },
            covers = MergeCovers { File(dir, "cover-$it") },
        )

        getConvertedMergeInfo = GetConvertedMergeInfo(originRepo)
        getMergedChapters = GetMergedChaptersByMangaId(
            chapterRepository = chapterRepo,
            getMergedReferencesById = GetMergedReferencesById(mergeRepo),
            mergeOriginRepository = originRepo,
        )
        getNextChapters = GetNextChapters(
            getChaptersByMangaId = GetChaptersByMangaId(chapterRepo),
            getMergedChaptersByMangaId = getMergedChapters,
            getManga = GetManga(mangaRepo),
            historyRepository = historyRepo,
            mergeOriginRepository = originRepo,
        )
        getAvailableScanlators = GetAvailableScanlators(chapterRepo, originRepo)
    }

    @AfterEach
    fun tearDown() {
        MergeUseSwitch.setEnabled(false)
        rawDriver.close()
        Injekt = previousInjekt
    }

    @Test
    fun `switch is on and switching MergeUseSwitch off runs zero migration-60 statements on legacy merge`() =
        runBlocking {
            assertTrue(MergeStoreSwitch.ENABLED, "MergeStoreSwitch.ENABLED is on")
            MergeUseSwitch.withEnabled(false) {
                assertFalse(MergeUseSwitch.enabled)

                val setup = seedLegacyMerge(sortMode = MergedMangaReference.CHAPTER_SORT_PRIORITY)
                recorder.clear()

                val chapters = getMergedChapters.await(setup.parentId, dedupe = true, applyFilter = true)
                val next = getNextChapters.await(setup.parentId, onlyUnread = true)
                val scanlators = getAvailableScanlators.awaitMerge(setup.parentId)
                val convertedInfo = getConvertedMergeInfo.await(setup.parentId)
                val isConverted = getConvertedMergeInfo.isConverted(setup.parentId)
                val convertedIds = getConvertedMergeInfo.convertedMangaIds()

                val downloadManager = mockk<DownloadManager>(relaxed = true) {
                    every { isChapterDownloaded(any(), any(), any(), any(), any(), any()) } returns false
                }
                val downloadCache = mockk<DownloadCache>(relaxed = true)
                val resolver = ContinueTargetsResolver(
                    handler = handler,
                    downloadManager = downloadManager,
                    downloadCache = downloadCache,
                    getMergedChaptersByMangaId = getMergedChapters,
                    getMergedMangaById = GetMergedMangaById(mergeRepo),
                    mergeOriginRepository = originRepo,
                )
                val parentManga = mangaRepo.getMangaById(setup.parentId)
                val continueRows = resolver.resolveMerged(listOf(ContinueTargetsResolver.Candidate(1L, parentManga)))

                assertNull(convertedInfo)
                assertFalse(isConverted)
                assertTrue(convertedIds.isEmpty())
                // Ch 1 (Alpha, read), Ch 2 (Beta replaces Alpha's unavailable Ch 2), Ch 3 (Alpha wins priority), Ch 4 (Beta)
                assertEquals(listOf(1.0, 2.0, 3.0, 4.0), chapters.map { it.chapterNumber }.sorted())
                assertEquals(setup.betaCh2Id, chapters.first { it.chapterNumber == 2.0 }.id)
                assertEquals(setup.alphaCh3Id, chapters.first { it.chapterNumber == 3.0 }.id)
                assertEquals(setup.betaCh2Id, next.first().id)
                assertEquals(setup.betaCh2Id, continueRows[1L]?.chapterId)
                assertEquals(setOf("GroupA", "GroupB"), scanlators)

                val touchedMigration60 = recorder.statements.filter { sql ->
                    MIGRATION_60_TABLES.any { table -> sql.contains(table, ignoreCase = true) }
                }
                assertEquals(
                    emptyList<String>(),
                    touchedMigration60,
                    "With switch off, no migration-60 table may be queried",
                )
            }
        }

    @Test
    fun `converted title chapter list, source names, filters, sorting, dedupe and detached origin`() = runBlocking {
        val setup = seedLegacyMerge(sortMode = MergedMangaReference.CHAPTER_SORT_PRIORITY)
        val conv = store.convert(setup.parentId, BackupReceipt("b1", verified = true, dbGeneration = 1L))
        assertTrue(conv is Conversion.Converted, "Expected conversion to succeed, got $conv")
        val ownerId = (conv as Conversion.Converted).ownerId

        MergeUseSwitch.withEnabled(true) {
            val owner = mangaRepo.getMangaById(ownerId)
            val info = getConvertedMergeInfo.await(ownerId)
            assertNotNull(info)
            assertEquals(2, info!!.activeOrigins.size)
            assertEquals(MergedMangaReference.CHAPTER_SORT_PRIORITY, info.sortMode)

            // Source names per origin via MergedMangaData
            val mergedData = info.toMergedMangaData(owner, sourceManager)
            assertEquals(2, mergedData.sources.size)
            assertEquals(setOf(SOURCE_ALPHA, SOURCE_BETA), mergedData.sources.map { it.id }.toSet())

            // Priority dedupe + preferAvailableOriginChapters:
            // Ch 1 (Alpha), Ch 2 (Beta replaces Alpha unavailable), Ch 3 (Alpha wins over Beta), Ch 4 (Beta)
            val deduped = getMergedChapters.await(ownerId, dedupe = true, applyFilter = true)
            assertEquals(listOf(1.0, 2.0, 3.0, 4.0), deduped.map { it.chapterNumber }.sorted())
            assertEquals(setup.alphaCh1Id, deduped.first { it.chapterNumber == 1.0 }.id)
            assertEquals(setup.betaCh2Id, deduped.first { it.chapterNumber == 2.0 }.id)
            assertEquals(setup.alphaCh3Id, deduped.first { it.chapterNumber == 3.0 }.id)
            assertEquals(setup.betaCh4Id, deduped.first { it.chapterNumber == 4.0 }.id)

            // Verify each chapter maps to its origin's source name
            val ch1Origin = info.originFor(deduped.first { it.id == setup.alphaCh1Id })
            val ch4Origin = info.originFor(deduped.first { it.id == setup.betaCh4Id })
            assertEquals(SOURCE_ALPHA, ch1Origin?.source)
            assertEquals(SOURCE_BETA, ch4Origin?.source)
            assertTrue(sourceManager.getOrStub(ch1Origin!!.source).getNameForMangaInfo().contains("Alpha Scans"))
            assertTrue(sourceManager.getOrStub(ch4Origin!!.source).getNameForMangaInfo().contains("Beta Manga"))

            // Sorting across origins with CHAPTER_SORTING_SOURCE (default) works even though owner.source != 6969
            val descOrder = deduped.sortedWith(getChapterSort(owner, sortDescending = true)).map { it.chapterNumber }
            val ascOrder = deduped.sortedWith(getChapterSort(owner, sortDescending = false)).map { it.chapterNumber }
            assertEquals(listOf(4.0, 3.0, 2.0, 1.0), descOrder)
            assertEquals(listOf(1.0, 2.0, 3.0, 4.0), ascOrder)

            // All 4 sort modes on the converted chapter set
            val allUnfiltered = getMergedChapters.await(ownerId, dedupe = false, applyFilter = false)
            assertEquals(6, allUnfiltered.size)

            val noneMode = getMergedChapters.transformConvertedChapters(
                info.copy(sortMode = MergedMangaReference.CHAPTER_SORT_NONE),
                allUnfiltered,
                dedupe = true,
            )
            // NONE keeps all chapters (only replacing Alpha's unavailable Ch 2 with Beta's available Ch 2)
            assertEquals(5, noneMode.size)

            val mostChaptersMode = getMergedChapters.transformConvertedChapters(
                info.copy(sortMode = MergedMangaReference.CHAPTER_SORT_MOST_CHAPTERS),
                allUnfiltered,
                dedupe = true,
            )
            // Alpha (3) vs Beta (3): tie-break by source id -> SOURCE_ALPHA (1001 < 2002) wins;
            // unavailable Ch 2 is replaced by Beta's Ch 2 via preferAvailableOriginChapters
            assertEquals(listOf(1.0, 2.0, 3.0), mostChaptersMode.map { it.chapterNumber }.sorted())
            assertEquals(setup.alphaCh3Id, mostChaptersMode.first { it.chapterNumber == 3.0 }.id)

            val highestNumberMode = getMergedChapters.transformConvertedChapters(
                info.copy(sortMode = MergedMangaReference.CHAPTER_SORT_HIGHEST_CHAPTER_NUMBER),
                allUnfiltered,
                dedupe = true,
            )
            // Beta has Ch 4 (highest) -> only Beta's 3 chapters
            assertEquals(listOf(2.0, 3.0, 4.0), highestNumberMode.map { it.chapterNumber }.sorted())
            assertTrue(highestNumberMode.all { it.originId == ch4Origin.id })

            // Scanlator filter & bookmark filter
            assertEquals(setOf("GroupA", "GroupB"), getAvailableScanlators.awaitConverted(ownerId))
            db.merge_storeQueries.insertExcludedScanlator(ownerId, "GroupB")
            val withoutGroupB = getMergedChapters.await(ownerId, dedupe = false, applyFilter = true)
            assertTrue(withoutGroupB.all { it.scanlator == "GroupA" })
            db.merge_storeQueries.deleteExcludedScanlatorsOf(listOf(ownerId))

            // Bookmark filter (only Alpha Ch 3 is bookmarked)
            rawDriver.execute(
                null,
                "UPDATE mangas SET chapter_flags = ${Manga.CHAPTER_SHOW_BOOKMARKED} WHERE _id = $ownerId",
                0,
            )
            val bookmarkedOnly = getMergedChapters.await(ownerId, dedupe = false, applyFilter = true)
            assertEquals(listOf(setup.alphaCh3Id), bookmarkedOnly.map { it.id })
            rawDriver.execute(null, "UPDATE mangas SET chapter_flags = 0 WHERE _id = $ownerId", 0)

            // Resume hidden chapter ID (Beta's Ch 3 hidden by priority) resolves to visible Ch 3 (Alpha)
            val resolved = resolveMergedChapter(setup.betaCh3Id, deduped, allUnfiltered)
            assertEquals(setup.alphaCh3Id, resolved?.id)

            // Detached origin is excluded from reading & scanlators
            rawDriver.execute(
                null,
                "UPDATE merge_origin SET role = 'detached' WHERE _id = ${ch4Origin.id}",
                0,
            )
            val afterDetach = getMergedChapters.await(ownerId, dedupe = false, applyFilter = true)
            assertTrue(afterDetach.all { it.originId == ch1Origin.id })
            assertEquals(setOf("GroupA"), getAvailableScanlators.awaitConverted(ownerId))
        }
    }

    @Test
    fun `reader loads each chapter from its origin source, Continue works, and missing or offline source does not stop others`() =
        runBlocking {
            val setup = seedLegacyMerge(sortMode = MergedMangaReference.CHAPTER_SORT_PRIORITY)
            val conv = store.convert(setup.parentId, BackupReceipt("b2", verified = true, dbGeneration = 1L))
            val ownerId = (conv as Conversion.Converted).ownerId

            MergeUseSwitch.withEnabled(true) {
                val owner = mangaRepo.getMangaById(ownerId)
                val info = getConvertedMergeInfo.await(ownerId)!!
                val visible = getMergedChapters.await(ownerId, dedupe = true, applyFilter = true)
                    .sortedWith(getChapterSort(owner, sortDescending = false))

                // Continue & GetNextChapters pick Ch 2 (Beta, first unread after Alpha Ch 1 read)
                val next = getNextChapters.await(ownerId, onlyUnread = true)
                assertEquals(listOf(setup.betaCh2Id, setup.alphaCh3Id, setup.betaCh4Id), next.map { it.id })

                val downloadManager = mockk<DownloadManager>(relaxed = true) {
                    every { isChapterDownloaded(any(), any(), any(), any(), any(), any()) } returns false
                }
                val downloadProvider = mockk<DownloadProvider>(relaxed = true)
                val downloadCache = mockk<DownloadCache>(relaxed = true)
                val resolver = ContinueTargetsResolver(
                    handler = handler,
                    downloadManager = downloadManager,
                    downloadCache = downloadCache,
                    getMergedChaptersByMangaId = getMergedChapters,
                    getMergedMangaById = GetMergedMangaById(mergeRepo),
                    mergeOriginRepository = originRepo,
                )
                val continueRow = resolver.resolveMerged(listOf(ContinueTargetsResolver.Candidate(42L, owner)))[42L]
                assertEquals(setup.betaCh2Id, continueRow?.chapterId)

                val context = mockk<Context>(relaxed = true)
                val loader = ChapterLoader(
                    context = context,
                    downloadManager = downloadManager,
                    downloadProvider = downloadProvider,
                    manga = owner,
                    source = sourceManager.getOrStub(owner.source),
                    sourceManager = sourceManager,
                    readerPrefs = ReaderPreferences(prefStore),
                    mergedReferences = emptyList(),
                    mergedManga = null,
                    convertedMerge = info,
                )

                // Open Ch 1 from Alpha and Ch 4 from Beta — each hits its own source!
                val ch1 = ReaderChapter(visible.first { it.id == setup.alphaCh1Id }.toDbChapter())
                val ch4 = ReaderChapter(visible.first { it.id == setup.betaCh4Id }.toDbChapter())
                loader.loadChapter(ch1)
                loader.loadChapter(ch4)

                assertEquals(
                    "https://alpha.test/ch/1/p1.jpg",
                    (ch1.state as ReaderChapter.State.Loaded).pages.single().imageUrl,
                )
                assertEquals(
                    "https://beta.test/ch/4/p1.jpg",
                    (ch4.state as ReaderChapter.State.Loaded).pages.single().imageUrl,
                )

                // One source offline (throws IOException): Beta fails, Alpha still loads cleanly!
                betaSource.failWith = IOException("Beta offline")
                val ch2Offline = ReaderChapter(visible.first { it.id == setup.betaCh2Id }.toDbChapter())
                val ch3Alpha = ReaderChapter(visible.first { it.id == setup.alphaCh3Id }.toDbChapter())
                val offlineError = runCatching { loader.loadChapter(ch2Offline) }.exceptionOrNull()
                assertTrue(offlineError is IOException)
                assertTrue(ch2Offline.state is ReaderChapter.State.Error)

                loader.loadChapter(ch3Alpha)
                assertEquals(
                    "https://alpha.test/ch/3/p1.jpg",
                    (ch3Alpha.state as ReaderChapter.State.Loaded).pages.single().imageUrl,
                )

                // One source uninstalled (missing -> StubSource): Beta errors on open, Alpha still loads!
                sourcesById.remove(SOURCE_BETA)
                val ch4Missing = ReaderChapter(visible.first { it.id == setup.betaCh4Id }.toDbChapter())
                val missingError = runCatching { loader.loadChapter(ch4Missing) }.exceptionOrNull()
                assertNotNull(missingError)
                assertTrue(ch4Missing.state is ReaderChapter.State.Error)

                val ch1StillWorks = ReaderChapter(visible.first { it.id == setup.alphaCh1Id }.toDbChapter())
                loader.loadChapter(ch1StillWorks)
                assertTrue(ch1StillWorks.state is ReaderChapter.State.Loaded)
            }
        }

    // ---- fixtures ------------------------------------------------------------------------------

    private data class SeededMerge(
        val parentId: Long,
        val alphaId: Long,
        val betaId: Long,
        val alphaCh1Id: Long,
        val alphaCh2Id: Long,
        val alphaCh3Id: Long,
        val betaCh2Id: Long,
        val betaCh3Id: Long,
        val betaCh4Id: Long,
    )

    private suspend fun seedLegacyMerge(sortMode: Int): SeededMerge = handler.await(inTransaction = true) {
        val q = merge_storeQueries
        fun insertManga(source: Long, url: String, title: String, favorite: Boolean): Long {
            q.insertMangaRow(
                source = source, url = url, artist = "Artist", author = "Author", description = "Desc",
                genre = listOf("Action"), title = title, status = 1L, thumbnailUrl = "https://img.test/$source.jpg",
                favorite = favorite, lastUpdate = 0L, nextUpdate = 0L, initialized = true, viewer = 0L,
                chapterFlags = 0L, coverLastModified = 0L, dateAdded = 1000L, filteredScanlators = null,
                updateStrategy = eu.kanade.tachiyomi.source.model.UpdateStrategy.ALWAYS_UPDATE,
                calculateInterval = 0L, lastModifiedAt = 1000L, favoriteModifiedAt = 1000L,
                version = 1L, isSyncing = 0L, notes = "", memo = JsonObject(emptyMap()),
            )
            return q.lastRowId().executeAsOne()
        }

        fun insertChapter(
            mangaId: Long,
            url: String,
            name: String,
            scanlator: String,
            read: Boolean,
            bookmark: Boolean,
            lastPage: Long,
            number: Double,
            order: Long,
            unavailable: Boolean = false,
        ): Long {
            val memo = if (unavailable) {
                JsonObject(mapOf("nekoUnavailable" to JsonPrimitive(true)))
            } else {
                JsonObject(emptyMap())
            }
            q.insertChapterRow(
                mangaId = mangaId, originId = null, url = url, name = name, scanlator = scanlator,
                read = read, bookmark = bookmark, lastPageRead = lastPage, chapterNumber = number,
                sourceOrder = order, dateFetch = 10_000L + order, dateUpload = (number * 1000).toLong(),
                lastModifiedAt = 1000L, version = 1L, isSyncing = 0L, memo = memo,
            )
            return q.lastRowId().executeAsOne()
        }

        val parentId = insertManga(MERGED_SOURCE_ID, "/alpha", "Merged Title", favorite = true)
        val alphaId = insertManga(SOURCE_ALPHA, "/alpha", "Manga Alpha", favorite = false)
        val betaId = insertManga(SOURCE_BETA, "/beta", "Manga Beta", favorite = false)

        // Self reference holds chapterSortMode
        q.insertMergedRow(
            infoManga = false, getChapterUpdates = false, chapterSortMode = sortMode.toLong(),
            chapterPriority = -1L, downloadChapters = false, mergeId = parentId, mergeUrl = "/alpha",
            mangaId = parentId, mangaUrl = "/alpha", mangaSource = MERGED_SOURCE_ID,
        )
        // Alpha: priority 0, info manga
        q.insertMergedRow(
            infoManga = true, getChapterUpdates = true, chapterSortMode = 0L,
            chapterPriority = 0L, downloadChapters = true, mergeId = parentId, mergeUrl = "/alpha",
            mangaId = alphaId, mangaUrl = "/alpha", mangaSource = SOURCE_ALPHA,
        )
        // Beta: priority 1
        q.insertMergedRow(
            infoManga = false, getChapterUpdates = true, chapterSortMode = 0L,
            chapterPriority = 1L, downloadChapters = true, mergeId = parentId, mergeUrl = "/alpha",
            mangaId = betaId, mangaUrl = "/beta", mangaSource = SOURCE_BETA,
        )

        val alphaCh1 = insertChapter(alphaId, "/ch/1", "Ch 1", "GroupA", read = true, bookmark = false, lastPage = 5, number = 1.0, order = 2)
        val alphaCh2 = insertChapter(alphaId, "/ch/2", "Ch 2", "GroupA", read = false, bookmark = false, lastPage = 0, number = 2.0, order = 1, unavailable = true)
        val alphaCh3 = insertChapter(alphaId, "/ch/3", "Ch 3", "GroupA", read = false, bookmark = true, lastPage = 0, number = 3.0, order = 0)

        val betaCh2 = insertChapter(betaId, "/ch/2", "Ch 2", "GroupB", read = false, bookmark = false, lastPage = 0, number = 2.0, order = 2)
        val betaCh3 = insertChapter(betaId, "/ch/3", "Ch 3", "GroupB", read = false, bookmark = false, lastPage = 0, number = 3.0, order = 1)
        val betaCh4 = insertChapter(betaId, "/ch/4", "Ch 4", "GroupB", read = false, bookmark = false, lastPage = 0, number = 4.0, order = 0)

        SeededMerge(parentId, alphaId, betaId, alphaCh1, alphaCh2, alphaCh3, betaCh2, betaCh3, betaCh4)
    }

    private class FakeHttpSource(
        override val id: Long,
        override val name: String,
        override val lang: String,
        private val pagesProvider: (SChapter) -> List<Page>,
    ) : HttpSource() {
        override val baseUrl: String = "https://$id.test"
        override val supportsLatest: Boolean = false
        var failWith: Throwable? = null

        override suspend fun getPageList(chapter: SChapter): List<Page> {
            failWith?.let { throw it }
            return pagesProvider(chapter)
        }

        override fun popularMangaRequest(page: Int) = throw UnsupportedOperationException()
        override fun popularMangaParse(response: okhttp3.Response) = throw UnsupportedOperationException()
        override fun searchMangaRequest(page: Int, query: String, filters: eu.kanade.tachiyomi.source.model.FilterList) =
            throw UnsupportedOperationException()
        override fun searchMangaParse(response: okhttp3.Response) = throw UnsupportedOperationException()
        override fun latestUpdatesRequest(page: Int) = throw UnsupportedOperationException()
        override fun latestUpdatesParse(response: okhttp3.Response) = throw UnsupportedOperationException()
        override fun mangaDetailsParse(response: okhttp3.Response) = throw UnsupportedOperationException()
        override fun chapterListParse(response: okhttp3.Response) = throw UnsupportedOperationException()
        override fun pageListParse(response: okhttp3.Response) = throw UnsupportedOperationException()
        override fun imageUrlParse(response: okhttp3.Response) = throw UnsupportedOperationException()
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
