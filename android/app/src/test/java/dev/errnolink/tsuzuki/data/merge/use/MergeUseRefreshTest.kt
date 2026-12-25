package dev.errnolink.tsuzuki.data.merge.use

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import dev.errnolink.tsuzuki.data.library.PartialMergeUpdate
import dev.errnolink.tsuzuki.data.merge.store.BackupReceipt
import dev.errnolink.tsuzuki.data.merge.store.Conversion
import dev.errnolink.tsuzuki.data.merge.store.FolderTokens
import dev.errnolink.tsuzuki.data.merge.store.MergeCovers
import dev.errnolink.tsuzuki.data.merge.store.MergeStore
import dev.errnolink.tsuzuki.data.merge.store.MergeStoreSwitch
import dev.errnolink.tsuzuki.extension.MutableTestPreferenceStore
import dev.errnolink.tsuzuki.mangadex.TakenDownChapters
import eu.kanade.domain.chapter.interactor.SyncChaptersWithSource
import eu.kanade.domain.manga.interactor.GetExcludedScanlators
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.data.backup.create.creators.MangaBackupCreator
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import exh.md.handlers.StatusHandler
import exh.source.MERGED_SOURCE_ID
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import mihon.domain.source.interactor.UpdateMangaFromRemote
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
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
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.GetMergedChaptersByMangaId
import tachiyomi.domain.chapter.interactor.ShouldUpdateDbChapter
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.service.unavailable
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetFlatMetadataById
import tachiyomi.domain.manga.interactor.GetMergedReferencesById
import tachiyomi.domain.manga.interactor.SetCustomMangaInfo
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
import java.util.Date
import java.util.Properties

/**
 * End-to-end Part 2 (Library update and refresh per origin) tests on real SQLite with foreign keys:
 * - Refreshing one origin never deletes or unreads chapters of another origin (even with identical chapter URLs).
 * - A chapter that temporarily disappears and returns keeps its read mark, lastPageRead, bookmark, and history.
 * - One source failing/offline does not wipe or block another origin's update (PartialMergeUpdate).
 * - Switch off executes zero migration-60 SQL statements.
 */
class MergeUseRefreshTest {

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
    private lateinit var getMergedChapters: GetMergedChaptersByMangaId
    private lateinit var updateMangaFromRemote: UpdateMangaFromRemote
    private lateinit var alphaSource: FakeRefreshSource
    private lateinit var betaSource: FakeRefreshSource
    private lateinit var sourceManager: SourceManager

    private val sourcesById = mutableMapOf<Long, Source>()

    /** What MangaDex says it still offers; null: the source is not MangaDex. */
    private var readable: suspend (List<String>) -> Set<String>? = { null }

