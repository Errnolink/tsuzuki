package dev.errnolink.tsuzuki.data.merge.library

import android.content.Context
import android.content.SharedPreferences
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.hippo.unifile.UniFile
import dev.errnolink.tsuzuki.data.library.UpdatedChapterTargets
import dev.errnolink.tsuzuki.data.merge.store.BackupReceipt
import dev.errnolink.tsuzuki.data.merge.store.Conversion
import dev.errnolink.tsuzuki.data.merge.store.FolderTokens
import dev.errnolink.tsuzuki.data.merge.store.MergeCovers
import dev.errnolink.tsuzuki.data.merge.store.MergeStore
import dev.errnolink.tsuzuki.data.merge.store.MergeStoreSwitch
import dev.errnolink.tsuzuki.extension.MutableTestPreferenceStore
import dev.errnolink.tsuzuki.ui.feed.FeedChapterItem
import dev.errnolink.tsuzuki.ui.feed.FeedMerger
import dev.errnolink.tsuzuki.ui.feed.feedChapters
import dev.errnolink.tsuzuki.ui.history.readingCalendar
import dev.errnolink.tsuzuki.ui.library.LibraryTileBadgeKind
import dev.errnolink.tsuzuki.ui.library.LibraryTileBadges
import dev.errnolink.tsuzuki.ui.library.LibraryTileOverlays
import dev.errnolink.tsuzuki.ui.library.matchesMergedFilter
import dev.errnolink.tsuzuki.ui.library.matchesSourcePrefixQuery
import dev.errnolink.tsuzuki.ui.library.matchesSourceTextQuery
import dev.errnolink.tsuzuki.ui.library.resolvedBadges
import dev.errnolink.tsuzuki.widget.NewChapterWidgetStore
import dev.errnolink.tsuzuki.widget.NewChapters
import dev.errnolink.tsuzuki.widget.WidgetBackground
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.data.backup.create.creators.MangaBackupCreator
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.library.LibraryItem
import exh.source.MERGED_SOURCE_ID
import tachiyomi.core.common.preference.TriState
import tachiyomi.domain.source.model.Source as DomainSource
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
import tachiyomi.data.updates.UpdatesRepositoryImpl
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.interactor.GetBookmarkedChaptersByMangaId
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.GetMergedChaptersByMangaId
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.history.interactor.GetNextChapters
import tachiyomi.domain.history.interactor.RemoveHistory
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetFlatMetadataById
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.GetMangaWithChapters
import tachiyomi.domain.manga.interactor.GetMergedReferencesById
import tachiyomi.domain.manga.interactor.SetCustomMangaInfo
import tachiyomi.domain.manga.model.MergeOrigin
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
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.io.File
import java.time.ZoneOffset
import java.util.Collections
import java.util.Date
import java.util.Properties

/**
 * End-to-end Part 4 tests (Areas 1-3: Library, Feed/Updates/Widget/Notifications, History)
 * against a real SQLite database with foreign keys enabled and a title converted via [MergeStore.convert].
 */
class MergeLibraryCoreTest {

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
    private lateinit var historyRepo: HistoryRepositoryImpl
    private lateinit var updatesRepo: UpdatesRepositoryImpl
    private lateinit var getMergedChapters: GetMergedChaptersByMangaId
    private lateinit var getBookmarkedChapters: GetBookmarkedChaptersByMangaId
    private lateinit var getNextChapters: GetNextChapters
    private lateinit var removeHistory: RemoveHistory
    private lateinit var sourceManager: SourceManager
    private lateinit var provider: DownloadProvider
    private lateinit var cache: DownloadCache
    private lateinit var downloadManager: DownloadManager
    private lateinit var prefStore: MutableTestPreferenceStore
    private lateinit var libraryPrefs: LibraryPreferences
    private lateinit var categories: GetCategories

    private val sourcesById = mutableMapOf<Long, Source>()

