package eu.kanade.tachiyomi.ui.manga

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import cafe.adriel.voyager.core.annotation.InternalVoyagerApi
import cafe.adriel.voyager.core.model.ScreenModelStore
import cafe.adriel.voyager.core.model.screenModelScope
import cafe.adriel.voyager.core.screen.Screen
import dev.errnolink.tsuzuki.data.merge.edit.AttachResult
import dev.errnolink.tsuzuki.data.merge.edit.MergeEdit
import dev.errnolink.tsuzuki.data.merge.store.BackupReceipt
import dev.errnolink.tsuzuki.data.merge.store.Conversion
import dev.errnolink.tsuzuki.data.merge.store.FolderTokens
import dev.errnolink.tsuzuki.data.merge.store.MergeCovers
import dev.errnolink.tsuzuki.data.merge.store.MergeStore
import dev.errnolink.tsuzuki.extension.MutableTestPreferenceStore
import dev.errnolink.tsuzuki.sync.MergeFences
import eu.kanade.domain.chapter.interactor.GetAvailableScanlators
import eu.kanade.domain.chapter.interactor.SetReadStatus
import eu.kanade.domain.manga.interactor.GetExcludedScanlators
import eu.kanade.domain.manga.interactor.SetExcludedScanlators
import eu.kanade.domain.manga.interactor.SmartSearchMerge
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.track.interactor.AddTracks
import eu.kanade.domain.track.interactor.RefreshTracks
import eu.kanade.domain.track.interactor.TrackChapter
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.tachiyomi.data.backup.create.creators.MangaBackupCreator
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.track.BaseTracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import exh.source.MERGED_SOURCE_ID
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import java.io.File
import java.util.Properties
import java.util.concurrent.Executors
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import mihon.domain.chapter.interactor.FilterChaptersForDownload
import mihon.domain.source.interactor.UpdateMangaFromRemote
import mihon.domain.source.models.RemoteMangaUpdate
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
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
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.chapter.interactor.DeleteChapters
import tachiyomi.domain.chapter.interactor.GetMergedChaptersByMangaId
import tachiyomi.domain.chapter.interactor.SetMangaDefaultChapterFlags
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.libraryUpdateError.interactor.DeleteLibraryUpdateErrors
import tachiyomi.domain.libraryUpdateError.interactor.InsertLibraryUpdateErrors
import tachiyomi.domain.libraryUpdateErrorMessage.interactor.InsertLibraryUpdateErrorMessages
import tachiyomi.domain.manga.interactor.GetConvertedMergeInfo
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetDuplicateLibraryManga
import tachiyomi.domain.manga.interactor.GetFlatMetadataById
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.GetMangaWithChapters
import tachiyomi.domain.manga.interactor.GetMergedMangaById
import tachiyomi.domain.manga.interactor.GetMergedReferencesById
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.interactor.SetCustomMangaInfo
import tachiyomi.domain.manga.interactor.SetMangaChapterFlags
import tachiyomi.domain.manga.interactor.UpdateMergedSettings
import tachiyomi.domain.manga.model.MergeOrigin
import tachiyomi.domain.manga.repository.CustomMangaRepository
import tachiyomi.domain.manga.repository.MergeOriginRepository
import tachiyomi.domain.merge.MergeUseSwitch
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.InsertTrack
import tachiyomi.domain.track.model.Track
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar

class MangaScreenModelMergeTest {

    private val previousInjekt = Injekt

    @TempDir
    lateinit var dir: File

    private lateinit var driver: JdbcSqliteDriver
    private lateinit var db: Database
    private lateinit var handler: AndroidDatabaseHandler
    private lateinit var mangaRepo: MangaRepositoryImpl
    private lateinit var chapterRepo: ChapterRepositoryImpl
    private lateinit var mergeRepo: MangaMergeRepositoryImpl
    private lateinit var originRepo: MergeOriginRepositoryImpl
    private lateinit var store: MergeStore
    private lateinit var mergeEdit: MergeEdit
    private lateinit var smartSearchMerge: SmartSearchMerge
    private lateinit var sourceManager: SourceManager
    private lateinit var downloadCache: DownloadCache
    private lateinit var prefStore: MutableTestPreferenceStore
    private lateinit var lifecycleOwner: TestLifecycleOwner
    private lateinit var context: Context
    private val modelHolders = mutableListOf<String>()
    private val modelJobs = mutableListOf<Job>()

