package dev.errnolink.tsuzuki.data.merge

import android.content.Context
import android.content.SharedPreferences
import androidx.work.WorkManager
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.hippo.unifile.UniFile
import dev.errnolink.tsuzuki.data.merge.edit.MergeEdit
import dev.errnolink.tsuzuki.data.merge.store.FolderTokens
import dev.errnolink.tsuzuki.data.merge.store.MergeConversionStart
import dev.errnolink.tsuzuki.data.merge.store.MergeCovers
import dev.errnolink.tsuzuki.data.merge.store.MergeStore
import dev.errnolink.tsuzuki.data.merge.store.MergeStoreSwitch
import dev.errnolink.tsuzuki.extension.MutableTestPreferenceStore
import dev.errnolink.tsuzuki.sync.MergeEditGate
import dev.errnolink.tsuzuki.sync.MergeFences
import dev.errnolink.tsuzuki.sync.NekoMergeExchange
import dev.errnolink.tsuzuki.ui.history.readingCalendar
import eu.kanade.domain.chapter.interactor.SyncChaptersWithSource
import eu.kanade.domain.manga.interactor.GetExcludedScanlators
import eu.kanade.domain.manga.interactor.SmartSearchMerge
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.create.creators.MangaBackupCreator
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.online.all.MergedSource
import exh.md.handlers.StatusHandler
import exh.source.MERGED_SOURCE_ID
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import mihon.domain.chapter.interactor.FilterChaptersForDownload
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
import tachiyomi.data.DatabaseHandler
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
import tachiyomi.data.track.TrackRepositoryImpl
import tachiyomi.data.updates.UpdatesRepositoryImpl
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.GetMergedChaptersByMangaId
import tachiyomi.domain.chapter.interactor.ShouldUpdateDbChapter
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.history.interactor.GetNextChapters
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.domain.manga.interactor.GetConvertedMergeInfo
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetFlatMetadataById
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.GetMergedReferencesById
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.interactor.SetCustomMangaInfo
import tachiyomi.domain.manga.model.MergedMangaReference
import tachiyomi.domain.manga.repository.CustomMangaRepository
import tachiyomi.domain.manga.repository.MergeOriginRepository
import tachiyomi.domain.merge.MergeUseSwitch
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.domain.track.interactor.GetTracks
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.io.File
import java.time.ZoneOffset
import java.util.Date
import java.util.Properties

/**
 * Walks a reader's full day on a made-up library with [MergeStoreSwitch.ENABLED] and
 * [NekoMergeExchange.ENABLED] on, against a real SQLite database (`PRAGMA foreign_keys = ON`)
 * and real downloads directory:
 *
 * 1. An old 6969 merged title before it is updated: reads, updates, downloads, shows once in Library, Feed and History.
 * 2. The update via [MergeConversionStart] -> [MergeStore.convert].
 * 3. The same title after the update: reads, updates, downloads (including pre-update files), shows once in Library, Feed and History.
 * 4. A new merge of two ordinary library titles via [SmartSearchMerge]: no 6969 row created, all progress/categories/downloads kept, shows once everywhere.
 */
class ReaderDayWithMergesOnTest {

    private val previousInjekt = Injekt

    @TempDir
    lateinit var dir: File

    private lateinit var downloadsRoot: File
    private lateinit var driver: JdbcSqliteDriver
    private lateinit var db: Database
    private lateinit var handler: AndroidDatabaseHandler
    private lateinit var mangaRepo: MangaRepositoryImpl
    private lateinit var chapterRepo: ChapterRepositoryImpl
    private lateinit var mergeRepo: MangaMergeRepositoryImpl
    private lateinit var originRepo: MergeOriginRepositoryImpl
    private lateinit var historyRepo: HistoryRepositoryImpl
    private lateinit var updatesRepo: UpdatesRepositoryImpl
    private lateinit var categoryRepo: CategoryRepositoryImpl
    private lateinit var trackRepo: TrackRepositoryImpl
    private lateinit var getMergedChapters: GetMergedChaptersByMangaId
    private lateinit var getConvertedMergeInfo: GetConvertedMergeInfo
    private lateinit var getNextChapters: GetNextChapters
    private lateinit var updateChapter: UpdateChapter
    private lateinit var upsertHistory: UpsertHistory
    private lateinit var updateMangaFromRemote: UpdateMangaFromRemote
    private lateinit var downloadProvider: DownloadProvider
    private lateinit var downloadCache: DownloadCache
    private lateinit var downloadManager: DownloadManager
    private lateinit var store: MergeStore
    private lateinit var mergeEdit: MergeEdit
    private lateinit var smartSearchMerge: SmartSearchMerge
    private lateinit var sourceManager: SourceManager
    private lateinit var alphaSource: FakeDaySource
    private lateinit var betaSource: FakeDaySource
    private lateinit var gammaSource: FakeDaySource
    private lateinit var prefStore: MutableTestPreferenceStore
    private lateinit var syncPrefs: SyncPreferences

    private val sourcesById = mutableMapOf<Long, Source>()