    @BeforeEach
    fun setUp() {
        Injekt = InjektScope(DefaultRegistrar())
        val prefStore = MutableTestPreferenceStore()
        val customManga = mockk<CustomMangaRepository>()
        every { customManga.get(any()) } returns null
        every { customManga.set(any()) } returns Unit
        Injekt.addSingleton(GetCustomMangaInfo(customManga))
        Injekt.addSingleton<PreferenceStore>(prefStore)
        val libraryPrefs = LibraryPreferences(prefStore)
        Injekt.addSingleton(libraryPrefs)

        alphaSource = FakeRefreshSource(SOURCE_ALPHA, "Alpha Scans")
        betaSource = FakeRefreshSource(SOURCE_BETA, "Beta Manga")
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
            "jdbc:sqlite:${File(dir, "merge-use-refresh.db").absolutePath}",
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
        val creator = MangaBackupCreator(handler, categories, sourceManager, GetCustomMangaInfo(customManga), metadata)
        store = MergeStore(
            handler = handler,
            creator = creator,
            getCategories = categories,
            setCustomMangaInfo = SetCustomMangaInfo(customManga),
            folders = FolderTokens { src, title -> "src-$src" to "dir-$title" },
            covers = MergeCovers { File(dir, "cover-$it") },
        )

        val downloadManager = mockk<DownloadManager>(relaxed = true) {
            every { isChapterDownloaded(any(), any(), any(), any(), any(), any()) } returns false
        }
        val downloadProvider = mockk<DownloadProvider>(relaxed = true) {
            every { isChapterDirNameChanged(any(), any()) } returns false
        }
        val coverCache = mockk<CoverCache>(relaxed = true)
        val statusHandler = mockk<StatusHandler>(relaxed = true) {
            coEvery { pull(any()) } returns Unit
        }
        val getChaptersByMangaId = GetChaptersByMangaId(chapterRepo)
        val updateManga = UpdateManga(mangaRepo, FetchInterval(getChaptersByMangaId))
        val syncChapters = SyncChaptersWithSource(
            downloadManager = downloadManager,
            downloadProvider = downloadProvider,
            chapterRepository = chapterRepo,
            shouldUpdateDbChapter = ShouldUpdateDbChapter(),
            updateManga = updateManga,
            updateChapter = UpdateChapter(chapterRepo, statusHandler),
            getChaptersByMangaId = getChaptersByMangaId,
            getExcludedScanlators = GetExcludedScanlators(handler),
            libraryPreferences = libraryPrefs,
            mangaDexStatus = statusHandler,
            handler = handler,
            mergeOriginRepository = originRepo,
            takenDownChapters = TakenDownChapters { _, urls -> readable(urls) },
        )
        updateMangaFromRemote = UpdateMangaFromRemote(
            sourceManager = sourceManager,
            chapterRepository = chapterRepo,
            mangaRepository = mangaRepo,
            syncChaptersWithSource = syncChapters,
            coverCache = coverCache,
            libraryPreferences = libraryPrefs,
            downloadManager = downloadManager,
            mergeOriginRepository = originRepo,
            updateManga = updateManga,
        )
        getMergedChapters = GetMergedChaptersByMangaId(
            chapterRepository = chapterRepo,
            getMergedReferencesById = GetMergedReferencesById(mergeRepo),
            mergeOriginRepository = originRepo,
        )
    }

    @AfterEach
    fun tearDown() {
        MergeUseSwitch.setEnabled(false)
        rawDriver.close()
        Injekt = previousInjekt
    }

