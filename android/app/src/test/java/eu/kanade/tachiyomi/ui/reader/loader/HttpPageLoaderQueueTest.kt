package eu.kanade.tachiyomi.ui.reader.loader

import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.database.models.ChapterImpl
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore

/** The queue of [HttpPageLoader] with downloads that finish only when the test lets them. */
class HttpPageLoaderQueueTest {

    private val started = CopyOnWriteArrayList<Int>()
    private val stopped = CopyOnWriteArrayList<Int>()
    private val gates = ConcurrentHashMap<Int, CompletableDeferred<Unit>>()

    /** How long a download takes to notice that it was cancelled, as a socket does. */
    private var slowToStop = 0L

    /** The page whose place in the disk cache takes long to look up. */
    private var slowToLookUp = -1
    private lateinit var pages: List<ReaderPage>
    private var loader: HttpPageLoader? = null

    @AfterEach
    fun tearDown() {
        loader?.recycle()
    }

    private fun finish(page: Int) {
        gates.getOrPut(page) { CompletableDeferred() }.complete(Unit)
    }

    private fun loader(pageCount: Int = 20, threads: Int = 1, preload: Int = 3, aggressive: Boolean = false, oneHost: Boolean = false): HttpPageLoader {
        val store = InMemoryPreferenceStore(
            sequenceOf(
                InMemoryPreferenceStore.InMemoryPreference("eh_reader_threads", threads, 2),
                InMemoryPreferenceStore.InMemoryPreference("eh_preload_size", preload, 4),
                InMemoryPreferenceStore.InMemoryPreference("eh_aggressive_page_loading", aggressive, false),
            ),
        )
        val source = mockk<HttpSource>(relaxed = true)
        coEvery { source.getPageList(any()) } answers {
            // A host per page keeps HostGate's spacing between requests out of these tests.
            List(pageCount) { Page(it, "/$it", "https://h${if (oneHost) "" else "$it"}.invalid/$it.png") }
        }
        coEvery { source.getImage(any()) } coAnswers {
            val index = firstArg<Page>().index
            started += index
            try {
                gates.getOrPut(index) { CompletableDeferred() }.await()
            } catch (e: kotlinx.coroutines.CancellationException) {
                withContext(NonCancellable) { delay(slowToStop) }
                stopped += index
                throw e
            }
            mockk(relaxed = true)
        }
        val cache = mockk<ChapterCache>(relaxed = true)
        every { cache.isImageInCache(any()) } answers {
            if (firstArg<String>().endsWith("/$slowToLookUp.png")) Thread.sleep(40)
            false
        }
        every { cache.getPageListFromCache(any()) } throws IllegalStateException("not cached")
        val chapter = ReaderChapter(ChapterImpl().apply { id = 1L; url = "/ch"; name = "Ch" })
        return HttpPageLoader(chapter, source, cache, ReaderPreferences(store), SourcePreferences(store)).also {
            loader = it
            pages = runBlocking { it.getPages() }.onEach { page -> page.chapter = chapter }
            chapter.state = ReaderChapter.State.Loaded(pages)
            chapter.pageLoader = it
        }
    }

    private suspend fun until(what: String, condition: () -> Boolean) {
        withTimeoutOrNull(5_000) { while (!condition()) delay(5) }
        assertTrue(condition(), "$what (started=$started stopped=$stopped)")
    }

    private fun CoroutineScope.want(page: Int, priority: Int = HttpPageLoader.PRIORITY_CURRENT) =
        launch(Dispatchers.IO) { loader!!.loadPage(pages[page], priority) }

    @Test
    fun `a page wanted again while its cancelled download is still stopping is loaded`() = runBlocking {
        slowToStop = 150
        loader(preload = 0)
        val first = want(0)
        until("page 0 starts") { started == listOf(0) }
        first.cancelAndJoin()
        val again = want(0)
        finish(0)
        val state = withTimeoutOrNull(3_000) { pages[0].statusFlow.first { it == Page.State.Ready } }
        again.cancelAndJoin()
        assertEquals(Page.State.Ready, state, "The page must not stay on its spinner")
    }

    @Test
    fun `a jump does not wait behind the pages ahead of the old place, whichever request ends first`() = runBlocking {
        loader(threads = 2)
        val before = want(0)
        until("page 0 and the one after it start") { started.toSet() == setOf(0, 1) }
        finish(0)
        until("both workers fetch ahead") { started.toSet() == setOf(0, 1, 2) }
        val after = want(10)
        until("page 10 waits for a worker") { loader!!.queuedCount() >= 4 }
        before.cancelAndJoin()
        until("page 10 starts") { 10 in started }
        until("the pages after page 0 stop") { stopped.toSet() == setOf(1, 2) }
        after.cancelAndJoin()
    }

