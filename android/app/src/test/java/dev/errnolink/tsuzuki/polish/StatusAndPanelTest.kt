package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.work.ForegroundUpdater
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.errnolink.tsuzuki.sync.SyncActivity
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.LibraryUpdateStatus
import eu.kanade.tachiyomi.data.LibraryUpdateStatus.Run
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.data.sync.SyncDataJob
import eu.kanade.tachiyomi.ui.home.HomeScreen
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.InjektRegistrar
import uy.kohesive.injekt.api.get
import java.lang.reflect.Type
import java.util.UUID

/** What the gap above the page and an open title claim, checked against what really happened. */
class StatusAndPanelTest : RenderScenes() {
    private val update get() = Injekt.get<LibraryUpdateStatus>()

    @Before
    fun blend() {
        Window.configure(Look.Light)
    }

    @After
    fun reset() {
        // One that stays behind takes the taps meant for the next.
        Window.closeAll()
        injekt?.let { Injekt = it }
        runBlocking { update.stop() }
        LedUpdate.forget(app)
    }

    private fun Window.control(name: String) = nodes().filter { node -> node.label().any { it.startsWith(name) } }
        .firstNotNullOfOrNull { node -> generateSequence(node) { it.parent }.firstOrNull { it.config.getOrNull(SemanticsActions.OnClick) != null } }

    private fun Window.has(name: String) = nodes().any { node -> !node.boundsInWindow.isEmpty && node.label().any { it.startsWith(name) } }

    private fun Window.read() = control("Continue") ?: control("Read")

    private fun androidx.compose.ui.semantics.SemanticsNode.off() = config.getOrNull(SemanticsProperties.Disabled) != null

    private fun params(tags: Set<String>, input: androidx.work.Data = androidx.work.Data.EMPTY) = mockk<WorkerParameters>(relaxed = true) {
        every { id } returns UUID.randomUUID()
        every { getTags() } returns tags
        every { inputData } returns input
        every { foregroundUpdater } returns ForegroundUpdater { _, _, _ ->
            androidx.work.impl.utils.futures.SettableFuture.create<Void>().apply { set(null) }
        }
    }

    private suspend fun updateNow(vararg titles: Long): ListenableWorker.Result = LibraryUpdateJob(
        app,
        params(setOf("LibraryUpdate", "LibraryUpdate-manual"), workDataOf("target" to "CHAPTERS", "manga_ids" to titles)),
    ).doWork()

    @Test
    fun `an update in which every title failed does not say that the library is updated`() {
        mode(SourceMode.Failing)
        try {
            runBlocking { updateNow(1, 2) }
            // It went through and says which titles it could not check, so that only they are tried again.
            val run = update.run.value
            assertTrue("$run", run is Run.Done && run.missed == 2 && run.misses.size == 2)
        } finally {
            mode(SourceMode.Ready)
        }
    }

    @Test
    fun `an update waits for no sync, and a sync that is stopped does not take it along`() {
        Injekt.get<SyncPreferences>().syncService().set(1)
        runBlocking { assertTrue(LibraryUpdateJob.startNow(app)) }
        val works = WorkManager.getInstance(app)
        fun update() = works.getWorkInfosForUniqueWork("LibraryUpdate-manual").get().single()
        fun syncs() = works.getWorkInfosByTag(SyncDataJob.TAG_JOB).get()
        assertFalse("nothing stands in front of it", update().state == WorkInfo.State.BLOCKED)
        assertFalse(SyncDataJob.TAG_JOB in update().tags)
        val sync = syncs().single()
        assertFalse("the sync goes beside it, unseen", SyncDataJob.TAG_MANUAL in sync.tags)
        SyncDataJob.stop(app)
        val end = System.nanoTime() + 5_000_000_000
        while (works.getWorkInfoById(sync.id).get()?.state?.isFinished == false && System.nanoTime() < end) Thread.sleep(20)
        assertEquals(WorkInfo.State.CANCELLED, works.getWorkInfoById(sync.id).get()?.state)
        assertFalse(update().state == WorkInfo.State.CANCELLED)
    }