    @BeforeEach
    fun setUp() {
        Injekt = InjektScope(DefaultRegistrar())
        mockkObject(WorkManager.Companion)
        every { WorkManager.getInstance(any<Context>()) } returns mockk(relaxed = true)
        downloadsRoot = File(dir, "downloads").apply { mkdirs() }
        val cacheDir = File(dir, "cache").apply { mkdirs() }

        prefStore = MutableTestPreferenceStore()
        val libraryPrefs = LibraryPreferences(prefStore)
        val downloadPrefs = DownloadPreferences(prefStore)
        syncPrefs = SyncPreferences(prefStore)

        val customManga = mockk<CustomMangaRepository>()
        every { customManga.get(any()) } returns null
        every { customManga.set(any()) } returns Unit
        val getCustomMangaInfo = GetCustomMangaInfo(customManga)
        val setCustomMangaInfo = SetCustomMangaInfo(customManga)

        Injekt.addSingleton<PreferenceStore>(prefStore)
        Injekt.addSingleton(libraryPrefs)
        Injekt.addSingleton(downloadPrefs)
        Injekt.addSingleton(syncPrefs)
        Injekt.addSingleton(getCustomMangaInfo)
        Injekt.addSingleton(setCustomMangaInfo)
        Injekt.addSingleton(Json { ignoreUnknownKeys = true })

        val sharedPrefs = mockk<SharedPreferences>(relaxed = true) {
            every { all } returns emptyMap<String, Any?>()
            every { edit() } returns mockk(relaxed = true)
        }
        val context = mockk<Context>(relaxed = true) {
            every { this@mockk.cacheDir } returns cacheDir
            every { getSharedPreferences(any(), any()) } returns sharedPrefs
            every { getSystemService(any<String>()) } returns mockk<android.app.NotificationManager>(relaxed = true)
        }

        alphaSource = FakeDaySource(SOURCE_ALPHA, "Alpha Scans")
        betaSource = FakeDaySource(SOURCE_BETA, "Beta Manga")
        gammaSource = FakeDaySource(SOURCE_GAMMA, "Gamma Press")
        sourcesById[SOURCE_ALPHA] = alphaSource
        sourcesById[SOURCE_BETA] = betaSource
        sourcesById[SOURCE_GAMMA] = gammaSource

        sourceManager = mockk {
            every { isInitialized } returns MutableStateFlow(true)
            every { sources } answers { MutableStateFlow(sourcesById.values.toList()) }
            every { getAll() } answers { sourcesById.values.toList() }
            every { getVisibleOnlineSources() } answers { sourcesById.values.filterIsInstance<HttpSource>() }
            every { getStubSources() } returns emptyList()
            every { this@mockk.get(any()) } answers { sourcesById[firstArg()] }
            every { getOrStub(any()) } answers {
                val id = firstArg<Long>()
                sourcesById[id] ?: StubSource(id, "", "")
            }
        }
        Injekt.addSingleton(sourceManager)

        val storageManager = mockk<StorageManager>(relaxed = true) {
            every { getDownloadsDirectory() } returns UniFile.fromFile(downloadsRoot)
            every { changes } returns MutableSharedFlow()
        }
        Injekt.addSingleton(storageManager)

        driver = JdbcSqliteDriver(
            "jdbc:sqlite:${File(dir, "reader-day.db").absolutePath}",
            Properties().apply {
                put("journal_mode", "WAL")
                put("foreign_keys", "true")
            },
        )
        Database.Schema.create(driver)
        db = Database(
            driver,
            Chapters.Adapter(MemoColumnAdapter),
            History.Adapter(DateColumnAdapter),
            Mangas.Adapter(StringListColumnAdapter, UpdateStrategyColumnAdapter, MemoColumnAdapter),
        )
        // One connection holds one transaction at a time, as Android's own lock sees to on a device.
        handler = AndroidDatabaseHandler(db, driver, Dispatchers.IO, Dispatchers.IO.limitedParallelism(1))
        Injekt.addSingleton<DatabaseHandler>(handler)

        mangaRepo = MangaRepositoryImpl(handler)
        chapterRepo = ChapterRepositoryImpl(handler)
        mergeRepo = MangaMergeRepositoryImpl(handler)
        originRepo = MergeOriginRepositoryImpl(handler)
        historyRepo = HistoryRepositoryImpl(handler)
        updatesRepo = UpdatesRepositoryImpl(handler)
        categoryRepo = CategoryRepositoryImpl(handler)
        trackRepo = TrackRepositoryImpl(handler)

        val getCategories = GetCategories(categoryRepo)
        val getManga = GetManga(mangaRepo)
        val getChapter = GetChapter(chapterRepo)
        val getChaptersByMangaId = GetChaptersByMangaId(chapterRepo)
        val getMergedRefs = GetMergedReferencesById(mergeRepo)
        val getTracks = GetTracks(trackRepo)
        getMergedChapters = GetMergedChaptersByMangaId(chapterRepo, getMergedRefs, originRepo)
        getConvertedMergeInfo = GetConvertedMergeInfo(originRepo)
        getNextChapters = GetNextChapters(getChaptersByMangaId, getMergedChapters, getManga, historyRepo, originRepo)
        val statusHandler = mockk<StatusHandler>(relaxed = true) {
            coEvery { pull(any()) } returns Unit
        }
        updateChapter = UpdateChapter(chapterRepo, statusHandler)
        upsertHistory = UpsertHistory(historyRepo)

        Injekt.addSingleton<MergeOriginRepository>(originRepo)
        Injekt.addSingleton(getCategories)
        Injekt.addSingleton(getManga)
        Injekt.addSingleton(getChapter)
        Injekt.addSingleton(getMergedRefs)
        Injekt.addSingleton(getTracks)
        Injekt.addSingleton(NetworkToLocalManga(mangaRepo))
        Injekt.addSingleton(FilterChaptersForDownload(getChaptersByMangaId, getMergedChapters, downloadPrefs, getCategories, originRepo))
        Injekt.addSingleton(mockk<ChapterCache>(relaxed = true))
        Injekt.addSingleton(mockk<eu.kanade.domain.source.service.SourcePreferences>(relaxed = true))
        Injekt.addSingleton(
            mockk<eu.kanade.tachiyomi.extension.ExtensionManager>(relaxed = true) {
                every { isInitialized } returns MutableStateFlow(true)
            },
        )

        downloadProvider = DownloadProvider(context, storageManager, libraryPrefs, downloadPrefs)
        Injekt.addSingleton(downloadProvider)
        downloadCache = DownloadCache(context, downloadProvider, sourceManager, lazy { Injekt.get() }, storageManager)
        Injekt.addSingleton(downloadCache)
        downloadManager = DownloadManager(
            context = context,
            provider = downloadProvider,
            cache = downloadCache,
            getCategories = getCategories,
            sourceManager = sourceManager,
            downloadPreferences = downloadPrefs,
            getManga = getManga,
            mergeOriginRepository = originRepo,
        )
        Injekt.addSingleton(downloadManager)

        val updateManga = UpdateManga(mangaRepo, FetchInterval(getChaptersByMangaId))
        val syncChapters = SyncChaptersWithSource(
            downloadManager = downloadManager,
            downloadProvider = downloadProvider,
            chapterRepository = chapterRepo,
            shouldUpdateDbChapter = ShouldUpdateDbChapter(),
            updateManga = updateManga,
            updateChapter = updateChapter,
            getChaptersByMangaId = getChaptersByMangaId,
            getExcludedScanlators = GetExcludedScanlators(handler),
            libraryPreferences = libraryPrefs,
            mangaDexStatus = statusHandler,
            handler = handler,
            mergeOriginRepository = originRepo,
        )
        updateMangaFromRemote = UpdateMangaFromRemote(
            sourceManager = sourceManager,
            chapterRepository = chapterRepo,
            mangaRepository = mangaRepo,
            syncChaptersWithSource = syncChapters,
            coverCache = mockk<CoverCache>(relaxed = true),
            libraryPreferences = libraryPrefs,
            downloadManager = downloadManager,
            mergeOriginRepository = originRepo,
            updateManga = updateManga,
        )
        Injekt.addSingleton(updateMangaFromRemote)
        sourcesById[MERGED_SOURCE_ID] = MergedSource()

        val folderTokens = FolderTokens { src, title ->
            downloadProvider.getSourceDirName(sourceManager.getOrStub(src)) to downloadProvider.getMangaDirName(title)
        }
        val metadata = GetFlatMetadataById(MangaMetadataRepositoryImpl(handler))
        val creator = MangaBackupCreator(handler, getCategories, sourceManager, getCustomMangaInfo, metadata)
        store = MergeStore(
            handler = handler,
            creator = creator,
            getCategories = getCategories,
            getCustomMangaInfo = getCustomMangaInfo,
            setCustomMangaInfo = setCustomMangaInfo,
            folders = folderTokens,
            covers = MergeCovers { File(dir, "cover-$it") },
        )
        mergeEdit = MergeEdit(
            handler = handler,
            creator = creator,
            folders = folderTokens,
            editGate = { MergeEditGate.refusal(syncPrefs) },
            fences = MergeFences(File(dir, "merge_fences")),
        )
        Injekt.addSingleton(mergeEdit)
        smartSearchMerge = SmartSearchMerge(handler, mergeEdit)
    }

