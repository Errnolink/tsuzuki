package dev.errnolink.tsuzuki.ui.shell

import android.app.NotificationManager
import androidx.work.ForegroundUpdater
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import androidx.work.impl.utils.futures.SettableFuture
import dev.errnolink.tsuzuki.data.library.MissReason
import dev.errnolink.tsuzuki.polish.LedUpdate
import dev.errnolink.tsuzuki.polish.RenderApplication
import dev.errnolink.tsuzuki.polish.SampleTitles
import dev.errnolink.tsuzuki.polish.sql
import eu.kanade.tachiyomi.data.LibraryUpdateStatus
import eu.kanade.tachiyomi.data.LibraryUpdateStatus.Run
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import eu.kanade.tachiyomi.source.online.all.MergedSource
import exh.source.MERGED_SOURCE_ID
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import java.lang.reflect.Type
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import tachiyomi.data.Database
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.libraryUpdateError.interactor.GetLibraryUpdateErrors
import tachiyomi.domain.libraryUpdateError.interactor.InsertLibraryUpdateErrors
import tachiyomi.domain.libraryUpdateError.model.LibraryUpdateError
import tachiyomi.domain.library.model.LibraryGroup
import tachiyomi.domain.manga.model.MergedMangaReference
import tachiyomi.domain.manga.repository.MangaMergeRepository
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektRegistrar
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.get