    @Test
    fun `a sync that is running does not turn an update away`() {
        Injekt.get<SyncPreferences>().syncService().set(1)
        val works = WorkManager.getInstance(app)
        val sync = androidx.work.OneTimeWorkRequestBuilder<SyncDataJob>().addTag(SyncDataJob.TAG_JOB).build()
        works.enqueue(sync).result.get()
        kotlin.concurrent.thread {
            val database = Class.forName("androidx.work.impl.WorkManagerImpl").getMethod("getWorkDatabase").invoke(works)
            val dao = database.javaClass.methods.first { it.name == "workSpecDao" }.apply { isAccessible = true }.invoke(database)
            dao.javaClass.methods.first { it.name == "setState" }.apply { isAccessible = true }.invoke(dao, WorkInfo.State.RUNNING, sync.id.toString())
        }.join()
        runBlocking {
            assertTrue(SyncDataJob.isRunning(app))
            assertTrue(LibraryUpdateJob.startNow(app))
        }
        assertEquals(1, works.getWorkInfosForUniqueWork("LibraryUpdate-manual").get().size)
    }

    /** The chapters behind an open title arrive when [gate] opens, or not at all when they are [lost]. */
    private suspend fun syncNow() = SyncDataJob(app, params(setOf(SyncDataJob.TAG_JOB, SyncDataJob.TAG_MANUAL))).doWork()

    @Test
    fun `the page hears how a sync ended`() {
        val prefs = Injekt.get<SyncPreferences>()
        try {
            runBlocking { syncNow() }
            assertEquals("without a service nothing was synced", SyncActivity.Idle, SyncActivity.state.value)

            prefs.syncService().set(1)
            prefs.clientHost().set("http://127.0.0.1:9")
            prefs.clientAPIKey().set("secret-key-of-the-hub")
            val window = tab(HomeScreen.Tab.Library())
            window.settleImages()
            runBlocking { syncNow() }
            assertTrue("${SyncActivity.state.value}", SyncActivity.state.value is SyncActivity.Failed)
            window.await("the failure") { has("Sync failed") }
            assertTrue(window.nodes().flatMap { it.label() }.none { "127.0.0.1" in it || "secret-key" in it })
        } finally {
            prefs.syncService().delete()
            prefs.clientHost().delete()
            prefs.clientAPIKey().delete()
            SyncActivity.idle()
        }
    }

    private var injekt: InjektScope? = null

    private fun slowChapters(gate: CompletableDeferred<Unit>, lost: Boolean = false) {
        val real = Injekt.get<ChapterRepository>()
        val slow = object : ChapterRepository by real {
            override suspend fun getChapterByMangaId(mangaId: Long, applyFilter: Boolean): List<Chapter> {
                gate.await()
                return if (lost) emptyList() else real.getChapterByMangaId(mangaId, applyFilter)
            }
        }
        // A singleton that was handed out once cannot be registered again.
        val app = Injekt
        injekt = app
        Injekt = InjektScope(object : InjektRegistrar by app.registrar {
            @Suppress("UNCHECKED_CAST")
            override fun <R : Any> getInstance(forType: Type): R = if (forType == ChapterRepository::class.java) slow as R else app.getInstance(forType)
        })
    }

    @Test
    fun `read waits until the next chapter is known`() {
        val gate = CompletableDeferred<Unit>()
        slowChapters(gate)
        feedDays()
        val window = tab(HomeScreen.Tab.Updates)
        window.settleImages()
        check(window.tap(SampleTitles[0].title))
        assertTrue("it would open whatever is newest", window.read()!!.off())
        gate.complete(Unit)
        window.await("the next chapter") { read()?.off() == false }
    }

    @Test
    fun `chapters that were not found are not called downloaded`() {
        slowChapters(CompletableDeferred(Unit), lost = true)
        feedDays()
        val window = tab(HomeScreen.Tab.Updates)
        window.settleImages()
        check(window.tap(SampleTitles[0].title))
        window.await("the way to try again") { has("Retry") }
        assertFalse(window.nodes().any { "Downloaded" in it.label() })
    }

    @Test
    fun `a bookmarked chapter says so in the feed`() {
        feedDays()
        sql("UPDATE chapters SET bookmark = 1 WHERE manga_id = 1", "chapters")
        val window = tab(HomeScreen.Tab.Updates)
        window.settleImages()
        check(window.tap(SampleTitles[0].title))
        window.settle(20)
        val states = window.nodes().mapNotNull { it.config.getOrNull(SemanticsProperties.StateDescription) }
        assertTrue("$states", states.any { "Bookmarked" in it })
    }