    @Test
    fun `refresh per origin isolates origins and returning chapter keeps read mark, place, bookmark and history`() =
        runBlocking {
            val seed = seedConvertedTitle()
            val ownerId = seed.ownerId

            MergeUseSwitch.withEnabled(true) {
                val owner = mangaRepo.getMangaById(ownerId)

                // Refresh 1:
                // - Alpha removes /ch/2 (unread, no state) and /ch/1 (READ, page 7, bookmarked, WITH HISTORY!) and adds /ch/4.
                // - Beta keeps /ch/2 (SAME URL /ch/2, READ, page 4, bookmarked, WITH HISTORY!) and /ch/3, adds /ch/5.
                alphaSource.chapters = listOf(sChapter("/ch/4", "Ch 4", 4f))
                betaSource.chapters = listOf(
                    sChapter("/ch/5", "Ch 5", 5f),
                    sChapter("/ch/3", "Ch 3", 3f),
                    sChapter("/ch/2", "Ch 2", 2f),
                )

                val refresh1 = updateMangaFromRemote(
                    manga = owner,
                    fetchDetails = false,
                    fetchChapters = true,
                    manualFetch = true,
                ).getOrThrow()

                assertEquals(setOf("/ch/4", "/ch/5"), refresh1.newChapters.map { it.url }.toSet())

                val visibleAfter1 = getMergedChapters.await(ownerId, dedupe = false, applyFilter = false)
                // Alpha's /ch/1 is parked (hidden while gone), Alpha's unread /ch/2 was deleted, Alpha's /ch/4 added.
                // Beta's /ch/2 (same URL!), /ch/3, /ch/5 are ALL intact!
                assertEquals(4, visibleAfter1.size)
                val betaCh2 = visibleAfter1.first { it.id == seed.betaCh2Id }
                assertTrue(betaCh2.read, "Beta's /ch/2 must NOT be unread by Alpha's refresh")
                assertEquals(4L, betaCh2.lastPageRead)
                assertTrue(betaCh2.bookmark)
                val betaHistory = db.merge_useQueries.historyByChapterId(seed.betaCh2Id).executeAsOneOrNull()
                assertEquals(BETA_LAST_READ, betaHistory?.last_read?.time)
                assertEquals(BETA_TIME_READ, betaHistory?.time_read)

                // Alpha's /ch/1 is not visible while missing, yet foreign keys are clean
                assertFalse(visibleAfter1.any { it.id == seed.alphaCh1Id })
                assertTrue(db.merge_storeQueries.foreignKeyViolations().executeAsList().isEmpty())

                // Refresh 2: Alpha's /ch/1 RETURNS!
                alphaSource.chapters = listOf(
                    sChapter("/ch/4", "Ch 4", 4f),
                    sChapter("/ch/1", "Ch 1 (Restored)", 1f),
                )
                val refresh2 = updateMangaFromRemote(
                    manga = mangaRepo.getMangaById(ownerId),
                    fetchDetails = false,
                    fetchChapters = true,
                    manualFetch = true,
                ).getOrThrow()

                // Returning chapter is not reported as a brand-new unread release
                assertTrue(refresh2.newChapters.isEmpty(), "Returning chapter should not fire new-chapter alert")

                val visibleAfter2 = getMergedChapters.await(ownerId, dedupe = false, applyFilter = false)
                val returnedCh1 = visibleAfter2.firstOrNull { it.id == seed.alphaCh1Id }
                assertNotNull(returnedCh1, "Returning /ch/1 must reappear with its original chapter id")
                assertEquals("Ch 1 (Restored)", returnedCh1!!.name)
                assertTrue(returnedCh1.read, "Returning chapter must keep read mark")
                assertEquals(7L, returnedCh1.lastPageRead, "Returning chapter must keep reading place")
                assertTrue(returnedCh1.bookmark, "Returning chapter must keep bookmark")
                val alphaHistory = db.merge_useQueries.historyByChapterId(seed.alphaCh1Id).executeAsOneOrNull()
                assertEquals(ALPHA_LAST_READ, alphaHistory?.last_read?.time, "Returning chapter must keep last_read")
                assertEquals(ALPHA_TIME_READ, alphaHistory?.time_read, "Returning chapter must keep time_read")

                // last_fetch recorded per origin
                val origins = originRepo.getActiveOrigins(ownerId)
                assertTrue(origins.all { (it.lastFetch ?: 0L) > 0L })
            }
        }

    @Test
    fun `when the source of the details is offline the others still bring their chapters`() = runBlocking {
        val seed = seedConvertedTitle()
        MergeUseSwitch.withEnabled(true) {
            alphaSource.failWith = IOException("Alpha is offline")
            betaSource.chapters = listOf(sChapter("/ch/9", "Ch 9", 9f), sChapter("/ch/3", "Ch 3", 3f), sChapter("/ch/2", "Ch 2", 2f))

            val result = updateMangaFromRemote(
                manga = mangaRepo.getMangaById(seed.ownerId),
                fetchDetails = true,
                fetchChapters = true,
                manualFetch = true,
            )

            val partial = result.exceptionOrNull() as? PartialMergeUpdate
            assertNotNull(partial, "got ${result.exceptionOrNull()}")
            assertEquals(listOf("/ch/9"), partial!!.chapters.map { it.url })
            assertTrue(getMergedChapters.await(seed.ownerId, dedupe = false, applyFilter = false).any { it.id == seed.alphaCh1Id && it.read })
        }
    }