    @Test
    fun `the page on screen is always asked for before the pages after it`() = runBlocking {
        // One host, as in life: its pages start 350 ms apart, so whoever is first makes the other one wait.
        loader(pageCount = 40, threads = 2, oneHost = true)
        val wrong = mutableListOf<Int>()
        for (page in 0 until 40 step 10) {
            slowToLookUp = page
            val reading = want(page)
            until("page $page and the one after it start") { page in started && page + 1 in started }
            if (started.indexOf(page) > started.indexOf(page + 1)) wrong += page
            reading.cancelAndJoin()
            (page..page + 4).forEach(::finish)
        }
        assertEquals(emptyList<Int>(), wrong)
    }

    @Test
    fun `leaving a page does not drop pages that aggressive loading asked for`() = runBlocking {
        loader(pageCount = 6, aggressive = true)
        until("the worker is busy") { started.size == 1 }
        val reading = want(2)
        until("page 2 is ahead of the others") { loader!!.queuedCount() == 5 }
        reading.cancelAndJoin()
        repeat(6) { finish(it) }
        until("all pages load") { pages.all { it.status == Page.State.Ready } }
    }

    @Test
    fun `the page asked for last goes first when several count as current`() = runBlocking {
        loader(preload = 0)
        val busy = want(0)
        until("page 0 starts") { started == listOf(0) }
        val jobs = listOf(5, 9, 14).map { index ->
            want(index).also { until("page $index waits") { loader!!.queuedCount() == listOf(5, 9, 14).indexOf(index) + 1 } }
        }
        finish(0)
        until("the next page starts") { started.size == 2 }
        assertEquals(14, started[1], "The reader is on page 14 by now")
        (jobs + busy).forEach { it.cancelAndJoin() }
    }

    @Test
    fun `opening a chapter fetches the first page before the ones after it`() = runBlocking {
        loader(preload = 3).prefetchInitialPage(pages[4])
        repeat(20) { finish(it) }
        until("four pages") { started.size == 4 }
        assertEquals(listOf(4, 5, 6, 7), started.toList())
    }

    @Test
    fun `a far jump frees the connection from the page prefetched on opening`() = runBlocking {
        loader(preload = 3).prefetchInitialPage(pages[0])
        until("page 0 starts") { started == listOf(0) }
        val jump = want(15)
        until("page 0 is stopped for page 15") { started.lastOrNull() == 15 }
        assertEquals(listOf(0), stopped.toList())
        finish(15)
        until("page 15 loads") { pages[15].status == Page.State.Ready }
        until("what follows page 15 is next") { started.size == 3 }
        assertEquals(16, started[2], "Pages 1 to 3 are not wanted any more")
        jump.cancelAndJoin()
    }

    @Test
    fun `cancelPrefetch stops what nobody waits for and keeps the page being read`() = runBlocking {
        val loader = loader(pageCount = 12, threads = 3, aggressive = true)
        until("three downloads run") { started.size == 3 }
        val reading = want(1)
        until("page 1 is on screen") { loader.shown === pages[1] }
        loader.cancelPrefetch()
        reading.let { until("the others stop") { stopped.size == 2 } }
        assertFalse(1 in stopped, "Page 1 is on screen")
        val before = started.size
        delay(100)
        assertTrue(started.size - before <= 3, "Only the lookahead of page 1 may still start: $started")
        reading.cancelAndJoin()
        until("nothing is left waiting") { loader.queuedCount() == 0 }

        loader.resumePrefetch()
        repeat(12) { finish(it) }
        until("the chapter goes on when it is read again") { pages.all { it.status == Page.State.Ready } }
    }

    @Test
    fun `a chapter read again takes up the page whose download was still stopping`() = runBlocking {
        slowToStop = 200
        val loader = loader(pageCount = 3, aggressive = true)
        until("page 0 starts") { started == listOf(0) }
        loader.cancelPrefetch()
        loader.resumePrefetch()
        repeat(3) { finish(it) }
        until("every page loads") { pages.all { it.status == Page.State.Ready } }
    }

    @Test
    fun `random turning over a chapter always ends with the last page loaded and nothing left over`() = runBlocking {
        slowToStop = 1
        val loader = loader(pageCount = 30, threads = 3, preload = 4)
        val random = kotlin.random.Random(7)
        // Downloads that take a moment, so that turns catch them queued, running and stopping.
        val server = launch(Dispatchers.IO) {
            while (true) {
                started.toList().takeLast(6).forEach { if (random.nextInt(3) == 0) finish(it) }
                delay(1)
            }
        }
        var last = 0
        repeat(400) {
            last = random.nextInt(30)
            val near = (last + 1).coerceAtMost(29)
            val jobs = listOf(want(last), want(near, HttpPageLoader.PRIORITY_NEAR))
            delay(random.nextLong(3))
            jobs.forEach { it.cancelAndJoin() }
        }
        val final = want(last)
        val state = withTimeoutOrNull(5_000) { pages[last].statusFlow.first { it == Page.State.Ready } }
        server.cancelAndJoin()
        final.cancelAndJoin()
        assertEquals(Page.State.Ready, state)
        until("queue is empty") { loader.queuedCount() == 0 }
        withTimeout(5_000) { while (pages.any { it.status == Page.State.DownloadImage && it.index !in started }) delay(5) }
    }
}
