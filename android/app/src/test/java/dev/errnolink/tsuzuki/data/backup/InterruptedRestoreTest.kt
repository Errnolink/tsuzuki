package dev.errnolink.tsuzuki.data.backup

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.JdbcCursor
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import dev.errnolink.tsuzuki.extension.MutableTestPreferenceStore
import dev.errnolink.tsuzuki.mangadex.AutoTrackBackfillJob
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.backup.restore.restorers.CategoriesRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.ExtensionStoreRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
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
import tachiyomi.data.track.TrackRepositoryImpl
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetFlatMetadataById
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import tachiyomi.domain.manga.interactor.InsertFlatMetadata
import tachiyomi.domain.manga.repository.CustomMangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.InsertTrack
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.io.File
import java.util.Properties

/** Restores into a real database: a whole backup of an older version, and the same one cut off on the way. */
class InterruptedRestoreTest {

    private val previousInjekt = Injekt
    @TempDir
    lateinit var dir: File
    private var databases = 0
    private lateinit var sqlite: JdbcSqliteDriver
    private lateinit var driver: StoppingDriver
    private lateinit var db: Database

    @BeforeEach
    fun setUp() {
        Injekt = InjektScope(DefaultRegistrar())
        val customManga = mockk<CustomMangaRepository>()
        every { customManga.get(any()) } returns null
        Injekt.addSingleton(GetCustomMangaInfo(customManga))
        Injekt.addSingleton<PreferenceStore>(MutableTestPreferenceStore())
        Injekt.addSingleton(LibraryPreferences(MutableTestPreferenceStore()))
        Injekt.addSingleton<SourceManager>(
            mockk {
                every { isInitialized } returns MutableStateFlow(true)
                every { getAll() } returns emptyList()
                every { getStubSources() } returns emptyList()
            },
        )
        mockkObject(AutoTrackBackfillJob.Companion)
        every { AutoTrackBackfillJob.tryStart(any()) } returns true
        openDatabase()
    }

    private fun openDatabase() {
        if (::sqlite.isInitialized) sqlite.close()
        // A file, not memory: titles and stores are restored at the same time, and in memory both
        // transactions would share one connection, which the app's never do.
        sqlite = JdbcSqliteDriver(
            "jdbc:sqlite:${File(dir, "${databases++}.db").absolutePath}",
            Properties().apply {
                put("journal_mode", "WAL")
                put("synchronous", "OFF")
                put("busy_timeout", "5000")
                put("foreign_keys", "true")
            },
        )
        driver = StoppingDriver(sqlite)
        Database.Schema.create(sqlite)
        db = Database(
            driver,
            Chapters.Adapter(MemoColumnAdapter),
            History.Adapter(DateColumnAdapter),
            Mangas.Adapter(StringListColumnAdapter, UpdateStrategyColumnAdapter, MemoColumnAdapter),
        )
    }

    @AfterEach
    fun tearDown() {
        unmockkObject(AutoTrackBackfillJob.Companion)
        sqlite.close()
        Injekt = previousInjekt
    }

    @Test
    fun `a backup of the older version restores completely`() = runBlocking {
        assertEquals(emptyList<Any>(), restorer().restore(olderBackup, everything))

        assertEquals(listOf(listOf("/title/1", "Title 1"), listOf("/title/2", "Title 2")), rows("SELECT url, title FROM mangas ORDER BY url"))
        assertEquals("$CHAPTERS", rows("SELECT count(*) FROM chapters WHERE read = 1").single().single())
        assertEquals("${CHAPTERS * 2}", rows("SELECT count(*) FROM chapters").single().single())
        assertEquals("$CHAPTERS", rows("SELECT count(*) FROM history WHERE last_read > 0 AND time_read = 60").single().single())
        assertEquals(
            listOf(listOf("/title/1", "Reading"), listOf("/title/2", "Reading")),
            rows(
                "SELECT M.url, C.name FROM mangas_categories X JOIN mangas M ON M._id = X.manga_id " +
                    "JOIN categories C ON C._id = X.category_id ORDER BY M.url",
            ),
        )
        assertEquals(listOf(listOf("77", "4.0"), listOf("77", "4.0")), rows("SELECT remote_id, last_chapter_read FROM manga_sync"))
        // The older version had no approval, so its stores wait for the reader. The oldest ones have no address type.
        assertEquals(
            listOf(listOf("https://new.invalid/index.json", "0"), listOf("https://old.invalid/repo.json", "0")),
            rows("SELECT index_url, approved FROM extension_store ORDER BY index_url"),
        )
    }

