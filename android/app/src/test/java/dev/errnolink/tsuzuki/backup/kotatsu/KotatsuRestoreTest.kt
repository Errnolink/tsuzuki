package dev.errnolink.tsuzuki.backup.kotatsu

import android.net.Uri
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import dev.errnolink.tsuzuki.data.backup.WholeApplication
import dev.errnolink.tsuzuki.mangadex.backup.NekoBackupMapper.SourceIdentity
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.api.addSingleton
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = WholeApplication::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class KotatsuRestoreTest {
    private val source = SourceIdentity(6084907896154116083, "MangaFire", "en", "https://mangafire.to")
    private val donor = KotatsuManga(id = 17, title = "Book", source = "MANGAFIRE_EN", url = "/book")
    private val archive = KotatsuBackup(
        categories = listOf(KotatsuCategory(categoryId = 1, title = "Imported")),
        favourites = listOf(KotatsuFavourite(mangaId = 17, categoryId = 1, manga = donor)),
        history = listOf(
            KotatsuHistoryEntry(
                mangaId = 17, chapterId = KotatsuIds.mangaId(donor.source, "/chapter/2"),
                updatedAt = 1_700_000_123_000, page = 6, percent = 0.45f, manga = donor,
            ),
        ),
    )

    private suspend fun restore(backup: Backup) {
        val errors = BackupRestorer(RuntimeEnvironment.getApplication(), null, isSync = false).restore(
            ProtoBuf.decodeFromByteArray(Backup.serializer(), ProtoBuf.encodeToByteArray(Backup.serializer(), backup)),
            RestoreOptions(appSettings = false, extensionStores = false, sourceSettings = false, savedSearchesFeeds = false),
        )
        assertTrue(errors.toString(), errors.isEmpty())
    }

    private suspend fun title() = Injekt.get<GetMangaByUrlAndSourceId>().await(donor.url, source.id)!!

    private fun freshUpdate() = SMangaUpdate(
        SManga.create().apply { url = donor.url; title = donor.title },
        (3 downTo 1).map {
            SChapter.create().apply { url = "/chapter/$it"; name = "Chapter $it"; chapter_number = it.toFloat() }
        },
    )

    @Test
    fun `fresh details and new chapters on first open recover waiting history and progress`() = runBlocking {
        restore(KotatsuBackupConverter(emptyList(), null).convert(archive).backup)
        val original = title()
        val online = mockk<Source>(relaxed = true)
        every { online.id } returns source.id
        coEvery { online.getMangaUpdate(any(), any(), true, true) } returns freshUpdate()
        Injekt.get<UpdateMangaFromRemote>()(online, original, fetchDetails = true, fetchChapters = true).getOrThrow()
        val chapter = Injekt.get<GetChaptersByMangaId>().await(original.id).single { it.url == "/chapter/2" }
        assertEquals(6L, chapter.lastPageRead)
        assertEquals(chapter.id, Injekt.get<GetHistory>().await(original.id).single { it.readAt != null }.chapterId)
        assertFalse(KotatsuProgress.KEY in title().memo)
    }

    @Test
    fun `a broken extension sees the entire saved library before the first fetch and reimport can finish`() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val file = File(app.cacheDir, "kotatsu-site.zip")
        val other = donor.copy(id = 18, url = "/two", title = "Second")
        ZipOutputStream(file.outputStream()).use { zip ->
            fun section(name: String, value: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(value.toByteArray())
                zip.closeEntry()
            }
            section("favourites", Json.encodeToString(archive.favourites + KotatsuFavourite(18, 1, manga = other)))
            section("history", Json.encodeToString(archive.history))
            section("categories", Json.encodeToString(archive.categories))
        }
        val site = mockk<HttpSource>(relaxed = true)
        every { site.id } returns source.id
        every { site.name } returns source.name
        every { site.lang } returns "en"
        every { site.baseUrl } returns "https://mangafire.to"
        val sources = mockk<SourceManager>(relaxed = true)
        every { sources.isInitialized } returns MutableStateFlow(true)
        every { sources.getAll() } returns listOf(site)
        every { sources.get(source.id) } returns site
        every { sources.getOrStub(source.id) } returns site
        Injekt.addSingleton<SourceManager>(sources)
        val seen = mutableListOf<String>()
        var savedBeforeRequest = false
        coEvery { site.getMangaUpdate(any(), any(), any(), true) } coAnswers {
            seen += firstArg<SManga>().url
            val stored = Injekt.get<GetMangaByUrlAndSourceId>().await(other.url, source.id)
            savedBeforeRequest = stored != null && Injekt.get<GetCategories>().await(stored.id).any { it.name == "Imported" }
            if (seen.size == 1) throw NotImplementedError("site unavailable")
            freshUpdate()
        }
        suspend fun importFile() = BackupRestorer(app, null, false).restore(Uri.fromFile(file), RestoreOptions())
        importFile()
        assertTrue(savedBeforeRequest)
        assertTrue(KotatsuProgress.KEY in title().memo)
        importFile()
        assertEquals(listOf(donor.url, donor.url), seen)
        val chapter = Injekt.get<GetChaptersByMangaId>().await(title().id).single { it.url == "/chapter/2" }
        assertEquals(6L, chapter.lastPageRead)
        assertEquals(chapter.id, Injekt.get<GetHistory>().await(title().id).single { it.readAt != null }.chapterId)
    }

    @Test
    fun `a missing parser has a readable saved name and never replaces a known source`() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val file = File(app.cacheDir, "kotatsu.zip")
        val other = KotatsuSourceResolver.mihonSourceId("Other", "es", 1)
        val handler = Injekt.get<DatabaseHandler>()
        handler.await { sourcesQueries.upsert(other, "es", "Local name") }
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("index"))
            zip.write("[]".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("favourites"))
            zip.write(
                """[{"manga":{"id":17,"title":"Book","url":"/book","source":"MANGAFIRE_EN"}},
                    {"manga":{"id":18,"title":"Otro","url":"/book","source":"OTHER_ES"}}]""".toByteArray(),
            )
            zip.closeEntry()
        }
        BackupRestorer(app, null, false).restore(Uri.fromFile(file), RestoreOptions())
        val stub = handler.awaitOneOrNull { sourcesQueries.findOne(source.id) }
        assertEquals("mangafire", stub?.name)
        assertEquals("en", stub?.lang)
        assertEquals("Local name", handler.awaitOne { sourcesQueries.findOne(other) }.name)
        assertEquals(2, handler.awaitList { mangasQueries.getAllMangaSourceAndUrl() }.count { it.url == "/book" })
    }

    @Test
    fun `fetching real chapters later recovers the stored history once with no guessed read marks`() = runBlocking {
        val unresolved = KotatsuBackupConverter(emptyList(), null).convert(archive)
        restore(unresolved.backup)
        val id = title().id
        val handler = Injekt.get<DatabaseHandler>()
        handler.await(true) {
            (3 downTo 1).forEach {
                chaptersQueries.insert(
                    id, "/chapter/$it", "Chapter $it", null, false, false, 0L, it.toDouble(),
                    (3 - it).toLong(), 0, 0, 1, kotlinx.serialization.json.JsonObject(emptyMap()),
                )
            }
            KotatsuProgress.applyPending(this, id)
            KotatsuProgress.applyPending(this, id)
        }
        val chapter = Injekt.get<GetChaptersByMangaId>().await(id).single { it.url == "/chapter/2" }
        assertEquals(6L, chapter.lastPageRead)
        assertFalse(chapter.read)
        val history = Injekt.get<GetHistory>().await(id).single { it.readAt != null }
        assertEquals(chapter.id, history.chapterId)
        assertEquals(1_700_000_123_000L, history.readAt!!.time)
    }

    @Test
    fun `reimporting a 0_4_2 stub recovers the same title with history and keeps reader changes`() = runBlocking {
        restore(
            Backup(
                backupManga = listOf(
                    BackupManga(source = source.id, url = donor.url, title = donor.title, version = 3, notes = "mine", categories = listOf(5)),
                ),
                backupCategories = listOf(BackupCategory("Local", order = 5)),
            ),
        )
        val original = title()
        val unresolved = KotatsuBackupConverter(emptyList(), null).convert(archive)
        restore(unresolved.backup)
        val saved = KotatsuProgress.read(title().memo[KotatsuProgress.KEY])!!.positions.single()
        assertEquals(1_700_000_123_000L, saved.at)
        assertEquals(6, saved.page)
        assertTrue(Injekt.get<GetChaptersByMangaId>().await(original.id).isEmpty())
        val converted = KotatsuBackupConverter(listOf(source), null) { _, _, _ ->
            (3 downTo 1).map { KotatsuChapter("/chapter/$it", "Chapter $it", it.toDouble()) }
        }.convert(archive)
        repeat(2) { restore(converted.backup) }
        val restored = title()
        assertEquals(original.id, restored.id)
        assertEquals("mine", restored.notes)
        assertTrue(restored.favorite)
        assertTrue(Injekt.get<GetCategories>().await(restored.id).any { it.name == "Local" })
        val copies = Injekt.get<DatabaseHandler>().awaitList { mangasQueries.getAllMangaSourceAndUrl() }
        assertEquals(1, copies.count { it.source == source.id && it.url == donor.url })
        val chapters = Injekt.get<GetChaptersByMangaId>().await(restored.id)
        assertEquals(3, chapters.size)
        val current = chapters.single { it.url == "/chapter/2" }
        assertFalse(current.read)
        assertEquals(6L, current.lastPageRead)
        val history = Injekt.get<GetHistory>().await(restored.id).single { it.readAt != null }
        assertEquals(current.id, history.chapterId)
        assertEquals(1_700_000_123_000L, history.readAt!!.time)
    }
}
