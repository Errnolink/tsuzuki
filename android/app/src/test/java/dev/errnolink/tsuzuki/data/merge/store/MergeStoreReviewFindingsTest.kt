package dev.errnolink.tsuzuki.data.merge.store

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.JdbcCursor
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import dev.errnolink.tsuzuki.data.merge.graph.GraphJson
import dev.errnolink.tsuzuki.data.merge.graph.GraphTitle
import dev.errnolink.tsuzuki.data.merge.graph.MergeGraph
import dev.errnolink.tsuzuki.data.merge.graph.Origin
import dev.errnolink.tsuzuki.data.merge.graph.OriginKey
import dev.errnolink.tsuzuki.data.merge.graph.Release
import dev.errnolink.tsuzuki.data.merge.graph.Role
import dev.errnolink.tsuzuki.data.merge.graph.carriedManifest
import dev.errnolink.tsuzuki.data.merge.graph.convertMerges
import dev.errnolink.tsuzuki.data.merge.graph.nativeRecords
import dev.errnolink.tsuzuki.data.merge.graph.projectMerges
import eu.kanade.tachiyomi.data.sync.merge.MergeWire
import dev.errnolink.tsuzuki.extension.MutableTestPreferenceStore
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.create.creators.MangaBackupCreator
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupMergedMangaReference
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.source.Source
import exh.source.MERGED_SOURCE_ID
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.util.Properties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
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
import tachiyomi.data.manga.MangaMapper
import tachiyomi.data.manga.MangaMetadataRepositoryImpl
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetFlatMetadataById
import tachiyomi.domain.manga.interactor.SetCustomMangaInfo
import tachiyomi.domain.manga.model.CustomMangaInfo
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.CustomMangaRepository
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.registry.default.DefaultRegistrar

/**
 * Tests reproducing the findings of REVIEW.md (Findings 2 through 13) against a real SQLite database.
 * Each assertion checks what a reader would notice in their library, backups, restores, or reversions.
 */
class MergeStoreReviewFindingsTest {

    private val previousInjekt = Injekt
    private val custom = mutableMapOf<Long, CustomMangaInfo>()

    @TempDir
    lateinit var dir: File
    private lateinit var sqlite: JdbcSqliteDriver
    private lateinit var db: Database
    private lateinit var handler: AndroidDatabaseHandler
    private lateinit var creator: MangaBackupCreator
    private lateinit var categories: GetCategories
    private lateinit var store: MergeStore
    private lateinit var backup: MergeBackup

    @BeforeEach
    fun setUp() {
        custom.clear()
        Injekt = InjektScope(DefaultRegistrar())
        val customManga = mockk<CustomMangaRepository>()
        every { customManga.get(any()) } answers { custom[firstArg()] }
        every { customManga.set(any()) } answers {
            val info = firstArg<CustomMangaInfo>()
            if (info.title == null && info.author == null && info.artist == null &&
                info.thumbnailUrl == null && info.description == null && info.genre == null && info.status == null
            ) {
                custom.remove(info.id)
            } else {
                custom[info.id] = info
            }
        }
        Injekt.addSingleton(GetCustomMangaInfo(customManga))
        Injekt.addSingleton<PreferenceStore>(MutableTestPreferenceStore())
        Injekt.addSingleton(LibraryPreferences(MutableTestPreferenceStore()))
        val sourceA = mockk<Source> { every { id } returns 1001L; every { name } returns "SrcA" }
        val sourceB = mockk<Source> { every { id } returns 2002L; every { name } returns "SrcB" }
        Injekt.addSingleton<SourceManager>(
            mockk {
                every { isInitialized } returns kotlinx.coroutines.flow.MutableStateFlow(true)
                every { getAll() } returns listOf(sourceA, sourceB)
                every { getStubSources() } returns emptyList()
                every { this@mockk.get(any()) } returns null
                every { this@mockk.get(1001L) } returns sourceA
                every { this@mockk.get(2002L) } returns sourceB
            },
        )
        Injekt.addSingleton<DownloadProvider>(
            mockk {
                every { getSourceDirName(any()) } answers { "src-${firstArg<Source>().id}" }
                every { getMangaDirName(any()) } answers { "dir-${firstArg<String>()}" }
            },
        )
        sqlite = JdbcSqliteDriver(
            "jdbc:sqlite:${File(dir, "merge-findings.db").absolutePath}",
            Properties().apply {
                put("journal_mode", "WAL")
                put("foreign_keys", "true")
            },
        )
        Database.Schema.create(sqlite)
        db = Database(
            sqlite,
            Chapters.Adapter(MemoColumnAdapter),
            History.Adapter(DateColumnAdapter),
            Mangas.Adapter(StringListColumnAdapter, UpdateStrategyColumnAdapter, MemoColumnAdapter),
        )
        handler = AndroidDatabaseHandler(db, sqlite, Dispatchers.IO)
        categories = GetCategories(CategoryRepositoryImpl(handler))
        val metadata = GetFlatMetadataById(MangaMetadataRepositoryImpl(handler))
        val customInfo = Injekt.get<GetCustomMangaInfo>()
        creator = MangaBackupCreator(handler, categories, Injekt.get(), customInfo, metadata)
        store = MergeStore(
            handler = handler,
            creator = creator,
            getCategories = categories,
            setCustomMangaInfo = SetCustomMangaInfo(customManga),
            folders = FolderTokens { source, title -> "src-$source" to "dir-$title" },
            covers = MergeCovers(::cover),
        )
        backup = MergeBackup(handler = handler, store = store, getCategories = categories)
    }

    @AfterEach
    fun tearDown() {
        sqlite.close()
        Injekt = previousInjekt
    }

    private fun cover(id: Long) = File(dir, "cover-$id")
    private fun receipt() = BackupReceipt("verified-backup", verified = true, dbGeneration = 1)

    private fun exec(sql: String, vararg args: Any?) {
        sqlite.execute(null, sql, args.size) {
            args.forEachIndexed { index, arg ->
                when (arg) {
                    null -> bindString(index, null)
                    is Long -> bindLong(index, arg)
                    is Int -> bindLong(index, arg.toLong())
                    is Boolean -> bindLong(index, if (arg) 1L else 0L)
                    is Double -> bindDouble(index, arg)
                    else -> bindString(index, arg.toString())
                }
            }
        }
    }

    private fun rows(sql: String): List<List<String?>> = sqlite.executeQuery(
        identifier = null,
        sql = sql,
        mapper = { cursor ->
            val columns = (cursor as JdbcCursor).resultSet.metaData.columnCount
            val out = mutableListOf<List<String?>>()
            while (cursor.next().value) out += List(columns) { cursor.getString(it) }
            QueryResult.Value(out)
        },
        parameters = 0,
        binders = null,
    ).value

    private fun insertCategory(name: String, order: Long): Long {
        exec("INSERT INTO categories(name, sort, flags, manga_order, hidden) VALUES (?, ?, 0, '', 0)", name, order)
        return rows("SELECT MAX(_id) FROM categories").single().single()!!.toLong()
    }

    private fun insertManga(
        source: Long,
        url: String,
        title: String,
        favorite: Boolean = true,
        notes: String = "",
        viewer: Long = 0L,
        chapterFlags: Long = 0L,
        id: Long? = null,
    ): Long {
        if (id == null) {
            exec(
                "INSERT INTO mangas(source, url, title, status, favorite, date_added, initialized, viewer, chapter_flags, " +
                    "cover_last_modified, update_strategy, last_modified_at, version, notes, memo) " +
                    "VALUES (?, ?, ?, 0, ?, 1700000000000, 1, ?, ?, 0, 0, 1700000000000, 1, ?, '{}')",
                source, url, title, favorite, viewer, chapterFlags, notes,
            )
            return rows("SELECT MAX(_id) FROM mangas").single().single()!!.toLong()
        }
        exec(
            "INSERT INTO mangas(_id, source, url, title, status, favorite, date_added, initialized, viewer, chapter_flags, " +
                "cover_last_modified, update_strategy, last_modified_at, version, notes, memo) " +
                "VALUES (?, ?, ?, ?, 0, ?, 1700000000000, 1, ?, ?, 0, 0, 1700000000000, 1, ?, '{}')",
            id, source, url, title, favorite, viewer, chapterFlags, notes,
        )
        return id
    }

    private fun insertChapter(
        mangaId: Long,
        url: String,
        name: String,
        read: Boolean = false,
        bookmark: Boolean = false,
        lastPageRead: Long = 0L,
        chapterNumber: Double = 1.0,
        sourceOrder: Long = 0L,
        originId: Long? = null,
    ): Long {
        exec(
            "INSERT INTO chapters(manga_id, origin_id, url, name, read, bookmark, last_page_read, chapter_number, " +
                "source_order, date_fetch, date_upload, last_modified_at, version, memo) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 1700000000000, 1700000000000, 1700000000000, 1, '{}')",
            mangaId, originId, url, name, read, bookmark, lastPageRead, chapterNumber, sourceOrder,
        )
        return rows("SELECT MAX(_id) FROM chapters").single().single()!!.toLong()
    }

    private fun insertMerged(
        mergeId: Long,
        mergeUrl: String,
        mangaId: Long?,
        mangaSource: Long,
        mangaUrl: String,
        infoManga: Boolean = false,
        priority: Long = 0L,
    ) {
        exec(
            "INSERT INTO merged(info_manga, get_chapter_updates, chapter_sort_mode, chapter_priority, download_chapters, " +
                "merge_id, merge_url, manga_id, manga_url, manga_source) VALUES (?, 1, 0, ?, 1, ?, ?, ?, ?, ?)",
            infoManga, priority, mergeId, mergeUrl, mangaId, mangaUrl, mangaSource,
        )
    }

    private fun insertTrack(
        mangaId: Long,
        syncId: Long,
        remoteId: Long,
        title: String,
        lastChapterRead: Double,
        score: Double = 0.0,
        status: Long = 1L,
        private: Boolean = false,
    ) {
        exec(
            "INSERT INTO manga_sync(manga_id, sync_id, remote_id, library_id, title, last_chapter_read, total_chapters, " +
                "status, score, remote_url, start_date, finish_date, private) " +
                "VALUES (?, ?, ?, NULL, ?, ?, 100, ?, ?, 'https://track.invalid/1', 0, 0, ?)",
            mangaId, syncId, remoteId, title, lastChapterRead, status, score, private,
        )
    }