    @BeforeEach
    fun setUp() {
        Injekt = InjektScope(DefaultRegistrar())
        downloadsRoot = File(dir, "downloads").apply { mkdirs() }
        val cacheDir = File(dir, "cache").apply { mkdirs() }

        prefStore = MutableTestPreferenceStore()
        libraryPrefs = LibraryPreferences(prefStore)
        val downloadPrefs = DownloadPreferences(prefStore)
        val securityPrefs = SecurityPreferences(prefStore)
        val customManga = mockk<CustomMangaRepository>()
        every { customManga.get(any()) } returns null
        every { customManga.set(any()) } returns Unit

        Injekt.addSingleton<PreferenceStore>(prefStore)
        Injekt.addSingleton(libraryPrefs)
        Injekt.addSingleton(downloadPrefs)
        Injekt.addSingleton(securityPrefs)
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

        val storageManager = mockk<StorageManager>(relaxed = true) {
            every { getDownloadsDirectory() } returns UniFile.fromFile(downloadsRoot)
            every { changes } returns MutableSharedFlow()
        }
        Injekt.addSingleton(storageManager)

        rawDriver = JdbcSqliteDriver(
            "jdbc:sqlite:${File(dir, "merge-library-core.db").absolutePath}",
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
        updatesRepo = UpdatesRepositoryImpl(handler)
        categories = GetCategories(CategoryRepositoryImpl(handler))

        Injekt.addSingleton<MergeOriginRepository>(originRepo)
        Injekt.addSingleton(GetManga(mangaRepo))
        Injekt.addSingleton(GetChapter(chapterRepo))
        Injekt.addSingleton(categories)
        Injekt.addSingleton(mockk<tachiyomi.domain.track.interactor.GetTracks>(relaxed = true))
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
                    SOURCE_BETA -> BETA_SOURCE_DIR to BETA_TITLE_DIR
                    SOURCE_GAMMA -> GAMMA_SOURCE_DIR to GAMMA_TITLE_DIR
                    else -> "src-$src" to "dir-$title"
                }
            },
            covers = MergeCovers { File(dir, "cover-$it") },
        )

        getMergedChapters = GetMergedChaptersByMangaId(
            chapterRepository = chapterRepo,
            getMergedReferencesById = GetMergedReferencesById(mergeRepo),
            mergeOriginRepository = originRepo,
        )
        getBookmarkedChapters = GetBookmarkedChaptersByMangaId(
            chapterRepository = chapterRepo,
            getManga = GetManga(mangaRepo),
            getMergedChaptersByMangaId = getMergedChapters,
        )
        getNextChapters = GetNextChapters(
            getChaptersByMangaId = GetChaptersByMangaId(chapterRepo),
            getMergedChaptersByMangaId = getMergedChapters,
            getManga = GetManga(mangaRepo),
            historyRepository = historyRepo,
            mergeOriginRepository = originRepo,
        )
        removeHistory = RemoveHistory(historyRepo)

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
    fun `library returns one row with exact unread, bookmarked, total and download counts across active origins only`() =
        runBlocking {
            val seed = seedConvertedThreeOrigins()
            val ownerId = seed.ownerId

            MergeUseSwitch.withEnabled(true) {
                val library = mangaRepo.getLibraryManga()
                assertEquals(1, library.size, "Converted title must appear once in library")
                val row = library.single()
                assertEquals(ownerId, row.id)

                // Active non-excluded non-removed chapters:
                // Alpha: Ch 1 (read, bookmarked), Ch 3 (unread, bookmarked) -> 2
                // Beta: Ch 2 (unread), Ch 3 (unread) -> 2  (Beta's Blocked Ch 4 is excluded)
                // Alpha's removed Ch 99 and detached Gamma's Ch 5 (unread, bookmarked) MUST NOT be counted!
                assertEquals(4L, row.totalChapters, "Total must exclude detached origin, removed chapters and blocked scanlators")
                assertEquals(1L, row.readCount, "Read count must reflect active origins only")
                assertEquals(3L, row.unreadCount, "Unread count must reflect active origins only")
                assertEquals(2L, row.bookmarkCount, "Bookmark count must exclude detached origin and removed chapters")

                val bookmarked = getBookmarkedChapters.await(ownerId)
                assertEquals(
                    setOf(seed.alphaCh1Id, seed.alphaCh3Id),
                    bookmarked.map { it.id }.toSet(),
                    "Bookmarked chapters must exclude detached origin and parked/removed chapters",
                )

                // Download count across all active origins using preserved legacy folders (excluding detached Gamma)
                val alphaCh1 = chapterRepo.getChapterById(seed.alphaCh1Id)!!
                val betaCh2 = chapterRepo.getChapterById(seed.betaCh2Id)!!
                val gammaCh5 = chapterRepo.getChapterById(seed.gammaCh5Id)!!
                val alphaDir = provider.getChapterDirName(alphaCh1.name, alphaCh1.scanlator, alphaCh1.url)
                val betaDir = provider.getChapterDirName(betaCh2.name, betaCh2.scanlator, betaCh2.url)
                val gammaDir = provider.getChapterDirName(gammaCh5.name, gammaCh5.scanlator, gammaCh5.url)
                File(downloadsRoot, "$ALPHA_SOURCE_DIR/$ALPHA_TITLE_DIR/$alphaDir/001.jpg").apply {
                    parentFile!!.mkdirs()
                    writeText("a")
                }
                File(downloadsRoot, "$BETA_SOURCE_DIR/$BETA_TITLE_DIR/$betaDir/001.jpg").apply {
                    parentFile!!.mkdirs()
                    writeText("b")
                }
                File(downloadsRoot, "$GAMMA_SOURCE_DIR/$GAMMA_TITLE_DIR/$gammaDir/001.jpg").apply {
                    parentFile!!.mkdirs()
                    writeText("g")
                }

                val owner = mangaRepo.getMangaById(ownerId)
                assertEquals(
                    2,
                    downloadManager.getDownloadCount(owner),
                    "Download count must sum across active origins' preserved folders and ignore detached origins",
                )

                // Merged filter, source badges, search by any active origin source name / id, sorting & stats counts
                val activeOrigins = originRepo.getAllActiveOriginsByMangaId()[ownerId].orEmpty()
                val originSourceIds = activeOrigins.map { it.source }.distinct()
                val originSourceNames = originSourceIds.mapNotNull { sourceManager.get(it)?.name }
                assertEquals(listOf(SOURCE_ALPHA, SOURCE_BETA), originSourceIds)

                assertTrue(matchesMergedFilter(TriState.ENABLED_IS, owner.source, isMerged = true))
                assertFalse(matchesMergedFilter(TriState.ENABLED_NOT, owner.source, isMerged = true))
                assertFalse(matchesMergedFilter(TriState.ENABLED_IS, owner.source, isMerged = false))

                assertTrue(matchesSourceTextQuery("Beta Manga", originSourceNames, originSourceIds))
                assertTrue(matchesSourceTextQuery("Alpha Scans", originSourceNames, originSourceIds))
                assertFalse(matchesSourceTextQuery("Gamma Press", originSourceNames, originSourceIds))
                assertTrue(matchesSourcePrefixQuery(SOURCE_BETA.toString(), originSourceIds))
                assertFalse(matchesSourcePrefixQuery(SOURCE_GAMMA.toString(), originSourceIds))

                val libraryItem = LibraryItem(
                    libraryManga = row,
                    downloadCount = 2L,
                    unreadCount = row.unreadCount,
                    sourceLanguage = "en",
                    source = DomainSource(SOURCE_ALPHA, "en", "Alpha Scans", supportsLatest = false, isStub = false),
                    isMerged = true,
                    originSourceIds = originSourceIds,
                )
                val overlays = LibraryTileOverlays.from(libraryItem, target = null, mergedLabel = "Merged")
                assertEquals("Merged", overlays.sourceName, "Converted title source badge must show Merged")
                assertEquals(null, overlays.sourceLanguage, "Converted title must hide single-source language badge")
                val badges = overlays.resolvedBadges(
                    LibraryTileBadges(download = true, unread = true, language = true, source = true),
                    localLabel = "Local",
                )
                assertEquals(
                    listOf(LibraryTileBadgeKind.Download, LibraryTileBadgeKind.Unread, LibraryTileBadgeKind.Source),
                    badges.map { it.kind },
                )
                assertEquals("Merged", badges.last().label)

                // Sorting & non-library read view: unfavorited read converted title appears once with active counts only
                rawDriver.execute(null, "UPDATE mangas SET favorite = 0 WHERE _id = $ownerId", 0)
                val readNonLib = mangaRepo.getReadMangaNotInLibraryView()
                assertEquals(1, readNonLib.size)
                assertEquals(4L, readNonLib.single().totalChapters)
                assertEquals(1L, readNonLib.single().readCount)
                rawDriver.execute(null, "UPDATE mangas SET favorite = 1 WHERE _id = $ownerId", 0)
                Unit
            }
        }

    @Test
    fun `updates, feed, widget and notification targets report each origin with right source and handle blocked scanlators and duplicate URLs`() =
        runBlocking {
            val seed = seedConvertedThreeOrigins()
            val ownerId = seed.ownerId

            MergeUseSwitch.withEnabled(true) {
                val updates = updatesRepo.subscribeAll(
                    after = 0L,
                    limit = 50L,
                    unread = null,
                    started = null,
                    bookmarked = null,
                    hideExcludedScanlators = true,
                ).first()

                // Active non-excluded non-removed chapters fetched after dateAdded (1000L):
                // Alpha Ch 1, Alpha Ch 3, Beta Ch 2, Beta Ch 3 (Beta Ch 4 is blocked; Alpha Ch 99 removed; Gamma Ch 5 detached)
                assertEquals(
                    setOf(seed.alphaCh1Id, seed.alphaCh3Id, seed.betaCh2Id, seed.betaCh3Id),
                    updates.map { it.chapterId }.toSet(),
                    "Updates must include all active origins and exclude detached, removed and blocked scanlator chapters",
                )
                assertTrue(updates.all { it.mangaId == ownerId }, "All updates must appear under the owner title")
                assertEquals(SOURCE_ALPHA, updates.first { it.chapterId == seed.alphaCh3Id }.sourceId)
                assertEquals(
                    SOURCE_BETA,
                    updates.first { it.chapterId == seed.betaCh3Id }.sourceId,
                    "Beta origin's update must carry Beta's source id, not the owner's",
                )

                // Feed chapter IDs exclude read, blocked scanlators, removed and detached
                val feedIds = updatesRepo.awaitFeedChapterIds(after = 0L, query = "", hideExcludedScanlators = true)
                assertEquals(
                    setOf(seed.alphaCh3Id, seed.betaCh2Id, seed.betaCh3Id),
                    feedIds.toSet(),
                )

                // FeedMerger preserves both Alpha's /ch/3 and Beta's /ch/3 because their sourceIds differ!
                val feedItems = updates.map { u ->
                    FeedChapterItem(
                        id = "lib-${u.mangaId}-${u.chapterId}",
                        mangaId = u.mangaId,
                        chapterId = u.chapterId,
                        mangaTitle = u.mangaTitle,
                        chapterName = u.chapterName,
                        chapterNumber = 3.0,
                        dateFetch = u.dateFetch,
                        coverUrl = u.coverData.url,
                        isLibrary = true,
                        isRead = u.read,
                        scanlator = u.scanlator,
                        sourceId = u.sourceId,
                        chapterUrl = u.chapterUrl,
                    )
                }
                // FeedMerger preserves both Alpha's /ch/3 and Beta's /ch/3 because their sourceIds differ,
                // while deduplicating a duplicate follows entry matching Beta's (sourceId, url) to 1!
                val duplicateFollowsBetaCh3 = FeedChapterItem(
                    id = "follows-beta-3",
                    mangaId = -1L,
                    chapterId = null,
                    mangaTitle = "Merged Saga",
                    chapterName = "Ch 3",
                    chapterNumber = 3.0,
                    dateFetch = 13_000L,
                    coverUrl = null,
                    isLibrary = false,
                    isRead = false,
                    scanlator = "GroupB",
                    sourceId = SOURCE_BETA,
                    chapterUrl = "/ch/3",
                )
                val mergedFeed = FeedMerger.merge(feedItems, listOf(duplicateFollowsBetaCh3), setOf(ownerId), emptySet())
                assertEquals(
                    setOf(seed.alphaCh1Id, seed.alphaCh3Id, seed.betaCh2Id, seed.betaCh3Id),
                    mergedFeed.map { it.chapterId }.toSet(),
                )
                assertEquals(4, mergedFeed.size, "Duplicate follows item for Beta /ch/3 must be deduplicated to one entry")

                // FeedDownloads.feedChapters excludes detached & removed chapters when matched by URL
                val owner = mangaRepo.getMangaById(ownerId)
                val detachedUrlItem = FeedChapterItem(
                    id = "detached-url",
                    mangaId = ownerId,
                    chapterId = null,
                    mangaTitle = owner.title,
                    chapterName = "Ch 5",
                    chapterNumber = 5.0,
                    dateFetch = 20_000L,
                    coverUrl = null,
                    isLibrary = true,
                    isRead = false,
                    sourceId = SOURCE_GAMMA,
                    chapterUrl = "/ch/5",
                )
                assertTrue(
                    chapterRepo.feedChapters(owner, listOf(detachedUrlItem)).isEmpty(),
                    "FeedDownloads must not resolve detached origin chapters",
                )

                // Widget (NewChapters) reads converted title through GetMergedChaptersByMangaId (deduped, active only)
                val widgetStore = NewChapterWidgetStore(prefStore)
                widgetStore.save(
                    widgetId = 7,
                    background = WidgetBackground.Opaque,
                    mangaIds = listOf(ownerId),
                    now = 5_000L,
                )
                val newChapters = NewChapters(
                    store = widgetStore,
                    getManga = GetManga(mangaRepo),
                    getMangaWithChapters = GetMangaWithChapters(mangaRepo, chapterRepo),
                    getMergedChapters = getMergedChapters,
                    getCategories = categories,
                    libraryPreferences = libraryPrefs,
                    securityPreferences = SecurityPreferences(prefStore),
                )
                val widgetState = newChapters.subscribe(7).first()
                assertEquals(1, widgetState.titles.size)
                val widgetTitle = widgetState.titles.single()
                // Active unread unique chapter numbers since 5_000L: Ch 2 (Beta) and Ch 3 (Alpha wins priority) -> 2, NOT 3 (Gamma Ch 5 excluded!)
                assertEquals(2, widgetTitle.count, "Widget must exclude detached origin Ch 5 and removed Ch 99")
                assertEquals(seed.betaCh2Id, widgetTitle.chapterId)

                // Notification UpdatedChapterTargets resolves BOTH origins even when both share URL "/ch/3" on ownerId!
                val alphaCh3 = chapterRepo.getChapterById(seed.alphaCh3Id)!!
                val betaCh3 = chapterRepo.getChapterById(seed.betaCh3Id)!!
                assertEquals("/ch/3", alphaCh3.url)
                assertEquals("/ch/3", betaCh3.url)
                assertEquals(ownerId, alphaCh3.mangaId)
                assertEquals(ownerId, betaCh3.mangaId)

                val targets = UpdatedChapterTargets(arrayOf(alphaCh3, betaCh3))
                val resolved = targets.resolve(GetChapter(chapterRepo))
                assertEquals(
                    listOf(seed.alphaCh3Id, seed.betaCh3Id),
                    resolved.map { it.id },
                    "Notification targets must resolve distinct chapters of two origins sharing the same URL",
                )
            }
        }

    @Test
    fun `history shows one entry per title and day, filters unfinished accurately, resumes hidden origin chapter and removes only chosen`() =
        runBlocking {
            val seed = seedConvertedThreeOrigins()
            val ownerId = seed.ownerId

            // Record reading history:
            // Day 1: Alpha Ch 1 (read) and Beta Ch 2 (read)
            // Day 2: Beta Ch 3 (in-progress, lastPageRead=5, hidden behind Alpha Ch 3 by CHAPTER_SORT_PRIORITY)
            val day1Alpha = 1_700_000_100_000L
            val day1Beta = 1_700_000_200_000L
            val day2Beta = 1_700_086_500_000L // next UTC day
            handler.await(inTransaction = true) {
                merge_storeQueries.upsertHistoryMax(seed.alphaCh1Id, Date(day1Alpha), 30_000L)
                merge_storeQueries.upsertHistoryMax(seed.betaCh2Id, Date(day1Beta), 40_000L)
                merge_storeQueries.upsertHistoryMax(seed.betaCh3Id, Date(day2Beta), 50_000L)
            }

            MergeUseSwitch.withEnabled(true) {
                // Day calendar groups Alpha Ch 1 and Beta Ch 2 into ONE entry on Day 1, and Beta Ch 3 on Day 2
                val calendar = readingCalendar(ZoneOffset.UTC).first()
                assertEquals(2, calendar.size)
                val day1 = calendar.keys.min()
                val day2 = calendar.keys.max()
                assertEquals(1, calendar.getValue(day1).books.size, "Converted title must appear once per day")
                assertEquals(listOf(seed.betaCh2Id, seed.alphaCh1Id), calendar.getValue(day1).books.single().entries.map { it.chapterId })
                assertEquals(1, calendar.getValue(day2).books.size)
                assertEquals(listOf(seed.betaCh3Id), calendar.getValue(day2).books.single().entries.map { it.chapterId })

                // Resume on Day 2's in-progress Beta Ch 3 (hidden by priority dedupe!) must open Beta Ch 3, not Beta Ch 2!
                val resumed = getNextChapters.await(ownerId, seed.betaCh3Id, onlyUnread = false)
                assertNotNull(resumed.firstOrNull())
                assertEquals(
                    seed.betaCh3Id,
                    resumed.first().id,
                    "Resume must open the exact in-progress chapter of the Beta origin even when dedupe prefers Alpha",
                )

                // Mark all active non-excluded chapters as read -> only detached Gamma Ch 5 remains unread
                rawDriver.execute(
                    null,
                    "UPDATE chapters SET read = 1 WHERE _id IN (${seed.alphaCh1Id}, ${seed.alphaCh3Id}, ${seed.betaCh2Id}, ${seed.betaCh3Id})",
                    0,
                )
                val unfinished = historyRepo.getHistory(
                    query = "",
                    unfinishedManga = true,
                    unfinishedChapter = null,
                    nonLibraryEntries = null,
                ).first()
                assertTrue(
                    unfinished.isEmpty(),
                    "Converted title with all active chapters read must not be reported as unfinished due to detached origin",
                )

                // Removing only Day 1's Alpha Ch 1 history leaves Day 1's Beta Ch 2 and Day 2's Beta Ch 3 untouched
                val alphaHistId = calendar.getValue(day1).books.single().entries.first { it.chapterId == seed.alphaCh1Id }.historyId
                removeHistory.await(listOf(alphaHistId))
                val calendarAfterRemove = readingCalendar(ZoneOffset.UTC).first()
                assertEquals(listOf(seed.betaCh2Id), calendarAfterRemove.getValue(day1).books.single().entries.map { it.chapterId })
                assertEquals(listOf(seed.betaCh3Id), calendarAfterRemove.getValue(day2).books.single().entries.map { it.chapterId })
                assertEquals(seed.betaCh3Id, historyRepo.getLastHistory()?.chapterId)

                // Removing entire title's history removes all remaining origins' history for that title
                removeHistory.awaitManga(listOf(ownerId))
                assertTrue(readingCalendar(ZoneOffset.UTC).first().isEmpty())
            }
        }

    @Test
    fun `switch is on and switching MergeUseSwitch off runs zero migration-60 statements for library, updates and history queries`() =
        runBlocking {
            assertTrue(MergeStoreSwitch.ENABLED)
            MergeUseSwitch.withEnabled(false) {
                assertFalse(MergeUseSwitch.enabled)

                val mangaId = handler.await(inTransaction = true) {
                    val q = merge_storeQueries
                    q.insertMangaRow(
                        source = SOURCE_ALPHA, url = "/plain", artist = null, author = null, description = null,
                        genre = emptyList(), title = "Plain Title", status = 1L, thumbnailUrl = null, favorite = true,
                        lastUpdate = 0L, nextUpdate = 0L, initialized = true, viewer = 0L, chapterFlags = 0L,
                        coverLastModified = 0L, dateAdded = 1000L, filteredScanlators = null,
                        updateStrategy = eu.kanade.tachiyomi.source.model.UpdateStrategy.ALWAYS_UPDATE,
                        calculateInterval = 0L, lastModifiedAt = 1000L, favoriteModifiedAt = 1000L,
                        version = 1L, isSyncing = 0L, notes = "", memo = JsonObject(emptyMap()),
                    )
                    val id = q.lastRowId().executeAsOne()
                    q.insertChapterRow(
                        mangaId = id, originId = null, url = "/p/1", name = "Ch 1", scanlator = "GroupA",
                        read = false, bookmark = true, lastPageRead = 0L, chapterNumber = 1.0, sourceOrder = 0L,
                        dateFetch = 20_000L, dateUpload = 20_000L, lastModifiedAt = 1000L, version = 1L, isSyncing = 0L,
                        memo = JsonObject(emptyMap()),
                    )
                    val chId = q.lastRowId().executeAsOne()
                    q.upsertHistoryMax(chId, Date(1_700_000_100_000L), 10_000L)
                    id
                }

                recorder.clear()
                assertEquals(1, mangaRepo.getLibraryManga().size)
                assertEquals(1, updatesRepo.awaitWithRead(read = false, after = 0L, limit = 10L).size)
                assertEquals(1, updatesRepo.awaitFeedChapterIds(after = 0L, query = "", hideExcludedScanlators = true).size)
                assertEquals(1, historyRepo.getHistory("", null, null, null).first().size)
                assertEquals(1, getBookmarkedChapters.await(mangaId).size)

                val touchedMigration60 = recorder.statements.filter { sql ->
                    MIGRATION_60_TABLES.any { table -> sql.contains(table, ignoreCase = true) }
                }
                assertEquals(emptyList<String>(), touchedMigration60, "Switch off must never query migration-60 tables")
            }
        }

    // ---- fixtures ------------------------------------------------------------------------------

    private data class SeededThreeOrigins(
        val ownerId: Long,
        val alphaCh1Id: Long,
        val alphaCh3Id: Long,
        val alphaCh99RemovedId: Long,
        val betaCh2Id: Long,
        val betaCh3Id: Long,
        val betaCh4BlockedId: Long,
        val gammaCh5Id: Long,
    )

    private suspend fun seedConvertedThreeOrigins(): SeededThreeOrigins {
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
                scanlator: String,
                read: Boolean,
                bookmark: Boolean,
                lastPage: Long,
                number: Double,
                order: Long,
                dateFetch: Long,
                removed: Boolean = false,
            ): Long {
                val memo = if (removed) {
                    JsonObject(mapOf(MergeOrigin.REMOVED_MEMO_KEY to JsonPrimitive(true)))
                } else {
                    JsonObject(emptyMap())
                }
                q.insertChapterRow(
                    mangaId = mangaId, originId = null, url = url, name = name, scanlator = scanlator,
                    read = read, bookmark = bookmark, lastPageRead = lastPage, chapterNumber = number,
                    sourceOrder = order, dateFetch = dateFetch, dateUpload = (number * 1000).toLong(),
                    lastModifiedAt = 1000L, version = 1L, isSyncing = 0L, memo = memo,
                )
                return q.lastRowId().executeAsOne()
            }

            val parentId = insertManga(MERGED_SOURCE_ID, "/alpha", "Merged Saga", favorite = true)
            val alphaId = insertManga(SOURCE_ALPHA, "/alpha", "Saga Alpha", favorite = false)
            val betaId = insertManga(SOURCE_BETA, "/beta", "Saga Beta", favorite = false)
            val gammaId = insertManga(SOURCE_GAMMA, "/gamma", "Saga Gamma", favorite = false)

            q.insertMergedRow(false, false, MergedMangaReference.CHAPTER_SORT_PRIORITY.toLong(), -1L, false, parentId, "/alpha", parentId, "/alpha", MERGED_SOURCE_ID)
            q.insertMergedRow(true, true, 0L, 0L, true, parentId, "/alpha", alphaId, "/alpha", SOURCE_ALPHA)
            q.insertMergedRow(false, true, 0L, 1L, true, parentId, "/alpha", betaId, "/beta", SOURCE_BETA)
            q.insertMergedRow(false, true, 0L, 2L, true, parentId, "/alpha", gammaId, "/gamma", SOURCE_GAMMA)
            q.insertExcludedScanlator(parentId, "BlockedGroup")

            val alphaCh1 = insertCh(alphaId, "/ch/1", "Ch 1", "GroupA", read = true, bookmark = true, lastPage = 0, number = 1.0, order = 2, dateFetch = 10_000L)
            val alphaCh3 = insertCh(alphaId, "/ch/3", "Ch 3", "GroupA", read = false, bookmark = true, lastPage = 0, number = 3.0, order = 1, dateFetch = 12_000L)
            val alphaCh99 = insertCh(alphaId, "/ch/99", "Ch 99", "GroupA", read = false, bookmark = true, lastPage = 0, number = 99.0, order = 0, dateFetch = 19_000L, removed = true)

            val betaCh2 = insertCh(betaId, "/ch/2", "Ch 2", "GroupB", read = false, bookmark = false, lastPage = 0, number = 2.0, order = 2, dateFetch = 11_000L)
            val betaCh3 = insertCh(betaId, "/ch/3", "Ch 3", "GroupB", read = false, bookmark = false, lastPage = 5, number = 3.0, order = 1, dateFetch = 13_000L)
            val betaCh4 = insertCh(betaId, "/ch/4", "Ch 4", "BlockedGroup", read = false, bookmark = false, lastPage = 0, number = 4.0, order = 0, dateFetch = 14_000L)

            val gammaCh5 = insertCh(gammaId, "/ch/5", "Ch 5", "GroupC", read = false, bookmark = true, lastPage = 0, number = 5.0, order = 0, dateFetch = 15_000L)

            listOf(parentId, alphaCh1, alphaCh3, alphaCh99, betaCh2, betaCh3, betaCh4, gammaCh5)
        }
        val conv = store.convert(ids[0], BackupReceipt("b-lib", verified = true, dbGeneration = 1L))
        assertTrue(conv is Conversion.Converted, "Expected conversion to succeed, got $conv")
        val ownerId = (conv as Conversion.Converted).ownerId
        // Detach Gamma origin
        rawDriver.execute(
            null,
            "UPDATE merge_origin SET role = 'detached' WHERE manga_id = $ownerId AND source = $SOURCE_GAMMA",
            0,
        )
        return SeededThreeOrigins(ownerId, ids[1], ids[2], ids[3], ids[4], ids[5], ids[6], ids[7])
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
        private const val SOURCE_BETA = 2002L
        private const val SOURCE_GAMMA = 3003L
        private const val ALPHA_SOURCE_DIR = "Legacy Alpha Dir"
        private const val ALPHA_TITLE_DIR = "Old Alpha Name"
        private const val BETA_SOURCE_DIR = "Legacy Beta Dir"
        private const val BETA_TITLE_DIR = "Old Beta Name"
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
