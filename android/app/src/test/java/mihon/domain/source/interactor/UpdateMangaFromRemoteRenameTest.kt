package mihon.domain.source.interactor

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.hippo.unifile.UniFile
import dev.errnolink.tsuzuki.data.download.downloadedInOrigins
import dev.errnolink.tsuzuki.data.merge.store.BackupReceipt
import dev.errnolink.tsuzuki.data.merge.store.Conversion
import dev.errnolink.tsuzuki.data.merge.store.FolderTokens
import dev.errnolink.tsuzuki.data.merge.store.MergeCovers
import dev.errnolink.tsuzuki.data.merge.store.MergeStore
import dev.errnolink.tsuzuki.data.merge.use.asOriginManga
import dev.errnolink.tsuzuki.extension.MutableTestPreferenceStore
import eu.kanade.domain.chapter.interactor.SyncChaptersWithSource
import eu.kanade.tachiyomi.data.backup.create.creators.MangaBackupCreator
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import exh.source.MERGED_SOURCE_ID
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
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
import tachiyomi.data.manga.MangaMetadataRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.data.manga.MergeOriginRepositoryImpl
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetFlatMetadataById
import tachiyomi.domain.manga.interactor.GetManga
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
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.io.File
import java.util.Properties

/**
 * Finding 6: when a remote source renames a converted merged title, every origin (primary, info,
 * and other attached origins) must keep sight of its downloaded chapters on disk and in DownloadCache.
 */
class UpdateMangaFromRemoteRenameTest {

    private val previousInjekt = Injekt

    @TempDir
    lateinit var dir: File

    private lateinit var downloadsRoot: File
    private lateinit var rawDriver: JdbcSqliteDriver
    private lateinit var db: Database
    private lateinit var handler: AndroidDatabaseHandler
    private lateinit var store: MergeStore
    private lateinit var mangaRepo: MangaRepositoryImpl
    private lateinit var chapterRepo: ChapterRepositoryImpl
    private lateinit var originRepo: MergeOriginRepositoryImpl
    private lateinit var sourceManager: SourceManager
    private lateinit var provider: DownloadProvider
    private lateinit var cache: DownloadCache
    private lateinit var downloadManager: DownloadManager
    private lateinit var updateMangaFromRemote: UpdateMangaFromRemote
    private lateinit var alphaSource: RenameFakeSource
    private lateinit var betaSource: RenameFakeSource
    private lateinit var gammaSource: RenameFakeSource

    private val sourcesById = mutableMapOf<Long, Source>()