    @AfterEach
    fun tearDown() {
        MergeUseSwitch.setEnabled(false)
        driver.close()
        unmockkObject(WorkManager.Companion)
        Injekt = previousInjekt
    }

    @Test
    fun `reader day with switches on covers old merge before update, the update, after update, and a new merge`() =
        runBlocking {
            assertTrue(MergeStoreSwitch.ENABLED, "MergeStoreSwitch.ENABLED must be on")
            assertTrue(NekoMergeExchange.ENABLED, "NekoMergeExchange.ENABLED must be on")

            val seed = seedLibrary()

            MergeUseSwitch.withEnabled(true) {
                // ================================================================================
                // 1. BEFORE THE UPDATE: old 6969 merged title works with switches on
                // ================================================================================
                val libraryBefore = mangaRepo.getLibraryManga()
                assertEquals(
                    setOf(seed.parentId, seed.starlightId, seed.starlightAltId),
                    libraryBefore.map { it.id }.toSet(),
                    "Old merged title must show once in Library alongside the two ordinary titles",
                )
                val dawnLibBefore = libraryBefore.single { it.id == seed.parentId }
                assertEquals(4L, dawnLibBefore.totalChapters)
                assertEquals(1L, dawnLibBefore.readCount)
                assertEquals(3L, dawnLibBefore.unreadCount)
                assertEquals(1L, dawnLibBefore.bookmarkCount)

                // Reading: chapter list dedupes by priority (Alpha Ch 2 beats Beta Ch 2), reader reads Alpha Ch 2
                val chaptersBefore = getMergedChapters.await(seed.parentId, dedupe = true, applyFilter = true)
                assertEquals(listOf(1.0, 2.0, 3.0), chaptersBefore.map { it.chapterNumber }.sorted())
                assertEquals(seed.alphaCh2Id, chaptersBefore.single { it.chapterNumber == 2.0 }.id)
                assertEquals(seed.alphaCh2Id, getNextChapters.await(seed.parentId, onlyUnread = true).first().id)

                updateChapter.await(ChapterUpdate(id = seed.alphaCh2Id, read = true, bookmark = true, lastPageRead = 14L))
                upsertHistory.await(HistoryUpdate(seed.alphaCh2Id, Date(DAY1_NOON), 120_000L))
                assertFalse(
                    chapterRepo.getChapterById(seed.betaCh2Id)!!.read,
                    "Reading Alpha's /ch/2 must not mark Beta's /ch/2 read",
                )

                // Updating: both origins publish new chapters via MergedSource
                alphaSource.chaptersByUrl["/dawn-blade"] = listOf(
                    sChapter("/ch/1", "Ch 1", 1f, DAY1_MORNING),
                    sChapter("/ch/2", "Ch 2", 2f, DAY1_MORNING + 1_000L),
                    sChapter("/ch/4", "Ch 4", 4f, DAY1_NOON + 10_000L),
                )
                betaSource.chaptersByUrl["/dawn-blade-beta"] = listOf(
                    sChapter("/ch/2", "Ch 2", 2f, DAY1_MORNING + 2_000L),
                    sChapter("/ch/3", "Ch 3", 3f, DAY1_MORNING + 3_000L),
                    sChapter("/ch/5", "Ch 5", 5f, DAY1_NOON + 20_000L),
                )
                val refreshBefore = updateMangaFromRemote(
                    manga = mangaRepo.getMangaById(seed.parentId),
                    fetchDetails = false,
                    fetchChapters = true,
                    manualFetch = false,
                ).getOrThrow()
                assertEquals(
                    setOf("/ch/4", "/ch/5"),
                    refreshBefore.newChapters.map { it.url }.toSet(),
                    "stored: " + listOf(seed.alphaPartId, seed.betaPartId).map { id -> chapterRepo.getChapterByMangaId(id).map { it.url to it.dateFetch } },
                )
                assertTrue(chapterRepo.getChapterById(seed.alphaCh1Id)!!.read)
                assertTrue(chapterRepo.getChapterById(seed.alphaCh2Id)!!.read)
                assertEquals(14L, chapterRepo.getChapterById(seed.alphaCh2Id)!!.lastPageRead)

                // Downloads: existing Alpha Ch 1 download found; queue Beta Ch 3 on the 6969 parent and save its file
                val alphaPartManga = mangaRepo.getMangaById(seed.alphaPartId)
                val betaPartManga = mangaRepo.getMangaById(seed.betaPartId)
                val alphaCh1 = chapterRepo.getChapterById(seed.alphaCh1Id)!!
                val betaCh3 = chapterRepo.getChapterById(seed.betaCh3Id)!!
                assertEquals(setOf(seed.alphaCh1Id), downloadManager.getDownloadedChapterIds(listOf(alphaCh1), alphaPartManga))
                downloadManager.downloadChapters(mangaRepo.getMangaById(seed.parentId), listOf(betaCh3), autoStart = false, asked = false)
                assertEquals(listOf(seed.betaCh3Id to SOURCE_BETA), downloadManager.queueState.value.map { it.chapter.id to it.source.id })
                downloadManager.clearQueue()
                writeDownloadPage(betaSource, betaPartManga, betaCh3)
                assertEquals(setOf(seed.betaCh3Id), downloadManager.getDownloadedChapterIds(listOf(betaCh3), betaPartManga))

                // Feed and History: old merged title shows once (Feed under parentId; legacy History on the read part)
                val feedBefore = updatesRepo.subscribeAll(0L, 50L, unread = null, started = null, bookmarked = null, hideExcludedScanlators = true).first()
                val dawnFeedBefore = feedBefore.filter { it.mangaId == seed.parentId || it.mangaId == seed.alphaPartId || it.mangaId == seed.betaPartId }
                assertTrue(dawnFeedBefore.all { it.mangaId == seed.parentId }, "Feed must list old merge chapters only under parentId")
                assertTrue(setOf("/ch/4", "/ch/5").all { url -> dawnFeedBefore.any { it.chapterUrl == url } })

                val historyBefore = historyRepo.getHistory("", null, null, null).first()
                val dawnHistoryBefore = historyBefore.filter { it.mangaId == seed.parentId || it.mangaId == seed.alphaPartId || it.mangaId == seed.betaPartId }
                assertEquals(1, dawnHistoryBefore.size, "Old merged title must appear once in History")
                assertEquals(seed.alphaPartId, dawnHistoryBefore.single().mangaId)
                assertEquals(seed.alphaCh2Id, dawnHistoryBefore.single().chapterId)
                val calendarBefore = readingCalendar(ZoneOffset.UTC).first()
                assertEquals(
                    1,
                    calendarBefore.values.flatMap { it.books }.count { it.cover.mangaId == seed.parentId || it.cover.mangaId == seed.alphaPartId || it.cover.mangaId == seed.betaPartId },
                    "Old merged title must appear once per day in reading calendar",
                )

                // ================================================================================
                // 2. THE UPDATE: convert old 6969 merged title via MergeConversionStart
                // ================================================================================
                val start = MergeConversionStart(
                    enabled = MergeStoreSwitch.ENABLED,
                    store = store,
                    expected = {
                        (mangaRepo.getFavorites() + mergeRepo.getMergedManga()).mapTo(HashSet()) { it.source to it.url }
                    },
                    backup = {
                        val keys = (mangaRepo.getFavorites() + mergeRepo.getMergedManga()).mapTo(HashSet()) { it.source to it.url }
                        "tsuzuki_before_merge_update.tachibk" to keys
                    },
                    downloading = { false },
                    busy = { false },
                )
                assertEquals(1, start.waiting())
                assertEquals(MergeConversionStart.Result.Done(moved = 1, left = 0), start.run())
                assertEquals(0, start.waiting())
                assertTrue(db.mangasQueries.getAll().executeAsList().none { it.source == MERGED_SOURCE_ID })

                val ownerId = db.merge_storeQueries.convertedOwnerIds().executeAsOne()
                val convertedInfo = getConvertedMergeInfo.await(ownerId)
                assertNotNull(convertedInfo)
                assertEquals(listOf(SOURCE_ALPHA, SOURCE_BETA), convertedInfo!!.activeOrigins.map { it.source })
                // Every piece of reader state survived conversion intact
                val ch1AfterConv = chapterRepo.getChapterById(seed.alphaCh1Id)!!
                val ch2AfterConv = chapterRepo.getChapterById(seed.alphaCh2Id)!!
                assertEquals(ownerId, ch1AfterConv.mangaId)
                assertTrue(ch1AfterConv.read && ch1AfterConv.bookmark && ch1AfterConv.lastPageRead == 20L)
                assertTrue(ch2AfterConv.read && ch2AfterConv.bookmark && ch2AfterConv.lastPageRead == 14L)
                assertEquals(listOf(seed.actionCategoryId), categoryRepo.getCategoriesByMangaId(ownerId).map { it.id })
                val tracksAfterConv = trackRepo.getTracksByMangaId(ownerId)
                assertEquals(1, tracksAfterConv.size)
                assertEquals(42L, tracksAfterConv.single().remoteId)

                // ================================================================================
                // 3. AFTER THE UPDATE: same converted title reads, updates, downloads, shows once
                // ================================================================================
                val libraryAfter = mangaRepo.getLibraryManga()
                assertEquals(
                    setOf(ownerId, seed.starlightId, seed.starlightAltId),
                    libraryAfter.map { it.id }.toSet(),
                    "Converted title must show once in Library",
                )
                val dawnLibAfter = libraryAfter.single { it.id == ownerId }
                assertEquals(6L, dawnLibAfter.totalChapters)
                assertEquals(2L, dawnLibAfter.readCount)
                assertEquals(4L, dawnLibAfter.unreadCount)
                assertEquals(2L, dawnLibAfter.bookmarkCount)

                // Reading: next unread chapter is Beta Ch 3; reader reads it
                val chaptersAfter = getMergedChapters.await(ownerId, dedupe = true, applyFilter = true)
                assertEquals(listOf(1.0, 2.0, 3.0, 4.0, 5.0), chaptersAfter.map { it.chapterNumber }.sorted())
                assertEquals(seed.betaCh3Id, getNextChapters.await(ownerId, onlyUnread = true).first().id)

                updateChapter.await(ChapterUpdate(id = seed.betaCh3Id, read = true, lastPageRead = 25L))
                upsertHistory.await(HistoryUpdate(seed.betaCh3Id, Date(DAY1_EVENING), 150_000L))

                // Updating: both origins publish Ch 6 and Ch 7 via per-origin converted refresh
                alphaSource.chaptersByUrl["/dawn-blade"] = alphaSource.chaptersByUrl.getValue("/dawn-blade") +
                    sChapter("/ch/6", "Ch 6", 6f, DAY1_EVENING + 10_000L)
                betaSource.chaptersByUrl["/dawn-blade-beta"] = betaSource.chaptersByUrl.getValue("/dawn-blade-beta") +
                    sChapter("/ch/7", "Ch 7", 7f, DAY1_EVENING + 20_000L)
                val refreshAfter = updateMangaFromRemote(
                    manga = mangaRepo.getMangaById(ownerId),
                    fetchDetails = false,
                    fetchChapters = true,
                    manualFetch = false,
                ).getOrThrow()
                assertEquals(setOf("/ch/6", "/ch/7"), refreshAfter.newChapters.map { it.url }.toSet())
                assertTrue(chapterRepo.getChapterById(seed.alphaCh1Id)!!.read)
                assertTrue(chapterRepo.getChapterById(seed.alphaCh2Id)!!.read)
                assertTrue(chapterRepo.getChapterById(seed.betaCh3Id)!!.read)

                // Downloads: both pre-update files (Alpha Ch 1 + Beta Ch 3) are STILL found, and new download queues to Beta
                val ownerManga = mangaRepo.getMangaById(ownerId)
                val allOwnerChapters = chapterRepo.getChapterByMangaId(ownerId)
                assertEquals(2, downloadManager.getDownloadCount(ownerManga))
                assertEquals(
                    setOf(seed.alphaCh1Id, seed.betaCh3Id),
                    downloadManager.getDownloadedChapterIds(allOwnerChapters, ownerManga),
                )
                val betaCh5 = allOwnerChapters.single { it.url == "/ch/5" }
                downloadManager.downloadChapters(ownerManga, listOf(betaCh5), autoStart = false, asked = false)
                assertEquals(listOf(betaCh5.id to SOURCE_BETA), downloadManager.queueState.value.map { it.chapter.id to it.source.id })
                downloadManager.clearQueue()

                // Feed and History: converted title shows once under ownerId with per-origin sources
                val feedAfter = updatesRepo.subscribeAll(0L, 50L, unread = null, started = null, bookmarked = null, hideExcludedScanlators = true).first()
                val dawnFeedAfter = feedAfter.filter { it.mangaId == ownerId }
                assertEquals(SOURCE_ALPHA, dawnFeedAfter.single { it.chapterUrl == "/ch/6" }.sourceId)
                assertEquals(SOURCE_BETA, dawnFeedAfter.single { it.chapterUrl == "/ch/7" }.sourceId)

                val historyAfter = historyRepo.getHistory("", null, null, null).first()
                val dawnHistoryAfter = historyAfter.filter { it.mangaId == ownerId }
                assertEquals(1, dawnHistoryAfter.size, "Converted title must appear once in History")
                assertEquals(seed.betaCh3Id, dawnHistoryAfter.single().chapterId)
                val calendarAfter = readingCalendar(ZoneOffset.UTC).first()
                val dawnDayBooks = calendarAfter.values.flatMap { it.books }.filter { it.cover.mangaId == ownerId }
                assertEquals(1, dawnDayBooks.size, "Converted title must appear once per day in reading calendar")
                assertEquals(
                    setOf(seed.alphaCh1Id, seed.alphaCh2Id, seed.betaCh3Id),
                    dawnDayBooks.single().entries.map { it.chapterId }.toSet(),
                )

                // ================================================================================
                // 4. NEW MERGE OF TWO ORDINARY TITLES: no 6969 row, all state kept, shows once
                // ================================================================================
                val mergedStarlightId = smartSearchMerge.attach(seed.starlightId, listOf(seed.starlightAltId))
                assertEquals(seed.starlightId, mergedStarlightId)
                assertTrue(db.mangasQueries.getAll().executeAsList().none { it.source == MERGED_SOURCE_ID })

                val starlightInfo = getConvertedMergeInfo.await(mergedStarlightId)
                assertNotNull(starlightInfo)
                assertEquals(listOf(SOURCE_ALPHA, SOURCE_GAMMA), starlightInfo!!.activeOrigins.map { it.source })

                val libraryFinal = mangaRepo.getLibraryManga()
                assertEquals(
                    setOf(ownerId, mergedStarlightId),
                    libraryFinal.map { it.id }.toSet(),
                    "Both merged titles must appear once each in Library",
                )
                val starlightLib = libraryFinal.single { it.id == mergedStarlightId }
                assertEquals(4L, starlightLib.totalChapters)
                assertEquals(1L, starlightLib.readCount)
                assertEquals(3L, starlightLib.unreadCount)
                assertEquals(1L, starlightLib.bookmarkCount)

                // Progress, categories, and pre-existing downloads of both ordinary titles survived the merge
                val sCh1 = chapterRepo.getChapterById(seed.starlightCh1Id)!!
                val sgCh2 = chapterRepo.getChapterById(seed.starlightAltCh2Id)!!
                assertTrue(sCh1.read && sCh1.bookmark && sCh1.lastPageRead == 18L)
                assertEquals(7L, sgCh2.lastPageRead)
                assertEquals(
                    setOf(seed.actionCategoryId, seed.scifiCategoryId),
                    categoryRepo.getCategoriesByMangaId(mergedStarlightId).map { it.id }.toSet(),
                )
                val starlightManga = mangaRepo.getMangaById(mergedStarlightId)
                assertEquals(2, downloadManager.getDownloadCount(starlightManga))

                // Reading, refreshing, Feed and History on the newly merged title
                assertEquals(
                    listOf(1.0, 2.0, 3.0),
                    getMergedChapters.await(mergedStarlightId, dedupe = true, applyFilter = true).map { it.chapterNumber }.sorted(),
                )
                alphaSource.chaptersByUrl["/starlight"] = listOf(
                    sChapter("/s/1", "Ch 1", 1f, DAY1_MORNING),
                    sChapter("/s/2", "Ch 2", 2f, DAY1_MORNING + 1_000L),
                )
                gammaSource.chaptersByUrl["/starlight-gamma"] = listOf(
                    sChapter("/sg/2", "Ch 2", 2f, DAY1_MORNING + 2_000L),
                    sChapter("/sg/3", "Ch 3", 3f, DAY1_MORNING + 3_000L),
                    sChapter("/sg/4", "Ch 4", 4f, DAY1_EVENING + 30_000L),
                )
                val starlightRefresh = updateMangaFromRemote(
                    manga = starlightManga,
                    fetchDetails = false,
                    fetchChapters = true,
                    manualFetch = false,
                ).getOrThrow()
                assertEquals(listOf("/sg/4"), starlightRefresh.newChapters.map { it.url })

                val feedFinal = updatesRepo.subscribeAll(0L, 50L, unread = null, started = null, bookmarked = null, hideExcludedScanlators = true).first()
                assertEquals(
                    SOURCE_GAMMA,
                    feedFinal.single { it.mangaId == mergedStarlightId && it.chapterUrl == "/sg/4" }.sourceId,
                )
                val starlightHistory = historyRepo.getHistory("", null, null, null).first()
                    .filter { it.mangaId == mergedStarlightId || it.mangaId == seed.starlightAltId }
                assertEquals(1, starlightHistory.size, "Newly merged title must appear once in History")
                assertEquals(mergedStarlightId, starlightHistory.single().mangaId)

                assertEquals(emptyList<Any>(), db.merge_storeQueries.foreignKeyViolations().executeAsList())
            }
        }