    private suspend fun allMangas(): List<Manga> = rows("SELECT _id FROM mangas ORDER BY _id").mapNotNull { row ->
        handler.awaitOneOrNull { mangasQueries.getMangaById(row.single()!!.toLong(), MangaMapper::mapManga) }
    }

    private fun simpleBackupGroup(
        parentUrl: String = "/merged/one",
        ownerSource: Long = 1001L,
        ownerUrl: String = "/a",
        partSource: Long = 2002L,
        partUrl: String = "/b",
        parentCategories: List<Long> = emptyList(),
        parentTrackers: List<BackupTracking> = emptyList(),
        ownerTrackers: List<BackupTracking> = emptyList(),
        ownerChapters: List<BackupChapter> = listOf(BackupChapter(url = "/ch1", name = "Ch 1")),
        partChapters: List<BackupChapter> = listOf(BackupChapter(url = "/ch1", name = "Ch 1")),
        customTitle: String? = null,
        version: Long = 1L,
    ): List<BackupManga> = listOf(
        BackupManga(
            source = ownerSource,
            url = ownerUrl,
            title = "Owner Title",
            favorite = true,
            chapters = ownerChapters,
            tracking = ownerTrackers,
            version = version,
        ),
        BackupManga(
            source = partSource,
            url = partUrl,
            title = "Part Title",
            favorite = false,
            chapters = partChapters,
            version = version,
        ),
        BackupManga(
            source = MERGED_SOURCE_ID,
            url = parentUrl,
            title = "Merged Title",
            favorite = true,
            categories = parentCategories,
            tracking = parentTrackers,
            customTitle = customTitle,
            version = version,
            mergedMangaReferences = listOf(
                BackupMergedMangaReference(
                    isInfoManga = false, getChapterUpdates = false, chapterSortMode = 0, chapterPriority = -1,
                    downloadChapters = false, mergeUrl = parentUrl, mangaUrl = parentUrl, mangaSourceId = MERGED_SOURCE_ID,
                ),
                BackupMergedMangaReference(
                    isInfoManga = true, getChapterUpdates = true, chapterSortMode = 0, chapterPriority = 0,
                    downloadChapters = true, mergeUrl = parentUrl, mangaUrl = ownerUrl, mangaSourceId = ownerSource,
                ),
                BackupMergedMangaReference(
                    isInfoManga = false, getChapterUpdates = true, chapterSortMode = 0, chapterPriority = 1,
                    downloadChapters = true, mergeUrl = parentUrl, mangaUrl = partUrl, mangaSourceId = partSource,
                ),
            ),
        ),
    )

    // ---- Finding 2 ---------------------------------------------------------------------------------

    @Test
    fun `finding 2 - backup reflects post-conversion state, live categories, live trackers, and keeps chapter variants`() = runBlocking {
        // Local phone categories: Reading=1, Completed=2, Dropped=5
        val readingId = insertCategory("Reading", 1L)
        val completedId = insertCategory("Completed", 2L)
        insertCategory("Dropped", 5L)

        // Incoming backup came from another device where Reading had order=5, and has two chapter variants for /ch1
        val backupCats = listOf(BackupCategory(name = "Reading", order = 5L))
        val records = simpleBackupGroup(
            parentCategories = listOf(5L),
            parentTrackers = listOf(BackupTracking(syncId = 1, mediaId = 100L, title = "Track", lastChapterRead = 2f)),
            ownerChapters = listOf(
                BackupChapter(url = "/ch1", name = "Ch 1", read = true, lastPageRead = 10L, version = 2L),
                BackupChapter(url = "/ch1", name = "Ch 1 old", read = false, lastPageRead = 3L, version = 1L),
            ),
        )
        assertEquals(emptyList<BackupManga>(), backup.restore(records, backupCats))
        val ownerId = store.convertedOwnerIds().single()
        // Phone has the title in Reading (order 1)
        assertEquals(listOf(listOf(readingId.toString())), rows("SELECT category_id FROM mangas_categories WHERE manga_id = $ownerId"))

        // Reader uses the title after restore: moves to Completed (order 2), advances tracker, binds tracker 2, edits notes/viewer/chapterFlags/excludedScanlators/customInfo
        exec("DELETE FROM mangas_categories WHERE manga_id = $ownerId")
        exec("INSERT INTO mangas_categories(manga_id, category_id) VALUES (?, ?)", ownerId, completedId)
        exec("UPDATE manga_sync SET last_chapter_read = 15.0 WHERE manga_id = ? AND sync_id = 1", ownerId)
        insertTrack(ownerId, syncId = 2L, remoteId = 200L, title = "New Tracker", lastChapterRead = 15.0)
        exec("UPDATE mangas SET notes = 'edited note', viewer = 3, chapter_flags = 7 WHERE _id = ?", ownerId)
        exec("INSERT INTO excluded_scanlators(manga_id, scanlator) VALUES (?, 'BadGroup')", ownerId)
        custom[ownerId] = CustomMangaInfo(id = ownerId, title = "My Custom Title")

        val mangas = allMangas()
        val projected = backup.project(mangas, creator(mangas, BackupOptions()))
        val projectedParent = projected.single { it.source == MERGED_SOURCE_ID }

        assertEquals(listOf(2L), projectedParent.categories, "must export live category order (Completed=2), not stale foreign order 5 (Dropped)")
        assertEquals("edited note", projectedParent.notes, "must export updated notes")
        assertEquals(3, projectedParent.viewer_flags, "must export updated viewer_flags")
        assertEquals(7, projectedParent.chapterFlags, "must export updated chapterFlags")
        assertEquals(listOf("BadGroup"), projectedParent.excludedScanlators, "must export updated excludedScanlators")
        assertEquals("My Custom Title", projectedParent.customTitle, "must export updated customTitle")
        assertEquals(setOf(1, 2), projectedParent.tracking.map { it.syncId }.toSet(), "must export newly bound tracker")
        assertEquals(15f, projectedParent.tracking.single { it.syncId == 1 }.lastChapterRead, "must export updated tracker progress")

        // Round-trip projected backup through convertMerges: chapter variants must still be preserved
        val roundTrip = convertMerges(JsonObject(mapOf("backupManga" to projected.map(::recordJson).array())))
        val ownerOrigin = roundTrip.titles.single().origins.first { it.key == OriginKey(1001L, "/a") }
        val ch1 = ownerOrigin.releases.single { it.chapter.text("url") == "/ch1" }
        assertTrue(ch1.chapterVariants.isNotEmpty(), "chapterVariants must not be stripped during backup projection")
    }

    @Test
    fun `finding 2 - titles whose old parents would share an address leave without one (P7)`(): Unit = runBlocking {
        // Two converted titles without wrappers whose synthesized parentKey (6969, "/same") collides
        val id1 = insertManga(1001L, "/same", "Title 1")
        val id2 = insertManga(2002L, "/same", "Title 2")
        fun storeWithoutWrapper(ownerId: Long, ownerKey: OriginKey, partKey: OriginKey) {
            val title = GraphTitle(
                owner = ownerKey,
                state = JsonObject(mapOf("favorite" to JsonPrimitive(true), "title" to JsonPrimitive("T"))),
                infoOrigin = ownerKey,
                origins = listOf(
                    Origin(key = ownerKey, role = Role.primary, update = true, download = true, header = JsonObject(mapOf("source" to JsonPrimitive(ownerKey.source), "url" to JsonPrimitive(ownerKey.url), "title" to JsonPrimitive("T")))),
                    Origin(key = partKey, role = Role.attached, update = true, download = true, priority = 1, header = JsonObject(mapOf("source" to JsonPrimitive(partKey.source), "url" to JsonPrimitive(partKey.url), "title" to JsonPrimitive("P")))),
                ),
                wrapper = null,
            )
            exec("INSERT INTO merge_origin(_id, manga_id, source, url, role, priority) VALUES ((SELECT IFNULL(MAX(_id),0)+1 FROM merge_origin), ?, ?, ?, 'primary', 0)", ownerId, ownerKey.source, ownerKey.url)
            exec("INSERT INTO merge_origin(_id, manga_id, source, url, role, priority) VALUES ((SELECT IFNULL(MAX(_id),0)+1 FROM merge_origin), ?, ?, ?, 'attached', 1)", ownerId, partKey.source, partKey.url)
            exec(
                "INSERT INTO merge_journal(manga_id, state, stage, generation, plan_version, legacy, title, created_at) VALUES (?, 'converted', 8, 1, 1, '{}', ?, 1)",
                ownerId, GraphJson.encodeToString(GraphTitle.serializer(), title),
            )
        }
        storeWithoutWrapper(id1, OriginKey(1001L, "/same"), OriginKey(3003L, "/p1"))
        storeWithoutWrapper(id2, OriginKey(2002L, "/same"), OriginKey(4004L, "/p2"))

        val mangas = allMangas()
        val raw = creator(mangas, BackupOptions())
        val file = backup.project(mangas, raw)
        assertTrue(file.none { it.source == MERGED_SOURCE_ID }, "no old parent for either")
        assertEquals(
            store.convertedOwnerIds().map { store.title(it)!!.owner }.toSet(),
            file.mapNotNull { carriedManifest(MergeWire.record(it))?.title?.owner }.toSet(),
            "both are in the file whole",
        )
        Unit
    }

    // ---- Finding 3 ---------------------------------------------------------------------------------