    @Test
    fun `a long batch is not laid out as a whole`() {
        feedDays()
        longBatch()
        val window = tab(HomeScreen.Tab.Updates)
        window.settleImages()
        check(window.tap(SampleTitles[0].title))
        window.settle(20)
        repeat(4) { window.control("Show all")?.config?.getOrNull(SemanticsActions.OnClick)?.action?.invoke(); window.settle(12) }
        val rows = window.nodes().count { node -> node.config.getOrNull(SemanticsActions.OnClick)?.label == "Open chapter" }
        assertTrue("$rows rows at once", rows in 5..40)
    }

    @Test
    fun `a failure that was read does not come back with the window`() {
        val window = tab(HomeScreen.Tab.Library())
        window.settleImages()
        runBlocking { update.start(userStarted = true) }
        update.finish(failed = true)
        window.await("failure") { has("Update failed") }
        val finger = androidx.compose.ui.geometry.Offset(206f, 600f) * window.density
        window.drag(finger, finger.copy(y = finger.y - 200 * window.density))
        window.await("its end") { !has("Update failed") }
        window.close()
        val next = tab(HomeScreen.Tab.Library())
        next.settleImages()
        assertFalse(next.has("Update failed"))
    }

    @Test
    fun `only Read stands over the chapters, as wide as they are, at every text size`() {
        for (look in listOf(Look.Light, Look.LargeText, Look.LargestText, Look.HugeText)) {
            Window.configure(look)
            if (look == Look.Light) feedDays()
            val window = tab(HomeScreen.Tab.Updates)
            window.settleImages()
            check(window.tap(SampleTitles[0].title))
            window.settle(40)
            fun button(name: String) = window.nodes().first { node -> node.label().any { it.startsWith(name) } }.boundsInWindow
            val read = button("Read, Chapter")
            assertTrue("$look: $read", read.height in 47.5f * window.density..53f * window.density)
            val chapter = window.nodes().first { node -> node.config.getOrNull(SemanticsActions.OnClick)?.label == "Open chapter" }.boundsInWindow
            assertTrue("$look: $chapter under $read", chapter.top >= read.bottom && read.left == chapter.left && read.right == chapter.right)
            assertTrue("$look: nothing else for the whole title", window.nodes().none { node -> node.label().any { it.startsWith("Download all") } })
            assertTrue("$look: room to touch a chapter $chapter and the name", chapter.height >= 48 * window.density && button("Open title page").height >= 47.5f * window.density)
            window.close()
        }
    }

    @Test
    fun `the name under the open cover leads to the title page and the cover still closes it`() {
        feedDays()
        val window = tab(HomeScreen.Tab.Updates)
        window.settleImages()
        assertNull("only for an open title", window.control("Open title page"))
        check(window.tap(SampleTitles[0].title))
        window.tapCover(SampleTitles[0].title)
        assertNull(window.control("Open title page"))
        check(window.tap(SampleTitles[0].title))
        val name = window.control("Open title page")!!
        assertEquals("Open title page", name.config[SemanticsActions.OnClick].label)
        assertTrue("a hold stays", name.config.getOrNull(SemanticsActions.OnLongClick) != null)
        name.config[SemanticsActions.OnClick].action?.invoke()
        window.await("the title page") { nodes().any { node -> node.label().any { it == "Tracking" || it == "Merge" || it == "Sources" } } }
    }

    @Test
    fun `large words leave the way to all chapters above the bar`() {
        Window.configure(Look.LargestText)
        feedDays()
        val window = tab(HomeScreen.Tab.Updates)
        window.settleImages()
        check(window.tap(SampleTitles[0].title))
        window.settle(40)
        val all = window.control("Show all")
        val bar = window.nodes().filter { node -> "Browse" in node.label() && node.boundsInWindow.top > window.activity.window.decorView.height / 2 }.minOf { it.boundsInWindow.top }
        assertNotNull("it is on the page", all)
        assertTrue("${all!!.boundsInWindow} under the bar at $bar", all.boundsInWindow.height > 40 * window.density && all.boundsInWindow.bottom <= bar)
    }
}

/** Ninety more chapters of the first title today. */
internal fun longBatch() {
    val midnight = java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    sql(
        """WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 90)
        INSERT INTO chapters(manga_id, url, name, scanlator, read, bookmark, last_page_read, chapter_number, source_order, date_fetch, date_upload)
        SELECT 1, 'batch' || i, 'Chapter ' || (500 + i), NULL, 0, 0, 0, 500 + i, 500 + i, ${midnight + 3}, ${midnight + 3} FROM n""",
        "chapters",
    )
}
