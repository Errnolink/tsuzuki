package dev.errnolink.tsuzuki.data.merge.library

import android.content.Context
import android.content.SharedPreferences
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.hippo.unifile.UniFile
import dev.errnolink.tsuzuki.data.merge.use.readWithoutGap
import dev.errnolink.tsuzuki.data.library.RemoveFromLibrary
import dev.errnolink.tsuzuki.data.merge.store.BackupReceipt
import dev.errnolink.tsuzuki.data.merge.store.Conversion
import dev.errnolink.tsuzuki.data.merge.store.FolderTokens
import dev.errnolink.tsuzuki.data.merge.store.MergeCovers
import dev.errnolink.tsuzuki.data.merge.store.MergeStore
import dev.errnolink.tsuzuki.extension.MutableTestPreferenceStore
import dev.errnolink.tsuzuki.mangadex.AutoTrackLibrary
import dev.errnolink.tsuzuki.mangadex.covers.ChapterVolume
import dev.errnolink.tsuzuki.mangadex.resolveMangaDex
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.track.interactor.AddTracks
import eu.kanade.domain.track.interactor.SyncChapterProgressWithTrack
import eu.kanade.domain.track.interactor.TrackChapter
import eu.kanade.domain.track.store.DelayedTrackingStore
import eu.kanade.tachiyomi.data.backup.create.creators.MangaBackupCreator
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.database.models.TrackImpl
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.track.BaseTracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.online.all.MangaDex
import exh.md.MangaDexPreferences
import exh.md.MangaDexTestPreferences
import exh.md.handlers.MangaDexArtwork
import exh.md.handlers.MangaDexDynamicCovers
import exh.source.MANGADEX_IDS
import exh.source.MERGED_SOURCE_ID
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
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
import tachiyomi.data.source.SourceRepositoryImpl
import tachiyomi.data.track.TrackRepositoryImpl
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.service.ChapterReadSync
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetFlatMetadataById
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.GetMergedMangaById
import tachiyomi.domain.manga.interactor.SetCustomMangaInfo
import tachiyomi.domain.manga.model.MergedMangaReference
import tachiyomi.domain.manga.repository.CustomMangaRepository
import tachiyomi.domain.manga.repository.MangaMergeRepository
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.manga.repository.MergeOriginRepository
import tachiyomi.domain.merge.MergeUseSwitch
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.InsertTrack
import tachiyomi.domain.track.model.Track
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.io.File
import java.util.Collections
import java.util.Properties

/**
 * End-to-end Part 4 tests (Areas 4-5: Trackers, Covers, Cleanup)
 * against a real SQLite database with foreign keys enabled and a title converted via [MergeStore.convert].
 */
class MergeLibraryTrackersCoversCleanupTest {

    private val previousInjekt = Injekt

    @TempDir
    lateinit var dir: File

    private lateinit var downloadsRoot: File
    private lateinit var rawDriver: JdbcSqliteDriver
    private lateinit var recorder: RecordingSqlDriver
    private lateinit var db: Database
    private lateinit var handler: AndroidDatabaseHandler
    private lateinit var store: MergeStore
    private lateinit var mangaRepo: MangaRepositoryImpl
    private lateinit var chapterRepo: ChapterRepositoryImpl
    private lateinit var mergeRepo: MangaMergeRepositoryImpl
    private lateinit var originRepo: MergeOriginRepositoryImpl
    private lateinit var trackRepo: TrackRepositoryImpl
    private lateinit var sourceRepo: SourceRepositoryImpl
    private lateinit var historyRepo: HistoryRepositoryImpl
    private lateinit var sourceManager: SourceManager
    private lateinit var provider: DownloadProvider
    private lateinit var cache: DownloadCache
    private lateinit var downloadManager: DownloadManager
    private lateinit var prefStore: MutableTestPreferenceStore
    private lateinit var alphaSource: FakeHttpSource
    private lateinit var mdSource: MangaDex
    private lateinit var gammaSource: FakeHttpSource

    private val sourcesById = mutableMapOf<Long, Source>()
    private val mdSourceId = MANGADEX_IDS.first()
    private val dexUuid = "f9c33607-9180-4ba6-b85c-e4b5faee7192"