    @Test
    fun `finding 3 - T5 merged trackers survive convert and restore, and M6 advanced trackers survive restore`() = runBlocking {
        // (a) T5 merged tracker on convert: parent has ch 10 & score 8.0, part has ch 20 & private=true (same syncId=1, remoteId=42)
        val ownerId = insertManga(1001L, "/a", "Owner", favorite = true)
        val partId = insertManga(2002L, "/b", "Part", favorite = false)
        val parentId = insertManga(MERGED_SOURCE_ID, "/m", "Merged", favorite = true)
        insertMerged(parentId, "/m", ownerId, 1001L, "/a", infoManga = true, priority = 0)
        insertMerged(parentId, "/m", partId, 2002L, "/b", infoManga = false, priority = 1)
        insertMerged(parentId, "/m", null, MERGED_SOURCE_ID, "/m", infoManga = false, priority = -1)
        insertChapter(ownerId, "/c1", "Ch 1")
        insertTrack(parentId, syncId = 1L, remoteId = 42L, title = "Series", lastChapterRead = 10.0, score = 8.0, private = false)
        insertTrack(partId, syncId = 1L, remoteId = 42L, title = "Series", lastChapterRead = 20.0, score = 0.0, private = true)

        val result = store.convert(parentId, receipt())
        assertTrue(result is Conversion.Converted, "T5 merged tracker must convert cleanly, got $result")
        val tracks = rows("SELECT sync_id, remote_id, last_chapter_read, score, private FROM manga_sync WHERE manga_id = $ownerId")
        assertEquals(listOf(listOf("1", "42", "20.0", "8.0", "1")), tracks)

        // (b) T5 merged tracker on restore
        val t5Backup = simpleBackupGroup(
            parentUrl = "/m2",
            ownerUrl = "/a2",
            partUrl = "/b2",
            parentTrackers = listOf(BackupTracking(syncId = 1, mediaId = 77L, title = "S2", lastChapterRead = 10f, score = 8f)),
            ownerTrackers = listOf(BackupTracking(syncId = 1, mediaId = 77L, title = "S2", lastChapterRead = 20f, private = true)),
        )
        assertEquals(emptyList<BackupManga>(), backup.restore(t5Backup, emptyList()))
        val restoredOwner2 = rows("SELECT _id FROM mangas WHERE source = 1001 AND url = '/a2'").single().single()!!.toLong()
        assertEquals(
            listOf(listOf("1", "77", "20.0", "8.0", "1")),
            rows("SELECT sync_id, remote_id, last_chapter_read, score, private FROM manga_sync WHERE manga_id = $restoredOwner2"),
        )

        // (c) M6 advanced tracker on restore: project a manifested backup, advance parent's tracker from 10 to 15, restore into fresh key
        val baseGroup = simpleBackupGroup(
            parentUrl = "/m3",
            ownerUrl = "/a3",
            partUrl = "/b3",
            parentTrackers = listOf(BackupTracking(syncId = 1, mediaId = 88L, title = "S3", lastChapterRead = 10f)),
        )
        val manifested = projectMerges(convertMerges(JsonObject(mapOf("backupManga" to baseGroup.map(::recordJson).array()))))
            .backup.items("backupManga").map(::recordOf)
        manifested.single { it.source == MERGED_SOURCE_ID }.tracking.single().lastChapterRead = 15f
        assertEquals(emptyList<BackupManga>(), backup.restore(manifested, emptyList()))
        val restoredOwner3 = rows("SELECT _id FROM mangas WHERE source = 1001 AND url = '/a3'").single().single()!!.toLong()
        assertEquals(
            listOf(listOf("1", "88", "15.0")),
            rows("SELECT sync_id, remote_id, last_chapter_read FROM manga_sync WHERE manga_id = $restoredOwner3"),
        )
    }

    @Test
    fun `finding 3 - re-restore over existing converted title preserves local trackers and progress`() = runBlocking {
        val group = simpleBackupGroup(
            parentTrackers = listOf(BackupTracking(syncId = 1, mediaId = 42L, title = "S", lastChapterRead = 10f, score = 7f)),
        )
        assertEquals(emptyList<BackupManga>(), backup.restore(group, emptyList()))
        val ownerId = store.convertedOwnerIds().single()

        // Reader reads further and binds a second tracker locally
        exec("UPDATE manga_sync SET last_chapter_read = 25.0, score = 9.0 WHERE manga_id = ? AND sync_id = 1", ownerId)
        insertTrack(ownerId, syncId = 2L, remoteId = 99L, title = "Local Tracker", lastChapterRead = 25.0)

        // Re-restore the older backup
        assertEquals(emptyList<BackupManga>(), backup.restore(group, emptyList()))
        val tracks = rows("SELECT sync_id, last_chapter_read, score FROM manga_sync WHERE manga_id = $ownerId ORDER BY sync_id")
        assertEquals(
            listOf(listOf("1", "25.0", "9.0"), listOf("2", "25.0", "0.0")),
            tracks,
            "re-restore must not delete local trackers or regress progress",
        )
    }

    // ---- Finding 4 ---------------------------------------------------------------------------------

    @Test
    fun `finding 4 - revert preserves post-conversion changes and succeeds after deleted categories, deleted chapters, and pending-origin chapters`() = runBlocking {
        val alphaId = insertCategory("Alpha", 0L)
        val betaId = insertCategory("Beta", 1L)
        val ownerId = insertManga(1001L, "/a", "Owner", favorite = true, notes = "old note", viewer = 1L, chapterFlags = 2L)
        val partId = insertManga(2002L, "/b", "Part", favorite = false)
        val parentId = insertManga(MERGED_SOURCE_ID, "/m", "Merged", favorite = true, notes = "old note", viewer = 1L, chapterFlags = 2L)
        insertMerged(parentId, "/m", ownerId, 1001L, "/a", infoManga = true, priority = 0)
        insertMerged(parentId, "/m", partId, 2002L, "/b", infoManga = false, priority = 1)
        // Pending origin (no manga row in mangas)
        insertMerged(parentId, "/m", null, 3003L, "/pending", infoManga = false, priority = 2)
        insertMerged(parentId, "/m", null, MERGED_SOURCE_ID, "/m", infoManga = false, priority = -1)
        exec("INSERT INTO mangas_categories(manga_id, category_id) VALUES (?, ?)", parentId, alphaId)
        exec("INSERT INTO excluded_scanlators(manga_id, scanlator) VALUES (?, 'OldGroup')", parentId)
        val ch1 = insertChapter(ownerId, "/c1", "Ch 1", read = false)
        val ch2 = insertChapter(partId, "/c2", "Ch 2", read = false)
        insertTrack(parentId, syncId = 1L, remoteId = 42L, title = "Series", lastChapterRead = 5.0)
        custom[parentId] = CustomMangaInfo(id = parentId, title = "Old Custom")

        assertTrue(store.convert(parentId, receipt()) is Conversion.Converted)
        store.finishWork(ownerId)

        // Post-conversion normal use:
        // 1. Advance tracker & bind new tracker
        exec("UPDATE manga_sync SET last_chapter_read = 12.0 WHERE manga_id = ? AND sync_id = 1", ownerId)
        insertTrack(ownerId, syncId = 2L, remoteId = 84L, title = "Added Later", lastChapterRead = 12.0)
        // 2. Move category to Beta and DELETE Day-1 category Alpha
        exec("DELETE FROM mangas_categories WHERE manga_id = ?", ownerId)
        exec("INSERT INTO mangas_categories(manga_id, category_id) VALUES (?, ?)", ownerId, betaId)
        exec("DELETE FROM categories WHERE _id = ?", alphaId)
        // 3. Edit notes, viewer, chapterFlags, excluded_scanlators, CustomMangaInfo
        exec("UPDATE mangas SET notes = 'new note', viewer = 4, chapter_flags = 9 WHERE _id = ?", ownerId)
        exec("DELETE FROM excluded_scanlators WHERE manga_id = ?", ownerId)
        exec("INSERT INTO excluded_scanlators(manga_id, scanlator) VALUES (?, 'NewGroup')", ownerId)
        custom[ownerId] = CustomMangaInfo(id = ownerId, title = "Edited Custom")
        // 4. Delete Day-1 chapter ch1, read ch2, and add a new chapter on the pending origin
        exec("DELETE FROM chapters WHERE _id = ?", ch1)
        exec("UPDATE chapters SET read = 1 WHERE _id = ?", ch2)
        val pendingOriginId = rows("SELECT _id FROM merge_origin WHERE manga_id = $ownerId AND source = 3003").single().single()!!.toLong()
        val pendingCh = insertChapter(ownerId, "/p1", "Pending Ch 1", read = true, originId = pendingOriginId)

        // Revert must succeed and keep every post-conversion change
        assertTrue(store.revert(ownerId), "revert must succeed after normal use")
        store.finishWork(ownerId)
        store.finishOpenWork()

        assertEquals(
            listOf(listOf("new note", "4", "9")),
            rows("SELECT notes, viewer, chapter_flags FROM mangas WHERE _id = $parentId"),
            "post-conversion notes/viewer/chapterFlags must survive revert",
        )
        assertEquals(
            listOf(listOf(betaId.toString())),
            rows("SELECT category_id FROM mangas_categories WHERE manga_id = $parentId"),
            "post-conversion category must survive revert",
        )
        assertEquals(
            listOf(listOf("NewGroup")),
            rows("SELECT scanlator FROM excluded_scanlators WHERE manga_id = $parentId"),
            "post-conversion excluded_scanlators must survive revert",
        )
        assertEquals(
            listOf(listOf("1", "12.0"), listOf("2", "12.0")),
            rows("SELECT sync_id, last_chapter_read FROM manga_sync WHERE manga_id = $parentId ORDER BY sync_id"),
            "post-conversion trackers and progress must survive revert",
        )
        assertEquals("Edited Custom", custom[parentId]?.title, "post-conversion CustomMangaInfo must survive revert on parent")
        assertEquals(listOf(listOf(partId.toString(), "1")), rows("SELECT manga_id, read FROM chapters WHERE _id = $ch2"))
        // Pending origin chapter must sit on a synthesized manga row linked in merged under parentId
        val pendingMangaId = rows("SELECT manga_id FROM chapters WHERE _id = $pendingCh").single().single()!!.toLong()
        assertNotEquals(ownerId, pendingMangaId)
        assertEquals(
            listOf(listOf(pendingMangaId.toString())),
            rows("SELECT manga_id FROM merged WHERE merge_id = $parentId AND manga_source = 3003 AND manga_url = '/pending'"),
            "pending origin chapter must be linked in merged",
        )
    }

    // ---- Finding 5 ---------------------------------------------------------------------------------

