package dev.errnolink.tsuzuki.data.merge.ids

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Uri
import android.util.Log
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import dev.errnolink.tsuzuki.data.merge.store.BackupReceipt
import dev.errnolink.tsuzuki.data.merge.store.Conversion
import dev.errnolink.tsuzuki.data.merge.store.FolderTokens
import dev.errnolink.tsuzuki.data.merge.store.MergeCovers
import dev.errnolink.tsuzuki.data.merge.store.MergeStore
import dev.errnolink.tsuzuki.extension.MutableTestPreferenceStore
import dev.errnolink.tsuzuki.mangadex.MangaDexFollow
import dev.errnolink.tsuzuki.mangadex.pullFollowsToLibrary
import dev.errnolink.tsuzuki.ui.feed.FeedChapterItem
import dev.errnolink.tsuzuki.ui.feed.FeedTitleGroup
import dev.errnolink.tsuzuki.ui.feed.UnifiedFeedScreenModel
import dev.errnolink.tsuzuki.ui.linkcard.LinkCardModel
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.chapter.interactor.SetReadStatus
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.backup.create.creators.MangaBackupCreator
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.online.ResolvableSource
import eu.kanade.tachiyomi.source.online.UriType
import eu.kanade.tachiyomi.source.online.all.MangaDex
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchItemResult
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchScreenModel
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SourceFilter
import eu.kanade.tachiyomi.ui.deeplink.DeepLinkScreenModel
import exh.md.dto.ChapterAttributesDto
import exh.md.dto.ChapterDataDto
import exh.md.dto.MangaAttributesDto
import exh.md.dto.MangaDataDto
import exh.md.handlers.MangaDexFeedEntry
import exh.md.utils.FollowStatus
import exh.source.MERGED_SOURCE_ID
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import mihon.domain.source.interactor.UpdateMangaFromRemote
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.preference.Preference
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
import tachiyomi.data.updates.UpdatesRepositoryImpl
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.interactor.GetChapterByUrlAndMangaId
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.GetMergedChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.interactor.GetNextChapters
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetConvertedMergeInfo
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetFlatMetadataById
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.GetMangaWithChapters
import tachiyomi.domain.manga.interactor.GetMergedReferencesById
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.interactor.SetCustomMangaInfo
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.model.MergeOrigin
import tachiyomi.domain.manga.model.MergedMangaReference
import tachiyomi.domain.manga.repository.CustomMangaRepository
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.manga.repository.MergeOriginRepository
import tachiyomi.domain.merge.MergeUseSwitch
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.updates.interactor.GetUpdates
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.io.File
import java.time.Instant
import java.util.Collections
import java.util.Properties
import kotlin.time.Duration.Companion.seconds