    @BeforeEach
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.getStackTraceString(any()) } returns ""
        every { Log.println(any(), any(), any()) } returns 0

        Injekt = InjektScope(DefaultRegistrar())
        prefStore = MutableTestPreferenceStore()
        Injekt.addSingleton<PreferenceStore>(prefStore)
        Injekt.addSingleton(LibraryPreferences(prefStore))
        Injekt.addSingleton(SourcePreferences(prefStore))

        val customManga = mockk<CustomMangaRepository>()
        every { customManga.get(any()) } returns null
        every { customManga.set(any()) } returns Unit
        Injekt.addSingleton(GetCustomMangaInfo(customManga))
        Injekt.addSingleton<RefreshTracks>(mockk(relaxed = true))

        sourceManager = mockk {
            every { isInitialized } returns MutableStateFlow(true)
            every { getAll() } returns emptyList()
            every { getStubSources() } returns emptyList()
            every { this@mockk.get(any()) } returns null
            every { getOrStub(any()) } answers { StubSource(firstArg(), "en", "Source ${firstArg<Long>()}") }
        }
        Injekt.addSingleton(sourceManager)

        driver = JdbcSqliteDriver(
            "jdbc:sqlite:${File(dir, "manga-screen-model.db").absolutePath}",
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
        handler = AndroidDatabaseHandler(db, driver, Dispatchers.IO)
        mangaRepo = MangaRepositoryImpl(handler)
        chapterRepo = ChapterRepositoryImpl(handler)
        mergeRepo = MangaMergeRepositoryImpl(handler)
        originRepo = MergeOriginRepositoryImpl(handler)
        Injekt.addSingleton<MergeOriginRepository>(originRepo)

        val categories = GetCategories(CategoryRepositoryImpl(handler))
        val metadata = GetFlatMetadataById(MangaMetadataRepositoryImpl(handler))
        val creator = MangaBackupCreator(handler, categories, sourceManager, GetCustomMangaInfo(customManga), metadata)
        val folders = FolderTokens { src, title -> "src-$src" to "dir-$title" }
        store = MergeStore(
            handler = handler,
            creator = creator,
            getCategories = categories,
            setCustomMangaInfo = SetCustomMangaInfo(customManga),
            folders = folders,
            covers = MergeCovers { File(dir, "cover-$it") },
        )
        mergeEdit = MergeEdit(
            handler = handler,
            creator = creator,
            folders = folders,
            editGate = { null },
            fences = MergeFences(File(dir, "fences")),
        )
        Injekt.addSingleton(mergeEdit)
        smartSearchMerge = SmartSearchMerge(handler, mergeEdit)

        downloadCache = mockk(relaxed = true) {
            every { changes } returns MutableSharedFlow<Unit>(replay = 1).apply { tryEmit(Unit) }
            every { getDownloadedChapterIds(any(), any(), any()) } returns emptySet()
            every { getDownloadedChapterIds(any(), any(), any(), any(), any()) } answers {
                val chapters = firstArg<List<tachiyomi.domain.chapter.model.Chapter>>()
                val sourceDir = arg<String?>(3)
                val titleDir = arg<String?>(4)
                if (sourceDir == "src-$SOURCE_BETA" && titleDir == "dir-Beta") {
                    chapters.map { it.id }.toSet()
                } else {
                    emptySet()
                }
            }
        }

        val prefs = mockk<SharedPreferences>(relaxed = true) {
            every { getLong(any(), any()) } returns System.currentTimeMillis()
        }
        context = mockk(relaxed = true) {
            every { getSharedPreferences(any(), any()) } returns prefs
        }
        lifecycleOwner = TestLifecycleOwner()
    }

    @OptIn(InternalVoyagerApi::class)
    @AfterEach
    fun tearDown() {
        // Closed as the app closes a page: the scope first, so nothing touches the lifecycle after it.
        modelHolders.forEach { holder ->
            ScreenModelStore.onDispose(mockk<Screen> { every { key } returns holder })
        }
        modelHolders.clear()
        // A query still running while the database closes can lock up SQLite for the next test.
        runBlocking { withTimeout(20.seconds) { modelJobs.joinAll() } }
        modelJobs.clear()
        runBlocking { withContext(mainDispatcher) { lifecycleOwner.destroy() } }
        MergeUseSwitch.setEnabled(false)
        driver.close()
        Injekt = previousInjekt
        unmockkStatic(Log::class)
    }

    @Test
    fun `a signed in reader's title page knows it before the database has answered about its trackers`() = runBlocking {
        val id = insertManga(SOURCE_ALPHA, "/alpha", "Alpha", favorite = true)
        insertChapter(id, "/a/1", "Ch 1", 1.0, 0L, scanlator = "GroupA")
        suspend fun signedInOn(loggedIn: List<BaseTracker>) = withTimeout(5.seconds) {
            val model = createModel(id, loggedIn, tracksOfTitle = MutableSharedFlow())
            (model.state.first { it is MangaScreenModel.State.Success } as MangaScreenModel.State.Success).hasLoggedInTrackers
        }
        assertTrue(signedInOn(listOf(mockk<BaseTracker>(relaxed = true))))
        assertFalse(signedInOn(emptyList()))
    }

    @Test
    fun `opening MangaScreenModel with a legacy id from before conversion shows the new owner title`() = runBlocking {
        val alphaId = insertManga(SOURCE_ALPHA, "/alpha", "Alpha", favorite = true)
        val betaId = insertManga(SOURCE_BETA, "/beta", "Beta", favorite = true)
        insertChapter(alphaId, "/a/1", "Ch 1", 1.0, 0L, scanlator = "GroupA")
        insertChapter(betaId, "/b/2", "Ch 2", 2.0, 0L, scanlator = "GroupB")
        val legacyParentId = insertLegacyMerged(alphaId, betaId)

        MergeUseSwitch.withEnabled(true) {
            val converted = store.convert(legacyParentId, BackupReceipt("backup", true, 1L))
            assertTrue(converted is Conversion.Converted)
            val ownerId = (converted as Conversion.Converted).ownerId

            val model = createModel(legacyParentId)
            val success = withTimeout(5.seconds) {
                model.state.first { it is MangaScreenModel.State.Success && it.manga.id == ownerId }
                    as MangaScreenModel.State.Success
            }
            assertEquals(ownerId, success.manga.id)
            assertEquals(ownerId, model.manga?.id)
        }
    }

    @Test
    fun `an open MangaScreenModel switches to the new owner when its title converts while open`() = runBlocking {
        val alphaId = insertManga(SOURCE_ALPHA, "/alpha2", "Alpha 2", favorite = true)
        val betaId = insertManga(SOURCE_BETA, "/beta2", "Beta 2", favorite = true)
        insertChapter(alphaId, "/a/1", "Ch 1", 1.0, 0L, scanlator = "GroupA")
        insertChapter(betaId, "/b/2", "Ch 2", 2.0, 0L, scanlator = "GroupB")
        val legacyParentId = insertLegacyMerged(alphaId, betaId)

        MergeUseSwitch.withEnabled(true) {
            val model = createModel(legacyParentId)
            withTimeout(5.seconds) {
                model.state.first { it is MangaScreenModel.State.Success && it.manga.id == legacyParentId }
            }

            val converted = store.convert(legacyParentId, BackupReceipt("backup", true, 1L))
            assertTrue(converted is Conversion.Converted)
            val ownerId = (converted as Conversion.Converted).ownerId

            val moved = withTimeout(5.seconds) {
                model.state.first { it is MangaScreenModel.State.Success && it.manga.id == ownerId }
                    as MangaScreenModel.State.Success
            }
            assertEquals(ownerId, moved.manga.id)
            assertEquals(SOURCE_ALPHA, moved.source.id)
        }
    }

    @Test
    fun `changing main source updates State Success source and detaching to one origin preserves converted download and scanlator handling`() =
        runBlocking {
            val alphaId = insertManga(SOURCE_ALPHA, "/alpha3", "Alpha", favorite = true)
            val betaId = insertManga(SOURCE_BETA, "/beta3", "Beta", favorite = true)
            insertChapter(alphaId, "/a/1", "Ch 1", 1.0, 0L, scanlator = "AlphaGroup")
            val betaCh = insertChapter(betaId, "/b/2", "Ch 2", 2.0, 0L, scanlator = "BetaGroup")

            MergeUseSwitch.withEnabled(true) {
                assertTrue(mergeEdit.attach(alphaId, listOf(betaId)) is AttachResult.Success)
                // Parent recovery chapter (origin_id = NULL) with a scanlator that must NOT leak into availableScanlators
                insertChapter(alphaId, "/recovery/99", "Ch 99", 99.0, 1L, scanlator = "RecoveryGroup")
                val model = createModel(alphaId)
                val initial = withTimeout(5.seconds) {
                    model.state.first { it is MangaScreenModel.State.Success && it.mergedData != null }
                        as MangaScreenModel.State.Success
                }
                assertEquals(SOURCE_ALPHA, initial.source.id)

                val betaRef = initial.mergedData!!.references.single { it.mangaSourceId == SOURCE_BETA }
                model.changeMainSource(betaRef)

                val afterMainSwap = withTimeout(5.seconds) {
                    model.state.first {
                        it is MangaScreenModel.State.Success && it.manga.source == SOURCE_BETA && it.source.id == SOURCE_BETA
                    } as MangaScreenModel.State.Success
                }
                assertEquals(SOURCE_BETA, afterMainSwap.source.id, "State.Success.source must update when main source changes")

                val alphaRef = afterMainSwap.mergedData!!.references.single { it.mangaSourceId == SOURCE_ALPHA }
                model.deleteMerge(alphaRef, onRestored = {})

                val afterDetach = withTimeout(5.seconds) {
                    model.state.first {
                        it is MangaScreenModel.State.Success &&
                            it.mergedData == null &&
                            it.chapters.any { ch -> ch.id == betaCh }
                    } as MangaScreenModel.State.Success
                }
                val betaItem = afterDetach.chapters.single { it.id == betaCh }
                assertEquals(
                    Download.State.DOWNLOADED,
                    betaItem.downloadState,
                    "1-origin converted title must keep looking up preserved (sourceDir, titleDir) downloads",
                )
                assertFalse(
                    "RecoveryGroup" in afterDetach.availableScanlators,
                    "1-origin converted title must keep using converted scanlators so recovery chapters do not leak",
                )
            }
        }

    @Test
    fun `opening or holding MangaScreenModel on a gone id without alias transitions to NotFound without crashing`() =
        runBlocking {
            MergeUseSwitch.withEnabled(true) {
                val missingModel = createModel(999_999L)
                val missingState = withTimeout(5.seconds) {
                    missingModel.state.first { it is MangaScreenModel.State.NotFound }
                }
                assertTrue(missingState is MangaScreenModel.State.NotFound)

                val plainId = insertManga(SOURCE_ALPHA, "/will-vanish", "Vanish", favorite = false)
                val liveModel = createModel(plainId)
                withTimeout(5.seconds) {
                    liveModel.state.first { it is MangaScreenModel.State.Success && it.manga.id == plainId }
                }
                handler.await(inTransaction = true) {
                    merge_storeQueries.deleteMangaRows(listOf(plainId))
                }
                val afterDelete = withTimeout(5.seconds) {
                    liveModel.state.first { it is MangaScreenModel.State.NotFound }
                }
                assertTrue(afterDelete is MangaScreenModel.State.NotFound)
            }
        }

    @Test
    fun `EditMergedSettings dialog stays live on main source change and mergeCandidate always signals onFinished`() =
        runBlocking {
            val alphaId = insertManga(SOURCE_ALPHA, "/alpha4", "Alpha 4", favorite = true)
            val betaId = insertManga(SOURCE_BETA, "/beta4", "Beta 4", favorite = true)

            MergeUseSwitch.withEnabled(true) {
                assertTrue(mergeEdit.attach(alphaId, listOf(betaId)) is AttachResult.Success)
                val model = createModel(alphaId)
                val initial = withTimeout(5.seconds) {
                    model.state.first { it is MangaScreenModel.State.Success && it.mergedData != null }
                        as MangaScreenModel.State.Success
                }
                model.showEditMergedSettingsDialog()
                assertEquals(MangaScreenModel.Dialog.EditMergedSettings, (model.state.value as MangaScreenModel.State.Success).dialog)

                val betaRef = initial.mergedData!!.references.single { it.mangaSourceId == SOURCE_BETA }
                model.changeMainSource(betaRef)
                val afterSwap = withTimeout(5.seconds) {
                    model.state.first {
                        it is MangaScreenModel.State.Success &&
                            it.mergedData?.converted?.activeOrigins?.firstOrNull { o -> o.isPrimary }?.source == SOURCE_BETA
                    } as MangaScreenModel.State.Success
                }
                assertEquals(MangaScreenModel.Dialog.EditMergedSettings, afterSwap.dialog)
                assertEquals(
                    SOURCE_BETA,
                    afterSwap.mergedData!!.converted!!.activeOrigins.first { it.isPrimary }.source,
                )

                // Passing owner itself yields changed=false (linkIds unchanged): onFinished must still fire!
                val finished = kotlinx.coroutines.CompletableDeferred<Unit>()
                model.mergeCandidate(
                    candidate = afterSwap.manga,
                    onMerged = {},
                    onFinished = { finished.complete(Unit) },
                )
                withTimeout(5.seconds) { finished.await() }
            }
        }

    @OptIn(InternalVoyagerApi::class)
    private fun createModel(
        mangaId: Long,
        loggedIn: List<BaseTracker> = emptyList(),
        tracksOfTitle: Flow<List<Track>> = flowOf(emptyList()),
    ): MangaScreenModel {
        val downloadManager = mockk<DownloadManager>(relaxed = true) {
            every { queueState } returns MutableStateFlow(emptyList())
            every { statusFlow(any()) } returns emptyFlow()
            every { progressFlow(any()) } returns emptyFlow()
            every { getQueuedDownloadsByChapterId() } returns emptyMap()
        }
        val trackerManager = mockk<TrackerManager>(relaxed = true) {
            every { loggedInTrackersFlow() } returns flowOf(loggedIn)
            every { loggedInTrackers() } returns loggedIn
            every { trackers } returns emptyList()
        }
        val getTracks = mockk<GetTracks> {
            every { subscribe(any()) } returns tracksOfTitle
            coEvery { await(any<Long>()) } returns emptyList()
        }
        val getExcludedScanlators = mockk<GetExcludedScanlators> {
            every { subscribe(any()) } returns flowOf(emptySet())
            coEvery { await(any()) } returns emptySet()
        }
        val updateMangaFromRemote = mockk<UpdateMangaFromRemote> {
            coEvery { this@mockk(any<tachiyomi.domain.manga.model.Manga>(), any(), any(), any(), any(), any()) } coAnswers {
                Result.success(RemoteMangaUpdate(firstArg(), emptyList()))
            }
            coEvery { this@mockk(any(), any(), any(), any(), any(), any(), any()) } coAnswers {
                Result.success(RemoteMangaUpdate(secondArg(), emptyList()))
            }
        }
        val model = MangaScreenModel(
            context = context,
            lifecycle = lifecycleOwner.lifecycle,
            mangaId = mangaId,
            isFromSource = false,
            smartSearched = false,
            refreshMerge = false,
            libraryPreferences = LibraryPreferences(prefStore),
            trackPreferences = TrackPreferences(prefStore),
            readerPreferences = ReaderPreferences(prefStore),
            uiPreferences = UiPreferences(prefStore),
            sourcePreferences = SourcePreferences(prefStore),
            downloadProvider = mockk<DownloadProvider>(relaxed = true),
            trackerManager = trackerManager,
            trackChapter = mockk<TrackChapter>(relaxed = true),
            downloadManager = downloadManager,
            downloadCache = downloadCache,
            getMangaAndChapters = GetMangaWithChapters(mangaRepo, chapterRepo),
            sourceManager = sourceManager,
            getManga = GetManga(mangaRepo),
            getMergedChaptersByMangaId = GetMergedChaptersByMangaId(
                chapterRepo,
                GetMergedReferencesById(mergeRepo),
                originRepo,
            ),
            getMergedMangaById = GetMergedMangaById(mergeRepo),
            getMergedReferencesById = GetMergedReferencesById(mergeRepo),
            smartSearchMerge = smartSearchMerge,
            updateMergedSettings = mockk<UpdateMergedSettings>(relaxed = true),
            networkToLocalManga = mockk<NetworkToLocalManga>(relaxed = true),
            getFlatMetadata = GetFlatMetadataById(MangaMetadataRepositoryImpl(handler)),
            insertTrack = mockk<InsertTrack>(relaxed = true),
            setCustomMangaInfo = mockk<SetCustomMangaInfo>(relaxed = true),
            getDuplicateLibraryManga = mockk<GetDuplicateLibraryManga>(relaxed = true),
            getAvailableScanlators = GetAvailableScanlators(chapterRepo, originRepo),
            getExcludedScanlators = getExcludedScanlators,
            setExcludedScanlators = mockk<SetExcludedScanlators>(relaxed = true),
            setMangaChapterFlags = mockk<SetMangaChapterFlags>(relaxed = true),
            setMangaDefaultChapterFlags = mockk<SetMangaDefaultChapterFlags>(relaxed = true),
            setReadStatus = mockk<SetReadStatus>(relaxed = true),
            updateChapter = mockk<UpdateChapter>(relaxed = true),
            updateManga = mockk<UpdateManga>(relaxed = true),
            getCategories = GetCategories(CategoryRepositoryImpl(handler)),
            getTracks = getTracks,
            addTracks = mockk<AddTracks>(relaxed = true),
            setMangaCategories = SetMangaCategories(mangaRepo),
            mangaRepository = mangaRepo,
            filterChaptersForDownload = mockk<FilterChaptersForDownload>(relaxed = true),
            updateMangaFromRemote = updateMangaFromRemote,
            deleteLibraryUpdateErrors = mockk<DeleteLibraryUpdateErrors>(relaxed = true),
            insertLibraryUpdateErrors = mockk<InsertLibraryUpdateErrors>(relaxed = true),
            insertLibraryUpdateErrorMessages = mockk<InsertLibraryUpdateErrorMessages>(relaxed = true),
            deleteChaptersFromDb = mockk<DeleteChapters>(relaxed = true),
            getConvertedMergeInfo = GetConvertedMergeInfo(originRepo),
            mergeEdit = mergeEdit,
        )
        // Through the store, as the app creates it, so that closing the page cancels its scope
        modelHolders += "MangaScreenModelMergeTest:${modelHolders.size}"
        return ScreenModelStore.getOrPut(modelHolders.last(), null) { model }
            .also { modelJobs += it.screenModelScope.coroutineContext.job }
    }

    private suspend fun insertLegacyMerged(firstId: Long, secondId: Long): Long =
        handler.await(inTransaction = true) {
            val first = mangasQueries.getMangaById(firstId).executeAsOne()
            val second = mangasQueries.getMangaById(secondId).executeAsOne()
            merge_storeQueries.insertMangaRow(
                source = MERGED_SOURCE_ID, url = first.url, artist = first.artist, author = first.author,
                description = first.description, genre = first.genre.orEmpty(), title = first.title,
                status = first.status, thumbnailUrl = first.thumbnail_url, favorite = true,
                lastUpdate = System.currentTimeMillis(), nextUpdate = 0L, initialized = true, viewer = 0L,
                chapterFlags = 0L, coverLastModified = 0L, dateAdded = 1000L, filteredScanlators = null,
                updateStrategy = UpdateStrategy.ALWAYS_UPDATE, calculateInterval = 0L, lastModifiedAt = 1000L,
                favoriteModifiedAt = 1000L, version = 1L, isSyncing = 0L, notes = "", memo = JsonObject(emptyMap()),
            )
            val parentId = merge_storeQueries.lastRowId().executeAsOne()
            mergedQueries.insert(false, false, 1L, -1L, false, parentId, first.url, parentId, first.url, MERGED_SOURCE_ID)
            mergedQueries.insert(true, true, 0L, 0L, true, parentId, first.url, firstId, first.url, first.source)
            mergedQueries.insert(false, true, 0L, 1L, true, parentId, first.url, secondId, second.url, second.source)
            mergedQueries.setMembership(false, first.date_added, firstId)
            mergedQueries.setMembership(false, second.date_added, secondId)
            parentId
        }

    private suspend fun insertManga(source: Long, url: String, title: String, favorite: Boolean): Long =
        handler.await(inTransaction = true) {
            merge_storeQueries.insertMangaRow(
                source = source, url = url, artist = null, author = null, description = null,
                genre = emptyList(), title = title, status = 1L, thumbnailUrl = null,
                favorite = favorite, lastUpdate = System.currentTimeMillis(), nextUpdate = 0L, initialized = true,
                viewer = 0L, chapterFlags = 0L, coverLastModified = 0L, dateAdded = 1000L, filteredScanlators = null,
                updateStrategy = UpdateStrategy.ALWAYS_UPDATE, calculateInterval = 0L, lastModifiedAt = 1000L,
                favoriteModifiedAt = 1000L, version = 1L, isSyncing = 0L, notes = "", memo = JsonObject(emptyMap()),
            )
            merge_storeQueries.lastRowId().executeAsOne()
        }

    private suspend fun insertChapter(
        mangaId: Long,
        url: String,
        name: String,
        number: Double,
        order: Long,
        scanlator: String,
        memo: JsonObject = JsonObject(emptyMap()),
    ): Long = handler.await(inTransaction = true) {
        merge_storeQueries.insertChapterRow(
            mangaId = mangaId, originId = null, url = url, name = name, scanlator = scanlator,
            read = false, bookmark = false, lastPageRead = 0L, chapterNumber = number,
            sourceOrder = order, dateFetch = 1000L, dateUpload = 1000L,
            lastModifiedAt = 1000L, version = 1L, isSyncing = 0L, memo = memo,
        )
        merge_storeQueries.lastRowId().executeAsOne()
    }

    private class TestLifecycleOwner : LifecycleOwner {
        private val registry = LifecycleRegistry.createUnsafe(this).apply {
            currentState = Lifecycle.State.RESUMED
        }
        override val lifecycle: Lifecycle get() = registry
        fun destroy() {
            registry.currentState = Lifecycle.State.DESTROYED
        }
    }

    companion object {
        private const val SOURCE_ALPHA = 1001L
        private const val SOURCE_BETA = 2002L

        // The lifecycle registry takes its observers on one thread, as a phone's does. Without a
        // dispatcher behind Main the observers of parallel IO threads corrupt it and a flow dies.
        // It stays for the whole class: the last coroutines of a page end after their own test.
        private val mainDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

        @JvmStatic
        @BeforeAll
        fun setMainDispatcher() {
            Dispatchers.setMain(mainDispatcher)
        }

        @JvmStatic
        @AfterAll
        fun resetMainDispatcher() {
            Dispatchers.resetMain()
            mainDispatcher.close()
        }
    }
}