    @Test
    fun `a title whose restore fails at any write is left as it was`() {
        val title = olderBackup.backupManga.first()
        seedLibrary()
        val writes = countWrites { mangaRestorer().restore(title, olderBackup.backupCategories) }
        assertTrue(writes > CHAPTERS, "only $writes writes")

        val silent = (1..writes).filter { failAt ->
            openDatabase()
            seedLibrary()
            val before = snapshot()
            driver.writes = 0
            driver.onWrite = { check(it != failAt) { "disk full" } }
            val failed = runCatching {
                runBlocking { mangaRestorer().restore(title, olderBackup.backupCategories) }
            }.isFailure
            driver.onWrite = {}

            assertEquals(before, snapshot(), "write $failAt of $writes")
            !failed
        }
        // Saving the expected next update swallows its own error; the title is still rolled back.
        assertTrue(silent.size <= 1, "no error reported at $silent")
    }

    @Test
    fun `a title whose restore is stopped at any write is finished first`() {
        val title = olderBackup.backupManga.first()
        seedLibrary()
        val writes = countWrites { mangaRestorer().restore(title, olderBackup.backupCategories) }

        for (stopAt in 1..writes) {
            openDatabase()
            seedLibrary()
            assertTrue(stopped(stopAt) { mangaRestorer().restore(title, olderBackup.backupCategories) })
            assertTitleOneIsComplete()
        }
    }

    @Test
    fun `a stopped restore keeps what it finished and still notices later reading`() {
        // Only titles the library already has are marked while they are restored.
        seedLibrary(titles = 2)

        assertTrue(stopped(CHAPTERS) { restorer().restore(olderBackup, everything) })

        assertEquals(listOf(listOf("/title/1", "3")), rows("SELECT url, version FROM mangas WHERE version = 3"))
        assertEquals("0", rows("SELECT sum(is_syncing) FROM mangas").single().single())
        assertTitleOneIsComplete()
        assertEquals("0", rows("SELECT sum(is_syncing) FROM chapters").single().single())
        assertEquals("2", rows("SELECT sum(approved) FROM extension_store").single().single())

        // With the marks left on, this would not count as a change and a sync would miss it.
        sqlite.execute(null, "UPDATE chapters SET read = 0 WHERE url = '/chapter/1-1'", 0)
        assertEquals("4", rows("SELECT version FROM mangas WHERE url = '/title/1'").single().single())
    }

    private fun assertTitleOneIsComplete() {
        val ofTitleOne = "manga_id = (SELECT _id FROM mangas WHERE url = '/title/1')"
        assertEquals(listOf(listOf("$CHAPTERS", "$CHAPTERS")), rows("SELECT count(*), sum(read) FROM chapters WHERE $ofTitleOne"))
        assertEquals("$CHAPTERS", rows("SELECT count(*) FROM history").single().single())
        assertEquals("77", rows("SELECT remote_id FROM manga_sync WHERE $ofTitleOne").single().single())
        assertEquals("1", rows("SELECT count(*) FROM mangas_categories WHERE $ofTitleOne").single().single())
    }

    private fun countWrites(restore: suspend () -> Unit): Int {
        driver.writes = 0
        runBlocking { restore() }
        return driver.writes
    }

    /** Cancels [restore] during its write number [stopAt], as stopping the restore job does. */
    private fun stopped(stopAt: Int, restore: suspend () -> Unit): Boolean = runBlocking {
        val job = launch(Dispatchers.IO, start = CoroutineStart.LAZY) { restore() }
        driver.writes = 0
        driver.onWrite = { if (it == stopAt) job.cancel() }
        job.join()
        driver.onWrite = {}
        job.isCancelled
    }

    private val everything = RestoreOptions(appSettings = false, sourceSettings = false, savedSearchesFeeds = false)