/**
 * Tests for Review Finding 5 and Requirement 3:
 * listings inside a converted merged title are recognized as in-library and open the merged title
 * across Browse (batch lookup, not once per title), Global Search, Deep Links, Link Cards,
 * Feed follows, and MangaDex follows sync — without creating duplicate library rows.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MergeIdsLookupTest {

    private val previousInjekt = Injekt

    /** What the app logged with a throwable, so a card that refuses says why. */
    private val logged = Collections.synchronizedList(mutableListOf<String>())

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
    private lateinit var getManga: GetManga
    private lateinit var getChapter: GetChapter
    private lateinit var getMergedChapters: GetMergedChaptersByMangaId
    private lateinit var getConvertedMergeInfo: GetConvertedMergeInfo
    private lateinit var networkToLocalManga: NetworkToLocalManga
    private lateinit var prefStore: MutableTestPreferenceStore
    private lateinit var sourceManager: SourceManager
    private lateinit var app: Application
    private val sourcesById = mutableMapOf<Long, Source>()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        mockkStatic(Log::class)
        every { Log.getStackTraceString(any()) } answers { firstArg<Throwable>().stackTraceToString().also { logged += it } }
        every { Log.println(any(), any(), any()) } returns 0

        Injekt = InjektScope(DefaultRegistrar())
        val cacheDir = File(dir, "cache").apply { mkdirs() }
        prefStore = MutableTestPreferenceStore()
        val libraryPrefs = LibraryPreferences(prefStore)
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
        // The chapter filter of a title page asks whether the library shows downloads only.
        Injekt.addSingleton(BasePreferences(app, prefStore))
        Injekt.addSingleton(libraryPrefs)
        Injekt.addSingleton(GetCustomMangaInfo(customManga))
        Injekt.addSingleton(Json { ignoreUnknownKeys = true })

        sourcesById[SOURCE_ALPHA] = FakeHttpSource(SOURCE_ALPHA, "Alpha Scans")
        sourcesById[SOURCE_BETA] = FakeHttpSource(SOURCE_BETA, "Beta Manga")
        sourcesById[SOURCE_GAMMA] = FakeHttpSource(SOURCE_GAMMA, "Gamma Press")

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

        rawDriver = JdbcSqliteDriver(
            "jdbc:sqlite:${File(dir, "merge-ids-lookup.db").absolutePath}",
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
        historyRepo = HistoryRepositoryImpl(handler)
        val categories = GetCategories(CategoryRepositoryImpl(handler))

        getManga = GetManga(mangaRepo)
        getChapter = GetChapter(chapterRepo)
        getMergedChapters = GetMergedChaptersByMangaId(
            chapterRepository = chapterRepo,
            getMergedReferencesById = GetMergedReferencesById(mergeRepo),
            mergeOriginRepository = originRepo,
        )
        getConvertedMergeInfo = GetConvertedMergeInfo(originRepo)
        networkToLocalManga = NetworkToLocalManga(mangaRepo)

        Injekt.addSingleton<MangaRepository>(mangaRepo)
        Injekt.addSingleton<ChapterRepository>(chapterRepo)
        Injekt.addSingleton<MergeOriginRepository>(originRepo)
        Injekt.addSingleton(getManga)
        Injekt.addSingleton(getChapter)
        Injekt.addSingleton(getMergedChapters)
        Injekt.addSingleton(getConvertedMergeInfo)
        Injekt.addSingleton(networkToLocalManga)
        Injekt.addSingleton(categories)
        Injekt.addSingleton(GetHistory(historyRepo))
        Injekt.addSingleton(GetUpdates(UpdatesRepositoryImpl(handler)))
        Injekt.addSingleton(UpdateChapter(chapterRepo, mockk(relaxed = true)))
        Injekt.addSingleton(
            GetNextChapters(
                getChaptersByMangaId = GetChaptersByMangaId(chapterRepo),
                getMergedChaptersByMangaId = getMergedChapters,
                getManga = getManga,
                historyRepository = historyRepo,
                mergeOriginRepository = originRepo,
            ),
        )
        Injekt.addSingleton(mockk<SetReadStatus>(relaxed = true))
        Injekt.addSingleton(mockk<UpdateMangaFromRemote>(relaxed = true))
        // The Feed's download state reads both flows as soon as a title's downloads are built.
        Injekt.addSingleton(
            mockk<DownloadManager>(relaxed = true) {
                every { queueState } returns MutableStateFlow(emptyList())
            },
        )
        Injekt.addSingleton(
            mockk<DownloadCache>(relaxed = true) {
                every { changes } returns MutableStateFlow(Unit)
            },
        )
        Injekt.addSingleton(mockk<SourcePreferences>(relaxed = true))
        Injekt.addSingleton(
            mockk<ExtensionManager>(relaxed = true) {
                every { isInitialized } returns MutableStateFlow(true)
            },
        )
        Injekt.addSingleton(
            mockk<TrackerManager>(relaxed = true) {
                every { loggedInTrackers() } returns emptyList()
            },
        )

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
        unmockkStatic(Log::class)
        Dispatchers.resetMain()
    }

    private data class SeededConverted(
        val ownerId: Long,
        val alphaCh1Id: Long,
        val alphaRemovedId: Long,
        val betaCh1Id: Long,
        val gammaDetachedChId: Long,
    )

    private suspend fun seedConvertedTitle(
        betaUrl: String = "/beta",
        betaSource: Long = SOURCE_BETA,
        extraBetaUrl: String? = null,
    ): SeededConverted {
        val ids = handler.await(inTransaction = true) {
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
            fun insertCh(mangaId: Long, url: String, name: String, number: Double, order: Long, removed: Boolean = false): Long {
                val memo = if (removed) {
                    JsonObject(mapOf(MergeOrigin.REMOVED_MEMO_KEY to JsonPrimitive(true)))
                } else {
                    JsonObject(emptyMap())
                }
                q.insertChapterRow(
                    mangaId = mangaId, originId = null, url = url, name = name, scanlator = "Group",
                    read = false, bookmark = false, lastPageRead = 0L, chapterNumber = number,
                    sourceOrder = order, dateFetch = 10_000L, dateUpload = 10_000L,
                    lastModifiedAt = 1_000L, version = 1L, isSyncing = 0L, memo = memo,
                )
                return q.lastRowId().executeAsOne()
            }

            val parentId = insertManga(MERGED_SOURCE_ID, "/alpha", "Merged Saga", favorite = true)
            val alphaId = insertManga(SOURCE_ALPHA, "/alpha", "Saga Alpha", favorite = false)
            val betaId = insertManga(betaSource, betaUrl, "Saga Beta", favorite = false)
            val gammaId = insertManga(SOURCE_GAMMA, "/gamma", "Saga Gamma", favorite = false)

            q.insertMergedRow(false, false, MergedMangaReference.CHAPTER_SORT_PRIORITY.toLong(), -1L, false, parentId, "/alpha", parentId, "/alpha", MERGED_SOURCE_ID)
            q.insertMergedRow(true, true, 0L, 0L, true, parentId, "/alpha", alphaId, "/alpha", SOURCE_ALPHA)
            q.insertMergedRow(false, true, 0L, 1L, true, parentId, "/alpha", betaId, betaUrl, betaSource)
            q.insertMergedRow(false, true, 0L, 2L, true, parentId, "/alpha", gammaId, "/gamma", SOURCE_GAMMA)

            if (extraBetaUrl != null) {
                val beta2Id = insertManga(betaSource, extraBetaUrl, "Saga Beta Alt", favorite = false)
                q.insertMergedRow(false, true, 0L, 3L, true, parentId, "/alpha", beta2Id, extraBetaUrl, betaSource)
            }

            val alphaCh1 = insertCh(alphaId, "/ch/1", "Ch 1", 1.0, 1L)
            val alphaRemoved = insertCh(alphaId, "/ch/removed", "Ch 99 Removed", 99.0, 0L, removed = true)
            val betaCh1 = insertCh(betaId, "/ch/1", "Ch 1 Beta", 1.0, 1L)
            val gammaCh = insertCh(gammaId, "/ch/detached", "Ch 5 Detached", 5.0, 0L)
            listOf(parentId, alphaCh1, alphaRemoved, betaCh1, gammaCh)
        }
        val conv = store.convert(ids[0], BackupReceipt("b-lookup", verified = true, dbGeneration = 1L))
        assertTrue(conv is Conversion.Converted, "Expected conversion to succeed, got $conv")
        val ownerId = (conv as Conversion.Converted).ownerId
        rawDriver.execute(
            null,
            "UPDATE merge_origin SET role = 'detached' WHERE manga_id = $ownerId AND source = $SOURCE_GAMMA",
            0,
        )
        return SeededConverted(ownerId, ids[1], ids[2], ids[3], ids[4])
    }

    @Test
    fun `browse page insertNetworkManga resolves live origins in batch without duplicate rows or per-title queries`() = runBlocking {
        MergeUseSwitch.withEnabled(true) {
            val seeded = seedConvertedTitle()
            val page = (1..25).map { idx ->
                val url = if (idx == 7) "/beta" else "/browse/$idx"
                Manga.create().copy(source = SOURCE_BETA, url = url, ogTitle = "Browse $idx")
            }

            recorder.clear()
            val resolved = mangaRepo.insertNetworkManga(page, updateInfo = true)
            val originQueries = recorder.snapshot().count { it.contains("merge_origin", ignoreCase = true) }

            assertEquals(25, resolved.size)
            assertEquals(seeded.ownerId, resolved[6].id, "Attached origin in browse page must resolve to converted owner")
            assertTrue(resolved[6].favorite, "Attached origin in browse page must show as in library")
            assertNull(mangaRepo.getMangaByUrlAndSourceId("/beta", SOURCE_BETA), "Must not insert duplicate standalone row for attached origin")
            assertTrue(originQueries <= 2, "Browse page lookup must be batched, not once per title (saw $originQueries merge_origin queries)")

            // Detached origin is not in the merged title and inserts normally as non-favorite.
            val detached = mangaRepo.insertNetworkManga(
                listOf(Manga.create().copy(source = SOURCE_GAMMA, url = "/gamma", ogTitle = "Gamma Fresh")),
                updateInfo = false,
            ).single()
            assertFalse(detached.favorite)
            assertTrue(detached.id != seeded.ownerId)
        }
    }

    @Test
    fun `partialUpdate refuses to favorite a stray standalone row owned by a live converted origin`() = runBlocking {
        MergeUseSwitch.withEnabled(true) {
            seedConvertedTitle()
            // Simulate a stray non-favorite row matching the live attached origin (SOURCE_BETA, "/beta").
            val strayId = handler.await(inTransaction = true) {
                merge_storeQueries.insertMangaRow(
                    source = SOURCE_BETA, url = "/beta", artist = null, author = null, description = null,
                    genre = null, title = "Stray Beta", status = 0L, thumbnailUrl = null,
                    favorite = false, lastUpdate = 0L, nextUpdate = 0L, initialized = false, viewer = 0L,
                    chapterFlags = 0L, coverLastModified = 0L, dateAdded = 0L, filteredScanlators = null,
                    updateStrategy = eu.kanade.tachiyomi.source.model.UpdateStrategy.ALWAYS_UPDATE,
                    calculateInterval = 0L, lastModifiedAt = 0L, favoriteModifiedAt = 0L,
                    version = 1L, isSyncing = 0L, notes = "", memo = JsonObject(emptyMap()),
                )
                merge_storeQueries.lastRowId().executeAsOne()
            }

            mangaRepo.update(MangaUpdate(id = strayId, favorite = true, dateAdded = 99_999L))
            val after = mangaRepo.getMangaById(strayId)
            assertFalse(after.favorite, "Stray row belonging to a live converted origin must never become a second library favorite")
        }
    }

    @Test
    fun `deep link to attached origin opens converted owner and resolves active origin chapter`() = runBlocking {
        MergeUseSwitch.withEnabled(true) {
            val seeded = seedConvertedTitle()
            val betaResolvable = mockk<ResolvableSource> {
                every { id } returns SOURCE_BETA
                every { getUriType(any()) } returns UriType.Chapter
                coEvery { getManga(any()) } returns SManga.create().apply {
                    url = "/beta"
                    title = "Saga Beta"
                }
                coEvery { getChapter(any()) } returns SChapter.create().apply {
                    url = "/ch/1"
                    name = "Ch 1 Beta"
                }
            }
            val model = DeepLinkScreenModel(
                query = "https://beta.test/ch/1",
                sourceManager = mockk { every { getAll() } returns listOf(betaResolvable) },
                networkToLocalManga = networkToLocalManga,
                getChapterByUrlAndMangaId = GetChapterByUrlAndMangaId(chapterRepo),
                updateMangaFromRemote = mockk(relaxed = true),
            )

            val state = withTimeout(5.seconds) {
                model.state.first { it != DeepLinkScreenModel.State.Loading }
            }
            assertTrue(state is DeepLinkScreenModel.State.Result, "Expected Result state, got $state")
            val result = state as DeepLinkScreenModel.State.Result
            assertEquals(seeded.ownerId, result.manga.id, "Deep link must open converted owner")
            assertEquals(seeded.betaCh1Id, result.chapterId, "Deep link chapter must resolve to Beta origin's chapter, not Alpha's")
            assertNull(mangaRepo.getMangaByUrlAndSourceId("/beta", SOURCE_BETA), "Deep link must not insert duplicate row")
        }
    }

    @Test
    fun `link card for attached origin opens converted owner and excludes parked and detached chapters`() = runBlocking {
        MergeUseSwitch.withEnabled(true) {
            val seeded = seedConvertedTitle()
            val fakeUri = mockk<Uri>(relaxed = true) {
                every { host } returns "beta.test"
            }
            // A refused card asks whether the phone is online.
            every { app.getSystemService(ConnectivityManager::class.java) } returns mockk<ConnectivityManager>(relaxed = true)
            every { app.getSystemService(any<String>()) } returns mockk<ConnectivityManager>(relaxed = true)
            // A link card only asks the sources that intercept foreign links, which is MangaDex alone.
            val importable = mockk<MangaDex>(relaxed = true) {
                every { id } returns SOURCE_BETA
                every { lang } returns "en"
                every { matchesUri(any()) } returns true
                every { mapUrlToChapterUrl(any()) } returns null
                coEvery { mapUrlToMangaUrl(any()) } returns "/beta"
                every { cleanMangaUrl(any()) } answers { firstArg() }
            }
            val linkSources = mockk<SourceManager> {
                every { isInitialized } returns MutableStateFlow(true)
                every { sources } returns MutableStateFlow(listOf(importable))
                every { getVisibleSources() } returns listOf(importable)
                every { getOrStub(any()) } returns importable
            }
            val sourcePrefs = mockk<SourcePreferences>(relaxed = true) {
                every { disabledSources() } returns mockk { every { get() } returns emptySet() }
                every { enabledLanguages() } returns mockk { every { get() } returns setOf("en") }
            }
            val downloadCache = mockk<DownloadCache>(relaxed = true) {
                every { getDownloadedChapterIds(any(), any(), any(), any(), any()) } returns emptySet()
            }
            val model = LinkCardModel(
                app = app,
                sourceManager = linkSources,
                sourcePreferences = sourcePrefs,
                libraryPreferences = LibraryPreferences(prefStore),
                networkToLocalManga = networkToLocalManga,
                updateMangaFromRemote = mockk(relaxed = true),
                getMangaWithChapters = GetMangaWithChapters(mangaRepo, chapterRepo),
                getChapter = getChapter,
                getHistory = GetHistory(historyRepo),
                getTracks = mockk(relaxed = true) { every { subscribe(any()) } returns MutableStateFlow(emptyList()) },
                downloadCache = downloadCache,
                parseUri = { fakeUri },
            )

            model.open("https://beta.test/beta")
            val understood = withTimeout(5.seconds) {
                model.state.first { it.page != null || it.trouble != null }
            }
            assertNull(understood.trouble, "The link card refused the link: ${understood.trouble}. Logged: ${logged.joinToString("\n")}")
            val state = withTimeout(5.seconds) {
                model.state.first { it.page != null && !it.page!!.chaptersPending }
            }
            val page = state.page!!
            assertEquals(seeded.ownerId, page.manga.id, "LinkCard must resolve attached origin to converted owner")
            assertTrue(page.manga.favorite, "LinkCard must show merged title as in library")
            val chapterIds = page.chapters.map { it.chapter.id }.toSet()
            assertFalse(seeded.alphaRemovedId in chapterIds, "LinkCard must not expose parked/removed chapters")
            assertFalse(seeded.gammaDetachedChId in chapterIds, "LinkCard must not expose detached origin chapters")
            assertNull(mangaRepo.getMangaByUrlAndSourceId("/beta", SOURCE_BETA), "LinkCard must not insert duplicate row")
        }
    }

    @Test
    fun `feed follows item for attached MangaDex origin resolves to converted owner without creating duplicate`() = runBlocking {
        MergeUseSwitch.withEnabled(true) {
            val mdId = 777L
            val mdUuid = "11111111-2222-3333-4444-555555555555"
            val mdUrl = "/manga/$mdUuid"
            val mdSource = mockk<MangaDex>(relaxed = true) {
                every { id } returns mdId
                every { lang } returns "en"
                every { isLogged() } returns false
            }
            sourcesById[mdId] = mdSource
            val seeded = seedConvertedTitle(betaUrl = mdUrl, betaSource = mdId)

            val feedModel = UnifiedFeedScreenModel()
            UnifiedFeedScreenModel::class.java.getDeclaredField("mangaDexSource").apply { isAccessible = true }
                .set(feedModel, mdSource)
            @Suppress("UNCHECKED_CAST")
            val followsField = UnifiedFeedScreenModel::class.java.getDeclaredField("followsSource").apply { isAccessible = true }
                .get(feedModel) as MutableStateFlow<List<MangaDexFeedEntry>>
            val entry = MangaDexFeedEntry(
                chapter = ChapterDataDto(
                    id = "ch-md-1",
                    type = "chapter",
                    attributes = ChapterAttributesDto(
                        title = "Ch 1",
                        volume = null,
                        chapter = "1",
                        translatedLanguage = "en",
                        externalUrl = null,
                        pages = 20,
                        version = 1,
                        createdAt = "2026-01-01T00:00:00+00:00",
                        updatedAt = "2026-01-01T00:00:00+00:00",
                        publishAt = "2026-01-01T00:00:00+00:00",
                        readableAt = "2026-01-01T00:00:00+00:00",
                    ),
                    relationships = emptyList(),
                ),
                manga = MangaDataDto(
                    id = mdUuid,
                    type = "manga",
                    attributes = MangaAttributesDto(
                        title = JsonObject(mapOf("en" to JsonPrimitive("Saga MD"))),
                        altTitles = emptyList(),
                        description = JsonObject(emptyMap()),
                        links = null,
                        originalLanguage = "ja",
                        lastVolume = null,
                        lastChapter = null,
                        contentRating = null,
                        publicationDemographic = null,
                        status = null,
                        year = null,
                        tags = emptyList(),
                    ),
                    relationships = emptyList(),
                ),
                mangaTitle = "Saga MD",
                chapterName = "Ch. 1",
                groups = "Group",
                coverUrl = null,
                publishedAt = Instant.ofEpochMilli(10_000L),
            )
            followsField.value = listOf(entry)

            val group = FeedTitleGroup(
                mangaId = -1L,
                mangaTitle = "Saga MD",
                coverUrl = null,
                chapters = listOf(
                    FeedChapterItem(
                        id = "md-ch-md-1",
                        mangaId = -1L,
                        chapterId = null,
                        mangaTitle = "Saga MD",
                        chapterName = "Ch. 1",
                        chapterNumber = 1.0,
                        dateFetch = 10_000L,
                        coverUrl = null,
                        isLibrary = true,
                        isRead = false,
                        scanlator = "Group",
                        mangaDexId = mdUuid,
                        sourceId = mdId,
                        chapterUrl = "/ch/1",
                    ),
                ),
                isLibrary = true,
                mangaDexId = mdUuid,
                sourceId = mdId,
            )

            val downloads = feedModel.resolveUpdates(group)
            assertNotNull(downloads)
            assertEquals(seeded.ownerId, downloads!!.manga.id, "Feed follows must resolve to converted owner")
            assertNull(mangaRepo.getMangaByUrlAndSourceId(mdUrl, mdId), "Feed follows must not insert duplicate MangaDex row")
        }
    }

    @Test
    fun `global search resolves two origins of one converted title to single in-library owner`() = runBlocking {
        MergeUseSwitch.withEnabled(true) {
            val seeded = seedConvertedTitle(betaUrl = "/beta-1", extraBetaUrl = "/beta-2")
            val searchSource = object : Source {
                override val id = SOURCE_BETA
                override val name = "Beta Manga"
                override val lang = "en"
                override val supportsLatest = false
                override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage =
                    MangasPage(
                        listOf(
                            SManga.create().apply { url = "/beta-1"; title = "Beta 1" },
                            SManga.create().apply { url = "/beta-2"; title = "Beta 2" },
                        ),
                        hasNextPage = false,
                    )
                override suspend fun getPopularManga(page: Int) = throw UnsupportedOperationException()
                override suspend fun getLatestUpdates(page: Int) = throw UnsupportedOperationException()
                override suspend fun getMangaUpdate(manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean, fetchChapters: Boolean): SMangaUpdate =
                    throw UnsupportedOperationException()
                override suspend fun getPageList(chapter: SChapter): List<Page> = throw UnsupportedOperationException()
            }
            sourcesById[SOURCE_BETA] = searchSource

            val prefs = mockk<SourcePreferences> {
                every { enabledLanguages() } returns pref(setOf("en"))
                every { disabledSources() } returns pref(emptySet())
                every { pinnedSources() } returns pref(emptySet())
                every { globalSearchFilterState() } returns pref(false)
                every { globalSearchPinnedState() } returns pref(SourceFilter.All)
            }
            val model = object : SearchScreenModel(
                initialState = State(searchQuery = "saga", sourceFilter = SourceFilter.All),
                sourcePreferences = prefs,
                sourceManager = mockk { every { getVisibleSources() } returns listOf(searchSource) },
                extensionManager = mockk(relaxed = true),
                networkToLocalManga = networkToLocalManga,
                getManga = getManga,
                preferences = prefs,
            ) {}

            model.search()
            val done = withTimeout(5.seconds) {
                model.state.first { it.items[searchSource] is SearchItemResult.Success }
            }
            val titles = (done.items[searchSource] as SearchItemResult.Success).result
            assertEquals(1, titles.size, "Two origins of the same merged title in one source search must deduplicate by owner id")
            assertEquals(seeded.ownerId, titles.single().id)
            assertTrue(titles.single().favorite)
            assertNull(mangaRepo.getMangaByUrlAndSourceId("/beta-1", SOURCE_BETA))
            assertNull(mangaRepo.getMangaByUrlAndSourceId("/beta-2", SOURCE_BETA))
        }
    }

    @Test
    fun `follows sync pull recognizes attached MangaDex origin without adding duplicate or clobbering categories`() = runBlocking {
        MergeUseSwitch.withEnabled(true) {
            val mdId = 777L
            val mdUrl = "/manga/md-attached-uuid"
            val seeded = seedConvertedTitle(betaUrl = mdUrl, betaSource = mdId)
            val assignedCategories = mutableListOf<Pair<Long, Long>>()

            val outcome = pullFollowsToLibrary(
                follows = listOf(MangaDexFollow(mdUrl, "Saga MD", FollowStatus.READING)),
                selectedStatuses = setOf(FollowStatus.READING),
                defaultCategoryId = 99L,
                findManga = { url ->
                    val liveOwner = originRepo.getLiveOriginByKey(mdId, url)?.mangaId?.let { getManga.await(it) }
                    val manga = liveOwner ?: getManga.await(url, mdId)
                    manga?.let { it.id to it.favorite }
                },
                insertFavorite = { url, title ->
                    networkToLocalManga(
                        Manga.create().copy(url = url, ogTitle = title, source = mdId, favorite = true),
                        updateInfo = false,
                    ).id
                },
                markFavorite = { },
                assignCategory = { id, cat -> assignedCategories += id to cat },
            )

            assertEquals(emptyList<Long>(), outcome.addedIds, "Attached MangaDex origin must not be added as a new library title")
            assertEquals(emptyList<Long>(), outcome.favoritedIds)
            assertEquals(emptyList<Pair<Long, Long>>(), assignedCategories, "Existing converted owner categories must not be overwritten")
            assertNull(mangaRepo.getMangaByUrlAndSourceId(mdUrl, mdId))
            assertEquals(listOf(seeded.ownerId), mangaRepo.getFavorites().map { it.id })
        }
    }

    private fun <T> pref(value: T) = mockk<Preference<T>> {
        every { get() } returns value
        every { changes() } returns emptyFlow()
    }

    private class RecordingSqlDriver(private val delegate: SqlDriver) : SqlDriver by delegate {
        private val recorded = Collections.synchronizedList(mutableListOf<String>())
        fun clear() = recorded.clear()
        fun snapshot(): List<String> = synchronized(recorded) { recorded.toList() }

        override fun execute(identifier: Int?, sql: String, parameters: Int, binders: (SqlPreparedStatement.() -> Unit)?): QueryResult<Long> {
            recorded += sql
            return delegate.execute(identifier, sql, parameters, binders)
        }

        override fun <R> executeQuery(identifier: Int?, sql: String, mapper: (SqlCursor) -> QueryResult<R>, parameters: Int, binders: (SqlPreparedStatement.() -> Unit)?): QueryResult<R> {
            recorded += sql
            return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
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
        override fun searchMangaRequest(page: Int, query: String, filters: FilterList) = throw UnsupportedOperationException()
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
        const val SOURCE_GAMMA = 303L
    }
}