    @Test
    fun `finding 5 - sync delta dropping 6969 parent does not unfavorite or corrupt converted title`() = runBlocking {
        val group = simpleBackupGroup()
        assertEquals(emptyList<BackupManga>(), backup.restore(group, emptyList()))
        val ownerId = store.convertedOwnerIds().single()
        val mangas = allMangas()
        val projected = backup.project(mangas, creator(mangas, BackupOptions()))

        // Simulate SyncManager's UnchangedRemoteManga.drop removing the 6969 parent and sending only the owner record (favorite=false + manifest) with /ch1 read=true
        val ownerOnlyDelta = projected.single { it.source == 1001L && it.url == "/a" }.copy(
            chapters = listOf(BackupChapter(url = "/ch1", name = "Ch 1", read = true, lastPageRead = 5L)),
        )
        val leftForOrdinary = backup.restore(listOf(ownerOnlyDelta), emptyList())

        assertEquals(emptyList<BackupManga>(), leftForOrdinary, "parentMissing delta for already-converted title must NOT go to MangaRestorer")
        assertEquals(listOf(listOf("1")), rows("SELECT favorite FROM mangas WHERE _id = $ownerId"), "owner must stay favorite=true")
        val reads = rows(
            "SELECT O.source, C.read FROM chapters C JOIN merge_origin O ON O._id = C.origin_id WHERE C.manga_id = $ownerId AND C.url = '/ch1' ORDER BY O.source",
        )
        assertEquals(listOf(listOf("1001", "1"), listOf("2002", "0")), reads, "only origin 1001's /ch1 should be marked read, not 2002's")
    }

    /** The converted title as another device sends it in a sync, after [edit] of its state and with [version] on its owner. */
    private suspend fun fromOtherDevice(ownerId: Long, version: Long, edit: (JsonObject) -> JsonObject): List<BackupManga> {
        val title = store.title(ownerId)!!
        val edited = title.copy(
            state = edit(title.state),
            origins = title.origins.map { origin ->
                if (origin.role != Role.primary) {
                    origin
                } else {
                    origin.copy(header = JsonObject(origin.header!! + ("version" to JsonPrimitive(version)) + ("lastModifiedAt" to JsonPrimitive(1_800_000_000L))))
                }
            },
        )
        return nativeRecords(edited, 1L).map(::recordOf)
    }

    private fun stateOf(ownerId: Long) = rows("SELECT favorite, notes, viewer FROM mangas WHERE _id = $ownerId").single() to
        rows("SELECT C.name FROM mangas_categories L JOIN categories C ON C._id = L.category_id WHERE L.manga_id = $ownerId ORDER BY C.name").map { it.single() }

    @Test
    fun `an older manual backup keeps a converted title on its new shelf but a winning file can move it`() = runBlocking {
        insertCategory("Reading", 0)
        val finished = insertCategory("Finished", 1)
        val named = listOf(BackupCategory(name = "Reading", order = 0), BackupCategory(name = "Finished", order = 1))
        val file = simpleBackupGroup(parentCategories = listOf(0L), version = 2)
        assertEquals(emptyList<BackupManga>(), backup.restore(file, named))
        val owner = store.convertedOwnerIds().single()
        exec("DELETE FROM mangas_categories WHERE manga_id = ?", owner)
        exec("INSERT INTO mangas_categories(manga_id, category_id) VALUES (?, ?)", owner, finished)
        assertEquals(listOf("Finished"), stateOf(owner).second)

        assertEquals(emptyList<BackupManga>(), backup.restore(file, named))
        assertEquals(listOf("Finished"), stateOf(owner).second)

        val newer = simpleBackupGroup(parentCategories = listOf(0L), version = 10)
        assertEquals(emptyList<BackupManga>(), backup.restore(newer, named))
        assertEquals(listOf("Reading"), stateOf(owner).second)
    }

    @Test
    fun `a manual backup that restores a removed converted favourite also restores its shelf`() = runBlocking {
        insertCategory("Reading", 0)
        insertCategory("Later", 1)
        val named = listOf(BackupCategory(name = "Reading", order = 0), BackupCategory(name = "Later", order = 1))
        backup.restore(simpleBackupGroup(parentCategories = listOf(1L), version = 5), named)
        val owner = store.convertedOwnerIds().single()
        exec("UPDATE mangas SET favorite = 0 WHERE _id = ?", owner)
        val file = simpleBackupGroup(parentCategories = listOf(0L), version = 2)
        assertEquals(emptyList<BackupManga>(), backup.restore(file, named))
        assertEquals(listOf<String?>("1", "", "0") to listOf<String?>("Reading"), stateOf(owner))
    }

    @Test
    fun `a sync brings favourite, category, notes and viewer of the other device to a converted title`() = runBlocking {
        insertCategory("Alpha", 0)
        insertCategory("Beta", 1)
        val named = listOf(BackupCategory(name = "Alpha", order = 0), BackupCategory(name = "Beta", order = 1))
        assertEquals(emptyList<BackupManga>(), backup.restore(simpleBackupGroup(parentCategories = listOf(0L)), named))
        val ownerId = store.convertedOwnerIds().single()
        assertEquals(listOf<String?>("1", "", "0") to listOf<String?>("Alpha"), stateOf(ownerId))

        val arrived = fromOtherDevice(ownerId, 9L) {
            JsonObject(
                it + ("favorite" to JsonPrimitive(false)) + ("notes" to JsonPrimitive("from the PC")) +
                    ("viewer_flags" to JsonPrimitive(3)) + ("categories" to JsonArray(listOf(JsonPrimitive(1)))),
            )
        }
        assertEquals(emptyList<BackupManga>(), backup.restore(arrived, named, isSync = true))
        assertEquals(listOf<String?>("0", "from the PC", "3") to listOf<String?>("Beta"), stateOf(ownerId))
        assertEquals(listOf(listOf("9", "0")), rows("SELECT version, is_syncing FROM mangas WHERE _id = $ownerId"))
        assertEquals("from the PC", store.title(ownerId)!!.state.text("notes"), "the next backup says the same")
    }

    private suspend fun arrived(ownerId: Long, generation: Long, version: Long = 9L, change: (GraphTitle) -> GraphTitle): List<BackupManga> {
        val title = store.title(ownerId)!!
        val changed = change(title)
        val stamp = mapOf("version" to JsonPrimitive(version))
        return nativeRecords(
            changed.copy(origins = changed.origins.map { origin -> origin.copy(header = origin.header?.let { JsonObject(it + stamp) }) }),
            generation,
        ).map(MergeWire::manga)
    }

    private fun rolesOf(ownerId: Long) =
        rows("SELECT source, url, role FROM merge_origin WHERE manga_id = $ownerId ORDER BY source, url").map { it.joinToString(" ") }

    private fun generationOf(ownerId: Long) = rows("SELECT generation FROM merge_journal WHERE manga_id = $ownerId").single().single()

    @Test
    fun `a source taken out on the PC is taken out here and keeps its reading`() = runBlocking {
        backup.restore(simpleBackupGroup(partChapters = listOf(BackupChapter(url = "/ch1", name = "Ch 1", read = true, bookmark = true, lastPageRead = 7))), emptyList())
        val ownerId = store.convertedOwnerIds().single()

        val records = arrived(ownerId, 4L) { title ->
            title.copy(origins = title.origins.map { if (it.key.source == 2002L) it.copy(role = Role.detached) else it })
        }
        repeat(2) {
            assertEquals(emptyList<BackupManga>(), backup.restore(records, emptyList(), isSync = true))
            assertEquals(listOf("1001 /a primary", "2002 /b detached"), rolesOf(ownerId))
            assertEquals("4", generationOf(ownerId), "both devices hold the number they agreed on")
        }
        assertEquals(
            listOf(listOf("2002", "/b", "0", "1", "1", "7")),
            rows("SELECT M.source, M.url, M.favorite, C.read, C.bookmark, C.last_page_read FROM chapters C JOIN mangas M ON M._id = C.manga_id WHERE M._id != $ownerId"),
        )
        assertEquals(listOf(Role.primary, Role.detached), store.title(ownerId)!!.origins.sortedBy { it.key.source }.map { it.role })
    }

    @Test
    fun `another main source and its settings chosen on the PC count here`() = runBlocking {
        backup.restore(simpleBackupGroup(), emptyList())
        val ownerId = store.convertedOwnerIds().single()
        val other = OriginKey(2002L, "/b")

        backup.restore(
            arrived(ownerId, 3L) { title ->
                title.copy(
                    owner = other,
                    infoOrigin = other,
                    sortMode = 1L,
                    origins = title.origins.map {
                        if (it.key == other) it.copy(role = Role.primary, priority = 0L, download = false) else it.copy(role = Role.attached, priority = 5L, update = false)
                    }.sortedBy { it.role },
                )
            },
            emptyList(),
            isSync = true,
        )

        assertEquals(listOf("1001 /a attached", "2002 /b primary"), rolesOf(ownerId))
        assertEquals(listOf(listOf("2002", "/b", "1")), rows("SELECT source, url, favorite FROM mangas WHERE _id = $ownerId"))
        assertEquals(
            listOf(listOf("5", "0", "1"), listOf("0", "1", "0")),
            rows("SELECT priority, `update`, download FROM merge_origin WHERE manga_id = $ownerId ORDER BY source"),
        )
        val title = store.title(ownerId)!!
        assertEquals(listOf(other, other, 1L), listOf(title.owner, title.infoOrigin, title.sortMode))
        assertEquals("2", rows("SELECT COUNT(*) FROM chapters WHERE manga_id = $ownerId").single().single())
    }

    @Test
    fun `an older arrangement from another device changes no source here`() = runBlocking {
        backup.restore(simpleBackupGroup(), emptyList())
        val ownerId = store.convertedOwnerIds().single()
        val old = arrived(ownerId, 2L) { title ->
            title.copy(origins = title.origins.map { if (it.key.source == 2002L) it.copy(role = Role.detached) else it })
        }
        exec("UPDATE merge_journal SET generation = 6 WHERE manga_id = ?", ownerId)

        backup.restore(old, emptyList(), isSync = true)

        assertEquals(listOf("1001 /a primary", "2002 /b attached"), rolesOf(ownerId))
        assertEquals("6", generationOf(ownerId))
    }