    /** Through bytes, as in a file. The format of these messages did not change with the approval. */
    private val olderBackup: Backup = Backup(
        backupManga = (1..2).map { title ->
            BackupManga(
                source = 5,
                url = "/title/$title",
                title = "Title $title",
                chapters = (1..CHAPTERS).map {
                    BackupChapter(
                        url = "/chapter/$title-$it",
                        name = "Chapter $it",
                        read = title == 1,
                        chapterNumber = it.toFloat(),
                        sourceOrder = it.toLong(),
                    )
                },
                history = (1..CHAPTERS).filter { title == 1 }.map { BackupHistory("/chapter/$title-$it", 1_000L * it, 60) },
                categories = listOf(1),
                tracking = listOf(BackupTracking(syncId = 2, mediaId = 77, title = "Tracked", lastChapterRead = 4f)),
                version = 3,
                lastModifiedAt = 100L - title,
            )
        },
        backupCategories = listOf(BackupCategory(name = "Reading", order = 1)),
        backupExtensionStores = listOf(
            BackupExtensionStore("https://new.invalid/index.json", "New", "N", "a".repeat(64), "https://new.invalid", isLegacy = false),
            BackupExtensionStore("https://old.invalid", "Old", signingKey = "b".repeat(64), contactWebsite = "https://old.invalid"),
        ),
    ).let { ProtoBuf.decodeFromByteArray(Backup.serializer(), ProtoBuf.encodeToByteArray(Backup.serializer(), it)) }

    /** Titles with half their chapters, on another page than in the backup, and a different track. */
    private fun seedLibrary(titles: Int = 1) = runBlocking {
        val halves = olderBackup.backupManga.take(titles).map { title ->
            title.copy(
                version = 1,
                chapters = title.chapters.take(CHAPTERS / 2).map { it.copy(read = false, lastPageRead = 9) },
                history = title.history.take(2),
                tracking = listOf(title.tracking.single().copy(mediaId = 78, lastChapterRead = 2f)),
            )
        }
        restorer().restore(olderBackup.copy(backupManga = halves), everything)
        sqlite.execute(null, "UPDATE extension_store SET approved = 1", 0)
        Unit
    }

    private fun handler() = AndroidDatabaseHandler(db, driver, Dispatchers.IO)

    private fun restorer(): BackupRestorer {
        val handler = handler()
        return BackupRestorer(
            context = mockk(relaxed = true),
            notifier = mockk(relaxed = true),
            isSync = false,
            categoriesRestorer = CategoriesRestorer(
                handler,
                GetCategories(CategoryRepositoryImpl(handler)),
                LibraryPreferences(MutableTestPreferenceStore()),
                DownloadPreferences(MutableTestPreferenceStore()),
            ),
            preferenceRestorer = mockk(),
            extensionStoreRestorer = ExtensionStoreRestorer(db),
            mangaRestorer = mangaRestorer(handler),
            savedSearchRestorer = mockk(),
            feedRestorer = mockk(),
            handler = handler,
            syncPreferences = SyncPreferences(MutableTestPreferenceStore()),
        )
    }

    private fun mangaRestorer(handler: AndroidDatabaseHandler = handler()): MangaRestorer {
        val getChapters = GetChaptersByMangaId(ChapterRepositoryImpl(handler))
        val mangaRepository = MangaRepositoryImpl(handler)
        val metadata = MangaMetadataRepositoryImpl(handler)
        val fetchInterval = FetchInterval(getChapters)
        return MangaRestorer(
            isSync = false,
            handler = handler,
            getCategories = GetCategories(CategoryRepositoryImpl(handler)),
            getMangaByUrlAndSourceId = GetMangaByUrlAndSourceId(mangaRepository),
            getChaptersByMangaId = getChapters,
            updateManga = UpdateManga(mangaRepository, fetchInterval),
            getTracks = GetTracks(TrackRepositoryImpl(handler)),
            insertTrack = InsertTrack(TrackRepositoryImpl(handler)),
            fetchInterval = fetchInterval,
            setCustomMangaInfo = mockk(relaxed = true),
            insertFlatMetadata = InsertFlatMetadata(metadata),
            getFlatMetadataById = GetFlatMetadataById(metadata),
        )
    }

    private fun snapshot() = rows("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name")
        .associate { (table) -> table to rows("SELECT * FROM $table") }

    private fun rows(sql: String): List<List<String?>> = sqlite.executeQuery(
        identifier = null,
        sql = sql,
        mapper = { cursor ->
            val columns = (cursor as JdbcCursor).resultSet.metaData.columnCount
            val rows = mutableListOf<List<String?>>()
            while (cursor.next().value) rows += List(columns) { cursor.getString(it) }
            QueryResult.Value(rows)
        },
        parameters = 0,
    ).value

    private class StoppingDriver(private val driver: SqlDriver) : SqlDriver by driver {
        var writes = 0
        var onWrite: (Int) -> Unit = {}

        override fun execute(
            identifier: Int?,
            sql: String,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<Long> {
            onWrite(++writes)
            return driver.execute(identifier, sql, parameters, binders)
        }
    }

    private companion object {
        const val CHAPTERS = 12
    }
}