    @Test
    fun `a chapter that gets a new address takes its reading along and the time counts once`() = runBlocking {
        val seed = seedConvertedTitle()
        MergeUseSwitch.withEnabled(true) {
            alphaSource.chapters = listOf(sChapter("/ch/2", "Ch 2", 2f), sChapter("/moved/1", "Ch 1", 1f))
            betaSource.chapters = listOf(sChapter("/ch/3", "Ch 3", 3f), sChapter("/ch/2", "Ch 2", 2f))

            updateMangaFromRemote(
                manga = mangaRepo.getMangaById(seed.ownerId),
                fetchDetails = false,
                fetchChapters = true,
                manualFetch = true,
            ).getOrThrow()

            val moved = getMergedChapters.await(seed.ownerId, dedupe = false, applyFilter = false).single { it.url == "/moved/1" }
            assertTrue(moved.read && moved.bookmark)
            assertEquals(7L, moved.lastPageRead)
            assertEquals(ALPHA_TIME_READ, db.merge_useQueries.historyByChapterId(moved.id).executeAsOne().time_read)
            val total = db.merge_storeQueries.historyOfManga(seed.ownerId) { _, _, time -> time }.executeAsList().sum()
            assertEquals(ALPHA_TIME_READ + BETA_TIME_READ, total)
        }
    }

    @Test
    fun `partial failure on one origin keeps the other origin's updates and respects update flag`() = runBlocking {
        val seed = seedConvertedTitle()
        val ownerId = seed.ownerId

        MergeUseSwitch.withEnabled(true) {
            val owner = mangaRepo.getMangaById(ownerId)
            alphaSource.chapters = listOf(
                sChapter("/ch/6", "Ch 6", 6f),
                sChapter("/ch/2", "Ch 2", 2f),
                sChapter("/ch/1", "Ch 1", 1f),
            )
            betaSource.failWith = IOException("Beta timed out")

            val result = updateMangaFromRemote(
                manga = owner,
                fetchDetails = false,
                fetchChapters = true,
                manualFetch = true,
            )
            assertTrue(result.isFailure)
            val partial = result.exceptionOrNull() as? PartialMergeUpdate
            assertNotNull(partial, "Expected PartialMergeUpdate when Alpha succeeded and Beta failed")
            assertEquals(listOf("/ch/6"), partial!!.chapters.map { it.url })

            // Alpha's new chapter is committed and Beta's existing chapters are completely untouched
            val chapters = getMergedChapters.await(ownerId, dedupe = false, applyFilter = false)
            assertTrue(chapters.any { it.url == "/ch/6" })
            assertTrue(chapters.any { it.id == seed.betaCh2Id && it.read })
            assertTrue(chapters.any { it.id == seed.betaCh3Id })

            // Disabling update on Beta skips Beta completely so refresh succeeds cleanly
            betaSource.fetchCount = 0
            rawDriver.execute(
                null,
                "UPDATE merge_origin SET `update` = 0 WHERE manga_id = $ownerId AND source = $SOURCE_BETA",
                0,
            )
            val clean = updateMangaFromRemote(
                manga = mangaRepo.getMangaById(ownerId),
                fetchDetails = false,
                fetchChapters = true,
                manualFetch = true,
            )
            assertTrue(clean.isSuccess)
            assertEquals(0, betaSource.fetchCount, "Origin with update=0 must not be fetched")
        }
    }