    @Test
    fun `a listing opened here joins the title it was added to on the PC and brings its reading`() = runBlocking {
        backup.restore(simpleBackupGroup(), emptyList())
        val ownerId = store.convertedOwnerIds().single()
        val opened = insertManga(1001L, "/c", "Opened here", favorite = false)
        insertChapter(opened, "/c/1", "Ch 1", read = true, bookmark = true, lastPageRead = 4L)

        backup.restore(
            arrived(ownerId, 2L) { title ->
                title.copy(origins = title.origins + Origin(key = OriginKey(1001L, "/c"), role = Role.attached, update = true, download = true, priority = 2L))
            },
            emptyList(),
            isSync = true,
        )

        assertEquals(listOf("1001 /a primary", "1001 /c attached", "2002 /b attached"), rolesOf(ownerId))
        assertEquals(listOf(listOf(ownerId.toString())), rows("SELECT _id FROM mangas"), "no second title with that address")
        assertEquals(listOf(listOf("1", "1", "4")), rows("SELECT read, bookmark, last_page_read FROM chapters WHERE url = '/c/1' AND manga_id = $ownerId"))
    }

    @Test
    fun `a title merged on the PC takes in what was opened here and never comes in the old form`() = runBlocking {
        backup.restore(simpleBackupGroup(), emptyList())
        val records = arrived(store.convertedOwnerIds().single(), 1L) { it.copy(wrapper = null) }
        exec("DELETE FROM mangas")
        assertEquals(emptyList<Long>(), store.convertedOwnerIds())
        val part = insertManga(2002L, "/b", "Opened here", favorite = false)
        insertChapter(part, "/ch1", "Ch 1", read = true, lastPageRead = 3L)

        assertEquals(emptyList<BackupManga>(), backup.restore(records, emptyList(), isSync = true))

        val ownerId = store.convertedOwnerIds().single()
        assertEquals(listOf(listOf(ownerId.toString(), "1001", "/a", "1")), rows("SELECT _id, source, url, favorite FROM mangas"))
        assertEquals(listOf("1001 /a primary", "2002 /b attached"), rolesOf(ownerId))
        assertEquals(
            listOf(listOf("1", "3")),
            rows("SELECT C.read, C.last_page_read FROM chapters C JOIN merge_origin O ON O._id = C.origin_id WHERE O.source = 2002"),
        )
    }

    @Test
    fun `a title with an open question still takes what a sync brings`() = runBlocking {
        backup.restore(simpleBackupGroup(), emptyList())
        val ownerId = store.convertedOwnerIds().single()

        backup.restore(
            arrived(ownerId, 1L) { it.copy(review = listOf("trackers"), state = JsonObject(it.state + ("notes" to JsonPrimitive("from the PC")))) },
            emptyList(),
            isSync = true,
        )

        assertEquals("from the PC", rows("SELECT notes FROM mangas WHERE _id = $ownerId").single().single())
        assertEquals(listOf("trackers"), store.title(ownerId)!!.review)
    }

    @Test
    fun `two merged titles with one address leave in a backup whole and come back`() = runBlocking {
        backup.restore(simpleBackupGroup(parentUrl = "/merged/one", ownerUrl = "/same", partUrl = "/p1"), emptyList())
        backup.restore(simpleBackupGroup(parentUrl = "/merged/two", ownerSource = 2002L, ownerUrl = "/same", partSource = 1001L, partUrl = "/p2"), emptyList())
        store.convertedOwnerIds().forEach { id ->
            val stored = GraphJson.decodeFromString(GraphTitle.serializer(), rows("SELECT title FROM merge_journal WHERE manga_id = $id").single().single()!!)
            exec("UPDATE merge_journal SET title = ? WHERE manga_id = ?", GraphJson.encodeToString(GraphTitle.serializer(), stored.copy(wrapper = null)), id)
        }
        insertManga(MERGED_SOURCE_ID, "/same", "Taken apart before", favorite = false)
        val before = store.convertedOwnerIds().map { id -> rolesOf(id) }.toSet()
        val mangas = allMangas()

        val file = backup.project(mangas, creator(mangas, BackupOptions()))

        exec("DELETE FROM mangas")
        exec("DELETE FROM merge_alias")
        backup.restore(file.filter { it.source != MERGED_SOURCE_ID }, emptyList())
        assertEquals(before, store.convertedOwnerIds().map { id -> rolesOf(id) }.toSet())
        assertEquals("4", rows("SELECT COUNT(*) FROM chapters WHERE origin_id IS NOT NULL").single().single())
    }

    @Test
    fun `a converted title changed here while a sync was running keeps the change`() = runBlocking {
        insertCategory("Alpha", 0)
        insertCategory("Beta", 1)
        val named = listOf(BackupCategory(name = "Alpha", order = 0), BackupCategory(name = "Beta", order = 1))
        backup.restore(simpleBackupGroup(parentCategories = listOf(0L)), named)
        val ownerId = store.convertedOwnerIds().single()
        val arrived = fromOtherDevice(ownerId, 2L) { JsonObject(it + ("notes" to JsonPrimitive("older")) + ("categories" to JsonArray(listOf(JsonPrimitive(1))))) }
        exec("UPDATE mangas SET notes = 'mine', version = 5 WHERE _id = ?", ownerId)

        backup.restore(arrived, named, isSync = true)

        assertEquals(listOf<String?>("1", "mine", "0") to listOf<String?>("Alpha"), stateOf(ownerId))
    }

    @Test
    fun `a restored file never takes a converted title out of the library`() = runBlocking {
        backup.restore(simpleBackupGroup(), emptyList())
        val ownerId = store.convertedOwnerIds().single()
        val removed = simpleBackupGroup(version = 9L).map { it.copy(favorite = false) }

        backup.restore(removed, emptyList())

        assertEquals("1", stateOf(ownerId).first.first())
    }

    @Test
    fun `one title that can not be written is named and the others are restored`() = runBlocking {
        val good = simpleBackupGroup()
        val bad = simpleBackupGroup(parentUrl = "/merged/two", ownerUrl = "/c", partUrl = "/d")
        exec("CREATE TRIGGER broken BEFORE INSERT ON merge_origin WHEN new.url = '/d' BEGIN SELECT RAISE(ABORT, 'broken'); END")
        val failed = mutableListOf<String>()

        backup.restore(bad + good, emptyList()) { title, _ -> failed += title }

        assertEquals(listOf("Merged Title"), failed)
        assertEquals(listOf(listOf("/a")), rows("SELECT url FROM mangas"), "nothing of the broken title stays behind")
    }

    @Test
    fun `finding 5 - review backup over already-converted title does not emit duplicate legacy 6969 to MangaRestorer`() = runBlocking {
        val group = simpleBackupGroup()
        assertEquals(emptyList<BackupManga>(), backup.restore(group, emptyList()))

        // Incoming backup has both parts favorite=true -> convertMerges adds review="severalFavorites"
        val reviewGroup = group.map { if (it.source == 2002L) it.copy(favorite = true) else it }
        val leftForOrdinary = backup.restore(reviewGroup, emptyList())

        assertTrue(
            leftForOrdinary.none { it.source == MERGED_SOURCE_ID || (it.source == 1001L && it.url == "/a") || (it.source == 2002L && it.url == "/b") },
            "must not hand already-converted title records to ordinary MangaRestorer, got ${leftForOrdinary.map { it.source to it.url }}",
        )
    }

    @Test
    fun `finding 5 - swapped owner, existing unconverted part, duplicate manga rows, and new origin on re-restore`() = runBlocking {
        // (a) Swapped owner: library has converted title with owner 2002 /b and attached 1001 /a
        val initial = simpleBackupGroup(ownerSource = 2002L, ownerUrl = "/b", partSource = 1001L, partUrl = "/a")
        assertEquals(emptyList<BackupManga>(), backup.restore(initial, emptyList()))
        val existingOwnerId = store.convertedOwnerIds().single()

        // Backup names 1001 /a as owner, 2002 /b as part, and adds a third origin 3003 /c with /ch1 read on 1001
        val swapped = simpleBackupGroup(
            ownerSource = 1001L,
            ownerUrl = "/a",
            partSource = 2002L,
            partUrl = "/b",
            ownerChapters = listOf(BackupChapter(url = "/ch1", name = "Ch 1", read = true)),
        ).map { m ->
            if (m.source == MERGED_SOURCE_ID) {
                m.copy(
                    mergedMangaReferences = m.mergedMangaReferences + BackupMergedMangaReference(
                        isInfoManga = false, getChapterUpdates = true, chapterSortMode = 0, chapterPriority = 2,
                        downloadChapters = true, mergeUrl = m.url, mangaUrl = "/c", mangaSourceId = 3003L,
                    ),
                )
            } else m
        } + BackupManga(source = 3003L, url = "/c", title = "Third", favorite = false, chapters = listOf(BackupChapter(url = "/ch3", name = "Ch 3")))

        // Must not crash on UNIQUE INDEX merge_origin_live_key
        assertEquals(emptyList<BackupManga>(), backup.restore(swapped, emptyList()))
        assertEquals(listOf(existingOwnerId), store.convertedOwnerIds(), "must merge into existing converted owner")
        // Origin 1001 /a got read=true and new origin 3003 /c is exported by store.title()
        assertEquals(
            listOf(listOf("1")),
            rows("SELECT C.read FROM chapters C JOIN merge_origin O ON O._id = C.origin_id WHERE C.manga_id = $existingOwnerId AND O.source = 1001 AND C.url = '/ch1'"),
        )
        assertTrue(
            store.title(existingOwnerId)!!.origins.any { it.key == OriginKey(3003L, "/c") },
            "new origin added on re-restore must be included in future backups",
        )

        // (b) A listing opened here before is taken in, not kept beside the title a second time
        insertManga(4004L, "/existing-part", "Existing Part", favorite = false)
        val groupWithExistingPart = simpleBackupGroup(
            parentUrl = "/m-part",
            ownerSource = 5005L,
            ownerUrl = "/new-owner",
            partSource = 4004L,
            partUrl = "/existing-part",
        )
        assertEquals(emptyList<BackupManga>(), backup.restore(groupWithExistingPart, emptyList()))
        val joined = rows("SELECT _id FROM mangas WHERE source = 5005 AND url = '/new-owner'").single().single()!!.toLong()
        assertEquals(listOf("4004 /existing-part attached", "5005 /new-owner primary"), rolesOf(joined))
        assertTrue(rows("SELECT _id FROM mangas WHERE source = 4004").isEmpty(), "one entry, not two")

        // (c) Duplicate (source, url) rows in mangas must not throw IllegalStateException
        insertManga(6006L, "/dup", "Dup 1")
        insertManga(6006L, "/dup", "Dup 2")
        val dupGroup = simpleBackupGroup(parentUrl = "/m-dup", ownerSource = 6006L, ownerUrl = "/dup", partSource = 7007L, partUrl = "/p-dup")
        assertEquals(emptyList<BackupManga>(), backup.restore(dupGroup, emptyList()))
        val dupOwner = rows("SELECT manga_id FROM merge_origin WHERE source = 6006").single().single()!!.toLong()
        assertEquals(listOf("6006 /dup primary", "7007 /p-dup attached"), rolesOf(dupOwner))
    }

