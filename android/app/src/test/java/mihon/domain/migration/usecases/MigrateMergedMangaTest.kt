package mihon.domain.migration.usecases

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import dev.errnolink.tsuzuki.data.merge.edit.AttachResult
import dev.errnolink.tsuzuki.data.merge.edit.MergeEdit
import dev.errnolink.tsuzuki.data.merge.store.FolderTokens
import dev.errnolink.tsuzuki.sync.MergeFences
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.backup.create.creators.MangaBackupCreator
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.track.BaseTracker
import eu.kanade.tachiyomi.data.track.EnhancedTracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import mihon.domain.migration.models.MigrationFlag
import mihon.domain.source.interactor.UpdateMangaFromRemote
import mihon.domain.source.models.RemoteMangaUpdate
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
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
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.data.history.HistoryRepositoryImpl
import tachiyomi.data.manga.MangaMetadataRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.data.manga.MergeOriginRepositoryImpl
import tachiyomi.data.track.TrackRepositoryImpl
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetFlatMetadataById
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
import java.io.File
import java.util.Date
import java.util.Properties

class MigrateMergedMangaTest {

    private val previousInjekt = Injekt

    @TempDir
    lateinit var dir: File

    private lateinit var driver: JdbcSqliteDriver
    private lateinit var db: Database
    private lateinit var handler: AndroidDatabaseHandler
    private lateinit var mangaRepo: MangaRepositoryImpl
    private lateinit var chapterRepo: ChapterRepositoryImpl
    private lateinit var historyRepo: HistoryRepositoryImpl
    private lateinit var trackRepo: TrackRepositoryImpl
    private lateinit var categoryRepo: CategoryRepositoryImpl
    private lateinit var originRepo: MergeOriginRepositoryImpl
    private lateinit var mergeEdit: MergeEdit
    private lateinit var sourceManager: SourceManager
    private lateinit var downloadManager: DownloadManager
    private var enhancedMigratedCount = 0
    private lateinit var migrateManga: MigrateMangaUseCase

