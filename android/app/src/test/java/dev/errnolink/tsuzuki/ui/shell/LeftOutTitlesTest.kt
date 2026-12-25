package dev.errnolink.tsuzuki.ui.shell

import androidx.work.ForegroundUpdater
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import androidx.work.impl.utils.futures.SettableFuture
import dev.errnolink.tsuzuki.polish.RenderApplication
import eu.kanade.tachiyomi.data.LibraryUpdateStatus
import eu.kanade.tachiyomi.data.LibraryUpdateStatus.Run
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import io.mockk.every
import io.mockk.mockk
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import tachiyomi.domain.library.model.LibraryGroup
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.repository.MangaRepository
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** A reader who asks for an update means every title. The rules about unread, finished and undue titles spare the sites during automatic updates. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = RenderApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class LeftOutTitlesTest {
    private val app get() = RuntimeEnvironment.getApplication() as RenderApplication
    private val status get() = Injekt.get<LibraryUpdateStatus>()
    private val mangas get() = Injekt.get<MangaRepository>()

    private fun library() = runBlocking { Injekt.get<GetLibraryManga>().await() }.distinctBy { it.id }

    private fun run(tag: String, category: Long?): Run.Done {
        val input = LibraryUpdateJob.manualInputs(category, LibraryUpdateJob.Target.CHAPTERS, LibraryGroup.BY_DEFAULT, null, null).single()
        val params = mockk<WorkerParameters>(relaxed = true) {
            every { id } returns UUID.randomUUID()
            every { tags } returns setOf(tag)
            every { inputData } returns input
            every { foregroundUpdater } returns ForegroundUpdater { _, _, _ -> SettableFuture.create<Void>().apply { set(null) } }
        }
        assertEquals(ListenableWorker.Result.success(), runBlocking { LibraryUpdateJob(app, params).doWork() })
        return status.run.value as Run.Done
    }

    @Test
    fun `a pull checks every title, an automatic update keeps the four rules`() {
        val preferences = Injekt.get<LibraryPreferences>()
        val rules = preferences.autoUpdateMangaRestrictions()
        assertFalse("nobody ever chose the rules", rules.isSet())
        assertEquals(4, rules.get().size)
        val all = library()
        assertTrue("unread", all.any { it.unreadCount > 0 })
        assertTrue("completed", all.any { it.manga.status.toInt() == SManga.COMPLETED })
        assertTrue("not started", all.any { it.totalChapters > 0 && !it.hasStarted })
        // Without unread chapters, going on and started: only the date can hold these back.
        val upToDate = all.filter { it.unreadCount == 0L && it.manga.status.toInt() != SManga.COMPLETED && it.hasStarted }
        assertTrue("up to date", upToDate.isNotEmpty())
        val undue = upToDate.first()
        val future = System.currentTimeMillis() + 90L * 24 * 60 * 60 * 1000
        runBlocking { mangas.update(MangaUpdate(undue.id, nextUpdate = future)) }
        try {
            // First, since a check works out new dates.
            assertEquals("automatic", upToDate.size - 1, run("LibraryUpdate-auto", null).total)
            val pulled = run("LibraryUpdate-manual", null)
            assertEquals("the whole library", all.size, pulled.total)
            assertEquals(0, pulled.leftOut)
            for (category in all.flatMap { it.categories }.distinct()) {
                assertEquals("category $category", all.count { category in it.categories }, run("LibraryUpdate-manual", category).total)
            }
        } finally {
            runBlocking { mangas.update(MangaUpdate(undue.id, nextUpdate = undue.manga.nextUpdate)) }
        }
    }

    @Test
    fun `a title whose source never adds a chapter is left out and said to be`() {
        val all = library()
        val once = all.first { it.totalChapters > 0 }
        runBlocking { mangas.update(MangaUpdate(once.id, updateStrategy = UpdateStrategy.ONLY_FETCH_ONCE)) }
        try {
            val done = run("LibraryUpdate-manual", null)
            assertEquals(all.size - 1, done.total)
            assertEquals(1, done.leftOut)
            assertEquals(1, pullNote(PullFacts(done)).leftOut)
        } finally {
            runBlocking { mangas.update(MangaUpdate(once.id, updateStrategy = once.manga.updateStrategy)) }
        }
    }
}
