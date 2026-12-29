package dev.errnolink.tsuzuki.data.merge.use

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.hippo.unifile.UniFile
import dev.errnolink.tsuzuki.data.download.downloadedInOrigins
import dev.errnolink.tsuzuki.data.merge.store.BackupReceipt
import dev.errnolink.tsuzuki.data.merge.store.Conversion
import dev.errnolink.tsuzuki.data.merge.store.FolderTokens
import dev.errnolink.tsuzuki.data.merge.store.MergeCovers
import dev.errnolink.tsuzuki.data.merge.store.MergeStore
import dev.errnolink.tsuzuki.data.merge.store.MergeStoreSwitch
import dev.errnolink.tsuzuki.extension.MutableTestPreferenceStore
import eu.kanade.tachiyomi.data.backup.create.creators.MangaBackupCreator
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.source.Source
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
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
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
import java.util.Collections
import java.util.Properties

/**
 * End-to-end Part 3 (Downloads per origin) verification on real SQLite + real temp filesystem:
 * - Downloads are found, queued, and deleted by origin using the preserved folder tokens in `merge_origin`.
 * - Two sources with the exact same chapter address (`/ch/1`, `/ch/2`) never share a file or directory.
 * - Deleting one origin's chapter never touches the other origin's file at the same chapter URL.
 * - Switch off executes zero migration-60 SQL statements.
 */
class MergeUseDownloadsTest {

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
    private lateinit var originRepo: MergeOriginRepositoryImpl
    private lateinit var sourceManager: SourceManager
    private lateinit var provider: DownloadProvider
    private lateinit var cache: DownloadCache
    private lateinit var downloadManager: DownloadManager
    private lateinit var alphaSource: FakeDownloadSource
    private lateinit var betaSource: FakeDownloadSource
    private lateinit var context: Context

    private val sourcesById = mutableMapOf<Long, Source>()

