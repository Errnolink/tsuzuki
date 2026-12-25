package dev.errnolink.tsuzuki.data.merge.store

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.JdbcCursor
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import dev.errnolink.tsuzuki.extension.MutableTestPreferenceStore
import eu.kanade.tachiyomi.data.backup.create.creators.MangaBackupCreator
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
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
import tachiyomi.data.manga.MangaMetadataRepositoryImpl
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetFlatMetadataById
import tachiyomi.domain.manga.interactor.SetCustomMangaInfo
import tachiyomi.domain.manga.model.CustomMangaInfo
import tachiyomi.domain.manga.repository.CustomMangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.data.manga.MergeOriginRepositoryImpl
import tachiyomi.domain.merge.MergeUseSwitch
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.io.File
import java.util.Properties
import kotlin.system.measureTimeMillis
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.io.TempDir

/**
 * The conversion of one merged title on a real SQLite database with foreign keys on. The rows are written and read
 * here with plain SQL, apart from the store, so that the check is not the store's own word.
 */
class MergeStoreTest {

    private val previousInjekt = Injekt
    private val custom = mutableMapOf<Long, CustomMangaInfo>()
    private val setCustom = mutableListOf<CustomMangaInfo>()

    @TempDir
    lateinit var dir: File
    private lateinit var sqlite: JdbcSqliteDriver
    private lateinit var db: Database
    private lateinit var handler: AndroidDatabaseHandler
    private lateinit var store: MergeStore