    // ---- fixtures ------------------------------------------------------------------------------

    private data class SeededDay(
        val actionCategoryId: Long,
        val scifiCategoryId: Long,
        val parentId: Long,
        val alphaPartId: Long,
        val betaPartId: Long,
        val alphaCh1Id: Long,
        val alphaCh2Id: Long,
        val betaCh2Id: Long,
        val betaCh3Id: Long,
        val starlightId: Long,
        val starlightAltId: Long,
        val starlightCh1Id: Long,
        val starlightAltCh2Id: Long,
        val starlightAltCh3Id: Long,
    )

    private suspend fun seedLibrary(): SeededDay {
        val seed = handler.await(inTransaction = true) {
            val q = merge_storeQueries
            categoriesQueries.insert(name = "Action", order = 1L, flags = 0L, hidden = 0L)
            val actionCat = q.lastRowId().executeAsOne()
            categoriesQueries.insert(name = "Sci-Fi", order = 2L, flags = 0L, hidden = 0L)
            val scifiCat = q.lastRowId().executeAsOne()

            fun insertManga(source: Long, url: String, title: String, favorite: Boolean): Long {
                q.insertMangaRow(
                    source = source, url = url, artist = "Artist", author = "Author", description = "Desc",
                    genre = listOf("Action"), title = title, status = 1L, thumbnailUrl = null,
                    favorite = favorite, lastUpdate = 0L, nextUpdate = 0L, initialized = true, viewer = 0L,
                    chapterFlags = 0L, coverLastModified = 0L, dateAdded = 1_000L, filteredScanlators = null,
                    updateStrategy = UpdateStrategy.ALWAYS_UPDATE, calculateInterval = 0L,
                    lastModifiedAt = 1_000L, favoriteModifiedAt = if (favorite) 1_000L else null,
                    version = 1L, isSyncing = 0L, notes = "", memo = JsonObject(emptyMap()),
                )
                return q.lastRowId().executeAsOne()
            }

            fun insertChapter(
                mangaId: Long,
                url: String,
                name: String,
                number: Double,
                order: Long,
                read: Boolean = false,
                bookmark: Boolean = false,
                lastPageRead: Long = 0L,
                dateFetch: Long = DAY1_MORNING,
            ): Long {
                q.insertChapterRow(
                    mangaId = mangaId, originId = null, url = url, name = name, scanlator = "Scans",
                    read = read, bookmark = bookmark, lastPageRead = lastPageRead, chapterNumber = number,
                    sourceOrder = order, dateFetch = dateFetch, dateUpload = dateFetch,
                    lastModifiedAt = 1_000L, version = 1L, isSyncing = 0L, memo = JsonObject(emptyMap()),
                )
                return q.lastRowId().executeAsOne()
            }

            // Old 6969 merged title + two hidden parts
            val parentId = insertManga(MERGED_SOURCE_ID, "/dawn-blade", "Dawn Blade", favorite = true)
            val alphaPartId = insertManga(SOURCE_ALPHA, "/dawn-blade", "Dawn Blade", favorite = false)
            val betaPartId = insertManga(SOURCE_BETA, "/dawn-blade-beta", "Dawn Blade (Beta)", favorite = false)
            mergedQueries.insert(false, false, MergedMangaReference.CHAPTER_SORT_PRIORITY.toLong(), -1L, false, parentId, "/dawn-blade", parentId, "/dawn-blade", MERGED_SOURCE_ID)
            mergedQueries.insert(true, true, 0L, 0L, true, parentId, "/dawn-blade", alphaPartId, "/dawn-blade", SOURCE_ALPHA)
            mergedQueries.insert(false, true, 0L, 1L, true, parentId, "/dawn-blade", betaPartId, "/dawn-blade-beta", SOURCE_BETA)
            q.insertCategoryLink(parentId, actionCat)
            q.insertTrackRow(
                mangaId = parentId, syncId = 1L, remoteId = 42L, libraryId = 0L, title = "Dawn Blade",
                lastChapterRead = 1.0, totalChapters = 10L, status = 1L, score = 8.0,
                remoteUrl = "https://myanimelist.net/manga/42", startDate = 0L, finishDate = 0L, private = false,
            )

            val alphaCh1Id = insertChapter(alphaPartId, "/ch/1", "Ch 1", 1.0, 0L, read = true, bookmark = true, lastPageRead = 20L, dateFetch = DAY1_MORNING)
            val alphaCh2Id = insertChapter(alphaPartId, "/ch/2", "Ch 2", 2.0, 1L, dateFetch = DAY1_MORNING + 1_000L)
            val betaCh2Id = insertChapter(betaPartId, "/ch/2", "Ch 2", 2.0, 0L, dateFetch = DAY1_MORNING + 2_000L)
            val betaCh3Id = insertChapter(betaPartId, "/ch/3", "Ch 3", 3.0, 1L, dateFetch = DAY1_MORNING + 3_000L)
            q.upsertHistoryMax(alphaCh1Id, Date(DAY1_MORNING), 90_000L)

            // Two ordinary library titles
            val starlightId = insertManga(SOURCE_ALPHA, "/starlight", "Starlight", favorite = true)
            val starlightAltId = insertManga(SOURCE_GAMMA, "/starlight-gamma", "Starlight (Alt)", favorite = true)
            q.insertCategoryLink(starlightId, actionCat)
            q.insertCategoryLink(starlightAltId, scifiCat)

            val starlightCh1Id = insertChapter(starlightId, "/s/1", "Ch 1", 1.0, 0L, read = true, bookmark = true, lastPageRead = 18L, dateFetch = DAY1_MORNING)
            insertChapter(starlightId, "/s/2", "Ch 2", 2.0, 1L, dateFetch = DAY1_MORNING + 1_000L)
            val starlightAltCh2Id = insertChapter(starlightAltId, "/sg/2", "Ch 2", 2.0, 0L, lastPageRead = 7L, dateFetch = DAY1_MORNING + 2_000L)
            val starlightAltCh3Id = insertChapter(starlightAltId, "/sg/3", "Ch 3", 3.0, 1L, dateFetch = DAY1_MORNING + 3_000L)
            q.upsertHistoryMax(starlightCh1Id, Date(DAY1_MORNING), 60_000L)
            q.upsertHistoryMax(starlightAltCh2Id, Date(DAY1_MORNING + 60_000L), 45_000L)

            SeededDay(
                actionCategoryId = actionCat,
                scifiCategoryId = scifiCat,
                parentId = parentId,
                alphaPartId = alphaPartId,
                betaPartId = betaPartId,
                alphaCh1Id = alphaCh1Id,
                alphaCh2Id = alphaCh2Id,
                betaCh2Id = betaCh2Id,
                betaCh3Id = betaCh3Id,
                starlightId = starlightId,
                starlightAltId = starlightAltId,
                starlightCh1Id = starlightCh1Id,
                starlightAltCh2Id = starlightAltCh2Id,
                starlightAltCh3Id = starlightAltCh3Id,
            )
        }

        // Pre-existing downloads on disk before the day starts
        writeDownloadPage(alphaSource, mangaRepo.getMangaById(seed.alphaPartId), chapterRepo.getChapterById(seed.alphaCh1Id)!!)
        writeDownloadPage(alphaSource, mangaRepo.getMangaById(seed.starlightId), chapterRepo.getChapterById(seed.starlightCh1Id)!!)
        writeDownloadPage(gammaSource, mangaRepo.getMangaById(seed.starlightAltId), chapterRepo.getChapterById(seed.starlightAltCh3Id)!!)
        return seed
    }