    @BeforeEach
    fun setUp() {
        Injekt = InjektScope(DefaultRegistrar())
        downloadsRoot = File(dir, "downloads").apply { mkdirs() }
        val cacheDir = File(dir, "cache").apply { mkdirs() }

        val prefStore = MutableTestPreferenceStore()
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

        val saved = mutableMapOf<String, String>()
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        every { editor.putString(any(), any()) } answers {
            saved[firstArg()] = secondArg()
            editor
        }
        every { editor.clear() } answers { saved.clear(); editor }
        val sharedPrefs = mockk<SharedPreferences>(relaxed = true) {
            every { all } answers { saved.toMap() }
            every { getString(any(), any()) } answers { saved[firstArg()] ?: secondArg() }
            every { edit() } returns editor
        }
        context = mockk(relaxed = true) {
            every { this@mockk.cacheDir } returns cacheDir
            every { getSharedPreferences(any(), any()) } returns sharedPrefs
        }

        alphaSource = FakeDownloadSource(SOURCE_ALPHA, "Alpha Scans")
        betaSource = FakeDownloadSource(SOURCE_BETA, "Beta Manga")
        sourcesById[SOURCE_ALPHA] = alphaSource
        sourcesById[SOURCE_BETA] = betaSource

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
            "jdbc:sqlite:${File(dir, "merge-use-downloads.db").absolutePath}",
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
        originRepo = MergeOriginRepositoryImpl(handler)
        Injekt.addSingleton<tachiyomi.domain.manga.repository.MergeOriginRepository>(originRepo)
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
                    else -> "src-$src" to "dir-$title"
                }
            },
            covers = MergeCovers { File(dir, "cover-$it") },
        )

        provider = DownloadProvider(context, storageManager, libraryPrefs, downloadPrefs)
        Injekt.addSingleton(provider)
        // Without Android a file has no address, and the cache writes them down in the background.
        mockkStatic(Uri::class)
        every { Uri.fromFile(any()) } answers { mockk { every { this@mockk.toString() } returns "file://made-up" } }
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
        DownloadCache::class.java.getDeclaredField("scope").apply { isAccessible = true }.let { (it.get(cache) as CoroutineScope).cancel() }
        unmockkStatic(Uri::class)
        rawDriver.close()
        Injekt = previousInjekt
    }

    @Test
    fun `downloads are found, queued and deleted by origin using preserved merge_origin folders without sharing files`() =
        runBlocking {
            val seed = seedConvertedWithSharedUrls()
            val ownerId = seed.ownerId

            MergeUseSwitch.withEnabled(true) {
                val owner = mangaRepo.getMangaById(ownerId)
                val info = originRepo.getConvertedInfo(ownerId)!!
                val alphaOrigin = info.activeOrigins.first { it.source == SOURCE_ALPHA }
                val betaOrigin = info.activeOrigins.first { it.source == SOURCE_BETA }
                assertEquals(ALPHA_SOURCE_DIR, alphaOrigin.sourceDir)
                assertEquals(ALPHA_TITLE_DIR, alphaOrigin.titleDir)
                assertEquals(BETA_SOURCE_DIR, betaOrigin.sourceDir)
                assertEquals(BETA_TITLE_DIR, betaOrigin.titleDir)

                val alphaCh1 = chapterRepo.getChapterById(seed.alphaCh1Id)!!
                val alphaCh2 = chapterRepo.getChapterById(seed.alphaCh2Id)!!
                val betaCh1 = chapterRepo.getChapterById(seed.betaCh1Id)!!
                val betaCh2 = chapterRepo.getChapterById(seed.betaCh2Id)!!

                // Both origins have the EXACT SAME chapter URL "/ch/1" and name "Ch 1"!
                assertEquals(alphaCh1.url, betaCh1.url)
                assertEquals(alphaCh1.name, betaCh1.name)
                assertEquals(alphaCh2.url, betaCh2.url)

                // Pre-create downloaded chapter folders inside each origin's preserved legacy folders
                val ch1DirName = provider.getChapterDirName(alphaCh1.name, alphaCh1.scanlator, alphaCh1.url)
                val alphaFile = File(downloadsRoot, "$ALPHA_SOURCE_DIR/$ALPHA_TITLE_DIR/$ch1DirName/001.jpg").apply {
                    parentFile!!.mkdirs()
                    writeText("ALPHA-PAGE")
                }
                val betaFile = File(downloadsRoot, "$BETA_SOURCE_DIR/$BETA_TITLE_DIR/$ch1DirName/001.jpg").apply {
                    parentFile!!.mkdirs()
                    writeText("BETA-PAGE")
                }

                // 1. Found by origin using preserved merge_origin folders (even though folder names != current source/title names!)
                val foundViaManager = downloadManager.getDownloadedChapterIds(
                    listOf(alphaCh1, alphaCh2, betaCh1, betaCh2),
                    owner,
                )
                assertEquals(setOf(alphaCh1.id, betaCh1.id), foundViaManager)

                val foundViaCache = cache.downloadedInOrigins(
                    listOf(alphaCh1, alphaCh2, betaCh1, betaCh2),
                    owner,
                    info,
                )
                assertEquals(setOf(alphaCh1.id, betaCh1.id), foundViaCache)

                // Direct skipCache lookup finds each origin's own folder
                val alphaDir = provider.findChapterDir(
                    alphaCh1.name, alphaCh1.scanlator, alphaCh1.url,
                    alphaOrigin.asOriginManga(owner).ogTitle, alphaSource,
                    alphaOrigin.sourceDir, alphaOrigin.titleDir,
                )
                val betaDir = provider.findChapterDir(
                    betaCh1.name, betaCh1.scanlator, betaCh1.url,
                    betaOrigin.asOriginManga(owner).ogTitle, betaSource,
                    betaOrigin.sourceDir, betaOrigin.titleDir,
                )
                assertNotNull(alphaDir)
                assertNotNull(betaDir)
                assertNotEquals(alphaDir!!.filePath, betaDir!!.filePath)

                // 2. Delete ONLY Alpha's /ch/1 -> Beta's /ch/1 at the EXACT SAME URL stays intact on disk!
                downloadManager.deleteChapters(
                    chapters = listOf(alphaCh1),
                    manga = owner,
                    source = alphaSource,
                    ignoreCategoryExclusion = true,
                )
                // deleteChapters runs on launchIO; wait briefly for filesystem delete
                val deadline = System.currentTimeMillis() + 3_000L
                while (alphaFile.exists() && System.currentTimeMillis() < deadline) {
                    delay(20)
                }
                assertFalse(alphaFile.exists(), "Alpha's /ch/1 file should be deleted")
                assertTrue(betaFile.exists(), "Beta's /ch/1 file at the same URL must NEVER be deleted")
                assertEquals("BETA-PAGE", betaFile.readText())

                val foundAfterDelete = downloadManager.getDownloadedChapterIds(
                    listOf(alphaCh1, alphaCh2, betaCh1, betaCh2),
                    owner,
                )
                assertEquals(setOf(betaCh1.id), foundAfterDelete)

                // 3. Queue chapters from BOTH origins (including same URL /ch/2 on both!) -> queued separately with origin folders!
                downloadManager.downloadChapters(
                    manga = owner,
                    chapters = listOf(alphaCh1, alphaCh2, betaCh1, betaCh2),
                    autoStart = false,
                    asked = false,
                )
                val queued = downloadManager.queueState.value
                // betaCh1 is already downloaded so it is skipped; alphaCh1, alphaCh2, betaCh2 are all queued!
                assertEquals(setOf(alphaCh1.id, alphaCh2.id, betaCh2.id), queued.map { it.chapter.id }.toSet())
                val queuedAlpha2 = queued.first { it.chapter.id == alphaCh2.id }
                val queuedBeta2 = queued.first { it.chapter.id == betaCh2.id }
                assertEquals(SOURCE_ALPHA, queuedAlpha2.source.id)
                assertEquals(ALPHA_SOURCE_DIR, queuedAlpha2.sourceDirName)
                assertEquals(ALPHA_TITLE_DIR, queuedAlpha2.titleDirName)
                assertEquals(SOURCE_BETA, queuedBeta2.source.id)
                assertEquals(BETA_SOURCE_DIR, queuedBeta2.sourceDirName)
                assertEquals(BETA_TITLE_DIR, queuedBeta2.titleDirName)

                // Download.fromChapterId resolves origin source + folder tokens too!
                val directBeta2 = Download.fromChapterId(
                    chapterId = betaCh2.id,
                    getChapter = GetChapter(chapterRepo),
                    getManga = GetManga(mangaRepo),
                    sourceManager = sourceManager,
                    mergeOriginRepository = originRepo,
                )
                assertNotNull(directBeta2)
                assertEquals(SOURCE_BETA, directBeta2!!.source.id)
                assertEquals(BETA_SOURCE_DIR, directBeta2.sourceDirName)
                assertEquals(BETA_TITLE_DIR, directBeta2.titleDirName)
            }
        }

    @Test
    fun `deleting the last download of a source without folder names leaves the files of the others`() = runBlocking {
        val seed = seedConvertedWithSharedUrls()
        rawDriver.execute(null, "UPDATE merge_origin SET source_dir = NULL, title_dir = NULL WHERE source = $SOURCE_ALPHA", 0)
        MergeUseSwitch.withEnabled(true) {
            val owner = mangaRepo.getMangaById(seed.ownerId)
            val alpha = originRepo.getConvertedInfo(seed.ownerId)!!.activeOrigins.first { it.source == SOURCE_ALPHA }
            val chapter = chapterRepo.getChapterById(seed.alphaCh1Id)!!
            val chapterDir = provider.getChapterDirName(chapter.name, chapter.scanlator, chapter.url)
            val alphaTitle = File(downloadsRoot, provider.getSourceDirName(alphaSource) + "/" + provider.getMangaDirName(alpha.asOriginManga(owner).ogTitle))
            File(alphaTitle, "$chapterDir/001.jpg").apply { parentFile!!.mkdirs(); writeText("ALPHA-PAGE") }
            val beta = File(downloadsRoot, "$BETA_SOURCE_DIR/$BETA_TITLE_DIR/$chapterDir/001.jpg").apply { parentFile!!.mkdirs(); writeText("BETA-PAGE") }

            downloadManager.deleteChapters(listOf(chapter), owner, alphaSource, ignoreCategoryExclusion = true)

            val deadline = System.currentTimeMillis() + 3_000L
            while (alphaTitle.exists() && System.currentTimeMillis() < deadline) delay(20)
            assertFalse(alphaTitle.exists(), "the empty folder goes")
            delay(300)
            assertTrue(beta.exists(), "the downloads of the other source stay")
        }
    }

    @Test
    fun `a chapter read in the reader is deleted after a restart from its origin's folder, also without its extension`() = runBlocking {
        val seed = seedConvertedWithSharedUrls()
        val owner = mangaRepo.getMangaById(seed.ownerId)
        val alpha = chapterRepo.getChapterById(seed.alphaCh1Id)!!
        val beta = chapterRepo.getChapterById(seed.betaCh1Id)!!
        assertNotNull(alpha.originId)
        assertNotEquals(alpha.originId, beta.originId)
        // The merged title has no extension of its own, and the attached source's is gone
        sourcesById.remove(SOURCE_ALPHA)
        val ch1DirName = provider.getChapterDirName(alpha.name, alpha.scanlator, alpha.url)
        val alphaFile = File(downloadsRoot, "$ALPHA_SOURCE_DIR/$ALPHA_TITLE_DIR/$ch1DirName/001.jpg").apply {
            parentFile!!.mkdirs()
            writeText("ALPHA-PAGE")
        }
        val betaFile = File(downloadsRoot, "$BETA_SOURCE_DIR/$BETA_TITLE_DIR/$ch1DirName/001.jpg").apply {
            parentFile!!.mkdirs()
            writeText("BETA-PAGE")
        }
        MergeUseSwitch.withEnabled(true) {
            // The reader queues the read chapter with the merged title, and the app restarts before it is deleted.
            downloadManager.enqueueChaptersToDelete(listOf(alpha.copy(read = true)), owner)
            downloadManager.deletePendingChapters()

            val deadline = System.currentTimeMillis() + 3_000L
            while (alphaFile.exists() && System.currentTimeMillis() < deadline) delay(20)
            assertFalse(alphaFile.exists(), "the chapter read in the reader goes")
            assertTrue(betaFile.exists(), "the other source's copy of the same chapter stays")
        }
    }

    @Test
    fun `a renamed chapter keeps its download in the folder its source has`() = runBlocking {
        val seed = seedConvertedWithSharedUrls()
        MergeUseSwitch.withEnabled(true) {
            val owner = mangaRepo.getMangaById(seed.ownerId)
            val alpha = originRepo.getConvertedInfo(seed.ownerId)!!.activeOrigins.first { it.source == SOURCE_ALPHA }
            val chapter = chapterRepo.getChapterById(seed.alphaCh1Id)!!
            val renamed = chapter.copy(name = "Ch 1 - A New Name")
            val folder = File(downloadsRoot, "$ALPHA_SOURCE_DIR/$ALPHA_TITLE_DIR")
            File(folder, provider.getChapterDirName(chapter.name, chapter.scanlator, chapter.url) + "/001.jpg").apply { parentFile!!.mkdirs(); writeText("P") }

            downloadManager.renameChapter(alphaSource, alpha.asOriginManga(owner), chapter, renamed, alpha.sourceDir, alpha.titleDir)

            assertTrue(File(folder, provider.getChapterDirName(renamed.name, renamed.scanlator, renamed.url) + "/001.jpg").exists())
        }
    }

    @Test
    fun `switch is on and switching MergeUseSwitch off runs zero migration-60 statements for download lookup and queueing`() =
        runBlocking {
            assertTrue(MergeStoreSwitch.ENABLED)
            MergeUseSwitch.withEnabled(false) {
                assertFalse(MergeUseSwitch.enabled)

                val (mangaId, chId) = handler.await(inTransaction = true) {
                    merge_storeQueries.insertMangaRow(
                        source = SOURCE_ALPHA, url = "/plain", artist = null, author = null, description = null,
                        genre = emptyList(), title = "Plain Manga", status = 1L, thumbnailUrl = null, favorite = true,
                        lastUpdate = 0L, nextUpdate = 0L, initialized = true, viewer = 0L, chapterFlags = 0L,
                        coverLastModified = 0L, dateAdded = 1000L, filteredScanlators = null,
                        updateStrategy = eu.kanade.tachiyomi.source.model.UpdateStrategy.ALWAYS_UPDATE,
                        calculateInterval = 0L, lastModifiedAt = 1000L, favoriteModifiedAt = 1000L,
                        version = 1L, isSyncing = 0L, notes = "", memo = JsonObject(emptyMap()),
                    )
                    val mId = merge_storeQueries.lastRowId().executeAsOne()
                    merge_storeQueries.insertChapterRow(
                        mangaId = mId, originId = null, url = "/p/1", name = "Ch 1", scanlator = "Scans",
                        read = false, bookmark = false, lastPageRead = 0L, chapterNumber = 1.0, sourceOrder = 0L,
                        dateFetch = 1000L, dateUpload = 1000L, lastModifiedAt = 1000L, version = 1L, isSyncing = 0L,
                        memo = JsonObject(emptyMap()),
                    )
                    mId to merge_storeQueries.lastRowId().executeAsOne()
                }
                val manga = mangaRepo.getMangaById(mangaId)
                val chapter = chapterRepo.getChapterById(chId)!!
                recorder.clear()

                val found = downloadManager.getDownloadedChapterIds(listOf(chapter), manga)
                assertTrue(found.isEmpty())
                downloadManager.downloadChapters(manga, listOf(chapter), autoStart = false, asked = false)
                assertEquals(listOf(chId), downloadManager.queueState.value.map { it.chapter.id })
                val direct = Download.fromChapterId(chId, GetChapter(chapterRepo), GetManga(mangaRepo), sourceManager, originRepo)
                assertEquals(SOURCE_ALPHA, direct?.source?.id)

                val touchedMigration60 = recorder.statements.filter { sql ->
                    MIGRATION_60_TABLES.any { table -> sql.contains(table, ignoreCase = true) }
                }
                assertEquals(emptyList<String>(), touchedMigration60)
            }
        }

    // ---- fixtures ------------------------------------------------------------------------------

    private data class SeededDownloads(
        val ownerId: Long,
        val alphaCh1Id: Long,
        val alphaCh2Id: Long,
        val betaCh1Id: Long,
        val betaCh2Id: Long,
    )

    private suspend fun seedConvertedWithSharedUrls(): SeededDownloads {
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
            fun insertCh(mangaId: Long, url: String, name: String, number: Double, order: Long): Long {
                q.insertChapterRow(
                    mangaId = mangaId, originId = null, url = url, name = name, scanlator = "Scans",
                    read = false, bookmark = false, lastPageRead = 0L, chapterNumber = number,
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

            val alphaCh1 = insertCh(alphaId, "/ch/1", "Ch 1", 1.0, 1)
            val alphaCh2 = insertCh(alphaId, "/ch/2", "Ch 2", 2.0, 0)
            val betaCh1 = insertCh(betaId, "/ch/1", "Ch 1", 1.0, 1)
            val betaCh2 = insertCh(betaId, "/ch/2", "Ch 2", 2.0, 0)

            listOf(parentId, alphaCh1, alphaCh2, betaCh1, betaCh2)
        }
        val conv = store.convert(ids[0], BackupReceipt("b-dl", verified = true, dbGeneration = 1L))
        assertTrue(conv is Conversion.Converted, "Expected conversion to succeed, got $conv")
        return SeededDownloads((conv as Conversion.Converted).ownerId, ids[1], ids[2], ids[3], ids[4])
    }

    private class FakeDownloadSource(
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
        private const val ALPHA_SOURCE_DIR = "Legacy Alpha Dir"
        private const val ALPHA_TITLE_DIR = "Old Alpha Name"
        private const val BETA_SOURCE_DIR = "Legacy Beta Dir"
        private const val BETA_TITLE_DIR = "Old Beta Name"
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