    @Test
    fun `switch is on and switching MergeUseSwitch off runs zero migration-60 statements during plain title refresh`() =
        runBlocking {
            assertTrue(MergeStoreSwitch.ENABLED)
            MergeUseSwitch.withEnabled(false) {
                assertFalse(MergeUseSwitch.enabled)

                val mangaId = handler.await(inTransaction = true) {
                    merge_storeQueries.insertMangaRow(
                        source = SOURCE_ALPHA, url = "/plain", artist = null, author = null, description = null,
                        genre = emptyList(), title = "Plain Title", status = 1L, thumbnailUrl = null, favorite = true,
                        lastUpdate = 0L, nextUpdate = 0L, initialized = true, viewer = 0L, chapterFlags = 0L,
                        coverLastModified = 0L, dateAdded = 1000L, filteredScanlators = null,
                        updateStrategy = eu.kanade.tachiyomi.source.model.UpdateStrategy.ALWAYS_UPDATE,
                        calculateInterval = 0L, lastModifiedAt = 1000L, favoriteModifiedAt = 1000L,
                        version = 1L, isSyncing = 0L, notes = "", memo = JsonObject(emptyMap()),
                    )
                    merge_storeQueries.lastRowId().executeAsOne()
                }
                val plainManga = mangaRepo.getMangaById(mangaId)
                alphaSource.chapters = listOf(sChapter("/p/1", "Ch 1", 1f))
                recorder.clear()

                val result = updateMangaFromRemote(plainManga, fetchDetails = false, fetchChapters = true).getOrThrow()
                assertEquals(listOf("/p/1"), result.newChapters.map { it.url })

                val touchedMigration60 = recorder.statements.filter { sql ->
                    MIGRATION_60_TABLES.any { table -> sql.contains(table, ignoreCase = true) }
                }
                assertEquals(emptyList<String>(), touchedMigration60)
            }
        }

    @Test
    fun `chapters that were read stay as unavailable when MangaDex takes them down`() = runBlocking {
        val plain = seedPlainTitle()
        val asked = mutableListOf<List<String>>()
        readable = { urls -> urls.also(asked::add).filterTo(hashSetOf()) { it == "/p/blocked" } }

        // The publisher's list: chapter 4 is new, chapter 1 comes again at another address, the rest is gone.
        alphaSource.chapters = listOf(sChapter("/o/4", "Ch 4", 4f), sChapter("/o/1", "Ch 1", 1f))
        val first = refresh(plain)
        assertEquals(listOf("/o/4"), first)
        assertEquals(
            listOf(
                "/o/4 unread",
                "/p/3 bookmarked unavailable",
                "/p/2 read unavailable",
                "/o/1 read",
            ),
            stored(plain),
        )
        assertEquals(listOf(setOf("/p/2", "/p/3", "/p/blocked")), asked.map { it.toSet() })

        // The next refresh asks nothing, writes nothing and brings nothing new.
        val before = chapterRepo.getChapterByMangaId(plain)
        assertEquals(emptyList<String>(), refresh(plain))
        assertEquals(before, chapterRepo.getChapterByMangaId(plain))
        assertEquals(1, asked.size)

        // Back on MangaDex it is an ordinary chapter again, still read. The publisher's chapter 3 takes the bookmark over.
        alphaSource.chapters = listOf(
            sChapter("/o/4", "Ch 4", 4f), sChapter("/o/3", "Ch 3", 3f), sChapter("/p/2", "Ch 2", 2f), sChapter("/o/1", "Ch 1", 1f),
        )
        assertEquals(emptyList<String>(), refresh(plain))
        assertEquals(listOf("/o/4 unread", "/o/3 bookmarked", "/p/2 read", "/o/1 read"), stored(plain))
    }

    @Test
    fun `without an answer from MangaDex nothing read is deleted, and other sources delete as before`() = runBlocking {
        val plain = seedPlainTitle()
        alphaSource.chapters = listOf(sChapter("/o/4", "Ch 4", 4f))
        readable = { throw java.io.IOException("offline") }
        refresh(plain)
        assertEquals(
            listOf("/o/4 unread", "/p/3 bookmarked", "/p/2 read", "/p/blocked read", "/p/1 read").sorted(),
            stored(plain).sorted(),
        )
        readable = { null }
        refresh(plain)
        assertEquals(listOf("/o/4 unread"), stored(plain))
    }

    private suspend fun refresh(mangaId: Long): List<String> =
        updateMangaFromRemote(mangaRepo.getMangaById(mangaId), fetchDetails = false, fetchChapters = true)
            .getOrThrow().newChapters.map { it.url }

