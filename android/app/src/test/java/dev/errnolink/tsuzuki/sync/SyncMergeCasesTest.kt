package dev.errnolink.tsuzuki.sync

import app.cash.sqldelight.db.SqlDriver
import dev.errnolink.tsuzuki.polish.RenderApplication
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.backup.restore.restorers.CategoriesRestorer
import eu.kanade.tachiyomi.data.sync.service.SyncData
import eu.kanade.tachiyomi.data.sync.service.SyncService
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.manga.MangaMapper
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.security.MessageDigest

/**
 * The merge cases shared with the Windows app. "file" is the merge with the file on WebDAV or Google Drive, "phoneAfter"
 * what this phone holds once it has saved the result of that merge or of the PC's.
 * docs/swarm/merge-cases.md explains the file and how to change it in both repositories.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = RenderApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class SyncMergeCasesTest {
    private val bytes = checkNotNull(javaClass.getResourceAsStream("/sync/merge-cases.json")).use { it.readBytes() }
    private val cases = Json.parseToJsonElement(bytes.decodeToString()).jsonObject.getValue("cases").jsonArray.map { it.jsonObject }

    @Test
    fun `the file is the one the Windows app has`() {
        assertEquals(SHARED_FILE, MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })
    }

    @Test
    fun `the merge with a file gives what the cases say`() = check("file") { case -> mergedWithFile(case) }

    @Test
    fun `the phone holds what the cases say after a merge with a file`() =
        check("phoneAfterFile") { case ->
            val phone = read(case.getValue("phone"))
            phoneAfter(case, mergedWithFile(case, phone), uploaded = phone)
        }

    @Test
    fun `the phone holds what the cases say after the PC answered`() =
        check("phoneAfterPc") { case ->
            phoneAfter(case, read(case.getValue("pc")), uploaded = read(case.getValue("phone")))
        }

    private fun check(side: String, result: (JsonObject) -> Backup) {
        val wrong = cases.mapNotNull { case ->
            val expected = text(case.getValue("expected"))
            val difference = case["knownDifferences"]?.jsonObject?.get(side)?.jsonObject?.getValue("gives")?.let(::text)
            val actual = result(case)
            val id = case.getValue("id").jsonPrimitive.content
            when {
                text(actual) != (difference ?: expected) -> "$id gives $side ${write(actual, names = false)}, unknown fields in ${unknownIn(actual)}"
                difference == expected -> "$id is no difference for $side"
                else -> null
            }
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    @Test
    fun `an older remote file cannot put WebDAV credentials into the next uploaded file`() {
        val remote = Backup(backupPreferences = listOf(BackupPreference("connection_webdav_password", StringPreferenceValue("old"))))
        val merged = FileMerge(SyncedCopies.titlesOf(RuntimeEnvironment.getApplication())).merge(Backup(), remote)
        assertEquals(emptyList<BackupPreference>(), merged.backupPreferences)
    }

    @Test
    fun `a shared source, setting and search survive repeated file merges`() {
        val phone = Backup(
            backupSources = listOf(BackupSource(name = "Site", sourceId = 7)),
            backupPreferences = listOf(BackupPreference("reader_theme", StringPreferenceValue("dark"))),
            backupSavedSearches = listOf(BackupSavedSearch("Daily", "new", source = 7)),
        )
        val remote = phone.copy(
            backupPreferences = listOf(BackupPreference("reader_theme", StringPreferenceValue("light"))),
            backupSavedSearches = listOf(BackupSavedSearch("Daily", "old", source = 7)),
        )
        val service = FileMerge(SyncedCopies.titlesOf(RuntimeEnvironment.getApplication()))
        var remoteFile = remote
        repeat(2) {
            remoteFile = service.merge(phone, remoteFile)
            assertEquals(phone.backupSources, remoteFile.backupSources)
            assertEquals(phone.backupPreferences, remoteFile.backupPreferences)
            assertEquals(phone.backupSavedSearches, remoteFile.backupSavedSearches)
        }
    }

    private class FileMerge(override val lastSynced: SyncedCopies) : SyncService(mockk(relaxed = true), Json, mockk(relaxed = true)) {
        override suspend fun doSync(syncData: SyncData) = error("not used")
        fun merge(phone: Backup, file: Backup) = mergeSyncData(SyncData(backup = phone), SyncData(backup = file)).backup!!
    }

    /** What the last sync left behind on the phone, from the copy both sides had then. */
    private fun remembered(name: String, case: JsonObject, remember: SyncedCopies.(List<BackupManga>) -> Unit): SyncedCopies {
        val file = File(RuntimeEnvironment.getApplication().noBackupFilesDir, name).apply { delete() }
        return SyncedCopies(file).apply { case["base"]?.let { remember(read(it).backupManga) } }
    }

    private fun mergedWithFile(case: JsonObject, phone: Backup = read(case.getValue("phone"))): Backup =
        saved(FileMerge(remembered("synced_titles", case) { rememberTitles(it) }).merge(phone, read(case.getValue("other"))))

    /** Saves the phone's copy in an empty app, then [result] the way SyncManager does. */
    private fun phoneAfter(case: JsonObject, result: Backup, uploaded: Backup): Backup = runBlocking {
        val phone = read(case.getValue("phone"))
        val database = Injekt.get<SqlDriver>()
        listOf(
            "history", "chapters", "merge_outbox", "merge_receipt", "merge_journal", "merge_alias", "merge_recovery",
            "merge_conflict", "merge_tracker_parked", "merge_origin", "merged", "manga_sync", "mangas_categories", "mangas",
        ).forEach { database.execute(null, "DELETE FROM $it", 0) }
        database.execute(null, "DELETE FROM categories WHERE _id > 0", 0)
        save(phone, emptyList(), phone)
        fun stamp(table: String, where: String, version: Long, at: Long) =
            database.execute(null, "UPDATE $table SET version = $version, last_modified_at = $at, is_syncing = 1 WHERE $where", 0)
        phone.backupManga.forEach { manga ->
            val title = "source = ${manga.source} AND url = '${manga.url}'"
            stamp("mangas", title, manga.version, manga.lastModifiedAt)
            manga.chapters.forEach {
                stamp("chapters", "url = '${it.url}' AND manga_id = (SELECT _id FROM mangas WHERE $title)", it.version, it.lastModifiedAt)
            }
        }
        Injekt.get<DatabaseHandler>().await {
            mangasQueries.resetIsSyncing()
            chaptersQueries.resetIsSyncing()
        }
        val held = held()
        assertEquals("the phone starts with its copy", text(saved(phone)), text(held))
        remembered("synced_links", case) { rememberLinks(it, emptyList(), keep = false) }
        save(UnchangedRemoteManga.drop(result, uploaded), held.backupCategories, result)
        held()
    }

    private suspend fun save(backup: Backup, categories: List<BackupCategory>, answer: Backup) {
        CategoriesRestorer().applySync(answer.backupCategories, categories)
        val errors = BackupRestorer(RuntimeEnvironment.getApplication(), null, isSync = true, mergeStoreOn = false).restore(
            backup,
            RestoreOptions(appSettings = true, sourceSettings = true, libraryEntries = true, extensionStores = true),
        )
        assertEquals(emptyList<Any>(), errors)
    }

    private suspend fun held(): Backup {
        val creator = BackupCreator(RuntimeEnvironment.getApplication(), isAutoBackup = false)
        val titles = Injekt.get<DatabaseHandler>().awaitList { mangasQueries.getAllManga(MangaMapper::mapManga) }
        return Backup(backupManga = creator.backupMangas(titles, BackupOptions()), backupCategories = creator.backupCategories(BackupOptions()))
    }

    private fun saved(backup: Backup) = ProtoBuf.decodeFromByteArray(Backup.serializer(), ProtoBuf.encodeToByteArray(Backup.serializer(), backup))

    /** Carries a field that no version of the app knows yet. */
    @Serializable
    private class Unknown(@ProtoNumber(30001) val unknown: String = "")

    @Serializable
    private class MangaParts(
        @ProtoNumber(16) val chapters: List<ByteArray> = emptyList(),
        @ProtoNumber(18) val tracking: List<ByteArray> = emptyList(),
    )

    @Serializable
    private class BackupParts(
        @ProtoNumber(1) val manga: List<ByteArray> = emptyList(),
        @ProtoNumber(2) val categories: List<ByteArray> = emptyList(),
    )

    private fun JsonElement.items(name: String) = jsonObject[name]?.jsonArray.orEmpty()

    /** A copy goes through its bytes, so that the app sees unknown fields as it would in a real file. */
    private fun read(copy: JsonElement): Backup {
        val manga = copy.items("manga").map { manga ->
            val parts = MangaParts(
                chapters = manga.items("chapters").map { bytes(it, BackupChapter.serializer()) },
                tracking = manga.items("tracking").map { bytes(it, BackupTracking.serializer()) },
            )
            bytes(manga, BackupManga.serializer(), "chapters", "tracking") + ProtoBuf.encodeToByteArray(MangaParts.serializer(), parts)
        }
        val parts = BackupParts(manga, copy.items("categories").map { bytes(it, BackupCategory.serializer()) })
        return ProtoBuf.decodeFromByteArray(Backup.serializer(), ProtoBuf.encodeToByteArray(BackupParts.serializer(), parts) + unknown(copy))
    }

    private fun <T> bytes(node: JsonElement, type: KSerializer<T>, vararg apart: String): ByteArray {
        val known = JsonObject(node.jsonObject - apart.toSet() - "unknown")
        return ProtoBuf.encodeToByteArray(type, Json.decodeFromJsonElement(type, known)) + unknown(node)
    }

    private fun unknown(node: JsonElement): ByteArray =
        ProtoBuf.encodeToByteArray(Unknown.serializer(), Unknown(node.jsonObject["unknown"]?.jsonPrimitive?.contentOrNull.orEmpty()))

    private fun <T> unknown(value: T, type: KSerializer<T>): String =
        ProtoBuf.decodeFromByteArray(Unknown.serializer(), ProtoBuf.encodeToByteArray(type, value)).unknown

    /** Where a copy of the file has an unknown field. The app's own models can't say, they leave it out when they read. */
    private fun unknownIn(copy: JsonElement): List<String> = buildList {
        fun look(node: JsonElement, name: String) { if ("unknown" in node.jsonObject) add(name) }
        look(copy, "copy")
        copy.items("categories").forEach { look(it, "category ${it.text("name")}") }
        copy.items("manga").forEach { manga ->
            look(manga, "title ${manga.text("url")}")
            manga.items("chapters").forEach { look(it, "chapter ${it.text("url")}") }
            manga.items("tracking").forEach { look(it, "link ${it.text("syncId")}") }
        }
    }

    private fun unknownIn(backup: Backup): List<String> = buildList {
        fun <T> look(value: T, type: KSerializer<T>, name: String) { if (unknown(value, type).isNotEmpty()) add(name) }
        look(backup, Backup.serializer(), "copy")
        backup.backupCategories.forEach { look(it, BackupCategory.serializer(), "category ${it.name}") }
        backup.backupManga.forEach { manga ->
            look(manga, BackupManga.serializer(), "title ${manga.url}")
            manga.chapters.forEach { look(it, BackupChapter.serializer(), "chapter ${it.url}") }
            manga.tracking.forEach { look(it, BackupTracking.serializer(), "link ${it.syncId}") }
        }
    }

    private fun JsonElement.text(name: String) = jsonObject.getValue(name).jsonPrimitive.content

    private fun text(copy: JsonElement) = "${write(read(copy), names = true)} ${unknownIn(copy).sorted()}"

    private fun text(backup: Backup) = "${write(backup, names = true)} ${unknownIn(backup).sorted()}"

    /** A copy without versions and change times, in a fixed order; with [names] a title names its categories instead of their places. */
    private fun write(backup: Backup, names: Boolean): JsonObject = node(
        "categories" to backup.backupCategories.sortedBy { it.name }.map {
            node("name" to it.name, "order" to it.order)
        },
        "manga" to backup.backupManga.sortedWith(compareBy({ "${it.source}|${it.url}" }, { it.title })).map { manga ->
            node(
                "source" to manga.source.toString(),
                "url" to manga.url,
                "title" to manga.title,
                "description" to manga.description,
                "notes" to manga.notes,
                "favorite" to JsonPrimitive(false).takeUnless { manga.favorite },
                "categories" to if (names) {
                    backup.backupCategories.filter { it.order in manga.categories }.map { it.name }.sorted().map(::JsonPrimitive)
                } else {
                    manga.categories.sorted().map(::JsonPrimitive)
                },
                "tracking" to manga.tracking.sortedWith(compareBy({ it.syncId }, { it.mediaId })).map {
                    node(
                        "syncId" to it.syncId, "mediaId" to it.mediaId, "title" to it.title, "lastChapterRead" to it.lastChapterRead,
                        "status" to it.status, "score" to it.score,
                    )
                },
                "history" to manga.history.sortedBy { it.url }.map {
                    node("url" to it.url, "lastRead" to it.lastRead, "readDuration" to it.readDuration)
                },
                "mergedMangaReferences" to manga.mergedMangaReferences.sortedBy { "${it.mangaSourceId}|${it.mangaUrl}" }.map {
                    node(
                        "isInfoManga" to it.isInfoManga, "getChapterUpdates" to it.getChapterUpdates, "chapterSortMode" to it.chapterSortMode,
                        "chapterPriority" to it.chapterPriority, "downloadChapters" to it.downloadChapters, "mergeUrl" to it.mergeUrl,
                        "mangaUrl" to it.mangaUrl, "mangaSourceId" to it.mangaSourceId.toString(),
                    )
                },
                "chapters" to manga.chapters.sortedWith(compareBy({ it.url }, { it.name })).map {
                    node(
                        "url" to it.url, "name" to it.name, "chapterNumber" to it.chapterNumber, "sourceOrder" to it.sourceOrder,
                        "read" to it.read, "bookmark" to it.bookmark, "lastPageRead" to it.lastPageRead,
                    )
                },
            )
        },
    )

    /** Leaves out what is empty, zero or false. */
    private fun node(vararg fields: Pair<String, Any?>) = JsonObject(
        fields.mapNotNull { (name, value) ->
            val json = when (value) {
                null, "", false, 0, 0L, 0f, emptyList<Any>() -> null
                is JsonElement -> value
                is List<*> -> JsonArray(value.map { it as JsonElement })
                is Boolean -> JsonPrimitive(value)
                is Float -> if (value % 1 == 0f) JsonPrimitive(value.toLong()) else JsonPrimitive(value)
                is Number -> JsonPrimitive(value)
                else -> JsonPrimitive(value.toString())
            }
            json?.let { name to it }
        }.toMap(),
    )

    private companion object {
        const val SHARED_FILE = "346c08ffc5cf91ecb49159476ca38bac095c98c71a86515124869ed1cbe4298b"
    }
}
