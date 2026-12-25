package dev.errnolink.tsuzuki.data.merge.ids

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.lifecycle.SavedStateHandle
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.hippo.unifile.UniFile
import dev.errnolink.tsuzuki.data.library.UpdatedChapterTargets
import dev.errnolink.tsuzuki.data.merge.store.BackupReceipt
import dev.errnolink.tsuzuki.data.merge.store.Conversion
import dev.errnolink.tsuzuki.data.merge.store.FolderTokens
import dev.errnolink.tsuzuki.data.merge.store.MergeCovers
import dev.errnolink.tsuzuki.data.merge.store.MergeStore
import dev.errnolink.tsuzuki.extension.MutableTestPreferenceStore
import dev.errnolink.tsuzuki.widget.NewChapterWidgetStore
import dev.errnolink.tsuzuki.widget.NewChapters
import dev.errnolink.tsuzuki.widget.WidgetBackground
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.track.interactor.TrackChapter
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.data.backup.create.creators.MangaBackupCreator
import eu.kanade.tachiyomi.data.database.models.ChapterImpl
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.online.all.MergedSource
import eu.kanade.presentation.manga.components.ChapterDownloadAction
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel
import eu.kanade.tachiyomi.ui.reader.loader.PageLoader
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import exh.source.MERGED_SOURCE_ID
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertSame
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
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.GetMergedChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.history.interactor.GetNextChapters
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetConvertedMergeInfo
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetFlatMetadataById
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.GetMangaWithChapters
import tachiyomi.domain.manga.interactor.GetMergedMangaById
import tachiyomi.domain.manga.interactor.GetMergedReferencesById
import tachiyomi.domain.manga.interactor.SetCustomMangaInfo
import tachiyomi.domain.manga.model.MergedMangaReference
import tachiyomi.domain.manga.repository.CustomMangaRepository
import tachiyomi.domain.manga.repository.MergeOriginRepository
import tachiyomi.domain.merge.MergeUseSwitch
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.io.File
import java.util.Properties