    @BeforeEach
    fun setUp() {
        Injekt = InjektScope(DefaultRegistrar())
        downloadsRoot = File(dir, "downloads").apply { mkdirs() }
        val cacheDir = File(dir, "cache").apply { mkdirs() }

        val prefStore = MutableTestPreferenceStore()
        val libraryPrefs = LibraryPreferences(prefStore)
        libraryPrefs.updateMangaTitles().set(true)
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

        alphaSource = RenameFakeSource(SOURCE_ALPHA, "Alpha Scans")
        betaSource = RenameFakeSource(SOURCE_BETA, "Beta Manga")
        gammaSource = RenameFakeSource(SOURCE_GAMMA, "Gamma Press")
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

        rawDriver = JdbcSqliteDriver(
            "jdbc:sqlite:${File(dir, "rename-downloads.db").absolutePath}",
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

        mangaRepo = MangaRepositoryImpl(handler)
        chapterRepo = ChapterRepositoryImpl(handler)
        originRepo = MergeOriginRepositoryImpl(handler)
        Injekt.addSingleton<MergeOriginRepository>(originRepo)
        Injekt.addSingleton(GetManga(mangaRepo))
        Injekt.addSingleton(GetChapter(chapterRepo))
        val categories = GetCategories(CategoryRepositoryImpl(handler))
        Injekt.addSingleton(categories)
        Injekt.addSingleton(mockk<tachiyomi.domain.track.interactor.GetTracks>(relaxed = true))
        Injekt.addSingleton(mockk<eu.kanade.tachiyomi.data.cache.ChapterCache>(relaxed = true))
        Injekt.addSingleton(mockk<eu.kanade.domain.source.service.SourcePreferences>(relaxed = true))
        Injekt.addSingleton(
            mockk<eu.kanade.tachiyomi.extension.ExtensionManager>(relaxed = true) {
                every { isInitialized } returns MutableStateFlow(true)
            },
        )

        provider = DownloadProvider(context, storageManager, libraryPrefs, downloadPrefs)
        Injekt.addSingleton(provider)

        mockkStatic(Uri::class)
        every { Uri.fromFile(any()) } answers {
            val f = firstArg<File>()
            mockk { every { this@mockk.toString() } returns "file://${f.absolutePath}" }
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

        val metadata = GetFlatMetadataById(MangaMetadataRepositoryImpl(handler))
        val creator = MangaBackupCreator(handler, categories, sourceManager, GetCustomMangaInfo(customManga), metadata)
        store = MergeStore(
            handler = handler,
            creator = creator,
            getCategories = categories,
            setCustomMangaInfo = SetCustomMangaInfo(customManga),
            folders = FolderTokens { src, title ->
                val s = sourcesById[src] ?: return@FolderTokens null to provider.getMangaDirName(title)
                provider.getSourceDirName(s) to provider.getMangaDirName(title)
            },
            covers = MergeCovers { File(dir, "cover-$it") },
        )

        updateMangaFromRemote = UpdateMangaFromRemote(
            sourceManager = sourceManager,
            chapterRepository = chapterRepo,
            mangaRepository = mangaRepo,
            syncChaptersWithSource = mockk<SyncChaptersWithSource>(relaxed = true),
            coverCache = mockk<CoverCache>(relaxed = true),
            libraryPreferences = libraryPrefs,
            downloadManager = downloadManager,
            mergeOriginRepository = originRepo,
            updateManga = null,
        )
    }

    @AfterEach
    fun tearDown() {
        MergeUseSwitch.setEnabled(false)
        DownloadCache::class.java.getDeclaredField("scope").apply { isAccessible = true }
            .let { (it.get(cache) as CoroutineScope).cancel() }
        unmockkStatic(Uri::class)
        rawDriver.close()
        Injekt = previousInjekt
    }

    @Test
    fun `renaming when info origin is primary keeps downloads visible on disk and in cache for every origin`() =
        runBlocking {
            val seed = seedConverted(
                parentTitle = "Old Title",
                alphaTitle = "Old Title",
                betaTitle = "Beta Listing",
                gammaTitle = "Gamma Listing",
                infoIsBeta = false,
            )
            MergeUseSwitch.withEnabled(true) {
                val owner = mangaRepo.getMangaById(seed.ownerId)
                val info = originRepo.getConvertedInfo(seed.ownerId)!!
                val alphaOrigin = info.activeOrigins.first { it.source == SOURCE_ALPHA }
                val betaOrigin = info.activeOrigins.first { it.source == SOURCE_BETA }
                val gammaOrigin = info.activeOrigins.first { it.source == SOURCE_GAMMA }

                val alphaCh = chapterRepo.getChapterById(seed.alphaChId)!!
                val betaCh = chapterRepo.getChapterById(seed.betaChId)!!
                val gammaCh = chapterRepo.getChapterById(seed.gammaChId)!!

                // Place real downloaded chapters under each origin's current folder on disk
                val alphaFile = createChapterFile(alphaSource, alphaOrigin.titleDir!!, alphaCh)
                val betaFile = createChapterFile(betaSource, betaOrigin.titleDir!!, betaCh)
                val gammaFile = createChapterFile(gammaSource, gammaOrigin.titleDir!!, gammaCh)

                // Wait for DownloadCache to index the folders
                cache.invalidateCache()
                waitUntil("cache indexed 3 downloads before rename") {
                    downloadManager.getDownloadCount(owner) == 3
                }

                // Remote info source (= primary Alpha) renames the title
                alphaSource.remoteTitle = "Renamed Title"
                val result = updateMangaFromRemote(
                    manga = owner,
                    fetchDetails = true,
                    fetchChapters = false,
                    manualFetch = true,
                )
                assertTrue(result.isSuccess, "Update failed: ${result.exceptionOrNull()}")
                val updatedOwner = mangaRepo.getMangaById(seed.ownerId)
                assertEquals("Renamed Title", updatedOwner.ogTitle)

                val updatedInfo = originRepo.getConvertedInfo(seed.ownerId)!!
                val updatedAlpha = updatedInfo.activeOrigins.first { it.source == SOURCE_ALPHA }
                val updatedBeta = updatedInfo.activeOrigins.first { it.source == SOURCE_BETA }
                val updatedGamma = updatedInfo.activeOrigins.first { it.source == SOURCE_GAMMA }

                // Every origin's file must STILL exist at its preserved location and be found!
                assertTrue(alphaFile.exists(), "Primary origin download folder must not be moved away from title_dir")
                assertTrue(betaFile.exists(), "Attached origin Beta download must stay intact")
                assertTrue(gammaFile.exists(), "Attached origin Gamma download must stay intact")

                assertNotNull(
                    provider.findChapterDir(
                        alphaCh.name, alphaCh.scanlator, alphaCh.url,
                        updatedAlpha.asOriginManga(updatedOwner).ogTitle, alphaSource,
                        updatedAlpha.sourceDir, updatedAlpha.titleDir,
                    ),
                    "Primary origin chapter must still be found on disk after rename",
                )
                assertEquals(
                    setOf(alphaCh.id, betaCh.id, gammaCh.id),
                    downloadManager.getDownloadedChapterIds(listOf(alphaCh, betaCh, gammaCh), updatedOwner),
                    "DownloadManager must still see all 3 origins' downloads after rename",
                )
                assertEquals(
                    setOf(alphaCh.id, betaCh.id, gammaCh.id),
                    cache.downloadedInOrigins(listOf(alphaCh, betaCh, gammaCh), updatedOwner, updatedInfo),
                    "DownloadCache must still see all 3 origins' downloads after rename",
                )
                assertEquals(
                    3,
                    downloadManager.getDownloadCount(updatedOwner),
                    "Total download count for renamed title must remain 3",
                )
            }
        }

    @Test
    fun `renaming when info origin differs from primary and other origins have null dirs keeps all downloads visible`() =
        runBlocking {
            val seed = seedConverted(
                parentTitle = "Shared Old Title",
                alphaTitle = "Shared Old Title",
                betaTitle = "Beta Old Title",
                gammaTitle = "Shared Old Title",
                infoIsBeta = true,
            )
            // Simulate origins whose title_dir and listing title were null (falling back to owner.ogTitle)
            rawDriver.execute(
                null,
                "UPDATE merge_origin SET title = NULL, source_dir = NULL, title_dir = NULL WHERE source IN ($SOURCE_ALPHA, $SOURCE_GAMMA)",
                0,
            )

            MergeUseSwitch.withEnabled(true) {
                val owner = mangaRepo.getMangaById(seed.ownerId)
                val info = originRepo.getConvertedInfo(seed.ownerId)!!
                val betaOrigin = info.activeOrigins.first { it.source == SOURCE_BETA }

                val alphaCh = chapterRepo.getChapterById(seed.alphaChId)!!
                val betaCh = chapterRepo.getChapterById(seed.betaChId)!!
                val gammaCh = chapterRepo.getChapterById(seed.gammaChId)!!

                // Primary Alpha and attached Gamma downloads live under owner's old title "Shared Old Title"
                val alphaFile = createChapterFile(alphaSource, "Shared Old Title", alphaCh)
                val betaFile = createChapterFile(betaSource, betaOrigin.titleDir!!, betaCh)
                val gammaFile = createChapterFile(gammaSource, "Shared Old Title", gammaCh)

                cache.invalidateCache()
                waitUntil("cache indexed 3 downloads before rename") {
                    downloadManager.getDownloadCount(owner) == 3
                }

                // Info origin (= Beta, NOT primary) renames the title!
                betaSource.remoteTitle = "Brand New Info Title"
                val result = updateMangaFromRemote(
                    manga = owner,
                    fetchDetails = true,
                    fetchChapters = false,
                    manualFetch = true,
                )
                assertTrue(result.isSuccess, "Update failed: ${result.exceptionOrNull()}")
                val updatedOwner = mangaRepo.getMangaById(seed.ownerId)
                assertEquals("Brand New Info Title", updatedOwner.ogTitle)

                val updatedInfo = originRepo.getConvertedInfo(seed.ownerId)!!
                assertTrue(alphaFile.exists(), "Primary origin download must stay intact")
                assertTrue(betaFile.exists(), "Info origin download must stay intact")
                assertTrue(gammaFile.exists(), "Other attached origin download must stay intact")

                assertEquals(
                    setOf(alphaCh.id, betaCh.id, gammaCh.id),
                    downloadManager.getDownloadedChapterIds(listOf(alphaCh, betaCh, gammaCh), updatedOwner),
                    "Every origin (primary, info, attached) must keep sight of its downloads after info-origin rename",
                )
                assertEquals(
                    setOf(alphaCh.id, betaCh.id, gammaCh.id),
                    cache.downloadedInOrigins(listOf(alphaCh, betaCh, gammaCh), updatedOwner, updatedInfo),
                    "DownloadCache must still see every origin's downloads after info-origin rename",
                )
                assertEquals(
                    3,
                    downloadManager.getDownloadCount(updatedOwner),
                    "Total download count must remain 3 across primary, info, and attached origins",
                )
            }
        }

    private fun createChapterFile(source: Source, titleDir: String, chapter: tachiyomi.domain.chapter.model.Chapter): File {
        val sourceDir = provider.getSourceDirName(source)
        val chDir = provider.getChapterDirName(chapter.name, chapter.scanlator, chapter.url)
        return File(downloadsRoot, "$sourceDir/$titleDir/$chDir/001.jpg").apply {
            parentFile!!.mkdirs()
            writeText("PAGE")
        }
    }

    private suspend fun waitUntil(reason: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "Timed out waiting for: $reason" }
            delay(20)
        }
    }

