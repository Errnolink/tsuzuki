package dev.errnolink.tsuzuki.data.merge.speed

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.hippo.unifile.UniFile
import dev.errnolink.tsuzuki.data.library.ContinueTargetsResolver
import dev.errnolink.tsuzuki.data.merge.use.asOriginManga
import dev.errnolink.tsuzuki.extension.MutableTestPreferenceStore
import eu.kanade.domain.base.BasePreferences
import eu.kanade.presentation.more.stats.StatsScreenState
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.track.BaseTracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.stats.StatsScreenModel
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkStatic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.preference.Preference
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
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.data.manga.MergeOriginRepositoryImpl
import tachiyomi.data.track.TrackRepositoryImpl
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.interactor.GetMergedChaptersByMangaId
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.history.interactor.GetTotalReadDuration
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.GetMergedMangaById
import tachiyomi.domain.manga.interactor.GetMergedReferencesById
import tachiyomi.domain.manga.interactor.GetReadMangaNotInLibraryView
import tachiyomi.domain.manga.model.Manga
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
import java.util.Properties
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Measures and enforces performance & correctness on a synthetic 2,300-title library (93 converted
 * merged titles, 3 origins each, 90,000 chapters) covering Findings 13a, 13b, 13d, and 13e.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class MergeSpeedBaselineTest {

    private val previousInjekt = Injekt

    @TempDir
    lateinit var dir: File

    private lateinit var downloadsRoot: File
    private lateinit var cacheDir: File
    private lateinit var rawDriver: JdbcSqliteDriver
    private lateinit var counterDriver: CountingSqlDriver
    private lateinit var db: Database
    private lateinit var handler: AndroidDatabaseHandler
    private lateinit var mangaRepo: MangaRepositoryImpl
    private lateinit var chapterRepo: ChapterRepositoryImpl
    private lateinit var mergeRepo: MangaMergeRepositoryImpl
    private lateinit var originRepo: MergeOriginRepositoryImpl
    private lateinit var historyRepo: HistoryRepositoryImpl
    private lateinit var trackRepo: TrackRepositoryImpl
    private lateinit var sourceManager: SourceManager
    private lateinit var storageManager: StorageManager
    private lateinit var libraryPrefs: LibraryPreferences
    private lateinit var downloadPrefs: DownloadPreferences
    private lateinit var context: Context
    private lateinit var provider: DownloadProvider
    private lateinit var cache: DownloadCache
    private lateinit var downloadManager: DownloadManager
    private lateinit var mainExecutor: java.util.concurrent.ExecutorService

    private val findMangaDirCalls = AtomicInteger(0)
    private val findChapterDirCalls = AtomicInteger(0)
    private val sourcesById = mutableMapOf<Long, Source>()

    @BeforeEach
    fun setUp() {
        Injekt = InjektScope(DefaultRegistrar())
        downloadsRoot = File(dir, "downloads").apply { mkdirs() }
        cacheDir = File(dir, "cache").apply { mkdirs() }
        mainExecutor = Executors.newSingleThreadExecutor { Thread(it, MAIN_THREAD_NAME) }
        Dispatchers.setMain(mainExecutor.asCoroutineDispatcher())

        val prefStore = MutableTestPreferenceStore()
        libraryPrefs = LibraryPreferences(prefStore)
        downloadPrefs = DownloadPreferences(prefStore)
        val customManga = mockk<CustomMangaRepository>()
        every { customManga.get(any()) } returns null
        every { customManga.set(any()) } returns Unit

        val downloadedOnly = mockk<Preference<Boolean>> { every { get() } returns false }
        val basePreferences = mockk<BasePreferences> { every { downloadedOnly() } returns downloadedOnly }

        Injekt.addSingleton<PreferenceStore>(prefStore)
        Injekt.addSingleton(libraryPrefs)
        Injekt.addSingleton(downloadPrefs)
        Injekt.addSingleton(basePreferences)
        Injekt.addSingleton(GetCustomMangaInfo(customManga))
        Injekt.addSingleton(Json { ignoreUnknownKeys = true })
        Injekt.addSingleton(mockk<Application>(relaxed = true))

        val sharedPrefs = mockk<SharedPreferences>(relaxed = true) {
            every { all } returns emptyMap<String, Any?>()
            every { edit() } returns mockk(relaxed = true)
        }
        context = mockk(relaxed = true) {
            every { this@mockk.cacheDir } returns this@MergeSpeedBaselineTest.cacheDir
            every { getSharedPreferences(any(), any()) } returns sharedPrefs
        }

        for (i in 1L..5L) {
            sourcesById[i] = FakeHttpSource(i, "Source $i")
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

        storageManager = mockk(relaxed = true) {
            every { getDownloadsDirectory() } returns UniFile.fromFile(downloadsRoot)
            every { changes } returns MutableSharedFlow()
        }
        Injekt.addSingleton(storageManager)

        rawDriver = JdbcSqliteDriver(
            "jdbc:sqlite:${File(dir, "speed-library.db").absolutePath}",
            Properties().apply {
                put("journal_mode", "WAL")
                put("synchronous", "OFF")
                put("foreign_keys", "true")
            },
        )
        Database.Schema.create(rawDriver)
        counterDriver = CountingSqlDriver(rawDriver)
        db = Database(
            counterDriver,
            Chapters.Adapter(MemoColumnAdapter),
            History.Adapter(DateColumnAdapter),
            Mangas.Adapter(StringListColumnAdapter, UpdateStrategyColumnAdapter, MemoColumnAdapter),
        )
        handler = AndroidDatabaseHandler(db, counterDriver, Dispatchers.IO)

        mangaRepo = MangaRepositoryImpl(handler)
        chapterRepo = ChapterRepositoryImpl(handler)
        mergeRepo = MangaMergeRepositoryImpl(handler)
        originRepo = MergeOriginRepositoryImpl(handler)
        historyRepo = HistoryRepositoryImpl(handler)
        trackRepo = TrackRepositoryImpl(handler)
        Injekt.addSingleton<MergeOriginRepository>(originRepo)
        Injekt.addSingleton(GetManga(mangaRepo))
        Injekt.addSingleton(tachiyomi.domain.chapter.interactor.GetChapter(chapterRepo))
        val categories = GetCategories(CategoryRepositoryImpl(handler))
        Injekt.addSingleton(categories)
        Injekt.addSingleton(GetTracks(trackRepo))
        Injekt.addSingleton(mockk<eu.kanade.tachiyomi.data.cache.ChapterCache>(relaxed = true))
        Injekt.addSingleton(mockk<eu.kanade.domain.source.service.SourcePreferences>(relaxed = true))
        Injekt.addSingleton(mockk<ExtensionManager>(relaxed = true) { every { isInitialized } returns MutableStateFlow(true) })

        val realProvider = DownloadProvider(context, storageManager, libraryPrefs, downloadPrefs)
        provider = spyk(realProvider)
        every { provider.findMangaDir(any(), any(), any(), any()) } answers {
            findMangaDirCalls.incrementAndGet()
            callOriginal()
        }
        every { provider.findChapterDir(any(), any(), any(), any(), any(), any(), any()) } answers {
            findChapterDirCalls.incrementAndGet()
            callOriginal()
        }
        Injekt.addSingleton(provider)

        mockkStatic(Uri::class, UniFile::class)
        every { Uri.fromFile(any()) } answers {
            val f = firstArg<File>()
            mockk { every { this@mockk.toString() } returns "file://${f.absolutePath}" }
        }
        every { Uri.parse(any()) } answers {
            val s = firstArg<String>()
            mockk { every { this@mockk.toString() } returns s }
        }
        every { UniFile.fromUri(any(), any()) } answers {
            val uriStr = secondArg<Uri>().toString().removePrefix("file://")
            UniFile.fromFile(File(uriStr))
        }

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
        DownloadCache::class.java.getDeclaredField("scope").apply { isAccessible = true }
            .let { (it.get(cache) as CoroutineScope).cancel() }
        unmockkStatic(Uri::class, UniFile::class)
        Dispatchers.resetMain()
        mainExecutor.shutdownNow()
        rawDriver.close()
        Injekt = previousInjekt
    }

    @Test
    fun `13a library draw performs zero disk folder lookups on 2300 titles with 93 merged`() = runBlocking {
        seedSyntheticLibrary(totalTitles = 2300, mergedTitles = 93, chaptersPerPlain = 38, chaptersPerOrigin = 20)

        MergeUseSwitch.withEnabled(true) {
            // Put real downloaded chapters in 2 merged origins (one current dir, one preserved legacy dir)
            File(downloadsRoot, "Source 1 (EN)/Merged 1/Ch 1/001.jpg").apply { parentFile!!.mkdirs(); writeText("a") }
            File(downloadsRoot, "Legacy Source 2/Old Merged 1/Ch 1/001.jpg").apply { parentFile!!.mkdirs(); writeText("b") }
            File(downloadsRoot, "Source 1 (EN)/Plain 100/Ch 1/001.jpg").apply { parentFile!!.mkdirs(); writeText("c") }

            cache.invalidateCache()
            waitUntil("initial cache renew completed") {
                val field = DownloadCache::class.java.getDeclaredField("lastRenew").apply { isAccessible = true }
                (field.get(cache) as Long) > 0L
            }

            val libraryManga = mangaRepo.getLibraryManga()
            assertEquals(2300, libraryManga.size)
            val originsByManga = originRepo.getAllActiveOriginsByMangaId()
            assertEquals(93, originsByManga.size)

            findMangaDirCalls.set(0)
            findChapterDirCalls.set(0)

            // Simulate what LibraryScreenModel.getFavoritesFlow() currently does for download counts
            val plainCounts = cache.getDownloadCounts(libraryManga.asSequence().map { it.manga })
            val finalCounts = libraryManga.associate { lm ->
                val origins = originsByManga[lm.id]
                val count = if (!origins.isNullOrEmpty()) {
                    origins
                        .distinctBy { o ->
                            val t = o.asOriginManga(lm.manga).ogTitle
                            (o.sourceDir?.takeIf { it.isNotBlank() } ?: o.source.toString()) to
                                (o.titleDir?.takeIf { it.isNotBlank() } ?: t)
                        }
                        .sumOf { o ->
                            val om = o.asOriginManga(lm.manga)
                            cache.getDownloadCount(om.ogTitle, o.source, o.sourceDir, o.titleDir)
                        }
                } else {
                    plainCounts[lm.id] ?: 0
                }
                lm.id to count
            }

            val lookups = findMangaDirCalls.get() + findChapterDirCalls.get()
            println("SPEED_13A_BASELINE titles=${libraryManga.size} merged=${originsByManga.size} folderLookups=$lookups merged1Count=${finalCounts[1L]} plain100Count=${finalCounts[100L]}")
            assertEquals(2, finalCounts[1L], "Merged title 1 must report 2 downloads across current + preserved folders")
            assertEquals(1, finalCounts[100L], "Plain title 100 must report 1 download")
            assertEquals(0, lookups, "Expected 0 disk folder lookups when drawing library from warm DownloadCache")
        }
    }

    @Test
    fun `13b download count check must not run SQLite on the main thread`() = runBlocking {
        seedSyntheticLibrary(totalTitles = 10, mergedTitles = 2, chaptersPerPlain = 2, chaptersPerOrigin = 2)
        MergeUseSwitch.withEnabled(true) {
            val owner = mangaRepo.getMangaById(1L)
            val sqlThread = AtomicReference<String?>(null)
            counterDriver.onQuery = { sql ->
                if (sql.contains("merge_origin", ignoreCase = true) && Thread.currentThread().name == MAIN_THREAD_NAME) {
                    sqlThread.set(Thread.currentThread().name)
                }
            }
            withContext(Dispatchers.Main) {
                downloadManager.getDownloadCount(owner)
            }
            println("SPEED_13B_BASELINE mainThreadBlockedBySql=${sqlThread.get() != null}")
            assertEquals(null, sqlThread.get(), "DownloadManager.getDownloadCount must not block the main thread on SQLite")
        }
    }

    @Test
    fun `13d continue targets over 93 merged titles should not run per-title queries on every emission`() = runBlocking {
        seedSyntheticLibrary(totalTitles = 93, mergedTitles = 93, chaptersPerPlain = 0, chaptersPerOrigin = 10)
        MergeUseSwitch.withEnabled(true) {
            val getMergedChapters = GetMergedChaptersByMangaId(
                chapterRepo,
                GetMergedReferencesById(mergeRepo),
                originRepo,
            )
            val resolver = ContinueTargetsResolver(
                handler = handler,
                downloadManager = downloadManager,
                downloadCache = cache,
                getMergedChaptersByMangaId = getMergedChapters,
                getMergedMangaById = GetMergedMangaById(mergeRepo),
                mergeOriginRepository = originRepo,
            )
            val candidates = mangaRepo.getLibraryManga().map { ContinueTargetsResolver.Candidate(it.id, it.manga) }
            assertEquals(93, candidates.size)

            counterDriver.reset()
            val first = resolver.resolveMerged(candidates)
            val firstEmissionQueries = counterDriver.queryCount.get()
            repeat(4) {
                resolver.resolveMerged(candidates)
            }
            val fiveEmissionQueries = counterDriver.queryCount.get()
            println("SPEED_13D_BASELINE mergedTitles=${candidates.size} resolved=${first.size} queries1stEmission=$firstEmissionQueries queries5Emissions=$fiveEmissionQueries")
            assertEquals(93, first.size)
            assertTrue(firstEmissionQueries <= 15, "Expected batched queries (<=15) for 93 merged titles, got $firstEmissionQueries")
        }
    }

    @Test
    fun `13e stats screen batches track queries instead of 2280 per-title queries on main thread`() = runBlocking {
        seedSyntheticLibrary(totalTitles = 2280, mergedTitles = 93, chaptersPerPlain = 5, chaptersPerOrigin = 3)
        // Seed 500 tracks across library titles
        rawDriver.execute(
            null,
            """
            WITH RECURSIVE t(id) AS (VALUES(1) UNION ALL SELECT id+1 FROM t WHERE id<500)
            INSERT INTO manga_sync(_id,manga_id,sync_id,remote_id,library_id,title,last_chapter_read,total_chapters,status,score,remote_url,start_date,finish_date,private)
            SELECT id, id, 2, 1000+id, 1, 'T'||id, 1.0, 10, 1, 8.0, 'https://anilist.co/'||id, 0, 0, 0 FROM t
            """.trimIndent(),
            0,
        )
        MergeUseSwitch.withEnabled(true) {
            val fakeTracker = mockk<BaseTracker> {
                every { id } returns 2L
                every { isLoggedIn } returns true
                every { get10PointScore(any()) } answers { firstArg<tachiyomi.domain.track.model.Track>().score }
            }
            val trackerManager = mockk<TrackerManager> {
                every { loggedInTrackers() } returns listOf(fakeTracker)
                every { get(2L) } returns fakeTracker
            }
            val trackQueries = AtomicInteger(0)
            val trackQueryOnMain = AtomicInteger(0)
            counterDriver.reset()
            counterDriver.onQuery = { sql ->
                if (sql.contains("manga_sync", ignoreCase = true)) {
                    trackQueries.incrementAndGet()
                    if (Thread.currentThread().name == MAIN_THREAD_NAME) {
                        trackQueryOnMain.incrementAndGet()
                    }
                }
            }

            val model = StatsScreenModel(
                downloadManager = downloadManager,
                getLibraryManga = GetLibraryManga(mangaRepo),
                getTotalReadDuration = GetTotalReadDuration(historyRepo),
                getTracks = GetTracks(trackRepo),
                preferences = libraryPrefs,
                trackerManager = trackerManager,
                getReadMangaNotInLibraryView = GetReadMangaNotInLibraryView(mangaRepo),
            )
            val state = model.state.first { it is StatsScreenState.Success } as StatsScreenState.Success
            println("SPEED_13E_STATS_BASELINE titles=${state.overview.libraryMangaCount} tracked=${state.trackers.trackedTitleCount} trackQueries=${trackQueries.get()} trackQueriesOnMain=${trackQueryOnMain.get()}")
            assertEquals(2280, state.overview.libraryMangaCount)
            assertEquals(500, state.trackers.trackedTitleCount)
            assertTrue(trackQueries.get() <= 5, "Expected batched track queries (<=5), got ${trackQueries.get()}")
            assertEquals(0, trackQueryOnMain.get(), "Track queries must not run on Main thread")
        }
    }

    private fun seedSyntheticLibrary(
        totalTitles: Int,
        mergedTitles: Int,
        chaptersPerPlain: Int,
        chaptersPerOrigin: Int,
    ) {
        rawDriver.execute(
            null,
            """
            WITH RECURSIVE t(id) AS (VALUES(1) UNION ALL SELECT id+1 FROM t WHERE id<$totalTitles)
            INSERT INTO mangas(_id,source,url,title,status,favorite,initialized,viewer,chapter_flags,cover_last_modified,date_added)
            SELECT id, 1, '/m/'||id, CASE WHEN id<=$mergedTitles THEN 'Merged '||id ELSE 'Plain '||id END, 1, 1, 1, 0, 0, 0, 1000 FROM t
            """.trimIndent(),
            0,
        )
        if (mergedTitles > 0) {
            rawDriver.execute(
                null,
                """
                WITH RECURSIVE m(id) AS (VALUES(1) UNION ALL SELECT id+1 FROM m WHERE id<$mergedTitles)
                INSERT INTO merge_journal(manga_id,state,stage,generation,plan_version,legacy,title,created_at)
                SELECT id,'converted',8,1,1,'{}','{"sortMode":1,"infoOrigin":{"source":1,"url":"/m/'||id||'"}}',1000 FROM m
                """.trimIndent(),
                0,
            )
            // 3 active origins per merged title: source 1 (current dir), source 2 (preserved legacy dir), source 3 (preserved dir)
            rawDriver.execute(
                null,
                """
                WITH RECURSIVE m(id) AS (VALUES(1) UNION ALL SELECT id+1 FROM m WHERE id<$mergedTitles)
                INSERT INTO merge_origin(_id,manga_id,source,url,role,title,source_dir,title_dir,priority,`update`,download)
                SELECT id*10+1, id, 1, '/m/'||id, 'primary', 'Merged '||id, 'Source 1 (EN)', 'Merged '||id, 0, 1, 1 FROM m
                UNION ALL
                SELECT id*10+2, id, 2, '/b/'||id, 'attached', 'Old Merged '||id, 'Legacy Source 2', 'Old Merged '||id, 1, 1, 1 FROM m
                UNION ALL
                SELECT id*10+3, id, 3, '/c/'||id, 'attached', 'Third Merged '||id, 'Legacy Source 3', 'Third Merged '||id, 2, 1, 1 FROM m
                """.trimIndent(),
                0,
            )
            if (chaptersPerOrigin > 0) {
                rawDriver.execute(
                    null,
                    """
                    WITH RECURSIVE c(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM c WHERE n<$chaptersPerOrigin)
                    INSERT INTO chapters(manga_id,origin_id,url,name,read,bookmark,last_page_read,chapter_number,source_order,date_fetch,date_upload)
                    SELECT MO.manga_id, MO._id, '/o/'||MO._id||'/ch/'||c.n, 'Ch '||c.n, CASE WHEN c.n=1 THEN 1 ELSE 0 END, 0, 0, c.n, c.n, 2000+c.n, 2000+c.n
                    FROM merge_origin MO CROSS JOIN c
                    """.trimIndent(),
                    0,
                )
            }
        }
        val plainCount = totalTitles - mergedTitles
        if (plainCount > 0 && chaptersPerPlain > 0) {
            rawDriver.execute(
                null,
                """
                WITH RECURSIVE m(id) AS (VALUES(${mergedTitles + 1}) UNION ALL SELECT id+1 FROM m WHERE id<$totalTitles),
                               c(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM c WHERE n<$chaptersPerPlain)
                INSERT INTO chapters(manga_id,origin_id,url,name,read,bookmark,last_page_read,chapter_number,source_order,date_fetch,date_upload)
                SELECT m.id, NULL, '/p/'||m.id||'/ch/'||c.n, 'Ch '||c.n, CASE WHEN c.n=1 THEN 1 ELSE 0 END, 0, 0, c.n, c.n, 2000+c.n, 2000+c.n
                FROM m CROSS JOIN c
                """.trimIndent(),
                0,
            )
        }
    }

    private suspend fun waitUntil(reason: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "Timed out waiting for: $reason" }
            delay(20)
        }
    }

    private class FakeHttpSource(override val id: Long, override val name: String) : HttpSource() {
        override val lang: String = "en"
        override val baseUrl: String = "https://$id.test"
        override val supportsLatest: Boolean = false
        override fun popularMangaRequest(page: Int) = throw UnsupportedOperationException()
        override fun popularMangaParse(response: okhttp3.Response) = throw UnsupportedOperationException()
        override fun searchMangaRequest(page: Int, query: String, filters: eu.kanade.tachiyomi.source.model.FilterList) = throw UnsupportedOperationException()
        override fun searchMangaParse(response: okhttp3.Response) = throw UnsupportedOperationException()
        override fun latestUpdatesRequest(page: Int) = throw UnsupportedOperationException()
        override fun latestUpdatesParse(response: okhttp3.Response) = throw UnsupportedOperationException()
        override fun mangaDetailsParse(response: okhttp3.Response) = throw UnsupportedOperationException()
        override fun chapterListParse(response: okhttp3.Response) = throw UnsupportedOperationException()
        override fun pageListParse(response: okhttp3.Response) = throw UnsupportedOperationException()
        override fun imageUrlParse(response: okhttp3.Response) = throw UnsupportedOperationException()
    }

    private class CountingSqlDriver(private val delegate: SqlDriver) : SqlDriver by delegate {
        val queryCount = AtomicInteger(0)
        @Volatile
        var onQuery: ((String) -> Unit)? = null

        fun reset() {
            queryCount.set(0)
            onQuery = null
        }

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            queryCount.incrementAndGet()
            onQuery?.invoke(sql)
            return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
        }
    }

    companion object {
        private const val MAIN_THREAD_NAME = "test-main-thread"
    }
}
