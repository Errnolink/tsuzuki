package eu.kanade.tachiyomi.ui.reader.loader

import dev.errnolink.tsuzuki.network.HostGate
import dev.errnolink.tsuzuki.reader.PagePreloadPolicy
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.database.models.toDomainChapter
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences

import exh.source.isEhBasedSource
import exh.util.DataSaver
import exh.util.DataSaver.Companion.getImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.withIOContext
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.PriorityBlockingQueue
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch

/**
 * Loader used to load chapters from an online source.
 */
@OptIn(DelicateCoroutinesApi::class)
internal class HttpPageLoader(
    private val chapter: ReaderChapter,
    private val source: HttpSource,
    private val chapterCache: ChapterCache = Injekt.get(),
    // SY -->
    private val readerPreferences: ReaderPreferences = Injekt.get(),
    private val sourcePreferences: SourcePreferences = Injekt.get(),
    // SY <--
) : PageLoader() {

    companion object {
        const val PRIORITY_LOOKAHEAD = 0
        const val PRIORITY_NEAR = 1
        const val PRIORITY_RETRY = 2
        const val PRIORITY_CURRENT = 3
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Pages waiting for a worker, best first. [queued], [running] and [holds] belong together and
     * are only touched under [lock]: a page is queued or running only while something holds it,
     * except for a lookahead page that was already being fetched when its holder went away.
     */
    private val queue = PriorityBlockingQueue<PriorityPage>()
    private val lock = Any()
    private val taking = Mutex()
    private val queued = HashMap<ReaderPage, PriorityPage>()
    private val running = HashMap<ReaderPage, Job>()

    /** Who wants a page and how badly. The keys of the inner map are a [loadPage] call or a [Hold]. */
    private val holds = HashMap<ReaderPage, HashMap<Any, Int>>()

    /** The page on screen: the last one asked for with [PRIORITY_CURRENT]. */
    internal var shown: ReaderPage? = null
        private set

    /**
     * The page on screen from when a worker has it until its download starts. [HostGate] lets one page start at a time,
     * so a page ahead that got there first would hold it up.
     */
    private val aboutToStart = MutableStateFlow<ReaderPage?>(null)

    private val preloadSize = /* SY --> */ readerPreferences.preloadSize().get() // SY <--

    val previewPages = MutableStateFlow<Int?>(null)

    // SY -->
    private val dataSaver = DataSaver(source, sourcePreferences)
    // SY <--

    init {
        // EXH -->
        repeat(readerPreferences.readerThreads().get()) {
            // EXH <--
            scope.launchIO {
                while (true) {
                    // One worker at a time, or a second one could begin the next page before this one has begun its own.
                    val (page, job) = taking.withLock { claim(runInterruptible { queue.take() }) } ?: continue
                    try {
                        job.join()
                    } finally {
                        finished(page, job)
                    }
                }
            }
            // EXH -->
        }
        // EXH <--
    }

    override var isLocal: Boolean = false

    /** Takes [entry] from the queue to a worker, or null when it was dropped or replaced meanwhile. */
    private fun claim(entry: PriorityPage): Pair<ReaderPage, Job>? = synchronized(lock) {
        val page = entry.page
        if (queued[page] !== entry) return null
        queued.remove(page)
        if (page.status != Page.State.Queue) return null
        if (page === shown) aboutToStart.value = page
        val job = scope.launch { internalLoadPage(page) }
        running[page] = job
        page to job
    }

    private fun finished(page: ReaderPage, job: Job) = synchronized(lock) {
        running.remove(page, job)
        aboutToStart.compareAndSet(page, null)
        if (page.status == Page.State.Queue) {
            // Cancelled when nobody wanted it, but wanted again before the download had stopped.
            schedule(page)
        } else {
            holds[page]?.let { held ->
                Hold.entries.forEach(held::remove)
                if (held.isEmpty()) holds.remove(page)
            }
        }
    }

    /** Puts [page] in the queue with the highest priority anyone holds it with, or takes it out. */
    private fun schedule(page: ReaderPage) = synchronized(lock) {
        val priority = holds[page]?.values?.maxOrNull()
        val entry = queued[page]
        if (priority != null && entry?.priority == priority) return@synchronized
        if (entry != null) {
            queued.remove(page)
            queue.remove(entry)
        }
        if (priority == null || isRecycled || page in running || page.status != Page.State.Queue) return@synchronized
        PriorityPage(page, priority).let {
            queued[page] = it
            queue.offer(it)
        }
    }

    private fun hold(page: ReaderPage, holder: Any, priority: Int) = synchronized(lock) {
        if (isRecycled) return@synchronized
        val held = holds.getOrPut(page) { HashMap() }
        held[holder] = maxOf(priority, held[holder] ?: priority)
        schedule(page)
    }

    /**
     * Ends the hold of [holder] on [page]. A page nobody else holds leaves the queue. If it is
     * already being fetched, it is stopped only with [stopRunning].
     */
    private fun release(page: ReaderPage, holder: Any, stopRunning: Boolean) = synchronized(lock) {
        val held = holds[page] ?: return@synchronized
        if (held.remove(holder) == null) return@synchronized
        if (held.isEmpty()) {
            holds.remove(page)
            if (stopRunning) running[page]?.cancel()
        }
        schedule(page)
    }

    /** Fetches that lost their holder and are not near the page on screen would only take its place in line. */
    private fun stopScrolledPast() = synchronized(lock) {
        val page = shown ?: return@synchronized
        val near = (page.index - 1)..(page.index + maxOf(1, preloadSize))
        running.forEach { (other, job) ->
            if (other !in holds && other.index !in near) job.cancel()
        }
    }

    internal fun queuedCount(): Int = synchronized(lock) { queued.size }

    override fun prefetchInitialPage(page: ReaderPage) {
        if (isRecycled || !PagePreloadPolicy.mayLoad(page.index, previewPages.value)) return
        if (page.status == Page.State.Queue) hold(page, Hold.INITIAL, PRIORITY_CURRENT)
        lookahead(page).forEach { hold(it, Hold.INITIAL, PRIORITY_LOOKAHEAD) }
    }

    override fun resumePrefetch() {
        chapter.pages?.let(::holdAggressively)
    }

    override fun cancelPrefetch() = synchronized(lock) {
        holds.keys.toList().forEach { page ->
            release(page, Hold.INITIAL, stopRunning = true)
            release(page, Hold.AGGRESSIVE, stopRunning = true)
        }
        // Lookahead pages still being fetched after the page before them was done.
        running.forEach { (page, job) -> if (page !in holds) job.cancel() }
    }

    private fun holdAggressively(pages: List<ReaderPage>) {
        if (!readerPreferences.aggressivePageLoading().get()) return
        synchronized(lock) {
            pages.forEach {
                // A page whose cancelled download is still stopping goes back to the queue once it has.
                if (it.status == Page.State.Queue || it in running) hold(it, Hold.AGGRESSIVE, PRIORITY_LOOKAHEAD)
            }
        }
    }

    /**
     * Returns the page list for a chapter. It tries to return the page list from the local cache,
     * otherwise fallbacks to network.
     */
    override suspend fun getPages(): List<ReaderPage> {
        val pages = try {
            chapterCache.getPageListFromCache(chapter.chapter.toDomainChapter()!!)
        } catch (e: Throwable) {
            if (e is CancellationException) {
                throw e
            }
            source.getPageList(chapter.chapter)
        }
        // SY -->
        val rp = pages.mapIndexed { index, page ->
            // Don't trust sources and use our own indexing
            ReaderPage(index, page.url, page.imageUrl)
        }
        holdAggressively(rp)
        return rp
        // SY <--
    }

    /**
     * Loads a page through the queue. Handles re-enqueueing pages if they were evicted from the cache.
     */
    override suspend fun loadPage(page: ReaderPage) = loadPage(page, PRIORITY_NEAR)

    override suspend fun loadPage(page: ReaderPage, priority: Int) = withIOContext {
        previewPages.first { PagePreloadPolicy.mayLoad(page.index, it) }
        val imageUrl = page.imageUrl

        // Check if the image has been deleted
        if (page.status == Page.State.Ready && imageUrl != null && !chapterCache.isImageInCache(imageUrl)) {
            page.status = Page.State.Queue
        }

        // Automatically retry failed pages when subscribed to this page
        if (page.status is Page.State.Error) {
            page.status = Page.State.Queue
        }

        val holder = Any()
        val ahead = if (priority >= PRIORITY_CURRENT) lookahead(page) else emptyList()
        if (priority >= PRIORITY_CURRENT) synchronized(lock) { shown = page }
        try {
            hold(page, holder, priority)
            ahead.forEach { hold(it, holder, PRIORITY_LOOKAHEAD) }
            if (priority >= PRIORITY_CURRENT) {
                // After the holds above, so nothing this call needs is dropped with it.
                dropInitialPrefetch()
                stopScrolledPast()
            }
            awaitCancellation()
        } finally {
            // A page that was scrolled past stops here, so its worker and HostGate permit are free
            // for the page now on screen. Lookahead pages that already started may finish.
            release(page, holder, stopRunning = true)
            ahead.forEach { release(it, holder, stopRunning = false) }
            // After a jump the new page often asks before this call has ended, while these were still held.
            stopScrolledPast()
        }
    }

    /** The reader has asked for a page itself, so the guess made while it opened is not needed. */
    private fun dropInitialPrefetch() = synchronized(lock) {
        holds.keys.toList().forEach { release(it, Hold.INITIAL, stopRunning = false) }
    }

    /**
     * Retries a page. This method is only called from user interaction on the viewer.
     */
    override fun retryPage(page: ReaderPage) {
        if (page.status is Page.State.Error) {
            page.status = Page.State.Queue
        }

        // EXH -->
        // Grab a new image URL on EXH sources
        if (source.isEhBasedSource()) {
            page.imageUrl = null
        }
        // EXH <--
        if (readerPreferences.readerInstantRetry().get()) {
            boostPage(page)
        } else {
            hold(page, Hold.MANUAL, PRIORITY_RETRY)
        }
    }

    override fun recycle() {
        super.recycle()
        scope.cancel()
        synchronized(lock) {
            queued.clear()
            queue.clear()
            running.clear()
            holds.clear()
        }

        // Cache current page list progress for online chapters to allow a faster reopen
        chapter.pages?.let { pages ->
            launchIO {
                try {
                    // Convert to pages without reader information
                    val pagesToSave = pages.map { Page(it.index, it.url, it.imageUrl) }
                    chapterCache.putPageListToCache(chapter.chapter.toDomainChapter()!!, pagesToSave)
                } catch (e: Throwable) {
                    if (e is CancellationException) {
                        throw e
                    }
                }
            }
        }
    }

    /** The pages after [currentPage] that are to be fetched ahead and still have to be. */
    private fun lookahead(currentPage: ReaderPage): List<ReaderPage> {
        val pages = currentPage.chapter.pages ?: return emptyList()
        if (currentPage.index == pages.lastIndex) return emptyList()
        return PagePreloadPolicy.lookahead(currentPage.index, preloadSize, pages.size, previewPages.value)
            .map { pages[it] }
            .filter { it.status == Page.State.Queue }
    }

    /**
     * Loads the page, retrieving the image URL and downloading the image if necessary.
     * Downloaded images are stored in the chapter cache.
     *
     * @param page the page whose source image has to be downloaded.
     */
    private suspend fun internalLoadPage(page: ReaderPage) {
        try {
            if (page.imageUrl.isNullOrEmpty()) {
                page.status = Page.State.LoadPage
                page.imageUrl = source.getImageUrl(page)
            }
            val imageUrl = page.imageUrl!!

            if (!chapterCache.isImageInCache(imageUrl)) {
                page.status = Page.State.DownloadImage
                aboutToStart.first { it == null || it === page }
                val imageResponse = HostGate.pages.pass(imageUrl) {
                    aboutToStart.compareAndSet(page, null)
                    source.getImage(page, dataSaver)
                }
                chapterCache.putImageToCache(imageUrl, imageResponse)
            }

            page.stream = { chapterCache.getImageFile(imageUrl).inputStream() }
            page.status = Page.State.Ready
        } catch (e: CancellationException) {
            if (page.status != Page.State.Ready) {
                page.status = Page.State.Queue
            }
            throw e
        } catch (e: Throwable) {
            page.status = Page.State.Error(e)
        }
    }

    // EXH -->
    fun boostPage(page: ReaderPage) {
        if (page.status == Page.State.Queue) {
            hold(page, Hold.MANUAL, PRIORITY_CURRENT)
        }
    }
    // EXH <--
}

/** Reasons to fetch a page that no [HttpPageLoader.loadPage] call is waiting for. */
private enum class Hold { INITIAL, AGGRESSIVE, MANUAL }

/**
 * Data class used to keep ordering of pages in order to maintain priority.
 */
@OptIn(ExperimentalAtomicApi::class)
private class PriorityPage(
    val page: ReaderPage,
    val priority: Int,
) : Comparable<PriorityPage> {
    companion object {
        private val idGenerator = AtomicInt(0)
    }

    private val identifier = idGenerator.incrementAndFetch()

    override fun compareTo(other: PriorityPage): Int {
        val p = other.priority.compareTo(priority)
        if (p != 0) return p
        // The last page to become current is the one on screen; all others go in reading order.
        return if (priority == HttpPageLoader.PRIORITY_CURRENT) {
            other.identifier.compareTo(identifier)
        } else {
            identifier.compareTo(other.identifier)
        }
    }
}