    private data class Seeded(val ownerId: Long, val alphaChId: Long, val betaChId: Long, val gammaChId: Long)

    private suspend fun seedConverted(
        parentTitle: String,
        alphaTitle: String,
        betaTitle: String,
        gammaTitle: String,
        infoIsBeta: Boolean,
    ): Seeded {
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
            fun insertCh(mangaId: Long, url: String, name: String): Long {
                q.insertChapterRow(
                    mangaId = mangaId, originId = null, url = url, name = name, scanlator = "Scans",
                    read = false, bookmark = false, lastPageRead = 0L, chapterNumber = 1.0,
                    sourceOrder = 0L, dateFetch = 10_000L, dateUpload = 10_000L,
                    lastModifiedAt = 1000L, version = 1L, isSyncing = 0L, memo = JsonObject(emptyMap()),
                )
                return q.lastRowId().executeAsOne()
            }

            val parentId = insertManga(MERGED_SOURCE_ID, "/alpha", parentTitle, favorite = true)
            val alphaId = insertManga(SOURCE_ALPHA, "/alpha", alphaTitle, favorite = false)
            val betaId = insertManga(SOURCE_BETA, "/beta", betaTitle, favorite = false)
            val gammaId = insertManga(SOURCE_GAMMA, "/gamma", gammaTitle, favorite = false)

            q.insertMergedRow(false, false, MergedMangaReference.CHAPTER_SORT_PRIORITY.toLong(), -1L, false, parentId, "/alpha", parentId, "/alpha", MERGED_SOURCE_ID)
            q.insertMergedRow(!infoIsBeta, true, 0L, 0L, true, parentId, "/alpha", alphaId, "/alpha", SOURCE_ALPHA)
            q.insertMergedRow(infoIsBeta, true, 0L, 1L, true, parentId, "/alpha", betaId, "/beta", SOURCE_BETA)
            q.insertMergedRow(false, true, 0L, 2L, true, parentId, "/alpha", gammaId, "/gamma", SOURCE_GAMMA)

            val alphaCh = insertCh(alphaId, "/ch/1", "Ch 1")
            val betaCh = insertCh(betaId, "/ch/1", "Ch 1")
            val gammaCh = insertCh(gammaId, "/ch/1", "Ch 1")
            listOf(parentId, alphaCh, betaCh, gammaCh)
        }
        val conv = store.convert(ids[0], BackupReceipt("b-rename", verified = true, dbGeneration = 1L))
        assertTrue(conv is Conversion.Converted, "Expected conversion to succeed, got $conv")
        return Seeded((conv as Conversion.Converted).ownerId, ids[1], ids[2], ids[3])
    }

    private class RenameFakeSource(
        override val id: Long,
        override val name: String,
    ) : HttpSource() {
        var remoteTitle: String = "Default Remote Title"
        override val lang: String = "en"
        override val baseUrl: String = "https://$id.test"
        override val supportsLatest: Boolean = false

        override suspend fun getMangaUpdate(
            manga: SManga,
            chapters: List<eu.kanade.tachiyomi.source.model.SChapter>,
            fetchDetails: Boolean,
            fetchChapters: Boolean,
        ): SMangaUpdate {
            val updated = SManga.create().apply {
                url = manga.url
                title = remoteTitle
                author = "Author"
                artist = "Artist"
                description = "Desc"
                genre = "Action"
                status = SManga.ONGOING
            }
            return SMangaUpdate(manga = updated, chapters = emptyList())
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

    companion object {
        private const val SOURCE_ALPHA = 1001L
        private const val SOURCE_BETA = 2002L
        private const val SOURCE_GAMMA = 3003L
    }
}