    @BeforeEach
    fun setUp() {
        Injekt = InjektScope(DefaultRegistrar())
        val customManga = mockk<CustomMangaRepository>()
        every { customManga.get(any()) } returns null
        every { customManga.set(any()) } returns Unit
        // Every domain Manga asks for it, as the app's registry has it.
        Injekt.addSingleton(GetCustomMangaInfo(customManga))

        val betaSource = mockk<Source> {
            every { id } returns SOURCE_BETA
            every { name } returns "Beta"
            every { lang } returns "en"
        }
        val targetSource = mockk<Source> {
            every { id } returns SOURCE_TARGET
            every { name } returns "Target"
            every { lang } returns "en"
        }
        val gammaSource = mockk<Source> {
            every { id } returns SOURCE_GAMMA
            every { name } returns "Gamma"
            every { lang } returns "en"
        }
        sourceManager = mockk {
            every { isInitialized } returns MutableStateFlow(true)
            every { getAll() } returns listOf(betaSource, targetSource)
            every { getStubSources() } returns emptyList()
            // Primary SOURCE_ALPHA is uninstalled (returns null from get)!
            every { this@mockk.get(SOURCE_ALPHA) } returns null
            every { this@mockk.get(SOURCE_BETA) } returns betaSource
            every { this@mockk.get(SOURCE_GAMMA) } returns gammaSource
            every { this@mockk.get(SOURCE_TARGET) } returns targetSource
            every { getOrStub(any()) } answers {
                when (val id = firstArg<Long>()) {
                    SOURCE_BETA -> betaSource
                    SOURCE_TARGET -> targetSource
                    else -> StubSource(id, "en", "Source $id")
                }
            }
        }
        Injekt.addSingleton(sourceManager)

        driver = JdbcSqliteDriver(
            "jdbc:sqlite:${File(dir, "migrate-merged.db").absolutePath}",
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
        historyRepo = HistoryRepositoryImpl(handler)
        trackRepo = TrackRepositoryImpl(handler)
        categoryRepo = CategoryRepositoryImpl(handler)
        originRepo = MergeOriginRepositoryImpl(handler)
        Injekt.addSingleton<MergeOriginRepository>(originRepo)

        val getCategories = GetCategories(categoryRepo)
        val metadata = GetFlatMetadataById(MangaMetadataRepositoryImpl(handler))
        val creator = MangaBackupCreator(handler, getCategories, sourceManager, GetCustomMangaInfo(customManga), metadata)
        mergeEdit = MergeEdit(
            handler = handler,
            creator = creator,
            folders = FolderTokens { s, t -> "src-$s" to "dir-$t" },
            editGate = { null },
            fences = MergeFences(File(dir, "fences")),
        )
        Injekt.addSingleton(mergeEdit)

        enhancedMigratedCount = 0
        // One tracker that is both a Tracker and an EnhancedTracker, as Komga, Suwayomi and Kavita are.
        // The cast is on the mock itself: `this` inside every { } is the matcher scope.
        val enhancedTracker = mockk<BaseTracker>(moreInterfaces = arrayOf(EnhancedTracker::class), relaxed = true)
        every { enhancedTracker.id } returns ENHANCED_SYNC_ID
        val enhanced = enhancedTracker as EnhancedTracker
        every { enhanced.isTrackFrom(any(), any(), any()) } answers {
            val track = firstArg<Track>()
            val manga = secondArg<tachiyomi.domain.manga.model.Manga>()
            val source = thirdArg<Source?>()
            track.trackerId == ENHANCED_SYNC_ID && source?.id == SOURCE_BETA && manga.url == "/beta"
        }
        every { enhanced.migrateTrack(any(), any(), any()) } answers {
            enhancedMigratedCount++
            val track = firstArg<Track>()
            val targetManga = secondArg<tachiyomi.domain.manga.model.Manga>()
            track.copy(remoteUrl = "https://enhanced${targetManga.url}")
        }
        val trackerManager = mockk<TrackerManager> {
            every { trackers } returns listOf(enhancedTracker)
        }
        downloadManager = mockk(relaxed = true)
        val coverCache = mockk<CoverCache> {
            every { getCustomCoverFile(any()) } returns File(dir, "nonexistent-cover")
        }
        val updateManga = mockk<UpdateManga> {
            coEvery { awaitAll(any()) } coAnswers { mangaRepo.updateAll(firstArg()) }
        }
        val updateMangaFromRemote = mockk<UpdateMangaFromRemote> {
            coEvery { this@mockk(any<tachiyomi.domain.manga.model.Manga>(), any(), any(), any(), any(), any()) } coAnswers {
                Result.success(RemoteMangaUpdate(firstArg(), emptyList()))
            }
        }
        val sourcePreferences = mockk<SourcePreferences>()

        migrateManga = MigrateMangaUseCase(
            sourcePreferences = sourcePreferences,
            trackerManager = trackerManager,
            sourceManager = sourceManager,
            downloadManager = downloadManager,
            updateManga = updateManga,
            getChaptersByMangaId = GetChaptersByMangaId(chapterRepo),
            updateChapter = UpdateChapter(chapterRepo, mockk(relaxed = true)),
            getCategories = getCategories,
            setMangaCategories = SetMangaCategories(mangaRepo),
            getTracks = GetTracks(trackRepo),
            insertTrack = InsertTrack(trackRepo),
            coverCache = coverCache,
            updateMangaFromRemote = updateMangaFromRemote,
            getHistory = GetHistory(historyRepo),
            upsertHistory = UpsertHistory(historyRepo),
        )
    }

    @AfterEach
    fun tearDown() {
        MergeUseSwitch.setEnabled(false)
        driver.close()
        Injekt = previousInjekt
    }

    @Test
    fun `migrating a converted merged title copies read marks, bookmarks, pages, history, and trackers of all active origins and unlocks origins on replace`() =
        runBlocking {
            val alphaId = insertManga(SOURCE_ALPHA, "/alpha", "Title", favorite = true, dateAdded = 1000L)
            val betaId = insertManga(SOURCE_BETA, "/beta", "Title Beta", favorite = true, dateAdded = 2000L)
            val gammaId = insertManga(SOURCE_GAMMA, "/gamma", "Title Gamma", favorite = true, dateAdded = 3000L)

            // Origin A: Ch 10 UNREAD (appears first!), Ch 12 read, Ch 15 parked/removed (read=true, must be ignored)
            insertChapter(alphaId, "/a/10", "Ch 10", read = false, bookmark = false, lastPage = 0, number = 10.0, order = 0)
            insertChapter(alphaId, "/a/12", "Ch 12", read = true, bookmark = false, lastPage = 5, number = 12.0, order = 1)
            insertChapter(
                alphaId, "/a/15", "Ch 15", read = true, bookmark = true, lastPage = 9, number = 15.0, order = 2,
                memo = JsonObject(mapOf(MergeOrigin.REMOVED_MEMO_KEY to JsonPrimitive(true))),
            )

            // Origin B: Ch 10 READ + BOOKMARK + page 18 + history, Ch 13 unread + bookmark + page 7 + history
            val betaCh10 = insertChapter(betaId, "/b/10", "Ch 10", read = true, bookmark = true, lastPage = 18, number = 10.0, order = 0)
            val betaCh13 = insertChapter(betaId, "/b/13", "Ch 13", read = false, bookmark = true, lastPage = 7, number = 13.0, order = 1)
            db.merge_storeQueries.upsertHistoryMax(betaCh10, Date(9000L), 450L)
            db.merge_storeQueries.upsertHistoryMax(betaCh13, Date(12_000L), 200L)

            // Origin C (will be detached): Ch 20 read (must be ignored after detach!)
            insertChapter(gammaId, "/g/20", "Ch 20", read = true, bookmark = false, lastPage = 3, number = 20.0, order = 0)

            // Trackers: regular syncId=1 + enhanced syncId=99 bound to attached Origin B
            insertTrack(alphaId, syncId = 1L, remoteId = 101L, remoteUrl = "https://mal/101")
            insertTrack(betaId, syncId = ENHANCED_SYNC_ID, remoteId = 202L, remoteUrl = "https://enhanced/beta")

            MergeUseSwitch.withEnabled(true) {
                assertTrue(mergeEdit.attach(alphaId, listOf(betaId, gammaId)) is AttachResult.Success)
                val infoBefore = originRepo.getConvertedInfo(alphaId)!!
                val gammaOrigin = infoBefore.activeOrigins.single { it.source == SOURCE_GAMMA }
                mergeEdit.detach(alphaId, gammaOrigin.id)

                // Parent recovery row (origin_id = NULL) with Ch 30 read (must be ignored!)
                insertChapter(alphaId, "/rec/30", "Ch 30", read = true, bookmark = false, lastPage = 1, number = 30.0, order = 9)

                val targetId = insertManga(SOURCE_TARGET, "/target", "Title Target", favorite = false, dateAdded = 0L)
                val t10 = insertChapter(targetId, "/t/10", "Ch 10", read = false, bookmark = false, lastPage = 0, number = 10.0, order = 0)
                val t11 = insertChapter(targetId, "/t/11", "Ch 11", read = false, bookmark = false, lastPage = 0, number = 11.0, order = 1)
                val t12 = insertChapter(targetId, "/t/12", "Ch 12", read = false, bookmark = false, lastPage = 0, number = 12.0, order = 2)
                val t13 = insertChapter(targetId, "/t/13", "Ch 13", read = false, bookmark = false, lastPage = 0, number = 13.0, order = 3)
                val t15 = insertChapter(targetId, "/t/15", "Ch 15", read = false, bookmark = false, lastPage = 0, number = 15.0, order = 4)
                val t20 = insertChapter(targetId, "/t/20", "Ch 20", read = false, bookmark = false, lastPage = 0, number = 20.0, order = 5)
                val t30 = insertChapter(targetId, "/t/30", "Ch 30", read = false, bookmark = false, lastPage = 0, number = 30.0, order = 6)

                val current = mangaRepo.getMangaById(alphaId)
                val target = mangaRepo.getMangaById(targetId)
                migrateManga(
                    current = current,
                    target = target,
                    replace = true,
                    presetFlags = setOf(
                        MigrationFlag.CHAPTER,
                        MigrationFlag.TRACK,
                        MigrationFlag.REMOVE_DOWNLOAD,
                    ),
                )

                val targetChapters = chapterRepo.getChapterByMangaId(targetId).associateBy { it.id }
                val ch10 = targetChapters.getValue(t10)
                assertTrue(ch10.read, "Ch 10 read mark from Origin B must survive even when Origin A's Ch 10 is unread")
                assertTrue(ch10.bookmark, "Ch 10 bookmark from Origin B must survive")
                assertEquals(18L, ch10.lastPageRead, "Ch 10 page from Origin B must survive")

                val ch11 = targetChapters.getValue(t11)
                assertTrue(ch11.read, "Ch 11 <= maxChapterRead (12.0) should be marked read")
                assertTrue(targetChapters.getValue(t12).read)

                val ch13 = targetChapters.getValue(t13)
                assertFalse(ch13.read)
                assertTrue(ch13.bookmark, "Ch 13 bookmark from Origin B must survive")
                assertEquals(7L, ch13.lastPageRead, "Ch 13 page from Origin B must survive")

                assertFalse(targetChapters.getValue(t15).read, "Parked/removed chapter must not carry over")
                assertFalse(targetChapters.getValue(t20).read, "Detached origin chapter must not carry over")
                assertFalse(targetChapters.getValue(t30).read, "Parent recovery row must not carry over")

                val targetHistory = historyRepo.getHistoryByMangaId(targetId).associateBy { it.chapterId }
                assertEquals(Date(9000L), targetHistory[t10]?.readAt, "Ch 10 history from Origin B must carry over")
                assertEquals(450L, targetHistory[t10]?.readDuration)
                assertEquals(Date(12_000L), targetHistory[t13]?.readAt, "Ch 13 history from Origin B must carry over")
                assertEquals(200L, targetHistory[t13]?.readDuration)

                val targetTracks = trackRepo.getTracksByMangaId(targetId)
                assertTrue(targetTracks.any { it.trackerId == 1L }, "Regular tracker must migrate")
                assertTrue(
                    targetTracks.any { it.trackerId == ENHANCED_SYNC_ID && it.remoteUrl == "https://enhanced/target" },
                    "Enhanced tracker bound to attached Origin B must migrate via migrateTrack",
                )
                assertEquals(1, enhancedMigratedCount)

                verify(exactly = 1) { downloadManager.deleteManga(current, any()) }

                // On replace = true, former origins must be unlocked so they can be attached elsewhere
                assertFalse(mangaRepo.getMangaById(alphaId).favorite)
                assertNull(originRepo.getLiveOriginByKey(SOURCE_ALPHA, "/alpha"), "Primary origin must not stay locked after replace")
                assertNull(originRepo.getLiveOriginByKey(SOURCE_BETA, "/beta"), "Attached origin must not stay locked after replace")
                val freshBeta = insertManga(SOURCE_BETA, "/beta", "Fresh Beta", favorite = false, dateAdded = 0L)
                val reattach = mergeEdit.attach(targetId, listOf(freshBeta))
                assertTrue(reattach is AttachResult.Success, "Former origin should be attachable after migration replace, got $reattach")
            }
        }

    private suspend fun insertManga(source: Long, url: String, title: String, favorite: Boolean, dateAdded: Long): Long =
        handler.await(inTransaction = true) {
            merge_storeQueries.insertMangaRow(
                source = source, url = url, artist = null, author = null, description = null,
                genre = emptyList(), title = title, status = 1L, thumbnailUrl = null,
                favorite = favorite, lastUpdate = 0L, nextUpdate = 0L, initialized = true, viewer = 0L,
                chapterFlags = 0L, coverLastModified = 0L, dateAdded = dateAdded, filteredScanlators = null,
                updateStrategy = UpdateStrategy.ALWAYS_UPDATE, calculateInterval = 0L, lastModifiedAt = 1000L,
                favoriteModifiedAt = 1000L, version = 1L, isSyncing = 0L, notes = "", memo = JsonObject(emptyMap()),
            )
            merge_storeQueries.lastRowId().executeAsOne()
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
        memo: JsonObject = JsonObject(emptyMap()),
    ): Long = handler.await(inTransaction = true) {
        merge_storeQueries.insertChapterRow(
            mangaId = mangaId, originId = null, url = url, name = name, scanlator = "Scan",
            read = read, bookmark = bookmark, lastPageRead = lastPage, chapterNumber = number,
            sourceOrder = order, dateFetch = 1000L + order, dateUpload = 1000L,
            lastModifiedAt = 1000L, version = 1L, isSyncing = 0L, memo = memo,
        )
        merge_storeQueries.lastRowId().executeAsOne()
    }

    private fun insertTrack(mangaId: Long, syncId: Long, remoteId: Long, remoteUrl: String) {
        db.merge_storeQueries.insertTrackRow(
            mangaId = mangaId, syncId = syncId, remoteId = remoteId, libraryId = null, title = "Track",
            lastChapterRead = 5.0, totalChapters = 10L, status = 1L, score = 0.0,
            remoteUrl = remoteUrl, startDate = 0L, finishDate = 0L, private = false,
        )
    }

    companion object {
        private const val SOURCE_ALPHA = 1001L
        private const val SOURCE_BETA = 2002L
        private const val SOURCE_GAMMA = 3003L
        private const val SOURCE_TARGET = 4004L
        private const val ENHANCED_SYNC_ID = 99L
    }
}