    // ---- Finding 6 ---------------------------------------------------------------------------------

    @Test
    fun `finding 6 - convert and backup succeed on merged title exceeding SQLite variable limit`() = runBlocking {
        // Android SQLite caps bound parameters per statement at SQLITE_MAX_VARIABLE_NUMBER = 999 (unlike desktop sqlite-jdbc).
        val androidCappedDriver = object : SqlDriver by sqlite {
            override fun execute(identifier: Int?, sql: String, parameters: Int, binders: (SqlPreparedStatement.() -> Unit)?): QueryResult<Long> {
                check(parameters <= 999) { "too many SQL variables ($parameters > 999)" }
                return sqlite.execute(identifier, sql, parameters, binders)
            }
            override fun <R> executeQuery(identifier: Int?, sql: String, mapper: (SqlCursor) -> QueryResult<R>, parameters: Int, binders: (SqlPreparedStatement.() -> Unit)?): QueryResult<R> {
                check(parameters <= 999) { "too many SQL variables ($parameters > 999)" }
                return sqlite.executeQuery(identifier, sql, mapper, parameters, binders)
            }
        }
        val cappedDb = Database(
            androidCappedDriver,
            Chapters.Adapter(MemoColumnAdapter),
            History.Adapter(DateColumnAdapter),
            Mangas.Adapter(StringListColumnAdapter, UpdateStrategyColumnAdapter, MemoColumnAdapter),
        )
        val cappedHandler = AndroidDatabaseHandler(cappedDb, androidCappedDriver, Dispatchers.IO)
        val cappedCategories = GetCategories(CategoryRepositoryImpl(cappedHandler))
        val cappedMetadata = GetFlatMetadataById(MangaMetadataRepositoryImpl(cappedHandler))
        val cappedCreator = MangaBackupCreator(cappedHandler, cappedCategories, Injekt.get(), Injekt.get(), cappedMetadata)
        val cappedStore = MergeStore(
            handler = cappedHandler,
            creator = cappedCreator,
            getCategories = cappedCategories,
            setCustomMangaInfo = SetCustomMangaInfo(mockk(relaxed = true)),
            folders = FolderTokens { source, title -> "src-$source" to "dir-$title" },
            covers = MergeCovers(::cover),
        )
        val cappedBackup = MergeBackup(handler = cappedHandler, store = cappedStore, getCategories = cappedCategories)

        val ownerId = insertManga(1001L, "/long-a", "Long A", favorite = true)
        val partId = insertManga(2002L, "/long-b", "Long B", favorite = false)
        val parentId = insertManga(MERGED_SOURCE_ID, "/long-m", "Long Merged", favorite = true)
        insertMerged(parentId, "/long-m", ownerId, 1001L, "/long-a", infoManga = true, priority = 0)
        insertMerged(parentId, "/long-m", partId, 2002L, "/long-b", infoManga = false, priority = 1)
        insertMerged(parentId, "/long-m", null, MERGED_SOURCE_ID, "/long-m", infoManga = false, priority = -1)
        handler.await(inTransaction = true) {
            for (i in 0 until 600) {
                exec("INSERT INTO chapters(manga_id, url, name, read, bookmark, last_page_read, chapter_number, source_order, date_fetch, date_upload, last_modified_at, version, memo) VALUES (?, ?, ?, 1, 0, 0, ?, ?, 1, 1, 1, 1, '{}')", ownerId, "/a/$i", "A $i", i.toDouble(), i.toLong())
                exec("INSERT INTO chapters(manga_id, url, name, read, bookmark, last_page_read, chapter_number, source_order, date_fetch, date_upload, last_modified_at, version, memo) VALUES (?, ?, ?, 0, 0, 0, ?, ?, 1, 1, 1, 1, '{}')", partId, "/b/$i", "B $i", i.toDouble(), i.toLong())
            }
            exec("INSERT INTO history(chapter_id, last_read, time_read) SELECT _id, 1700000000000, 1000 FROM chapters WHERE manga_id = $ownerId LIMIT 10")
            exec("INSERT INTO tsuzuki_page_totals(chapter_id, total_pages) SELECT _id, 20 FROM chapters WHERE manga_id = $ownerId LIMIT 10")
        }

        val res = cappedStore.convert(parentId, receipt())
        assertTrue(res is Conversion.Converted, "1200-chapter title must convert cleanly under 999-var limit, got $res")
        val mangas = allMangas()
        val projected = cappedBackup.project(mangas, cappedCreator(mangas, BackupOptions()))
        assertEquals(1200, projected.sumOf { it.chapters.size })
    }

    // ---- Finding 7 ---------------------------------------------------------------------------------

    @Test
    fun `finding 7 - reused rowids and swapped ids do not cause false AlreadyDone, UNIQUE crashes, or cover and custom info leaks`() = runBlocking {
        // Title A: owner=1, part=2, parent=3
        val ownerA = insertManga(1001L, "/a1", "A1", favorite = true, id = 1L)
        val partA = insertManga(2002L, "/a2", "A2", favorite = false, id = 2L)
        val parentA = insertManga(MERGED_SOURCE_ID, "/am", "AM", favorite = true, id = 3L)
        insertMerged(parentA, "/am", ownerA, 1001L, "/a1", infoManga = true, priority = 0)
        insertMerged(parentA, "/am", partA, 2002L, "/a2", infoManga = false, priority = 1)
        insertMerged(parentA, "/am", null, MERGED_SOURCE_ID, "/am", infoManga = false, priority = -1)
        insertChapter(ownerA, "/c1", "Ch 1")
        cover(parentA).writeText("title-A-cover")
        custom[parentA] = CustomMangaInfo(id = parentA, title = "Title A Custom")

        assertTrue(store.convert(parentA, receipt()) is Conversion.Converted)
        store.finishWork(ownerA)

        // Deleted parent id=3 must NOT keep Title A's cover file or custom info
        assertFalse(cover(parentA).exists(), "cover-$parentA must be removed after moving to owner")
        assertNull(custom[parentA], "custom info for deleted parent $parentA must be cleared")

        // Title B reuses deleted rowids 2 (part) and 3 (parent)
        val ownerB = insertManga(1001L, "/b1", "B1", favorite = true, id = 4L)
        val partB = insertManga(2002L, "/b2", "B2", favorite = false, id = 2L)
        val parentB = insertManga(MERGED_SOURCE_ID, "/bm", "BM", favorite = true, id = 3L)
        insertMerged(parentB, "/bm", ownerB, 1001L, "/b1", infoManga = true, priority = 0)
        insertMerged(parentB, "/bm", partB, 2002L, "/b2", infoManga = false, priority = 1)
        insertMerged(parentB, "/bm", null, MERGED_SOURCE_ID, "/bm", infoManga = false, priority = -1)
        insertChapter(ownerB, "/c1", "Ch 1")

        val resultB = store.convert(parentB, receipt())
        assertTrue(resultB is Conversion.Converted, "Title B reusing deleted ids 2 & 3 must convert, not return AlreadyDone or crash: $resultB")

        // Delete Title A and re-add Title A with swapped part IDs (10 and 11 swapped after a prior delete)
        exec("DELETE FROM mangas WHERE _id = ?", ownerA)
        val newPartA1 = insertManga(1001L, "/a1", "A1", favorite = true, id = 20L)
        val newPartA2 = insertManga(2002L, "/a2", "A2", favorite = false, id = 1L) // previously ownerA's legacy_manga_id!
        val newParentA = insertManga(MERGED_SOURCE_ID, "/am", "AM", favorite = true, id = 21L)
        insertMerged(newParentA, "/am", newPartA1, 1001L, "/a1", infoManga = true, priority = 0)
        insertMerged(newParentA, "/am", newPartA2, 2002L, "/a2", infoManga = false, priority = 1)
        insertMerged(newParentA, "/am", null, MERGED_SOURCE_ID, "/am", infoManga = false, priority = -1)
        val resultA2 = store.convert(newParentA, receipt())
        assertTrue(resultA2 is Conversion.Converted, "re-added Title A with swapped part IDs must convert cleanly: $resultA2")
    }

    // ---- Finding 8 ---------------------------------------------------------------------------------

    @Test
    fun `finding 8 - restore drains customInfo outbox immediately, never overwrites later edits, and cover back is crash-safe`() = runBlocking {
        // (a) Restored merged title with customTitle must have customInfo applied immediately
        val withCustom = simpleBackupGroup(customTitle = "Restored Custom")
        assertEquals(emptyList<BackupManga>(), backup.restore(withCustom, emptyList()))
        val owner1 = store.convertedOwnerIds().single()
        assertEquals("Restored Custom", custom[owner1]?.title, "customTitle must be visible right after restore")
        assertEquals(emptyList<Any>(), rows("SELECT * FROM merge_outbox WHERE manga_id = $owner1 AND done = 0"))

        // (b) Restored merged title without customTitle: reader edits custom info later, finishOpenWork must not wipe it
        val withoutCustom = simpleBackupGroup(parentUrl = "/m2", ownerUrl = "/a2", partUrl = "/b2", customTitle = null)
        assertEquals(emptyList<BackupManga>(), backup.restore(withoutCustom, emptyList()))
        val owner2 = rows("SELECT _id FROM mangas WHERE source = 1001 AND url = '/a2'").single().single()!!.toLong()
        custom[owner2] = CustomMangaInfo(id = owner2, title = "Reader Edited Later")
        store.finishOpenWork()
        assertEquals("Reader Edited Later", custom[owner2]?.title, "finishOpenWork must not wipe later user edits")

        // (c) MergeCovers.back() crash-safety when owner originally had no cover (kept is 0-byte file):
        // Simulate crash right after moving/copying cover to parent (or verify back() deletes own before kept is gone, without deleting parent on retry)
        val covers = MergeCovers(::cover)
        val pId = 900L
        val oId = 901L
        cover(pId).writeText("merged-cover")
        covers.toOwner(pId, oId)
        assertEquals("merged-cover", cover(oId).readText())
        // Now run back() and then simulate a retry where kept still existed after own was moved to parent
        covers.back(pId, oId)
        assertEquals("merged-cover", cover(pId).readText())
        assertFalse(cover(oId).exists())
        // Simulate retry after crash between moving own->chosen and deleting kept (kept still exists, own gone, chosen exists)
        File(dir, "cover-$oId.unmerged").createNewFile()
        covers.back(pId, oId)
        assertTrue(cover(pId).exists(), "retrying back() after crash must not delete the parent's restored cover")
        assertEquals("merged-cover", cover(pId).readText())
        assertFalse(cover(oId).exists(), "owner must not keep the merged cover")
    }