/**
 * Tests for Review Finding 4 (resolving old/moved manga IDs in reader, widget, notifications, and history)
 * and Finding 11 point 4 (reader download deletion and WebView source when primary extension is uninstalled).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MergeIdsResolutionTest {

    private val previousInjekt = Injekt

    @TempDir
    lateinit var dir: File

    private lateinit var rawDriver: JdbcSqliteDriver
    private lateinit var db: Database
    private lateinit var handler: AndroidDatabaseHandler
    private lateinit var store: MergeStore
    private lateinit var mangaRepo: MangaRepositoryImpl
    private lateinit var chapterRepo: ChapterRepositoryImpl
    private lateinit var mergeRepo: MangaMergeRepositoryImpl
    private lateinit var originRepo: MergeOriginRepositoryImpl
    private lateinit var historyRepo: HistoryRepositoryImpl
    private lateinit var getManga: GetManga
    private lateinit var getChapter: GetChapter
    private lateinit var getChaptersByMangaId: GetChaptersByMangaId
    private lateinit var getMergedChapters: GetMergedChaptersByMangaId
    private lateinit var getConvertedMergeInfo: GetConvertedMergeInfo
    private lateinit var getNextChapters: GetNextChapters
    private lateinit var prefStore: MutableTestPreferenceStore
    private lateinit var sourceManager: SourceManager
    private lateinit var app: Application
    private val sourcesById = mutableMapOf<Long, Source>()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        Injekt = InjektScope(DefaultRegistrar())
        val cacheDir = File(dir, "cache").apply { mkdirs() }
        val downloadsRoot = File(dir, "downloads").apply { mkdirs() }

        prefStore = MutableTestPreferenceStore()
        val libraryPrefs = LibraryPreferences(prefStore)
        val downloadPrefs = DownloadPreferences(prefStore)
        val securityPrefs = SecurityPreferences(prefStore)
        val customManga = mockk<CustomMangaRepository>()
        every { customManga.get(any()) } returns null
        every { customManga.set(any()) } returns Unit

        val sharedPrefs = mockk<SharedPreferences>(relaxed = true) {
            every { all } returns emptyMap<String, Any?>()
            every { edit() } returns mockk(relaxed = true)
        }
        app = mockk(relaxed = true) {
            every { this@mockk.cacheDir } returns cacheDir
            every { getSharedPreferences(any(), any()) } returns sharedPrefs
            every { applicationContext } returns this
        }

        Injekt.addSingleton<Application>(app)
        Injekt.addSingleton<Context>(app)
        Injekt.addSingleton<PreferenceStore>(prefStore)
        Injekt.addSingleton(libraryPrefs)
        Injekt.addSingleton(downloadPrefs)
        Injekt.addSingleton(securityPrefs)
        Injekt.addSingleton(GetCustomMangaInfo(customManga))
        Injekt.addSingleton(Json { ignoreUnknownKeys = true })

        sourcesById[SOURCE_ALPHA] = FakeHttpSource(SOURCE_ALPHA, "Alpha Scans")
        sourcesById[SOURCE_BETA] = FakeHttpSource(SOURCE_BETA, "Beta Manga")
        sourcesById[MERGED_SOURCE_ID] = mockk<MergedSource>(relaxed = true) {
            every { id } returns MERGED_SOURCE_ID
            every { name } returns "MergedSource"
        }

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

        rawDriver = JdbcSqliteDriver(
            "jdbc:sqlite:${File(dir, "merge-ids-resolution.db").absolutePath}",
            Properties().apply {
                put("journal_mode", "WAL")
                put("foreign_keys", "true")
            },
        )
        Database.Schema.create(rawDriver)
        db = Database(
            rawDriver,
            Chapters.Adapter(MemoColumnAdapter),
            History.Adapter(DateColumnAdapter),
            Mangas.Adapter(StringListColumnAdapter, UpdateStrategyColumnAdapter, MemoColumnAdapter),
        )
        handler = AndroidDatabaseHandler(db, rawDriver, Dispatchers.IO)
        Injekt.addSingleton<DatabaseHandler>(handler)

        mangaRepo = MangaRepositoryImpl(handler)
        chapterRepo = ChapterRepositoryImpl(handler)
        mergeRepo = MangaMergeRepositoryImpl(handler)
        originRepo = MergeOriginRepositoryImpl(handler)
        historyRepo = HistoryRepositoryImpl(handler)
        val categories = GetCategories(CategoryRepositoryImpl(handler))

        getManga = GetManga(mangaRepo)
        getChapter = GetChapter(chapterRepo)
        getChaptersByMangaId = GetChaptersByMangaId(chapterRepo)
        getMergedChapters = GetMergedChaptersByMangaId(
            chapterRepository = chapterRepo,
            getMergedReferencesById = GetMergedReferencesById(mergeRepo),
            mergeOriginRepository = originRepo,
        )
        getConvertedMergeInfo = GetConvertedMergeInfo(originRepo)
        getNextChapters = GetNextChapters(
            getChaptersByMangaId = getChaptersByMangaId,
            getMergedChaptersByMangaId = getMergedChapters,
            getManga = getManga,
            historyRepository = historyRepo,
            mergeOriginRepository = originRepo,
        )

        Injekt.addSingleton<MergeOriginRepository>(originRepo)
        Injekt.addSingleton(getManga)
        Injekt.addSingleton(getChapter)
        Injekt.addSingleton(getConvertedMergeInfo)
        Injekt.addSingleton(categories)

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
    }

    @AfterEach
    fun tearDown() {
        rawDriver.close()
        Injekt = previousInjekt
        Dispatchers.resetMain()
    }

    private data class SeededMerge(
        val parentId: Long,
        val alphaId: Long,
        val betaId: Long,
        val alphaCh1Id: Long,
        val betaCh2Id: Long,
    )

    private suspend fun seedLegacyMerge(): SeededMerge = handler.await(inTransaction = true) {
        val q = merge_storeQueries
        fun insertManga(source: Long, url: String, title: String, favorite: Boolean): Long {
            q.insertMangaRow(
                source = source, url = url, artist = "Artist", author = "Author", description = "Desc",
                genre = listOf("Action"), title = title, status = 1L, thumbnailUrl = null,
                favorite = favorite, lastUpdate = 0L, nextUpdate = 0L, initialized = true, viewer = 0L,
                chapterFlags = 0L, coverLastModified = 0L, dateAdded = 1_000L, filteredScanlators = null,
                updateStrategy = eu.kanade.tachiyomi.source.model.UpdateStrategy.ALWAYS_UPDATE,
                calculateInterval = 0L, lastModifiedAt = 1_000L, favoriteModifiedAt = 1_000L,
                version = 1L, isSyncing = 0L, notes = "", memo = JsonObject(emptyMap()),
            )
            return q.lastRowId().executeAsOne()
        }
        fun insertCh(mangaId: Long, url: String, name: String, number: Double, order: Long, dateFetch: Long): Long {
            q.insertChapterRow(
                mangaId = mangaId, originId = null, url = url, name = name, scanlator = "Group",
                read = false, bookmark = false, lastPageRead = 0L, chapterNumber = number,
                sourceOrder = order, dateFetch = dateFetch, dateUpload = dateFetch,
                lastModifiedAt = 1_000L, version = 1L, isSyncing = 0L, memo = JsonObject(emptyMap()),
            )
            return q.lastRowId().executeAsOne()
        }

        val parentId = insertManga(MERGED_SOURCE_ID, "/alpha", "Merged Title", favorite = true)
        val alphaId = insertManga(SOURCE_ALPHA, "/alpha", "Alpha Title", favorite = false)
        val betaId = insertManga(SOURCE_BETA, "/beta", "Beta Title", favorite = false)

        q.insertMergedRow(false, false, MergedMangaReference.CHAPTER_SORT_PRIORITY.toLong(), -1L, false, parentId, "/alpha", parentId, "/alpha", MERGED_SOURCE_ID)
        q.insertMergedRow(true, true, 0L, 0L, true, parentId, "/alpha", alphaId, "/alpha", SOURCE_ALPHA)
        q.insertMergedRow(false, true, 0L, 1L, true, parentId, "/alpha", betaId, "/beta", SOURCE_BETA)

        val alphaCh1 = insertCh(alphaId, "/ch/1", "Ch. 1", 1.0, 1L, 10_000L)
        val betaCh2 = insertCh(betaId, "/ch/2", "Ch. 2", 2.0, 0L, 20_000L)
        SeededMerge(parentId, alphaId, betaId, alphaCh1, betaCh2)
    }

    private suspend fun convert(parentId: Long): Long {
        val result = store.convert(parentId, BackupReceipt("b-ids", verified = true, dbGeneration = 1L))
        assertTrue(result is Conversion.Converted, "Expected conversion to succeed, got $result")
        return (result as Conversion.Converted).ownerId
    }

    private fun createReaderViewModel(
        downloadManager: DownloadManager = mockk(relaxed = true),
        trackChapter: TrackChapter = mockk(relaxed = true),
    ): ReaderViewModel {
        val trackPrefs = TrackPreferences(prefStore)
        trackPrefs.autoUpdateTrack().set(true)
        return ReaderViewModel(
            savedState = SavedStateHandle(),
            sourceManager = sourceManager,
            downloadManager = downloadManager,
            downloadProvider = mockk(relaxed = true),
            tempFileManager = mockk(relaxed = true),
            imageSaver = mockk(relaxed = true),
            readerPreferences = ReaderPreferences(prefStore),
            basePreferences = BasePreferences(mockk(relaxed = true), prefStore),
            downloadPreferences = DownloadPreferences(prefStore),
            trackPreferences = trackPrefs,
            trackChapter = trackChapter,
            getManga = getManga,
            getChaptersByMangaId = getChaptersByMangaId,
            getNextChapters = getNextChapters,
            upsertHistory = UpsertHistory(historyRepo),
            updateChapter = UpdateChapter(chapterRepo, mockk(relaxed = true)),
            setMangaViewerFlags = mockk(relaxed = true),
            getIncognitoState = mockk(relaxed = true),
            libraryPreferences = LibraryPreferences(prefStore),
            syncPreferences = SyncPreferences(prefStore),
            uiPreferences = UiPreferences(prefStore),
            getFlatMetadataById = GetFlatMetadataById(MangaMetadataRepositoryImpl(handler)),
            getMergedMangaById = GetMergedMangaById(mergeRepo),
            getMergedReferencesById = GetMergedReferencesById(mergeRepo),
            getMergedChaptersByMangaId = getMergedChapters,
            getConvertedMergeInfo = getConvertedMergeInfo,
        )
    }

    @Test
    fun `reader initial load resolves old parent id after conversion`() = runBlocking {
        MergeUseSwitch.withEnabled(true) {
            val seeded = seedLegacyMerge()
            val ownerId = convert(seeded.parentId)

            val vm = createReaderViewModel()
            // Even if network pages cannot load in a unit test, manga must resolve to ownerId instead of returning false.
            val result = vm.init(seeded.parentId, seeded.betaCh2Id, page = null)
            assertEquals(ownerId, vm.manga?.id, "Reader initial load should resolve old parent id to ownerId (result=$result)")
            assertNotNull(vm.state.value.convertedMerge, "Converted merge info should be loaded for resolved owner")
        }
    }

    @Test
    fun `open reader whose title converts meanwhile writes progress, history and trackers to the moved title`() = runBlocking {
        MergeUseSwitch.withEnabled(true) {
            val seeded = seedLegacyMerge()
            val trackChapter = mockk<TrackChapter>(relaxed = true)
            val vm = createReaderViewModel(trackChapter = trackChapter)

            // Simulate reader opened on legacy 6969 parent before conversion runs in background.
            val oldParent = getManga.await(seeded.parentId)!!
            val oldBeta = getManga.await(seeded.betaId)!!
            val ch = ChapterImpl().apply {
                id = seeded.betaCh2Id
                manga_id = seeded.betaId
                url = "/ch/2"
                name = "Ch. 2"
                chapter_number = 2f
                last_page_read = 0
            }
            val rc = ReaderChapter(ch).apply {
                val pages = listOf(ReaderPage(0, "u0", "i0"), ReaderPage(1, "u1", "i1")).onEach { it.chapter = this }
                state = ReaderChapter.State.Loaded(pages)
                pageLoader = object : PageLoader() {
                    override var isLocal: Boolean = true
                    override suspend fun getPages(): List<ReaderPage> = pages
                }
            }
            val stateField = ReaderViewModel::class.java.getDeclaredField("mutableState").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val stateFlow = stateField.get(vm) as MutableStateFlow<ReaderViewModel.State>
            stateFlow.value = ReaderViewModel.State(
                manga = oldParent,
                mergedManga = mapOf(seeded.betaId to oldBeta),
                viewerChapters = ViewerChapters(rc, null, null).apply { ref() },
            )
            ReaderViewModel::class.java.getDeclaredField("chapterList").apply { isAccessible = true }.set(vm, listOf(rc))

            // Now conversion runs while the reader stays open.
            val ownerId = convert(seeded.parentId)

            // Reader completes the chapter and saves history.
            val updateProgress = ReaderViewModel::class.java.getDeclaredMethod(
                "updateChapterProgress",
                ReaderChapter::class.java,
                eu.kanade.tachiyomi.source.model.Page::class.java,
                Boolean::class.javaPrimitiveType,
                kotlin.coroutines.Continuation::class.java,
            ).apply { isAccessible = true }
            kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn<Any?> { cont ->
                updateProgress.invoke(vm, rc, rc.pages!!.last(), false, cont)
            }
            vm.updateHistory()

            assertEquals(ownerId, vm.manga?.id, "Open reader should move its manga state to the converted owner")
            assertNotNull(vm.state.value.convertedMerge, "Open reader should load convertedMerge after moving")
            assertTrue(getChapter.await(seeded.betaCh2Id)!!.read, "Chapter read mark must be saved on moved title")
            assertTrue(historyRepo.getHistoryByMangaId(ownerId).any { it.chapterId == seeded.betaCh2Id }, "History must belong to moved title")
            coVerify(timeout = 2_000) { trackChapter.await(any(), ownerId, 2.0) }
        }
    }

    @Test
    fun `pinned widget title survives conversion and rewrites stored pin to owner id`() = runBlocking {
        MergeUseSwitch.withEnabled(true) {
            val seeded = seedLegacyMerge()
            val widgetStore = NewChapterWidgetStore(prefStore)
            val pinSince = 5_000L
            widgetStore.save(widgetId = 42, background = WidgetBackground.Opaque, mangaIds = listOf(seeded.parentId), now = pinSince)

            val ownerId = convert(seeded.parentId)

            val newChapters = NewChapters(
                store = widgetStore,
                getManga = getManga,
                getMangaWithChapters = GetMangaWithChapters(mangaRepo, chapterRepo),
                getMergedChapters = getMergedChapters,
                getCategories = GetCategories(CategoryRepositoryImpl(handler)),
                libraryPreferences = LibraryPreferences(prefStore),
                securityPreferences = SecurityPreferences(prefStore),
                mergeOriginRepository = originRepo,
            )

            val emitted = withTimeout(5_000) {
                newChapters.subscribe(42).first { it.titles.isNotEmpty() }
            }
            assertEquals(ownerId, emitted.titles.single().mangaId)
            val rewrittenPin = widgetStore[42]?.titles?.single()
            assertEquals(ownerId, rewrittenPin?.mangaId, "Widget pin should be rewritten to ownerId")
            assertEquals(pinSince, rewrittenPin?.since, "Widget pin should keep its original since timestamp")
        }
    }

    @Test
    fun `history resume and legacy notification targets resolve old ids after conversion`() = runBlocking {
        MergeUseSwitch.withEnabled(true) {
            val seeded = seedLegacyMerge()
            val ownerId = convert(seeded.parentId)

            // History entry holding old parentId before conversion still resumes the chapter on ownerId.
            val resumed = getNextChapters.await(seeded.parentId, seeded.betaCh2Id, onlyUnread = false)
            assertTrue(resumed.isNotEmpty(), "GetNextChapters should resolve old parent id to ownerId")
            assertEquals(seeded.betaCh2Id, resumed.first().id)
            assertEquals(ownerId, resumed.first().mangaId)

            // Legacy 2-arg UpdatedChapterTargets holding old partId resolves the chapter after conversion.
            val targets = UpdatedChapterTargets(arrayOf("/ch/2"), longArrayOf(seeded.betaId))
            val resolved = targets.resolve(getChapter)
            assertEquals(listOf(seeded.betaCh2Id), resolved.map { it.id })
        }
    }

    @Test
    fun `reader deletes downloaded chapter and resolves webview source even when primary extension is uninstalled`() = runBlocking {
        MergeUseSwitch.withEnabled(true) {
            val seeded = seedLegacyMerge()
            val ownerId = convert(seeded.parentId)

            // Uninstall primary extension (SOURCE_ALPHA), keeping attached SOURCE_BETA installed.
            val betaSource = sourcesById[SOURCE_BETA] as HttpSource
            sourcesById.remove(SOURCE_ALPHA)

            val downloadManager = mockk<DownloadManager>(relaxed = true)
            val vm = createReaderViewModel(downloadManager = downloadManager)
            val owner = getManga.await(ownerId)!!
            val converted = getConvertedMergeInfo.await(ownerId)!!
            val betaChapter = getChapter.await(seeded.betaCh2Id)!!

            val chImpl = ChapterImpl().apply {
                id = betaChapter.id
                manga_id = betaChapter.mangaId
                origin_id = betaChapter.originId
                url = betaChapter.url
                name = betaChapter.name
            }
            val rc = ReaderChapter(chImpl)
            val stateField = ReaderViewModel::class.java.getDeclaredField("mutableState").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val stateFlow = stateField.get(vm) as MutableStateFlow<ReaderViewModel.State>
            stateFlow.value = ReaderViewModel.State(
                manga = owner,
                convertedMerge = converted,
                viewerChapters = ViewerChapters(rc, null, null).apply { ref() },
            )

            // Finding 11.4: deleting a downloaded chapter must not abort when primary source is uninstalled.
            vm.handleDownloadAction(betaChapter, ChapterDownloadAction.DELETE)
            coVerify(timeout = 2_000) {
                downloadManager.deleteChapters(
                    listOf(betaChapter),
                    owner,
                    any(),
                    ignoreCategoryExclusion = true,
                )
            }

            // Reader WebView source should resolve to the active chapter's installed attached HttpSource.
            assertSame(betaSource, vm.getSource())
        }
    }

    private class FakeHttpSource(
        override val id: Long,
        override val name: String,
    ) : HttpSource() {
        override val lang: String = "en"
        override val baseUrl: String = "https://$id.test"
        override val supportsLatest: Boolean = false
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

    private companion object {
        const val SOURCE_ALPHA = 101L
        const val SOURCE_BETA = 202L
    }
}