    private suspend fun writeDownloadPage(
        source: Source,
        manga: tachiyomi.domain.manga.model.Manga,
        chapter: tachiyomi.domain.chapter.model.Chapter,
    ) {
        val sourceDir = downloadProvider.getSourceDirName(source)
        val titleDir = downloadProvider.getMangaDirName(manga.ogTitle)
        val chDir = downloadProvider.getChapterDirName(chapter.name, chapter.scanlator, chapter.url)
        val mangaDir = File(downloadsRoot, "$sourceDir/$titleDir")
        File(mangaDir, "$chDir/001.jpg").apply {
            parentFile!!.mkdirs()
            writeText("PAGE")
        }
        downloadCache.addChapter(chDir, UniFile.fromFile(mangaDir)!!, manga)
    }

    private fun sChapter(url: String, name: String, number: Float, dateUpload: Long): SChapter = SChapter.create().apply {
        this.url = url
        this.name = name
        this.chapter_number = number
        this.scanlator = "Scans"
        this.date_upload = dateUpload
    }

    private class FakeDaySource(
        override val id: Long,
        override val name: String,
    ) : HttpSource() {
        override val baseUrl: String = "https://example.invalid/$id"
        override val lang: String = "en"
        override val supportsLatest: Boolean = false
        val chaptersByUrl = mutableMapOf<String, List<SChapter>>()

        override suspend fun getMangaUpdate(
            manga: SManga,
            chapters: List<SChapter>,
            fetchDetails: Boolean,
            fetchChapters: Boolean,
        ): SMangaUpdate = SMangaUpdate(
            manga = manga,
            chapters = if (fetchChapters) chaptersByUrl[manga.url].orEmpty() else emptyList(),
        )

        override fun popularMangaRequest(page: Int) = throw UnsupportedOperationException()
        override fun popularMangaParse(response: okhttp3.Response) = throw UnsupportedOperationException()
        override fun latestUpdatesRequest(page: Int) = throw UnsupportedOperationException()
        override fun latestUpdatesParse(response: okhttp3.Response) = throw UnsupportedOperationException()
        override fun searchMangaRequest(page: Int, query: String, filters: eu.kanade.tachiyomi.source.model.FilterList) =
            throw UnsupportedOperationException()
        override fun searchMangaParse(response: okhttp3.Response) = throw UnsupportedOperationException()
        override fun mangaDetailsParse(response: okhttp3.Response) = throw UnsupportedOperationException()
        override fun chapterListParse(response: okhttp3.Response) = throw UnsupportedOperationException()
        override fun pageListParse(response: okhttp3.Response) = throw UnsupportedOperationException()
        override fun imageUrlParse(response: okhttp3.Response) = throw UnsupportedOperationException()
    }

    private companion object {
        const val SOURCE_ALPHA = 1001L
        const val SOURCE_BETA = 2002L
        const val SOURCE_GAMMA = 3003L

        const val DAY1_MORNING = 1_700_000_000_000L
        const val DAY1_NOON = 1_700_000_400_000L
        const val DAY1_EVENING = 1_700_000_800_000L
    }
}