    // ---- Finding 9 ---------------------------------------------------------------------------------

    @Test
    fun `finding 9 - remembered owner choice survives revert, re-conversion, and restore without manifest`() = runBlocking {
        // Initially ownerA is favorite=true, partB is favorite=false with lower priority (-1 vs 1) -> O2 picks ownerA
        val ownerA = insertManga(1001L, "/a", "A", favorite = true)
        val partB = insertManga(2002L, "/b", "B", favorite = false)
        val parentId = insertManga(MERGED_SOURCE_ID, "/m", "Merged", favorite = true)
        insertMerged(parentId, "/m", ownerA, 1001L, "/a", infoManga = false, priority = 1)
        insertMerged(parentId, "/m", partB, 2002L, "/b", infoManga = false, priority = -1)
        insertMerged(parentId, "/m", null, MERGED_SOURCE_ID, "/m", infoManga = false, priority = -1)

        val first = store.convert(parentId, receipt())
        assertTrue(first is Conversion.Converted && first.ownerId == ownerA, "first convert should pick A: $first")
        assertTrue(store.revert(ownerA))

        // Now neither part is favorite: without remembered O1, O5 would pick B (lower priority) AND refuse with review:weakOwner!
        exec("UPDATE mangas SET favorite = 0 WHERE _id IN (?, ?)", ownerA, partB)
        val second = store.convert(parentId, receipt())
        assertTrue(second is Conversion.Converted && second.ownerId == ownerA, "re-convert must remember owner A via O1, got $second")
        assertTrue(store.revert(ownerA))

        // Restore a manifest-stripped backup (old app stripped manifest per M10) when merge_alias remembers owner A:
        // delete the old rows (keeping ownerA in mangas or restoring into another db? keep ownerA row or check MergeBackup uses owners map)
        // Wait: to let MergeBackup.restore write fresh, delete parent and partB, keep merge_alias (which points to ownerA);
        // Actually if ownerA is still unconverted in mangas, restore returns it to ordinary restore; instead check convertMerges via MergeBackup.restore on a backup without manifest where ownerA is NOT in mangas vs in mangas:
        // Let's test MergeBackup.restore when the library has no rows for this group except the remembered owner alias -> Wait: if ownerA is still in mangas, MergeBackup routes unconverted group to ordinary restore.
        // Instead, test a second remembered group where ownerA was converted, reverted, and its rows were cleaned up (alias remains) OR check that MergeBackup passes remembered owners:
        val secondConverted = store.convert(parentId, receipt())
        assertTrue(secondConverted is Conversion.Converted && secondConverted.ownerId == ownerA)
        // Re-restore manifest-stripped backup with neither favorite (would be review:weakOwner without remembered O1!)
        val stripped = listOf(
            BackupManga(source = 1001L, url = "/a", title = "A", favorite = false, chapters = listOf(BackupChapter(url = "/new", name = "New", read = true))),
            BackupManga(source = 2002L, url = "/b", title = "B", favorite = false),
            BackupManga(
                source = MERGED_SOURCE_ID,
                url = "/m",
                title = "Merged",
                favorite = true,
                mergedMangaReferences = listOf(
                    BackupMergedMangaReference(isInfoManga = false, getChapterUpdates = false, chapterSortMode = 0, chapterPriority = -1, downloadChapters = false, mergeUrl = "/m", mangaUrl = "/m", mangaSourceId = MERGED_SOURCE_ID),
                    BackupMergedMangaReference(isInfoManga = false, getChapterUpdates = true, chapterSortMode = 0, chapterPriority = 1, downloadChapters = true, mergeUrl = "/m", mangaUrl = "/a", mangaSourceId = 1001L),
                    BackupMergedMangaReference(isInfoManga = false, getChapterUpdates = true, chapterSortMode = 0, chapterPriority = -1, downloadChapters = true, mergeUrl = "/m", mangaUrl = "/b", mangaSourceId = 2002L),
                ),
            ),
        )
        assertEquals(emptyList<BackupManga>(), backup.restore(stripped, emptyList()))
        assertEquals(
            listOf(listOf("1")),
            rows("SELECT C.read FROM chapters C JOIN merge_origin O ON O._id = C.origin_id WHERE C.manga_id = $ownerA AND O.source = 1001 AND C.url = '/new'"),
        )
    }

    // ---- Finding 10 --------------------------------------------------------------------------------

    @Test
    fun `a manual read edit advances a converted release once but never the title counter`() = runBlocking {
        insertCategory("Cat1", 1L)
        insertCategory("Cat2", 2L)
        val cats = listOf(BackupCategory(name = "Cat1", order = 1L), BackupCategory(name = "Cat2", order = 2L))
        val chTime = 1700000123L
        val group = simpleBackupGroup(
            parentCategories = listOf(1L, 2L),
            ownerChapters = listOf(BackupChapter(url = "/ch1", name = "Ch 1", read = false, lastModifiedAt = chTime, version = 3L)),
            version = 5L,
        )
        assertEquals(emptyList<BackupManga>(), backup.restore(group, cats))
        val ownerId = store.convertedOwnerIds().single()
        assertEquals(listOf(listOf("5", "0")), rows("SELECT version, is_syncing FROM mangas WHERE _id = $ownerId"), "category inserts must not inflate mangas.version")

        // Re-restore with chapter marked read and a specific historical lastModifiedAt
        val chTime2 = 1700000456L
        val updated = simpleBackupGroup(
            parentCategories = listOf(1L, 2L),
            ownerChapters = listOf(BackupChapter(url = "/ch1", name = "Ch 1", read = true, lastModifiedAt = chTime2, version = 4L)),
            version = 5L,
        )
        val before = System.currentTimeMillis() / 1000
        assertEquals(emptyList<BackupManga>(), backup.restore(updated, cats))
        fun released() = rows(
            "SELECT C.last_modified_at, C.version, C.is_syncing, C.read FROM chapters C JOIN merge_origin O ON O._id = C.origin_id WHERE C.manga_id = $ownerId AND O.source = 1001 AND C.url = '/ch1'",
        ).single()
        val first = released()
        assertEquals(listOf("5", "0", "1"), first.drop(1))
        assertTrue(first[0]!!.toLong() in before..(System.currentTimeMillis() / 1000))
        assertEquals(emptyList<BackupManga>(), backup.restore(updated, cats))
        assertEquals(first, released(), "replaying the same file does not count as another edit")
        assertEquals(emptyList<BackupManga>(), backup.restore(group, cats, isSync = true))
        assertEquals(first, released(), "the earlier PC copy cannot undo the import or move its stamp backwards")
        assertEquals(listOf(listOf("5", "0")), rows("SELECT version, is_syncing FROM mangas WHERE _id = $ownerId"), "re-restore must not inflate mangas.version")
    }

    @Test
    fun `a converted child counts file page and bookmark edits separately but adopts a newer sync stamp exactly`() = runBlocking {
        val pc = BackupChapter(url = "/ch1", name = "Ch 1", lastModifiedAt = 123L, version = 8L)
        assertEquals(emptyList<BackupManga>(), backup.restore(simpleBackupGroup(partChapters = listOf(pc)), emptyList()))
        val owner = store.convertedOwnerIds().single()
        val child = db.merge_storeQueries.originByKey(owner, 2002L, "/b").executeAsOne()._id
        fun row() = db.merge_storeQueries.chapterByOrigin(child, pc.url).executeAsOne()
        suspend fun apply(chapter: BackupChapter, sync: Boolean = false) {
            val delta = BackupManga(source = 2002L, url = "/b", title = "Part Title", favorite = false, chapters = listOf(chapter))
            assertEquals(emptyList<BackupManga>(), backup.restore(listOf(delta), emptyList(), isSync = sync))
        }

        val fromFile = pc.copy(version = 1, lastModifiedAt = 0, lastPageRead = 21)
        apply(fromFile)
        assertEquals(9L, row().version)
        apply(fromFile.copy(bookmark = true))
        val marked = row()
        assertEquals(10L, marked.version)
        assertTrue(marked.bookmark)
        assertEquals(21L, marked.last_page_read)
        apply(fromFile.copy(bookmark = true))
        assertEquals(marked, row())
        apply(pc.copy(version = 11, lastModifiedAt = 456, lastPageRead = 2), sync = true)
        val synced = row()
        assertEquals(11L, synced.version)
        assertEquals(456L, synced.last_modified_at)
        assertFalse(synced.bookmark)
        assertEquals(2L, synced.last_page_read)
    }

    // ---- Finding 11 --------------------------------------------------------------------------------