    @BeforeEach
    fun setUp() {
        Injekt = InjektScope(DefaultRegistrar())
        downloadsRoot = File(dir, "downloads").apply { mkdirs() }
        val cacheDir = File(dir, "cache").apply { mkdirs() }

        prefStore = MutableTestPreferenceStore()
        val libraryPrefs = LibraryPreferences(prefStore)
        val downloadPrefs = DownloadPreferences(prefStore)
        val customManga = mockk<CustomMangaRepository>()
        every { customManga.get(any()) } returns null
        every { customManga.set(any()) } returns Unit

        Injekt.addSingleton<PreferenceStore>(prefStore)
        Injekt.addSingleton(libraryPrefs)
        Injekt.addSingleton(downloadPrefs)
        Injekt.addSingleton(GetCustomMangaInfo(customManga))
        Injekt.addSingleton(Json { ignoreUnknownKeys = true })

        val sharedPrefs = mockk<SharedPreferences>(relaxed = true) {
            every { all } returns emptyMap<String, Any?>()
            every { edit() } returns mockk(relaxed = true)
        }
        val context = mockk<Context>(relaxed = true) {
            every { this@mockk.cacheDir } returns cacheDir
            every { getSharedPreferences(any(), any()) } returns sharedPrefs
        }

        alphaSource = FakeHttpSource(SOURCE_ALPHA, "Alpha Scans")
        mdSource = mockk<MangaDex>(relaxed = true) {
            every { id } returns mdSourceId
            every { name } returns "MangaDex"
            every { lang } returns "en"
        }
        gammaSource = FakeHttpSource(SOURCE_GAMMA, "Gamma Press")
        sourcesById[SOURCE_ALPHA] = alphaSource
        sourcesById[mdSourceId] = mdSource
        sourcesById[SOURCE_GAMMA] = gammaSource

        sourceManager = mockk {
            every { isInitialized } returns MutableStateFlow(true)
            every { sources } answers { MutableStateFlow(sourcesById.values.toList()) }
            every { getAll() } answers { sourcesById.values.toList() }
            every { getOnlineSources() } answers { sourcesById.values.filterIsInstance<HttpSource>() }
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
            "jdbc:sqlite:${File(dir, "merge-library-tcc.db").absolutePath}",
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
        Injekt.addSingleton<DatabaseHandler>(handler)

        mangaRepo = MangaRepositoryImpl(handler)
        chapterRepo = ChapterRepositoryImpl(handler)
        mergeRepo = MangaMergeRepositoryImpl(handler)
        originRepo = MergeOriginRepositoryImpl(handler)
        trackRepo = TrackRepositoryImpl(handler)
        sourceRepo = SourceRepositoryImpl(sourceManager, handler)
        historyRepo = HistoryRepositoryImpl(handler)
        val categories = GetCategories(CategoryRepositoryImpl(handler))

        Injekt.addSingleton<MangaRepository>(mangaRepo)
        Injekt.addSingleton<MangaMergeRepository>(mergeRepo)
        Injekt.addSingleton<MergeOriginRepository>(originRepo)
        Injekt.addSingleton(GetManga(mangaRepo))
        Injekt.addSingleton(GetChapter(chapterRepo))
        Injekt.addSingleton(GetHistory(historyRepo))
        Injekt.addSingleton(categories)
        Injekt.addSingleton(GetTracks(trackRepo))
        Injekt.addSingleton(mockk<eu.kanade.tachiyomi.data.cache.ChapterCache>(relaxed = true))
        Injekt.addSingleton(mockk<eu.kanade.domain.source.service.SourcePreferences>(relaxed = true))
        Injekt.addSingleton(
            mockk<eu.kanade.tachiyomi.extension.ExtensionManager>(relaxed = true) {
                every { isInitialized } returns MutableStateFlow(true)
            },
        )

        val metadata = GetFlatMetadataById(MangaMetadataRepositoryImpl(handler))
        val creator = MangaBackupCreator(handler, categories, sourceManager, GetCustomMangaInfo(customManga), metadata)
        store = MergeStore(
            handler = handler,
            creator = creator,
            getCategories = categories,
            setCustomMangaInfo = SetCustomMangaInfo(customManga),
            folders = FolderTokens { src, title ->
                when (src) {
                    SOURCE_ALPHA -> ALPHA_SOURCE_DIR to ALPHA_TITLE_DIR
                    mdSourceId -> MD_SOURCE_DIR to MD_TITLE_DIR
                    SOURCE_GAMMA -> GAMMA_SOURCE_DIR to GAMMA_TITLE_DIR
                    else -> "src-$src" to "dir-$title"
                }
            },
            covers = MergeCovers { File(dir, "cover-$it") },
        )

        provider = DownloadProvider(context, storageManager, libraryPrefs, downloadPrefs)
        Injekt.addSingleton(provider)
        cache = DownloadCache(context, provider, sourceManager, lazy { Injekt.get() }, storageManager)
        Injekt.addSingleton(cache)
        downloadManager = DownloadManager(
            context = context,
            provider = provider,
            cache = cache,
            getCategories = categories,
            sourceManager = sourceManager,
            downloadPreferences = downloadPrefs,
            getManga = GetManga(mangaRepo),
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
    fun `trackers use furthest read chapter over active origins and AutoTrackLibrary and resolveMangaDex find attached MangaDex origin once`() =
        runBlocking {
            val seed = seedConvertedAlphaPlusMd()
            val ownerId = seed.ownerId

            MergeUseSwitch.withEnabled(true) {
                // 1. AutoTrackLibrary finds converted title with non-MD owner + MD attached origin ONCE
                val autoTrackLib = AutoTrackLibrary(
                    trackerIds = mapOf("al" to TRACKER_AL_ID),
                    mangaRepository = mangaRepo,
                    merges = mergeRepo,
                    trackRepository = trackRepo,
                    store = prefStore,
                )
                val candidates = autoTrackLib.candidates(setOf("al"))
                assertEquals(
                    listOf(ownerId),
                    candidates.map { it.mangaId },
                    "AutoTrackLibrary must find converted title via its MangaDex origin once",
                )

                // 2. resolveMangaDex resolves the attached MangaDex origin for a non-MD owner
                val mdCtx = resolveMangaDex(ownerId)
                assertNotNull(mdCtx, "resolveMangaDex must find attached MangaDex origin")
                assertEquals("/manga/$dexUuid", mdCtx!!.manga.url)

                // 3. AddTracks.bind sends the furthest read chapter across ALL active origins (Ch 3 on MD),
                //    even though Alpha's Ch 2 is unread and MD's Ch 1 is unread, and ignores detached Gamma's Ch 99!
                val updateChapter = UpdateChapter(chapterRepo, ChapterReadSync { })
                val insertTrack = InsertTrack(trackRepo)
                val getChapters = GetChaptersByMangaId(chapterRepo)
                val syncProgress = SyncChapterProgressWithTrack(updateChapter, insertTrack, getChapters)
                val trackerManager = mockk<TrackerManager>(relaxed = true)
                val addTracks = AddTracks(insertTrack, syncProgress, getChapters, trackerManager)

                var sentChapterRead: Int? = null
                val fakeTracker = mockk<BaseTracker>(relaxed = true) {
                    every { id } returns TRACKER_AL_ID
                    coEvery { bind(any(), any()) } answers { firstArg() }
                    coEvery { setRemoteLastChapterRead(any(), any()) } answers {
                        val t = firstArg<eu.kanade.tachiyomi.data.database.models.Track>()
                        val ch = secondArg<Int>()
                        sentChapterRead = ch
                        t.apply { last_chapter_read = ch.toDouble() }
                    }
                    coEvery { update(any(), any()) } answers { firstArg() }
                }

                val item = TrackImpl().apply {
                    manga_id = ownerId
                    tracker_id = TRACKER_AL_ID
                    remote_id = 777L
                    title = "Tracked Saga"
                    last_chapter_read = 0.0
                }
                addTracks.bind(fakeTracker, item, ownerId)
                assertEquals(
                    3,
                    sentChapterRead,
                    "AddTracks must push furthest read chapter across active origins (3), not stop at unread Ch 1/2 or read detached Ch 99",
                )
                assertEquals(1, trackRepo.getTracksByMangaId(ownerId).size, "Exactly one binding per service")

                // 4. SyncChapterProgressWithTrack advances tracker to furthest read across active origins (3.0)
                val savedTrack = trackRepo.getTracksByMangaId(ownerId).single().copy(lastChapterRead = 1.0)
                var updatedTo: Double? = null
                coEvery { fakeTracker.update(any(), any()) } answers {
                    val t = firstArg<eu.kanade.tachiyomi.data.database.models.Track>()
                    updatedTo = t.last_chapter_read
                    t
                }
                syncProgress.sync(ownerId, savedTrack, fakeTracker)
                assertEquals(
                    3.0,
                    updatedTo,
                    "SyncChapterProgressWithTrack must compute furthest read over active origins (3.0), ignoring detached Ch 99",
                )

                // 5. Once tracked, AutoTrackLibrary no longer emits the title as a candidate for that service
                assertTrue(autoTrackLib.candidates(setOf("al")).isEmpty())

                // 6. TrackChapter advances single binding on ownerId when reading a chapter of any origin and never regresses
                every { fakeTracker.isLoggedIn } returns true
                every { fakeTracker.getRereadingStatus() } returns 99L
                coEvery { fakeTracker.refresh(any()) } answers { firstArg() }
                every { trackerManager.get(TRACKER_AL_ID) } returns fakeTracker
                val trackChapter = TrackChapter(
                    getTracks = GetTracks(trackRepo),
                    trackerManager = trackerManager,
                    insertTrack = insertTrack,
                    delayedTrackingStore = mockk<DelayedTrackingStore>(relaxed = true),
                )
                trackChapter.await(mockk(relaxed = true), ownerId, 4.0, setupJobOnFailure = false)
                assertEquals(4.0, trackRepo.getTracksByMangaId(ownerId).single().lastChapterRead)
                trackChapter.await(mockk(relaxed = true), ownerId, 2.0, setupJobOnFailure = false)
                assertEquals(4.0, trackRepo.getTracksByMangaId(ownerId).single().lastChapterRead)
            }
        }

    @Test
    fun `dynamic MangaDex covers follow converted title with non-MD owner and respect custom covers`() =
        runBlocking {
            val seed = seedConvertedAlphaPlusMd()
            val ownerId = seed.ownerId

            val mdPrefs = MangaDexPreferences(MangaDexTestPreferences()).apply { dynamicCovers().set(true) }
            val art1 = MangaDexArtwork("1-en", dexUuid, "1-en.jpg", "1", "en", "")
            val art2 = MangaDexArtwork("2-en", dexUuid, "2-en.jpg", "2", "en", "")
            val artwork = object : MangaDexDynamicCovers.Artwork {
                override fun chapters(id: String) = listOf(
                    ChapterVolume(1.0, "1"),
                    ChapterVolume(2.0, "2"),
                    ChapterVolume(3.0, "2"),
                )
                override fun chapter(id: String, chapterId: String) = null
                override fun covers(id: String) = listOf(art1, art2)
                override fun coversSavedAt(id: String) = 1_000L
                override suspend fun fetchCovers(id: String, source: MangaDex) = listOf(art1, art2)
            }
            var hasCustomCover = false
            val dynamicCovers = MangaDexDynamicCovers(
                chapters = chapterRepo,
                titles = mangaRepo,
                merges = mergeRepo,
                sources = sourceManager,
                preferences = mdPrefs,
                artwork = artwork,
                setByHand = { hasCustomCover },
                originalLanguage = { "ja" },
                now = { 2_000L },
                refresh = { },
            )

            MergeUseSwitch.withEnabled(true) {
                val owner = mangaRepo.getMangaById(ownerId)
                val mdCh3 = chapterRepo.getChapterById(seed.mdCh3Id)!!
                dynamicCovers.follow(owner, listOf(mdCh3))

                val updated = mangaRepo.getMangaById(ownerId)
                assertEquals(
                    art2.url,
                    updated.ogThumbnailUrl,
                    "Dynamic cover must follow converted title's attached MangaDex origin",
                )

                // Custom cover always stays untouched
                hasCustomCover = true
                val alphaCh1 = chapterRepo.getChapterById(seed.alphaCh1Id)!!
                dynamicCovers.follow(updated, listOf(alphaCh1))
                assertEquals(art2.url, mangaRepo.getMangaById(ownerId).ogThumbnailUrl)
            }
        }

    @Test
    fun `a chapter read ahead does not count for trackers, a number read on one source does`() {
        fun chapter(number: Double, read: Boolean, origin: Long) =
            tachiyomi.domain.chapter.model.Chapter.create().copy(chapterNumber = number, read = read, originId = origin)
        val chapters = listOf(chapter(1.0, true, 1), chapter(2.0, false, 1), chapter(2.0, true, 2), chapter(3.0, false, 2), chapter(50.0, true, 1))
        assertEquals(2.0, chapters.readWithoutGap())
        assertEquals(null, chapters.drop(3).readWithoutGap())
    }

    @Test
    fun `download cleanup keeps every file of a folder that two sources or two titles share`() = runBlocking {
        val seed = seedConvertedAlphaPlusMd()
        val sourceDir = provider.getSourceDirName(mdSource)
        val folder = provider.getMangaDirName("Shared")
        rawDriver.execute(null, "UPDATE merge_origin SET role = 'attached', source_dir = '$sourceDir', title_dir = '$folder' WHERE manga_id = ${seed.ownerId} AND source != $SOURCE_ALPHA", 0)
        val (mdFile, gammaFile) = listOf(seed.mdCh2Id, seed.gammaCh99Id).map { id ->
            val chapter = chapterRepo.getChapterById(id)!!
            File(downloadsRoot, "$sourceDir/$folder/${provider.getChapterDirName(chapter.name, chapter.scanlator, chapter.url)}/001.jpg")
                .apply { parentFile!!.mkdirs(); writeText("$id") }
        }
        val other = File(downloadsRoot, "$sourceDir/$folder/Of another title/001.jpg").apply { parentFile!!.mkdirs(); writeText("other") }
        suspend fun clean() = downloadManager.cleanupSourceDownloads(
            mangaList = mangaRepo.getAll(),
            sources = listOf(mdSource),
            getChapters = { chapterRepo.getChapterByMangaId(it) },
            removeRead = false,
            removeNonFavorite = true,
        )
        MergeUseSwitch.withEnabled(true) {
            val plain = handler.await(inTransaction = true) {
                merge_storeQueries.insertMangaRow(
                    source = mdSourceId, url = "/manga/plain", artist = null, author = null, description = null,
                    genre = emptyList(), title = "Shared", status = 1L, thumbnailUrl = null, favorite = true,
                    lastUpdate = 0L, nextUpdate = 0L, initialized = true, viewer = 0L, chapterFlags = 0L,
                    coverLastModified = 0L, dateAdded = 0L, filteredScanlators = null,
                    updateStrategy = eu.kanade.tachiyomi.source.model.UpdateStrategy.ALWAYS_UPDATE,
                    calculateInterval = 0L, lastModifiedAt = 0L, favoriteModifiedAt = 0L,
                    version = 1L, isSyncing = 0L, notes = "", memo = JsonObject(emptyMap()),
                )
                merge_storeQueries.lastRowId().executeAsOne()
            }
            clean()
            assertTrue(other.exists(), "a folder shared with another title is left alone")
            rawDriver.execute(null, "UPDATE mangas SET favorite = 0 WHERE _id = $plain", 0)
            clean()
            assertFalse(other.exists(), "control: now it belongs to nobody")
            assertTrue(mdFile.exists() && gammaFile.exists(), "both sources keep their files")
            downloadManager.cleanupChapters(chapterRepo.getChapterByMangaId(seed.ownerId), mangaRepo.getMangaById(seed.ownerId), alphaSource, removeRead = false, removeNonFavorite = true)
            assertTrue(mdFile.exists() && gammaFile.exists(), "also when the title is cleaned by itself")
        }
    }

    @Test
    fun `cleanup RemoveFromLibrary, download cleanup and database cleanup protect live origins`() =
        runBlocking {
            val seed = seedConvertedAlphaPlusMd()
            val ownerId = seed.ownerId

            // Create downloaded chapters in both active origins' preserved folders + an orphan junk folder in Alpha
            val alphaCh1 = chapterRepo.getChapterById(seed.alphaCh1Id)!!
            val alphaCh2 = chapterRepo.getChapterById(seed.alphaCh2Id)!!
            val mdCh2 = chapterRepo.getChapterById(seed.mdCh2Id)!!
            val alphaCh1Dir = provider.getChapterDirName(alphaCh1.name, alphaCh1.scanlator, alphaCh1.url)
            val alphaCh2Dir = provider.getChapterDirName(alphaCh2.name, alphaCh2.scanlator, alphaCh2.url)
            val mdCh2Dir = provider.getChapterDirName(mdCh2.name, mdCh2.scanlator, mdCh2.url)

            val alphaCh1File = File(downloadsRoot, "$ALPHA_SOURCE_DIR/$ALPHA_TITLE_DIR/$alphaCh1Dir/001.jpg").apply {
                parentFile!!.mkdirs(); writeText("a1")
            }
            val alphaCh2File = File(downloadsRoot, "$ALPHA_SOURCE_DIR/$ALPHA_TITLE_DIR/$alphaCh2Dir/001.jpg").apply {
                parentFile!!.mkdirs(); writeText("a2")
            }
            val alphaJunkFile = File(downloadsRoot, "$ALPHA_SOURCE_DIR/$ALPHA_TITLE_DIR/StaleDeletedChapter/001.jpg").apply {
                parentFile!!.mkdirs(); writeText("junk")
            }
            val mdCh2File = File(downloadsRoot, "$MD_SOURCE_DIR/$MD_TITLE_DIR/$mdCh2Dir/001.jpg").apply {
                parentFile!!.mkdirs(); writeText("md2")
            }

            // Insert a stray non-favorite manga row matching the live MangaDex origin (source, url)
            // plus an unrelated non-favorite manga row that SHOULD be deleted by database cleanup
            val (strayMdRowId, unrelatedRowId) = handler.await(inTransaction = true) {
                merge_storeQueries.insertMangaRow(
                    source = mdSourceId, url = "/manga/$dexUuid", artist = null, author = null, description = null,
                    genre = emptyList(), title = "Saga MD", status = 1L, thumbnailUrl = null, favorite = false,
                    lastUpdate = 0L, nextUpdate = 0L, initialized = true, viewer = 0L, chapterFlags = 0L,
                    coverLastModified = 0L, dateAdded = 0L, filteredScanlators = null,
                    updateStrategy = eu.kanade.tachiyomi.source.model.UpdateStrategy.ALWAYS_UPDATE,
                    calculateInterval = 0L, lastModifiedAt = 0L, favoriteModifiedAt = 0L,
                    version = 1L, isSyncing = 0L, notes = "", memo = JsonObject(emptyMap()),
                )
                val strayId = merge_storeQueries.lastRowId().executeAsOne()
                merge_storeQueries.insertMangaRow(
                    source = mdSourceId, url = "/manga/unrelated-non-lib", artist = null, author = null, description = null,
                    genre = emptyList(), title = "Unrelated", status = 1L, thumbnailUrl = null, favorite = false,
                    lastUpdate = 0L, nextUpdate = 0L, initialized = true, viewer = 0L, chapterFlags = 0L,
                    coverLastModified = 0L, dateAdded = 0L, filteredScanlators = null,
                    updateStrategy = eu.kanade.tachiyomi.source.model.UpdateStrategy.ALWAYS_UPDATE,
                    calculateInterval = 0L, lastModifiedAt = 0L, favoriteModifiedAt = 0L,
                    version = 1L, isSyncing = 0L, notes = "", memo = JsonObject(emptyMap()),
                )
                strayId to merge_storeQueries.lastRowId().executeAsOne()
            }

            // Also create a truly orphaned download folder under MD's source dir that belongs to no manga or live origin
            val mdSourceFolderName = provider.getSourceDirName(mdSource)
            val trulyOrphanDir = File(downloadsRoot, "$mdSourceFolderName/TrulyOrphanedTitle/Ch 1/001.jpg").apply {
                parentFile!!.mkdirs(); writeText("orphan")
            }

            MergeUseSwitch.withEnabled(true) {
                val owner = mangaRepo.getMangaById(ownerId)

                // 1. Download cleanup on converted owner removes ONLY junk (and read if asked), NEVER live unread chapters!
                val allOwnerChapters = chapterRepo.getChapterByMangaId(ownerId)
                val cleaned = downloadManager.cleanupChapters(
                    allChapters = allOwnerChapters,
                    manga = owner,
                    source = alphaSource,
                    removeRead = false,
                    removeNonFavorite = true,
                )
                assertEquals(1, cleaned, "Should clean only the 1 unmatched junk directory")
                assertFalse(alphaJunkFile.exists(), "Unmatched junk chapter dir should be deleted")
                assertTrue(alphaCh1File.exists(), "Live origin chapter file must not be deleted")
                assertTrue(alphaCh2File.exists(), "Live origin unread chapter file must not be deleted")
                assertTrue(mdCh2File.exists(), "Second live origin chapter file must not be deleted")

                // 1b. Settings-style cleanupSourceDownloads deletes truly orphaned folders, never live attached origins!
                val sourceCleanupCount = downloadManager.cleanupSourceDownloads(
                    mangaList = mangaRepo.getAll(),
                    sources = listOf(alphaSource, mdSource),
                    getChapters = { chapterRepo.getChapterByMangaId(it) },
                    removeRead = false,
                    removeNonFavorite = true,
                )
                assertTrue(sourceCleanupCount >= 1)
                assertFalse(trulyOrphanDir.exists(), "Truly orphaned folder should be deleted")
                assertTrue(alphaCh1File.exists(), "Live Alpha origin folder must stay intact")
                assertTrue(alphaCh2File.exists(), "Live Alpha unread chapter must stay intact")
                assertTrue(mdCh2File.exists(), "Live attached MD origin folder must NEVER be treated as orphaned")

                // 2. Database cleanup must NOT list or delete stray row matching live origin, while deleting unrelated non-lib row
                val nonLibrarySources = sourceRepo.getSourcesWithNonLibraryManga().first()
                assertEquals(
                    1L,
                    nonLibrarySources.firstOrNull { it.id == mdSourceId }?.count,
                    "Only the 1 unrelated non-library row should be counted, never the stray live-origin row",
                )
                db.merge_libraryQueries.deleteNonLibraryMangaConverted(listOf(mdSourceId), keepReadManga = 0L)
                assertNotNull(db.mangasQueries.getMangaById(strayMdRowId).executeAsOneOrNull(), "Live-origin row must survive DB cleanup")
                assertEquals(null, db.mangasQueries.getMangaById(unrelatedRowId).executeAsOneOrNull(), "Unrelated non-library row should be cleaned")
                assertEquals(2, originRepo.getActiveOrigins(ownerId).size, "Live origins must survive DB cleanup")
                assertTrue(chapterRepo.getChapterByMangaId(ownerId).isNotEmpty(), "Chapters must survive DB cleanup")

                // 3. RemoveFromLibrary on stray row matching a live origin must NOT delete the live origin's downloads
                val coverCache = mockk<CoverCache>(relaxed = true)
                val updateManga = UpdateManga(mangaRepo, FetchInterval(GetChaptersByMangaId(chapterRepo)))
                val remover = RemoveFromLibrary(
                    updateManga = updateManga,
                    coverCache = coverCache,
                    sourceManager = sourceManager,
                    downloadManager = downloadManager,
                    getMergedMangaById = GetMergedMangaById(mergeRepo),
                )
                val strayRow = mangaRepo.getMangaById(strayMdRowId)
                remover.await(listOf(strayRow), fromLibrary = false, downloads = true)
                delay(200)
                assertTrue(mdCh2File.exists(), "RemoveFromLibrary on a stray row must never delete a live origin's files")

                // 4. RemoveFromLibrary on owner with fromLibrary=true, downloads=false keeps chapters, origins & files intact
                remover.await(listOf(owner), fromLibrary = true, downloads = false)
                assertFalse(mangaRepo.getMangaById(ownerId).favorite)
                assertEquals(2, originRepo.getActiveOrigins(ownerId).size)
                assertTrue(alphaCh2File.exists())
                assertTrue(mdCh2File.exists())

                // 5. RemoveFromLibrary on owner with downloads=true works even when owner's source is uninstalled (stub)!
                sourcesById.remove(SOURCE_ALPHA)
                remover.await(listOf(mangaRepo.getMangaById(ownerId)), fromLibrary = false, downloads = true)
                val deadline = System.currentTimeMillis() + 3_000L
                while ((alphaCh2File.exists() || mdCh2File.exists()) && System.currentTimeMillis() < deadline) {
                    delay(20)
                }
                assertFalse(alphaCh2File.exists(), "Alpha origin downloads should be removed when explicitly requested on owner")
                assertFalse(mdCh2File.exists(), "MD origin downloads should be removed even if owner source is stub")
            }
        }

    @Test
    fun `switch is on and switching MergeUseSwitch off runs zero migration-60 statements for trackers, covers and cleanup`() =
        runBlocking {
            assertTrue(dev.errnolink.tsuzuki.data.merge.store.MergeStoreSwitch.ENABLED)
            MergeUseSwitch.withEnabled(false) {
                assertFalse(MergeUseSwitch.enabled)

                val mangaId = handler.await(inTransaction = true) {
                    merge_storeQueries.insertMangaRow(
                        source = SOURCE_ALPHA, url = "/plain-tcc", artist = null, author = null, description = null,
                        genre = emptyList(), title = "Plain TCC", status = 1L, thumbnailUrl = null, favorite = true,
                        lastUpdate = 0L, nextUpdate = 0L, initialized = true, viewer = 0L, chapterFlags = 0L,
                        coverLastModified = 0L, dateAdded = 1000L, filteredScanlators = null,
                        updateStrategy = eu.kanade.tachiyomi.source.model.UpdateStrategy.ALWAYS_UPDATE,
                        calculateInterval = 0L, lastModifiedAt = 1000L, favoriteModifiedAt = 1000L,
                        version = 1L, isSyncing = 0L, notes = "", memo = JsonObject(emptyMap()),
                    )
                    merge_storeQueries.lastRowId().executeAsOne()
                }
                val plain = mangaRepo.getMangaById(mangaId)
                recorder.clear()

                val autoTrackLib = AutoTrackLibrary(
                    trackerIds = mapOf("al" to TRACKER_AL_ID),
                    mangaRepository = mangaRepo,
                    merges = mergeRepo,
                    trackRepository = trackRepo,
                    store = prefStore,
                )
                assertTrue(autoTrackLib.candidates(setOf("al")).isEmpty())
                assertEquals(null, resolveMangaDex(mangaId))
                assertEquals(0, downloadManager.getDownloadCount(plain))
                assertTrue(sourceRepo.getSourcesWithNonLibraryManga().first().isEmpty())
                val remover = RemoveFromLibrary(
                    updateManga = UpdateManga(mangaRepo, FetchInterval(GetChaptersByMangaId(chapterRepo))),
                    coverCache = mockk(relaxed = true),
                    sourceManager = sourceManager,
                    downloadManager = downloadManager,
                    getMergedMangaById = GetMergedMangaById(mergeRepo),
                )
                remover.await(listOf(plain), fromLibrary = true, downloads = false)

                val touchedMigration60 = recorder.statements.filter { sql ->
                    MIGRATION_60_TABLES.any { table -> sql.contains(table, ignoreCase = true) }
                }
                assertEquals(emptyList<String>(), touchedMigration60, "Switch off must never query migration-60 tables")
            }
        }

    // ---- fixtures ------------------------------------------------------------------------------

    private data class SeededAlphaMd(
        val ownerId: Long,
        val alphaCh1Id: Long,
        val alphaCh2Id: Long,
        val mdCh1Id: Long,
        val mdCh2Id: Long,
        val mdCh3Id: Long,
        val gammaCh99Id: Long,
    )

    private suspend fun seedConvertedAlphaPlusMd(): SeededAlphaMd {
        val ids = handler.await(inTransaction = true) {
            val q = merge_storeQueries
            fun insertManga(source: Long, url: String, title: String, favorite: Boolean): Long {
                q.insertMangaRow(
                    source = source, url = url, artist = "Artist", author = "Author", description = "Desc",
                    genre = listOf("Action"), title = title, status = 1L, thumbnailUrl = "https://img.test/orig.jpg",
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
                number: Double,
                order: Long,
            ): Long {
                q.insertChapterRow(
                    mangaId = mangaId, originId = null, url = url, name = name, scanlator = "Scans",
                    read = read, bookmark = false, lastPageRead = 0L, chapterNumber = number,
                    sourceOrder = order, dateFetch = 10_000L + order, dateUpload = (number * 1000).toLong(),
                    lastModifiedAt = 1000L, version = 1L, isSyncing = 0L, memo = JsonObject(emptyMap()),
                )
                return q.lastRowId().executeAsOne()
            }

            val parentId = insertManga(MERGED_SOURCE_ID, "/alpha", "Merged Alpha MD", favorite = true)
            val alphaId = insertManga(SOURCE_ALPHA, "/alpha", "Saga Alpha", favorite = false)
            val mdId = insertManga(mdSourceId, "/manga/$dexUuid", "Saga MD", favorite = false)
            val gammaId = insertManga(SOURCE_GAMMA, "/gamma", "Saga Gamma", favorite = false)

            q.insertMergedRow(false, false, MergedMangaReference.CHAPTER_SORT_PRIORITY.toLong(), -1L, false, parentId, "/alpha", parentId, "/alpha", MERGED_SOURCE_ID)
            q.insertMergedRow(true, true, 0L, 0L, true, parentId, "/alpha", alphaId, "/alpha", SOURCE_ALPHA)
            q.insertMergedRow(false, true, 0L, 1L, true, parentId, "/alpha", mdId, "/manga/$dexUuid", mdSourceId)
            q.insertMergedRow(false, true, 0L, 2L, true, parentId, "/alpha", gammaId, "/gamma", SOURCE_GAMMA)

            val alphaCh1 = insertCh(alphaId, "/a/1", "Ch 1", read = true, number = 1.0, order = 1)
            val alphaCh2 = insertCh(alphaId, "/a/2", "Ch 2", read = false, number = 2.0, order = 0)

            val mdCh1 = insertCh(mdId, "/chapter/md-1", "Ch 1", read = false, number = 1.0, order = 2)
            val mdCh2 = insertCh(mdId, "/chapter/md-2", "Ch 2", read = true, number = 2.0, order = 1)
            val mdCh3 = insertCh(mdId, "/chapter/md-3", "Ch 3", read = true, number = 3.0, order = 0)

            val gammaCh99 = insertCh(gammaId, "/g/99", "Ch 99", read = true, number = 99.0, order = 0)

            listOf(parentId, alphaCh1, alphaCh2, mdCh1, mdCh2, mdCh3, gammaCh99)
        }
        val conv = store.convert(ids[0], BackupReceipt("b-tcc", verified = true, dbGeneration = 1L))
        assertTrue(conv is Conversion.Converted, "Expected conversion to succeed, got $conv")
        val ownerId = (conv as Conversion.Converted).ownerId
        rawDriver.execute(
            null,
            "UPDATE merge_origin SET role = 'detached' WHERE manga_id = $ownerId AND source = $SOURCE_GAMMA",
            0,
        )
        return SeededAlphaMd(ownerId, ids[1], ids[2], ids[3], ids[4], ids[5], ids[6])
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
        private const val SOURCE_GAMMA = 3003L
        private const val TRACKER_AL_ID = 2L
        private const val ALPHA_SOURCE_DIR = "Legacy Alpha Dir"
        private const val ALPHA_TITLE_DIR = "Old Alpha Name"
        private const val MD_SOURCE_DIR = "Legacy MD Dir"
        private const val MD_TITLE_DIR = "Old MD Name"
        private const val GAMMA_SOURCE_DIR = "Legacy Gamma Dir"
        private const val GAMMA_TITLE_DIR = "Old Gamma Name"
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