/** A title whose source has no chapter of it yet was checked like any other. The real update job runs over made-up sources. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = RenderApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class EmptyTitlesTest {
    private val app get() = RuntimeEnvironment.getApplication() as RenderApplication
    private lateinit var scope: InjektScope

    /** By the title's address: what its source answers. */
    private val answers = mutableMapOf<String, () -> List<SChapter>>()

    private fun source(number: Long): Source = mockk(relaxed = true) {
        every { id } returns number
        every { name } returns "Source $number"
        coEvery { getMangaUpdate(any(), any(), any(), any()) } answers {
            val manga = firstArg<eu.kanade.tachiyomi.source.model.SManga>()
            SMangaUpdate(manga, answers.getValue(manga.url)())
        }
    }

    @Before
    fun fakeSources() {
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        scope = Injekt
        val real = Injekt.get<SourceManager>()
        val fakes = listOf(First, Second).associateWith(::source)
        lateinit var merged: MergedSource
        val fake = object : SourceManager by real {
            override fun get(sourceKey: Long): Source? = fakes[sourceKey] ?: if (sourceKey == MERGED_SOURCE_ID) merged else real.get(sourceKey)
            override fun getOrStub(sourceKey: Long): Source = get(sourceKey) ?: real.getOrStub(sourceKey)
        }
        // A singleton that was handed out once cannot be registered again.
        val app = scope
        Injekt = InjektScope(object : InjektRegistrar by app.registrar {
            @Suppress("UNCHECKED_CAST")
            override fun <R : Any> getInstance(forType: Type): R = if (forType == SourceManager::class.java) fake as R else app.getInstance(forType)
        })
        merged = MergedSource()
    }

    @After
    fun back() {
        Injekt = scope
        shadowOf(app).denyPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        sql("DELETE FROM merged WHERE merge_url LIKE '/empty/%'", "merged")
        sql("DELETE FROM mangas WHERE url LIKE '/empty/%'", "mangas", "chapters", "libraryView")
        sql("DELETE FROM libraryUpdateError", "libraryUpdateError")
        notifications.cancelAll()
        LedUpdate.forget(app)
    }

    private val notifications get() = app.getSystemService(NotificationManager::class.java)

    private fun title(name: String, source: Long = First, stored: Int = 0, answer: () -> List<SChapter> = { emptyList() }): Long = runBlocking {
        val url = "/empty/$name"
        answers[url] = answer
        val database = Injekt.get<Database>()
        database.mangasQueries.insert(
            source = source, url = url, artist = null, author = null, description = null, genre = SampleTitles[0].genres, title = name, status = 1L,
            thumbnailUrl = null, favorite = true, lastUpdate = 0L, nextUpdate = 0L, initialized = true, viewerFlags = 0L, chapterFlags = 0L,
            coverLastModified = 0L, dateAdded = 1L, updateStrategy = UpdateStrategy.ALWAYS_UPDATE, calculateInterval = 0L, version = 1L, notes = "",
            memo = JsonObject(emptyMap()),
        )
        val id = Injekt.get<tachiyomi.domain.manga.repository.MangaRepository>().getMangaByUrlAndSourceId(url, source)!!.id
        Injekt.get<ChapterRepository>().addAll(
            List(stored) { Chapter.create().copy(mangaId = id, url = "$url/$it", name = "Chapter ${it + 1}", chapterNumber = it + 1.0) },
        )
        id
    }

    private fun merge(name: String, vararg parts: Pair<Long, Long>): Long {
        val id = title(name, MERGED_SOURCE_ID)
        runBlocking {
            Injekt.get<MangaMergeRepository>().insertAll(
                (listOf(id to MERGED_SOURCE_ID) + parts).map { (manga, source) ->
                    val url = Injekt.get<tachiyomi.domain.manga.repository.MangaRepository>().getMangaById(manga).url
                    MergedMangaReference(
                        id = -1, isInfoManga = manga != id, getChapterUpdates = true, chapterSortMode = 0, chapterPriority = 0,
                        downloadChapters = true, mergeId = id, mergeUrl = "/empty/$name", mangaId = manga, mangaUrl = url, mangaSourceId = source,
                    )
                },
            )
        }
        return id
    }

    private fun chapter(url: String) = SChapter.create().apply { this.url = url; name = "Chapter 1" }

    private fun chapters(id: Long) = runBlocking { Injekt.get<GetChaptersByMangaId>().await(id) }.size

    private fun errors() = runBlocking { Injekt.get<GetLibraryUpdateErrors>().await() }.map { it.mangaId }

    private fun complaint() = shadowOf(notifications).getNotification(Notifications.ID_LIBRARY_ERROR) != null

    private fun update(vararg ids: Long): Run.Done {
        val input = LibraryUpdateJob.manualInputs(null, LibraryUpdateJob.Target.CHAPTERS, LibraryGroup.BY_DEFAULT, null, ids.toList()).single()
        val params = mockk<WorkerParameters>(relaxed = true) {
            every { id } returns UUID.randomUUID()
            every { tags } returns setOf("LibraryUpdate-manual")
            every { inputData } returns input
            every { foregroundUpdater } returns ForegroundUpdater { _, _, _ -> SettableFuture.create<Void>().apply { set(null) } }
        }
        assertEquals(ListenableWorker.Result.success(), runBlocking { LibraryUpdateJob(app, params).doWork() })
        return (Injekt.get<LibraryUpdateStatus>().run.value as Run.Done).also { assertEquals(ids.size, it.total) }
    }

    private fun assertChecked(id: Long) {
        // As an update before this one left it.
        runBlocking { Injekt.get<InsertLibraryUpdateErrors>().upsert(LibraryUpdateError(-1L, id, 1L)) }
        assertTrue(id in errors())
        val done = update(id)
        assertEquals(0, done.missed)
        assertTrue("no grey cover", done.misses.isEmpty())
        assertFalse("the old entry is gone", id in errors())
        assertFalse("no notification", complaint())
        assertEquals(PullKind.Nothing, pullNote(PullFacts(done)).kind)
    }

    private fun assertMissed(id: Long, vararg reasons: MissReason) {
        val done = update(id)
        assertEquals(1, done.missed)
        assertTrue("${done.misses.map { it.reason }}", done.misses.single().reason in reasons)
        assertTrue("in the list", id in errors())
        assertTrue("a notification", complaint())
    }

    @Test fun `nothing there and nothing kept counts as checked`() = assertChecked(title("new"))

    @Test fun `an empty answer for a title with chapters stays an error and deletes nothing`() {
        val id = title("kept", stored = 3)
        assertMissed(id, MissReason.NoChapters)
        assertEquals(3, chapters(id))
    }

    @Test fun `a site that doesn't answer stays an error, also for a title without chapters`() =
        assertMissed(title("offline") { throw IOException("offline") }, MissReason.NotAnswering, MissReason.Offline)

    @Test fun `only the real failure of a run is counted`() {
        val empty = title("new")
        val broken = title("broken") { throw IllegalStateException("changed") }
        val done = update(empty, broken)
        assertEquals(1, done.missed)
        assertEquals(listOf(broken), done.misses.map { it.cover.mangaId })
        assertEquals(listOf(broken), errors())
    }

    @Test fun `a merged title of nothing but empty parts counts as checked`() =
        assertChecked(merge("merged", title("a") to First, title("b", Second) to Second))

    @Test fun `a merged title with chapters in one part stays an error`() {
        val kept = title("a", stored = 2)
        assertMissed(merge("merged", kept to First, title("b", Second) to Second), MissReason.NoChapters)
        assertEquals(2, chapters(kept))
    }

    @Test fun `a merged title with one part that brings chapters stays an error for the other`() {
        val full = title("a", answer = { listOf(chapter("/empty/a/1")) })
        val id = merge("merged", full to First, title("b", Second) to Second)
        val done = update(id)
        assertEquals(1, done.finds.single().chapters)
        assertEquals(MissReason.NoChapters, done.misses.single().reason)
    }

    @Test fun `a real failure in one part is the reason, whatever answered first`() {
        val empty = title("a")
        val silent = title("b", Second) { Thread.sleep(300); throw IOException("offline") }
        assertMissed(merge("merged", empty to First, silent to Second), MissReason.NotAnswering, MissReason.Offline)
    }

    private companion object {
        const val First = 910_001L
        const val Second = 910_002L
    }
}