    private suspend fun stored(mangaId: Long): List<String> =
        chapterRepo.getChapterByMangaId(mangaId).sortedBy { it.sourceOrder }.map { chapter ->
            listOfNotNull(
                chapter.url,
                "read".takeIf { chapter.read },
                "bookmarked".takeIf { chapter.bookmark },
                "unread".takeIf { !chapter.read && !chapter.bookmark },
                "unavailable".takeIf { chapter.unavailable },
            ).joinToString(" ")
        }

    private suspend fun seedPlainTitle(): Long = handler.await(inTransaction = true) {
        val q = merge_storeQueries
        q.insertMangaRow(
            source = SOURCE_ALPHA, url = "/taken", artist = null, author = null, description = null,
            genre = emptyList(), title = "Taken Down", status = 1L, thumbnailUrl = null, favorite = true,
            lastUpdate = 0L, nextUpdate = 0L, initialized = true, viewer = 0L, chapterFlags = 0L,
            coverLastModified = 0L, dateAdded = 1000L, filteredScanlators = null,
            updateStrategy = eu.kanade.tachiyomi.source.model.UpdateStrategy.ALWAYS_UPDATE,
            calculateInterval = 0L, lastModifiedAt = 1000L, favoriteModifiedAt = 1000L,
            version = 1L, isSyncing = 0L, notes = "", memo = JsonObject(emptyMap()),
        )
        val id = q.lastRowId().executeAsOne()
        fun chapter(url: String, number: Double, order: Long, read: Boolean = false, bookmark: Boolean = false) =
            q.insertChapterRow(
                mangaId = id, originId = null, url = url, name = "Ch ${number.toInt()}", scanlator = "Fans",
                read = read, bookmark = bookmark, lastPageRead = 0L, chapterNumber = number,
                sourceOrder = order, dateFetch = 10_000L - order, dateUpload = (number * 1000).toLong(),
                lastModifiedAt = 1000L, version = 1L, isSyncing = 0L, memo = JsonObject(emptyMap()),
            )
        chapter("/p/5", 5.0, 0)
        chapter("/p/3", 3.0, 1, bookmark = true)
        chapter("/p/2", 2.0, 2, read = true)
        chapter("/p/blocked", 2.0, 3, read = true)
        chapter("/p/1", 1.0, 4, read = true)
        id
    }

    // ---- fixtures ------------------------------------------------------------------------------

    private data class SeededConverted(
        val ownerId: Long,
        val alphaCh1Id: Long,
        val alphaCh2Id: Long,
        val betaCh2Id: Long,
        val betaCh3Id: Long,
    )