    private val folder = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "docs/neko-merge/fixtures") }.first { it.isDirectory }

    @BeforeEach
    fun setUp() {
        Injekt = InjektScope(DefaultRegistrar())
        val customManga = mockk<CustomMangaRepository>()
        every { customManga.get(any()) } answers { custom[firstArg()] }
        every { customManga.set(any()) } answers { setCustom += firstArg<CustomMangaInfo>(); custom[firstArg<CustomMangaInfo>().id] = firstArg() }
        Injekt.addSingleton(GetCustomMangaInfo(customManga))
        Injekt.addSingleton<PreferenceStore>(MutableTestPreferenceStore())
        Injekt.addSingleton(LibraryPreferences(MutableTestPreferenceStore()))
        Injekt.addSingleton<SourceManager>(
            mockk {
                every { isInitialized } returns kotlinx.coroutines.flow.MutableStateFlow(true)
                every { getAll() } returns emptyList()
                every { getStubSources() } returns emptyList()
                every { this@mockk.get(any()) } returns null
            },
        )
        sqlite = JdbcSqliteDriver(
            "jdbc:sqlite:${File(dir, "merge.db").absolutePath}",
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
        val categories = GetCategories(CategoryRepositoryImpl(handler))
        val metadata = GetFlatMetadataById(MangaMetadataRepositoryImpl(handler))
        val customInfo = Injekt.get<GetCustomMangaInfo>()
        val creator = MangaBackupCreator(handler, categories, Injekt.get(), customInfo, metadata)
        store = MergeStore(
            handler = handler,
            creator = creator,
            getCategories = categories,
            setCustomMangaInfo = SetCustomMangaInfo(customManga),
            folders = FolderTokens { source, title -> "src-$source" to "dir-$title" },
            covers = MergeCovers(::cover),
        )
    }

    @AfterEach
    fun tearDown() {
        sqlite.close()
        Injekt = previousInjekt
    }

    /** An empty database again, for a test that runs several cases. */
    private fun fresh() {
        tearDown()
        dir.listFiles()!!.forEach { it.delete() }
        setUp()
    }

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

    // ---- the old shape, written with plain SQL -------------------------------------------------------------

    private fun JsonObject.number(name: String) = this[name] as? kotlinx.serialization.json.JsonPrimitive
    private fun JsonObject.strings(name: String) = (this[name] as? kotlinx.serialization.json.JsonArray).orEmpty()
        .map { (it as kotlinx.serialization.json.JsonPrimitive).content }
    private fun JsonObject.num(name: String) = this[name]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.longOrNull } ?: 0L
    private fun JsonObject.str(name: String) = this[name]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { p -> p.isString }?.content }
    private fun JsonObject.list(name: String) = this[name]?.let { it as? kotlinx.serialization.json.JsonArray }?.map { it as JsonObject }.orEmpty()
    private fun JsonObject.bool(name: String) = this[name]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.booleanOrNull } ?: false

    private fun categories(vararg names: String) {
        names.forEachIndexed { index, name -> exec("INSERT INTO categories(name, sort, flags, manga_order, hidden) VALUES (?, ?, 0, '', 0)", name, index.toLong()) }
    }

    /** The memo column holds an object and nothing else; other text has no place in a library. */
    private fun column(memo: String?): String = memo?.let { runCatching { (Json.parseToJsonElement(it) as JsonObject).toString() }.getOrNull() } ?: "{}"

    /** Writes the old backup of a case into the database as an old app would have it. */
    private fun load(legacy: JsonObject): Map<String, Long> {
        val records = legacy.list("backupManga")
        val ids = HashMap<String, Long>()
        records.forEach { record ->
            val memo = column(record.str("memo"))
            exec(
                "INSERT INTO mangas(source, url, artist, author, description, genre, title, status, thumbnail_url, favorite, date_added, " +
                    "initialized, viewer, chapter_flags, cover_last_modified, update_strategy, last_modified_at, favorite_modified_at, " +
                    "version, notes, memo) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?)",
                record.num("source"), record.str("url")!!, record.str("artist"), record.str("author"), record.str("description"),
                record.strings("genre").joinToString(", "), record.str("title") ?: "", record.num("status"),
                record.str("thumbnailUrl"), record.number("favorite")?.booleanOrNull ?: true, // C2: a record without the field is a favourite
                record.num("dateAdded"), record.bool("initialized"), record.num("viewer_flags").takeIf { it != 0L } ?: record.num("viewer"),
                record.num("chapterFlags"), record.num("updateStrategy"), record.num("lastModifiedAt"), record.num("favoriteModifiedAt"),
                record.num("version"), record.str("notes") ?: "", memo,
            )
            // Outside a transaction every statement may have a connection of its own.
            val id = rows("SELECT MAX(_id) FROM mangas").single().single()!!.toLong()
            ids[record.num("source").toString() + "|" + record.str("url")] = id
            record.list("chapters").forEach { chapter ->
                exec(
                    "INSERT INTO chapters(manga_id, url, name, scanlator, read, bookmark, last_page_read, chapter_number, source_order, " +
                        "date_fetch, date_upload, last_modified_at, version, memo) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    id, chapter.str("url")!!, chapter.str("name") ?: "", chapter.str("scanlator"), chapter.bool("read"), chapter.bool("bookmark"),
                    chapter.num("lastPageRead"), (chapter.number("chapterNumber")?.content?.toDouble() ?: 0.0), chapter.num("sourceOrder"), chapter.num("dateFetch"),
                    chapter.num("dateUpload"), chapter.num("lastModifiedAt"), chapter.num("version"),
                    column(chapter.str("memo")),
                )
            }
            val chapterIds = rows("SELECT _id, url FROM chapters WHERE manga_id = $id").associate { it[1]!! to it[0]!!.toLong() }
            record.list("history").forEach { history ->
                val chapterId = chapterIds[history.str("url")] ?: return@forEach
                exec("INSERT INTO history(chapter_id, last_read, time_read) VALUES (?, ?, ?) " +
                    "ON CONFLICT(chapter_id) DO UPDATE SET last_read = MAX(last_read, excluded.last_read), time_read = MAX(time_read, excluded.time_read)",
                    chapterId, history.num("lastRead"), history.num("readDuration"))
            }
            record.list("tracking").forEach { track ->
                val legacyId = track.num("mediaIdInt")
                exec(
                    "INSERT INTO manga_sync(manga_id, sync_id, remote_id, library_id, title, last_chapter_read, total_chapters, status, score, " +
                        "remote_url, start_date, finish_date, private) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    id, track.num("syncId"), if (legacyId != 0L) legacyId else track.num("mediaId"), track.str("libraryId")?.toLong(),
                    track.str("title") ?: "", (track.number("lastChapterRead")?.content?.toDouble() ?: 0.0), track.num("totalChapters"), track.num("status"),
                    (track.number("score")?.content?.toDouble() ?: 0.0), track.str("trackingUrl") ?: "", track.num("startedReadingDate"),
                    track.num("finishedReadingDate"), track.bool("private"),
                )
            }
            (record["categories"] as? kotlinx.serialization.json.JsonArray)?.let { array ->
                array.map { it.toString().toLong() }.forEach { order ->
                    exec("INSERT INTO mangas_categories(manga_id, category_id) SELECT ?, _id FROM categories WHERE sort = ?", id, order)
                }
            }
        }
        records.filter { it.num("source") == 6969L }.forEach { parent ->
            val parentId = ids.getValue("6969|" + parent.str("url"))
            parent.list("mergedMangaReferences").forEach { edge ->
                exec(
                    "INSERT INTO merged(info_manga, get_chapter_updates, chapter_sort_mode, chapter_priority, download_chapters, merge_id, " +
                        "merge_url, manga_id, manga_url, manga_source) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    edge.bool("isInfoManga"), edge.bool("getChapterUpdates"), edge.num("chapterSortMode"), edge.num("chapterPriority"),
                    edge.bool("downloadChapters"), parentId, edge.str("mergeUrl") ?: "", ids["${edge.num("mangaSourceId")}|${edge.str("mangaUrl")}"],
                    edge.str("mangaUrl") ?: "", edge.num("mangaSourceId"),
                )
            }
        }
        return ids
    }

    // ---- what must not change ------------------------------------------------------------------------------

    /** Every row of the old shape, named by keys rather than by ids, with the ids of chapters and rows left out. */
    private fun oldRows(): Map<String, List<List<String?>>> = listOf(
        "SELECT source, url, artist, author, description, genre, title, status, thumbnail_url, favorite, date_added, initialized, viewer, chapter_flags, update_strategy, last_modified_at, favorite_modified_at, version, notes, memo FROM mangas ORDER BY source, url",
        "SELECT M.source, M.url, C.url, C.name, C.scanlator, C.read, C.bookmark, C.last_page_read, C.chapter_number, C.source_order, C.date_fetch, C.date_upload, C.last_modified_at, C.version, C.memo FROM chapters C JOIN mangas M ON M._id = C.manga_id ORDER BY M.source, M.url, C.url, C._id",
        "SELECT M.source, M.url, C.url, H.last_read, H.time_read FROM history H JOIN chapters C ON C._id = H.chapter_id JOIN mangas M ON M._id = C.manga_id ORDER BY M.source, M.url, C.url, C._id",
        "SELECT M.source, M.url, S.sync_id, S.remote_id, S.library_id, S.title, S.last_chapter_read, S.total_chapters, S.status, S.score, S.remote_url, S.start_date, S.finish_date, S.private FROM manga_sync S JOIN mangas M ON M._id = S.manga_id ORDER BY M.source, M.url, S.sync_id",
        "SELECT M.source, M.url, CA.name FROM mangas_categories L JOIN mangas M ON M._id = L.manga_id JOIN categories CA ON CA._id = L.category_id ORDER BY M.source, M.url, CA.name",
        "SELECT M.source, M.url, E.scanlator FROM excluded_scanlators E JOIN mangas M ON M._id = E.manga_id ORDER BY M.source, M.url, E.scanlator",
        "SELECT P.url, R.info_manga, R.get_chapter_updates, R.chapter_sort_mode, R.chapter_priority, R.download_chapters, R.merge_url, C.source, C.url, R.manga_url, R.manga_source FROM merged R JOIN mangas P ON P._id = R.merge_id LEFT JOIN mangas C ON C._id = R.manga_id ORDER BY P.url, R.manga_source, R.manga_url",
        "SELECT chapter_id, total_pages FROM tsuzuki_page_totals ORDER BY chapter_id",
    ).mapIndexed { index, sql -> "$index" to rows(sql) }.toMap()

    /** The reading state by real key: what a reader must find again, wherever the rows sit. */
    private fun reading(): Map<String, List<List<String?>>> {
        val chapters = rows(
            "SELECT M.source, M.url, COALESCE(O.source, -1), COALESCE(O.url, ''), C.url, C.read, C.bookmark, C.last_page_read, C.name, C.scanlator, C.chapter_number, C.source_order, C.date_fetch, C.date_upload, C.last_modified_at, C.version " +
                "FROM chapters C JOIN mangas M ON M._id = C.manga_id LEFT JOIN merge_origin O ON O._id = C.origin_id ORDER BY M.source, M.url, O.source, O.url, C.url",
        )
        val history = rows(
            "SELECT C.url, H.last_read, H.time_read, H.chapter_id FROM history H JOIN chapters C ON C._id = H.chapter_id ORDER BY H.chapter_id",
        )
        val tracks = rows(
            "SELECT M.source, M.url, S.sync_id, S.remote_id, S.title, S.last_chapter_read, S.total_chapters, S.status, S.score FROM manga_sync S JOIN mangas M ON M._id = S.manga_id ORDER BY S.sync_id, S.remote_id, S.title",
        )
        val parked = rows("SELECT O.source, O.url, T.record FROM merge_tracker_parked T JOIN merge_origin O ON O._id = T.origin_id ORDER BY O.source, O.url, T.record")
        return mapOf("chapters" to chapters, "history" to history, "tracks" to tracks, "parked" to parked)
    }

    private fun parentIdOf(legacy: JsonObject, ids: Map<String, Long>): Long =
        ids.getValue("6969|" + legacy.list("backupManga").first { it.num("source") == 6969L }.str("url"))

    private fun legacy(case: String) = Json.parseToJsonElement(File(caseNames().single { it.name.startsWith("$case-") }, "legacy.json").readText()) as JsonObject

    private fun receipt() = BackupReceipt("made-up", verified = true, dbGeneration = 1)

    private fun caseNames() = folder.listFiles()!!.filter { it.isDirectory }.sorted()

    @TestFactory
    fun `every case`() = caseNames().map { case ->
        dynamicTest(case.name) {
            fresh()
            runBlocking {
                val legacyFile = Json.parseToJsonElement(File(case, "legacy.json").readText()) as JsonObject
                categories("Alpha", "Beta", "Gamma", "Delta")
                val ids = load(legacyFile)
                val parent = parentIdOf(legacyFile, ids)
                val group = rows("SELECT manga_id FROM merged WHERE merge_id = $parent AND manga_id IS NOT NULL").map { it.single()!!.toLong() }.toSet() + parent
                val names = rows("SELECT DISTINCT CA.name FROM mangas_categories L JOIN categories CA ON CA._id = L.category_id WHERE L.manga_id IN (${group.joinToString()}) ORDER BY CA.name")
                if (rows("SELECT _id FROM mangas WHERE source = 6969 AND _id = $parent").isEmpty()) return@runBlocking
                val before = oldRows()
                val beforeReading = reading()
                assertEquals(listOf(listOf("ok")), rows("PRAGMA integrity_check"))
                assertEquals(emptyList<Any>(), rows("PRAGMA foreign_key_check"))

                when (val first = store.convert(parent, receipt())) {
                    is Conversion.Converted -> {
                        val owner = first.ownerId
                        val after = reading()
                        // Every chapter, history row and tracker of the group is found again, by its real key.
                        beforeReading.getValue("chapters").forEach { row ->
                            val key = row.subList(0, 2)
                            val kept = row.subList(4, 8)
                            assertTrue(after.getValue("chapters").any { (it.subList(2, 4) == key || it.subList(0, 2) == key || (key[0] == "6969" && it[2] == "-1")) && it.subList(4, 8) == kept }, "chapter $row")
                        }
                        assertEquals(beforeReading.getValue("history"), after.getValue("history"))
                        beforeReading.getValue("tracks").forEach { row ->
                            val active = after.getValue("tracks").any { it.subList(2, 9) == row.subList(2, 9) }
                            val parked = after.getValue("parked").any { "\"title\":\"${row[4]}\"" in it[2]!! }
                            assertTrue(active || parked, "tracker $row")
                        }
                        val ownerKey = rows("SELECT source, url FROM mangas WHERE _id = $owner").single()
                        after.getValue("chapters").filter { it.subList(0, 2) == ownerKey && it[2] == "-1" }.forEach { row ->
                            assertTrue(rows("SELECT url FROM merge_recovery WHERE manga_id = $owner AND url = '${row[4]}'").isNotEmpty(), "no origin and no recovery: $row")
                        }
                        // No row of the old shape is left, except the owner's, which now holds the title.
                        assertEquals(listOf(listOf(owner.toString())), rows("SELECT _id FROM mangas WHERE _id IN (${group.joinToString()})"))
                        val others = ids.values.toSet() - group
                        assertEquals(listOf(others.size.toString()), rows("SELECT COUNT(*) FROM mangas WHERE _id IN (${others.joinToString()})").single())
                        assertEquals(listOf("0"), rows("SELECT COUNT(*) FROM merged WHERE merge_id = $parent").single())
                        assertEquals(names, rows("SELECT CA.name FROM mangas_categories L JOIN categories CA ON CA._id = L.category_id WHERE L.manga_id = $owner ORDER BY CA.name"), "categories")
                        assertEquals(listOf(listOf("ok")), rows("PRAGMA integrity_check"))
                        // Again: nothing changes.
                        val once = oldRows()
                        assertTrue(store.convert(parent, receipt()) is Conversion.AlreadyDone)
                        assertEquals(once, oldRows())
                        // The way back, and the same comparison as before.
                        assertTrue(store.revert(owner))
                        assertEquals(before, oldRows(), "after the way back")
                        assertEquals(emptyList<Any>(), rows("SELECT * FROM merge_journal"))
                        assertEquals(listOf(listOf("ok")), rows("PRAGMA integrity_check"))
                        // And once more, from the old rows: the same result.
                        assertTrue(store.convert(parent, receipt()) is Conversion.Converted)
                        assertEquals(after.map { it.key to it.value.map { r -> r.dropLast(1) } }, reading().map { it.key to it.value.map { r -> r.dropLast(1) } })
                        assertTrue(store.revert(owner))
                        assertEquals(before, oldRows())
                    }
                    else -> {
                        println("case ${case.name}: $first")
                        assertEquals(before, oldRows(), "a refused title changes nothing")
                    }
                }
            }
        }
    }

    @Test
    fun `a title that waits for the reader's answer is not converted`() = runBlocking {
        categories("Alpha")
        val legacyFile = legacy("14")
        val ids = load(legacyFile)
        val parent = parentIdOf(legacyFile, ids)
        val before = oldRows()
        val result = store.convert(parent, receipt())
        assertTrue(result is Conversion.Refused && (result as Conversion.Refused).reason.startsWith("review"), "$result")
        assertEquals(before, oldRows())
    }

    private fun cover(id: Long) = File(dir, "cover-$id")

    @Test
    fun `the cover of a merged title goes with it and comes back, also after a crash`() = runBlocking {
        for (own in listOf("own", null)) {
            categories("Alpha", "Beta")
            val ids = load(legacy("01"))
            val parent = parentIdOf(legacy("01"), ids)
            cover(parent).writeText("merged")
            val owner = (store.convert(parent, receipt()) as Conversion.Converted).ownerId
            if (own != null) cover(owner).writeText(own)

            // The app died right after the commit: the next run finishes it, and once more changes nothing.
            store.finishOpenWork()
            MergeCovers(::cover).toOwner(parent, owner)
            assertEquals("merged", cover(owner).readText())

            cover(owner).writeText("changed since")
            assertTrue(store.revert(owner))
            store.finishOpenWork()
            assertEquals("changed since", cover(parent).readText())
            assertEquals(own, cover(owner).takeIf { it.exists() }?.readText())
            assertEquals(emptyList<Any>(), rows("SELECT * FROM merge_outbox WHERE done = 0"))

            fresh()
        }
    }

    @Test
    fun `an owner keeps its cover when the merged title had none`() = runBlocking {
        categories("Alpha", "Beta")
        val ids = load(legacy("01"))
        val parent = parentIdOf(legacy("01"), ids)
        val owner = (store.convert(parent, receipt()) as Conversion.Converted).ownerId
        cover(owner).writeText("own")
        store.finishWork(owner)
        assertTrue(store.revert(owner))
        store.finishWork(owner)
        assertEquals("own", cover(owner).readText())
        assertFalse(cover(parent).exists())
    }

    /** The settings button: what it refuses, what it waits for, and that asking again changes nothing. */
    @Test
    fun `the reader's own update of merged titles saves a backup first and can be asked twice`() = runBlocking {
        categories("Alpha", "Beta")
        val ids = load(legacy("01"))
        val parent = parentIdOf(legacy("01"), ids)
        val before = oldRows()
        val all = rows("SELECT source, url FROM mangas").map { it[0]!!.toLong() to it[1]!! }.toSet()
        var saved: Pair<String, Set<Pair<Long, String>>>? = null
        var downloads = true
        var busyFor = 0
        val steps = mutableListOf<String>()
        val start = MergeConversionStart(
            enabled = true,
            store = store,
            expected = { all },
            backup = { steps += "backup"; saved },
            downloading = { downloads },
            busy = { (busyFor-- > 0).also { if (it) steps += "wait" } },
        )
        assertEquals(1, start.waiting())
        assertEquals(MergeConversionStart.Result.Downloading, start.run())
        downloads = false
        assertEquals(MergeConversionStart.Result.NoBackup, start.run())
        saved = "short" to all.drop(1).toSet()
        assertEquals(MergeConversionStart.Result.NoBackup, start.run(), "a backup without one of the titles")
        assertEquals(before, oldRows())

        // A download that is queued while the backup is written names the old title.
        saved = "whole" to all
        var asks = 0
        val interrupted = MergeConversionStart(
            enabled = true, store = store, expected = { all }, backup = { saved }, downloading = { asks++ > 0 }, busy = { false },
        )
        assertEquals(MergeConversionStart.Result.Downloading, interrupted.run())
        assertEquals(before, oldRows())
        assertFalse(MergeConversionStart.running)

        steps.clear()
        busyFor = 1
        assertEquals(MergeConversionStart.Result.Done(moved = 1, left = 0), start.run())
        assertEquals(listOf("wait", "backup"), steps)
        assertEquals(null, MergeConversionStart.progress.value)
        assertTrue(store.convert(parent, receipt()) is Conversion.AlreadyDone)
        assertEquals(0, start.waiting())
        // A shortcut or notification from before still finds the title, and an unknown id stays what it is.
        val origins = MergeOriginRepositoryImpl(handler)
        val owner = store.convertedOwnerIds().single()
        MergeUseSwitch.withEnabled(true) {
            assertEquals(listOf(owner, owner, 987_654L), listOf(parent, owner, 987_654L).map { origins.currentMangaId(it) })
        }
        assertEquals(MergeConversionStart.Result.Done(moved = 0, left = 0), start.run())
        assertEquals(0, MergeConversionStart(enabled = false, store = store, backup = { error("off") }, downloading = { error("off") }, busy = { error("off") }).waiting())
    }

    @Test
    fun `without a verified backup nothing is written`() = runBlocking {
        categories("Alpha")
        val ids = load(legacy("01"))
        val parent = parentIdOf(legacy("01"), ids)
        val before = oldRows()
        assertTrue(store.convert(parent, null) is Conversion.Refused)
        assertTrue(store.convert(parent, BackupReceipt("unverified", verified = false, dbGeneration = 1)) is Conversion.Refused)
        assertEquals(before, oldRows())
    }

    @Test
    fun `a stop at every stage leaves the old rows or the new, never a mix`() {
        categories("Alpha", "Beta")
        val ids = load(legacy("01"))
        val parent = parentIdOf(legacy("01"), ids)
        val before = oldRows()
        for (stage in 1..MergeStoreSwitch.RETIRE) {
            val stopped = runCatching { runBlocking { store.convert(parent, receipt(), stopAfterStage = stage) } }
            assertTrue(stopped.exceptionOrNull() is StoppedAfterStage, "stage $stage: $stopped")
            assertEquals(before, oldRows(), "stopped after stage $stage")
            assertEquals(emptyList<Any>(), rows("SELECT * FROM merge_journal"))
        }
    }

    @Test
    fun `a row that was broken before does not keep a title from moving`() = runBlocking {
        categories("Alpha")
        val ids = load(legacy("01"))
        val parent = parentIdOf(legacy("01"), ids)
        // A row no foreign key allows: the constraint was off when it came in, as on a damaged library.
        java.sql.DriverManager.getConnection("jdbc:sqlite:${File(dir, "merge.db").absolutePath}").use { raw ->
            raw.createStatement().use { it.executeUpdate("INSERT INTO history(chapter_id, last_read, time_read) VALUES (999999, 1, 1)") }
        }
        val before = oldRows()
        val moved = store.convert(parent, receipt())
        assertTrue(moved is Conversion.Converted, "$moved")
        assertEquals(1, rows("PRAGMA foreign_key_check").size, "the broken row is neither spread nor removed")
        assertTrue(store.revert((moved as Conversion.Converted).ownerId))
        assertEquals(before, oldRows())
    }

    @Test
    fun `a title whose check fails stays as it is and the others go on`() = runBlocking {
        val odd = mockk<MergeStore>(relaxed = true)
        coEvery { odd.parents() } returns listOf(1L to "/a", 2L to "/b")
        coEvery { odd.convert(1L, any()) } throws CheckFailed("made up")
        coEvery { odd.convert(2L, any()) } returns Conversion.Converted(5L, 1, 0)
        val report = MergeConversionRunner(odd) { receipt() }.run(enabled = true)
        assertEquals(1, report.converted)
        assertEquals(1, report.refused.values.sum())
    }

    @Test
    fun `a part two merged titles share is left to both`() = runBlocking {
        categories("Alpha")
        val ids = load(legacy("09"))
        val parent = parentIdOf(legacy("09"), ids)
        val before = oldRows()
        val result = store.convert(parent, receipt())
        assertTrue(result is Conversion.Refused && (result as Conversion.Refused).reason.startsWith("quarantine"), "$result")
        assertEquals(before, oldRows())
    }

    @Test
    fun `a made-up library of 2,300 titles, 90,000 chapters and 100 merges`() = runBlocking {
        val plain = 2_000
        val merges = 100
        val chaptersEach = 41
        val total = System.currentTimeMillis()
        val memory = Runtime.getRuntime()
        fun used() = (memory.totalMemory() - memory.freeMemory()) / 1_048_576
        val before = used()
        handler.await(inTransaction = true) {
            for (m in 0 until merges) {
                exec("INSERT INTO mangas(source, url, artist, author, description, genre, title, status, favorite, date_added, initialized, viewer, chapter_flags, cover_last_modified, update_strategy, last_modified_at, version, notes, memo) VALUES (6969, ?, NULL, NULL, NULL, '', ?, 0, 1, 1700000000000, 1, 1, 0, 0, 0, 1700000000000, 1, '', '{}')", "/m/$m", "Merged $m")
                val parent = rows("SELECT last_insert_rowid()").single().single()!!.toLong()
                for (p in 0 until 2) {
                    val source = 1000L + m * 2 + p
                    exec("INSERT INTO mangas(source, url, artist, author, description, genre, title, status, favorite, date_added, initialized, viewer, chapter_flags, cover_last_modified, update_strategy, last_modified_at, version, notes, memo) VALUES (?, ?, NULL, NULL, NULL, '', ?, 0, ?, 1700000000000, 1, 1, 0, 0, 0, 1700000000000, 1, '', '{}')", source, "/m/$m/$p", "Part $m/$p", p == 0)
                    val part = rows("SELECT last_insert_rowid()").single().single()!!.toLong()
                    exec("INSERT INTO merged(info_manga, get_chapter_updates, chapter_sort_mode, chapter_priority, download_chapters, merge_id, merge_url, manga_id, manga_url, manga_source) VALUES (?, 1, 0, ?, 1, ?, '/m/$m', ?, '/m/$m/$p', ?)", p == 0, p.toLong(), parent, part, source)
                    for (c in 0 until 40) {
                        exec("INSERT INTO chapters(manga_id, url, name, scanlator, read, bookmark, last_page_read, chapter_number, source_order, date_fetch, date_upload, last_modified_at, version, memo) VALUES (?, ?, ?, NULL, ?, ?, ?, ?, ?, 1700000000000, 1700000000000, 1700000000000, 1, '{}')", part, "/m/$m/$p/$c", "Chapter $c", c % 3 == 0, c % 7 == 0, (c % 5).toLong(), c.toDouble(), c.toLong())
                    }
                    for (c in 0 until 10) {
                        exec("INSERT INTO history(chapter_id, last_read, time_read) SELECT _id, 1700000000000 + ?, 60000 FROM chapters WHERE manga_id = ? AND url = ?", (c * 1000).toLong(), part, "/m/$m/$p/$c")
                    }
                }
                exec("INSERT INTO merged(info_manga, get_chapter_updates, chapter_sort_mode, chapter_priority, download_chapters, merge_id, merge_url, manga_id, manga_url, manga_source) VALUES (0, 0, 1, -1, 0, ?, '/m/$m', NULL, '/m/$m', 6969)", parent)
            }
            for (t in 0 until plain) {
                exec("INSERT INTO mangas(source, url, artist, author, description, genre, title, status, favorite, date_added, initialized, viewer, chapter_flags, cover_last_modified, update_strategy, last_modified_at, version, notes, memo) VALUES (2000, ?, NULL, NULL, NULL, '', ?, 0, 1, 1700000000000, 1, 1, 0, 0, 0, 1700000000000, 1, '', '{}')", "/t/$t", "Title $t")
                val manga = rows("SELECT last_insert_rowid()").single().single()!!.toLong()
                for (c in 0 until chaptersEach) {
                    exec("INSERT INTO chapters(manga_id, url, name, scanlator, read, bookmark, last_page_read, chapter_number, source_order, date_fetch, date_upload, last_modified_at, version, memo) VALUES (?, ?, ?, NULL, ?, 0, ?, ?, ?, 1700000000000, 1700000000000, 1700000000000, 1, '{}')", manga, "/t/$t/$c", "Chapter $c", c % 4 == 0, (c % 3).toLong(), c.toDouble(), c.toLong())
                }
            }
        }
        assertEquals(listOf("2300"), rows("SELECT COUNT(*) FROM mangas").single())
        assertEquals(listOf("90000"), rows("SELECT COUNT(*) FROM chapters").single())
        val parents = rows("SELECT _id FROM mangas WHERE source = 6969 ORDER BY _id").map { it.single()!!.toLong() }
        val owners = ArrayList<Long>()
        val convertMs = measureTimeMillis {
            parents.forEach { parent ->
                when (val result = store.convert(parent, receipt())) {
                    is Conversion.Converted -> owners += result.ownerId
                    else -> throw AssertionError("$result")
                }
            }
        }
        val afterConvert = used()
        assertEquals(listOf("2100"), rows("SELECT COUNT(*) FROM mangas").single())
        assertEquals(listOf("90000"), rows("SELECT COUNT(*) FROM chapters").single())
        assertEquals(listOf("200"), rows("SELECT COUNT(*) FROM merge_origin").single())
        assertEquals(listOf("100"), rows("SELECT COUNT(*) FROM merge_journal").single())
        assertEquals(listOf(listOf("ok")), rows("PRAGMA integrity_check"))
        val revertMs = measureTimeMillis { owners.forEach { assertTrue(store.revert(it)) } }
        assertEquals(listOf("2300"), rows("SELECT COUNT(*) FROM mangas").single())
        assertEquals(listOf("0"), rows("SELECT COUNT(*) FROM merge_journal").single())
        println(
            "made-up library: 2,300 titles, 90,000 chapters, 100 merges, foreign keys on\n" +
                "  convert 100 merges: $convertMs ms, heap in use ${afterConvert} MB (before $before MB)\n" +
                "  back again 100: $revertMs ms, heap in use ${used()} MB, max ${memory.maxMemory() / 1_048_576} MB\n" +
                "  whole test: ${System.currentTimeMillis() - total} ms",
        )
    }
}