    @Test
    fun `finding 11 - unresolved merged rows resolve parts, detect shared parts, and detect nested parents`() = runBlocking {
        // (a) Unresolved part: merged.manga_id IS NULL while mangas has (2002, '/b') with a read chapter
        val owner1 = insertManga(1001L, "/a1", "A1", favorite = true)
        val part1 = insertManga(2002L, "/b1", "B1", favorite = false)
        val parent1 = insertManga(MERGED_SOURCE_ID, "/m1", "M1", favorite = true)
        insertChapter(part1, "/read-ch", "Read Ch", read = true)
        insertMerged(parent1, "/m1", owner1, 1001L, "/a1", infoManga = true, priority = 0)
        insertMerged(parent1, "/m1", null, 2002L, "/b1", infoManga = false, priority = 1) // manga_id IS NULL!
        insertMerged(parent1, "/m1", null, MERGED_SOURCE_ID, "/m1", infoManga = false, priority = -1)

        val res1 = store.convert(parent1, receipt())
        assertTrue(res1 is Conversion.Converted, "unresolved part must convert cleanly: $res1")
        assertTrue(rows("SELECT _id FROM mangas WHERE _id = $part1").isEmpty(), "resolved part row must be retired, not stranded")
        assertEquals(
            listOf(listOf("1")),
            rows("SELECT C.read FROM chapters C JOIN merge_origin O ON O._id = C.origin_id WHERE C.manga_id = $owner1 AND O.source = 2002 AND C.url = '/read-ch'"),
            "chapters of unresolved part must move onto owner",
        )

        // (b) Unresolved shared part: P3 points to P2's part by (source, url) with manga_id = NULL -> P2 must refuse with quarantine:sharedPart
        val owner2 = insertManga(1001L, "/a2", "A2", favorite = true)
        val sharedPart = insertManga(2002L, "/shared", "Shared", favorite = false)
        val parent2 = insertManga(MERGED_SOURCE_ID, "/m2", "M2", favorite = true)
        val parent3 = insertManga(MERGED_SOURCE_ID, "/m3", "M3", favorite = true)
        insertMerged(parent2, "/m2", owner2, 1001L, "/a2", infoManga = true, priority = 0)
        insertMerged(parent2, "/m2", sharedPart, 2002L, "/shared", infoManga = false, priority = 1)
        insertMerged(parent3, "/m3", null, 2002L, "/shared", infoManga = false, priority = 0) // manga_id IS NULL!

        val res2 = store.convert(parent2, receipt())
        assertTrue(res2 is Conversion.Refused && res2.reason.contains("sharedPart"), "unresolved sharedPart must be refused, got $res2")

        // (c) Unresolved nested parent: P4 has edge (6969, '/m5') with manga_id = NULL while P5 exists at (6969, '/m5') -> quarantine:nestedParent
        val owner4 = insertManga(1001L, "/a4", "A4", favorite = true)
        val owner5 = insertManga(1001L, "/other", "Other", favorite = true)
        val parent4 = insertManga(MERGED_SOURCE_ID, "/m4", "M4", favorite = true)
        val parent5 = insertManga(MERGED_SOURCE_ID, "/m5", "M5", favorite = true)
        insertMerged(parent4, "/m4", owner4, 1001L, "/a4", infoManga = true, priority = 0)
        insertMerged(parent4, "/m4", null, MERGED_SOURCE_ID, "/m5", infoManga = false, priority = 1) // manga_id IS NULL!
        insertMerged(parent5, "/m5", owner5, 1001L, "/other", infoManga = true, priority = 0)

        val res4 = store.convert(parent4, receipt())
        assertTrue(res4 is Conversion.Refused && res4.reason.contains("nestedParent"), "unresolved nestedParent must be refused, got $res4")
    }

    // ---- Finding 12 --------------------------------------------------------------------------------

    @Test
    fun `finding 12 - deleting or updating merge_origin while chapters reference it is blocked, while deleting manga still works`() = runBlocking {
        val group = simpleBackupGroup()
        assertEquals(emptyList<BackupManga>(), backup.restore(group, emptyList()))
        val ownerId = store.convertedOwnerIds().single()
        val otherMangaId = insertManga(3003L, "/other", "Other")
        val originId = rows("SELECT _id FROM merge_origin WHERE manga_id = $ownerId AND source = 1001").single().single()!!.toLong()

        assertThrows(Exception::class.java) {
            exec("DELETE FROM merge_origin WHERE _id = ?", originId)
        }
        assertThrows(Exception::class.java) {
            exec("UPDATE merge_origin SET _id = ? WHERE _id = ?", originId + 100, originId)
        }
        assertThrows(Exception::class.java) {
            exec("UPDATE merge_origin SET manga_id = ? WHERE _id = ?", otherMangaId, originId)
        }

        // Deleting the owning manga row itself must still cascade cleanly
        exec("DELETE FROM mangas WHERE _id = ?", ownerId)
        assertEquals(emptyList<Any>(), rows("SELECT * FROM merge_origin WHERE manga_id = $ownerId"))
        assertEquals(emptyList<Any>(), rows("SELECT * FROM chapters WHERE manga_id = $ownerId"))
    }

    // ---- Finding 13 --------------------------------------------------------------------------------

    @Test
    fun `finding 13 - restore populates folder tokens, handles non-JSON memos, preserves detached alias, and converts empty chapter URL`() = runBlocking {
        // (a) Download folder tokens populated on restore
        val group = simpleBackupGroup()
        assertEquals(emptyList<BackupManga>(), backup.restore(group, emptyList()))
        val ownerId = store.convertedOwnerIds().single()
        val dirs = rows("SELECT source, source_dir, title_dir FROM merge_origin WHERE manga_id = $ownerId ORDER BY source")
        assertEquals(
            listOf(listOf("1001", "src-1001", "dir-Owner Title"), listOf("2002", "src-2002", "dir-Part Title")),
            dirs,
            "restore must populate download folder tokens when source and title are known",
        )

        // (b) Non-JSON-object memo on manga and chapter does not crash restore and round-trips in backup
        val plainMemoGroup = simpleBackupGroup(
            parentUrl = "/m-memo",
            ownerUrl = "/a-memo",
            partUrl = "/b-memo",
            ownerChapters = listOf(BackupChapter(url = "/ch1", name = "Ch 1", memo = "plain-chapter-memo".toByteArray())),
        ).map { if (it.source == 1001L) it.copy(memo = "plain-manga-memo".toByteArray()) else it }
        assertEquals(emptyList<BackupManga>(), backup.restore(plainMemoGroup, emptyList()))
        val memoOwnerId = rows("SELECT _id FROM mangas WHERE source = 1001 AND url = '/a-memo'").single().single()!!.toLong()
        assertNotNull(store.title(memoOwnerId))

        // (c) Detached origin is written with state='detached' in merge_alias and never hijacks another title's live alias
        val detachedGraphTitle = GraphTitle(
            owner = OriginKey(1001L, "/det-owner"),
            state = JsonObject(mapOf("favorite" to JsonPrimitive(true), "title" to JsonPrimitive("Det"))),
            infoOrigin = OriginKey(1001L, "/det-owner"),
            origins = listOf(
                Origin(key = OriginKey(1001L, "/det-owner"), role = Role.primary, update = true, download = true, header = JsonObject(mapOf("source" to JsonPrimitive(1001L), "url" to JsonPrimitive("/det-owner"), "title" to JsonPrimitive("Det")))),
                Origin(key = OriginKey(2002L, "/det-part"), role = Role.attached, update = true, download = true, priority = 1, header = JsonObject(mapOf("source" to JsonPrimitive(2002L), "url" to JsonPrimitive("/det-part"), "title" to JsonPrimitive("P")))),
                Origin(key = OriginKey(2002L, "/b"), role = Role.detached, update = false, download = false, priority = 2, header = JsonObject(mapOf("source" to JsonPrimitive(2002L), "url" to JsonPrimitive("/b"), "title" to JsonPrimitive("Old")))),
            ),
        )
        val detRecords = projectMerges(MergeGraph(titles = listOf(detachedGraphTitle))).backup.items("backupManga").map(::recordOf)
        assertEquals(emptyList<BackupManga>(), backup.restore(detRecords, emptyList()))
        // Alias for (2002, '/b') was already owned by ownerId (attached), so the detached origin in another title must NOT hijack it!
        assertEquals(
            listOf(listOf(ownerId.toString(), MergeStore.ATTACHED)),
            rows("SELECT manga_id, state FROM merge_alias WHERE source = 2002 AND url = '/b'"),
            "detached origin must not overwrite another title's live alias",
        )
        // And a fresh detached origin not owned elsewhere must have state='detached'
        val detGraph2 = detachedGraphTitle.copy(
            owner = OriginKey(1001L, "/det-owner-2"),
            infoOrigin = OriginKey(1001L, "/det-owner-2"),
            origins = listOf(
                Origin(key = OriginKey(1001L, "/det-owner-2"), role = Role.primary, update = true, download = true, header = JsonObject(mapOf("source" to JsonPrimitive(1001L), "url" to JsonPrimitive("/det-owner-2"), "title" to JsonPrimitive("Det2")))),
                Origin(key = OriginKey(2002L, "/det-part-2"), role = Role.attached, update = true, download = true, priority = 1, header = JsonObject(mapOf("source" to JsonPrimitive(2002L), "url" to JsonPrimitive("/det-part-2"), "title" to JsonPrimitive("P2")))),
                Origin(key = OriginKey(9999L, "/gone"), role = Role.detached, update = false, download = false, priority = 2, header = JsonObject(mapOf("source" to JsonPrimitive(9999L), "url" to JsonPrimitive("/gone"), "title" to JsonPrimitive("Gone")))),
            ),
        )
        val detRecords2 = projectMerges(MergeGraph(titles = listOf(detGraph2))).backup.items("backupManga").map(::recordOf)
        assertEquals(emptyList<BackupManga>(), backup.restore(detRecords2, emptyList()))
        assertEquals(
            listOf(listOf("detached")),
            rows("SELECT state FROM merge_alias WHERE source = 9999 AND url = '/gone'"),
            "detached origin alias must have state='detached'",
        )

        // (d) Empty chapter URL must not refuse conversion
        val emptyUrlOwner = insertManga(1001L, "/empty-a", "EA", favorite = true)
        val emptyUrlPart = insertManga(2002L, "/empty-b", "EB", favorite = false)
        val emptyUrlParent = insertManga(MERGED_SOURCE_ID, "/empty-m", "EM", favorite = true)
        insertMerged(emptyUrlParent, "/empty-m", emptyUrlOwner, 1001L, "/empty-a", infoManga = true, priority = 0)
        insertMerged(emptyUrlParent, "/empty-m", emptyUrlPart, 2002L, "/empty-b", infoManga = false, priority = 1)
        insertMerged(emptyUrlParent, "/empty-m", null, MERGED_SOURCE_ID, "/empty-m", infoManga = false, priority = -1)
        insertChapter(emptyUrlOwner, "", "Empty URL Chapter")
        val emptyRes = store.convert(emptyUrlParent, receipt())
        assertTrue(emptyRes is Conversion.Converted, "chapter with empty URL must convert cleanly, got $emptyRes")
    }
}