    private suspend fun seedConvertedTitle(): SeededConverted {
        val ids = handler.await(inTransaction = true) {
            val q = merge_storeQueries
            fun insertManga(source: Long, url: String, title: String, favorite: Boolean): Long {
                q.insertMangaRow(
                    source = source, url = url, artist = "Artist", author = "Author", description = "Desc",
                    genre = listOf("Action"), title = title, status = 1L, thumbnailUrl = null,
                    favorite = favorite, lastUpdate = 0L, nextUpdate = 0L, initialized = true, viewer = 0L,
                    chapterFlags = 0L, coverLastModified = 0L, dateAdded = 1000L, filteredScanlators = null,
                    updateStrategy = eu.kanade.tachiyomi.source.model.UpdateStrategy.ALWAYS_UPDATE,
                    calculateInterval = 0L, lastModifiedAt = 1000L, favoriteModifiedAt = 1000L,
                    version = 1L, isSyncing = 0L, notes = "", memo = JsonObject(emptyMap()),
                )
                return q.lastRowId().executeAsOne()
            }
            fun insertCh(
                mangaId: Long,
                url: String,
                name: String,
                read: Boolean,
                bookmark: Boolean,
                lastPage: Long,
                number: Double,
                order: Long,
            ): Long {
                q.insertChapterRow(
                    mangaId = mangaId, originId = null, url = url, name = name, scanlator = "Scans",
                    read = read, bookmark = bookmark, lastPageRead = lastPage, chapterNumber = number,
                    sourceOrder = order, dateFetch = 10_000L + order, dateUpload = (number * 1000).toLong(),
                    lastModifiedAt = 1000L, version = 1L, isSyncing = 0L, memo = JsonObject(emptyMap()),
                )
                return q.lastRowId().executeAsOne()
            }

            val parentId = insertManga(MERGED_SOURCE_ID, "/alpha", "Merged Title", favorite = true)
            val alphaId = insertManga(SOURCE_ALPHA, "/alpha", "Manga Alpha", favorite = false)
            val betaId = insertManga(SOURCE_BETA, "/beta", "Manga Beta", favorite = false)

            q.insertMergedRow(false, false, MergedMangaReference.CHAPTER_SORT_PRIORITY.toLong(), -1L, false, parentId, "/alpha", parentId, "/alpha", MERGED_SOURCE_ID)
            q.insertMergedRow(true, true, 0L, 0L, true, parentId, "/alpha", alphaId, "/alpha", SOURCE_ALPHA)
            q.insertMergedRow(false, true, 0L, 1L, true, parentId, "/alpha", betaId, "/beta", SOURCE_BETA)

            val alphaCh1 = insertCh(alphaId, "/ch/1", "Ch 1", read = true, bookmark = true, lastPage = 7, number = 1.0, order = 1)
            val alphaCh2 = insertCh(alphaId, "/ch/2", "Ch 2", read = false, bookmark = false, lastPage = 0, number = 2.0, order = 0)
            val betaCh2 = insertCh(betaId, "/ch/2", "Ch 2", read = true, bookmark = true, lastPage = 4, number = 2.0, order = 1)
            val betaCh3 = insertCh(betaId, "/ch/3", "Ch 3", read = false, bookmark = false, lastPage = 0, number = 3.0, order = 0)

            q.upsertHistoryMax(alphaCh1, Date(ALPHA_LAST_READ), ALPHA_TIME_READ)
            q.upsertHistoryMax(betaCh2, Date(BETA_LAST_READ), BETA_TIME_READ)

            listOf(parentId, alphaCh1, alphaCh2, betaCh2, betaCh3)
        }
        val conv = store.convert(ids[0], BackupReceipt("b-refresh", verified = true, dbGeneration = 1L))
        assertTrue(conv is Conversion.Converted, "Expected conversion to succeed, got $conv")
        return SeededConverted((conv as Conversion.Converted).ownerId, ids[1], ids[2], ids[3], ids[4])
    }

    private fun sChapter(url: String, name: String, number: Float): SChapter = SChapter.create().apply {
        this.url = url
        this.name = name
        this.chapter_number = number
        this.scanlator = "Scans"
        this.date_upload = (number * 1000).toLong()
    }

    private class FakeRefreshSource(
        override val id: Long,
        override val name: String,
    ) : HttpSource() {
        override val lang: String = "en"
        override val baseUrl: String = "https://$id.test"
        override val supportsLatest: Boolean = false
        var chapters: List<SChapter> = emptyList()
        var failWith: Throwable? = null
        var fetchCount: Int = 0

        override suspend fun getMangaUpdate(
            manga: SManga,
            chapters: List<SChapter>,
            fetchDetails: Boolean,
            fetchChapters: Boolean,
        ): SMangaUpdate {
            fetchCount++
            failWith?.let { throw it }
            return SMangaUpdate(manga, if (fetchChapters) this.chapters else chapters)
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
        private const val ALPHA_LAST_READ = 1_700_000_001_000L
        private const val ALPHA_TIME_READ = 45_000L
        private const val BETA_LAST_READ = 1_700_000_002_000L
        private const val BETA_TIME_READ = 90_000L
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
