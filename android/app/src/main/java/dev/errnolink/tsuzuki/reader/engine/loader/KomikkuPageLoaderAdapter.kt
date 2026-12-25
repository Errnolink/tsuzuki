package dev.errnolink.tsuzuki.reader.engine.loader

import dev.errnolink.tsuzuki.reader.engine.model.PageFacts
import dev.errnolink.tsuzuki.reader.engine.model.ReaderChapter
import dev.errnolink.tsuzuki.reader.engine.model.ReaderPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.loader.HttpPageLoader
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage as KomikkuReaderPage
import java.util.Collections
import java.util.WeakHashMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Bridges the engine [PageLoader] contract onto Komikku's
 * [eu.kanade.tachiyomi.ui.reader.loader.PageLoader] implementations (Http, Download, Archive, Epub,
 * Directory). Every Komikku page gets an engine mirror whose status and stream follow the Komikku
 * page, so the preload engine watches engine flows while the actual loading stays in Komikku's
 * loaders with their politeness caps untouched.
 *
 * [loadPage] launches the Komikku call in the caller's context, so the preload engine cancelling an
 * out-of-window download propagates into the Komikku loader (its Http loader then un-queues or
 * cancels scrolled-past pages). Once the Komikku page reaches a terminal status the launched call
 * is stopped.
 *
 * [isHttpLoader] marks a wrapped `HttpPageLoader`; the next-chapter reload gate uses it to decide
 * whether a since-downloaded chapter should be reloaded from disk.
 */
class KomikkuPageLoaderAdapter(
    private val loader: eu.kanade.tachiyomi.ui.reader.loader.PageLoader,
    komikkuPages: List<KomikkuReaderPage>,
    engineChapter: ReaderChapter,
    val isHttpLoader: Boolean = false,
    mirrorDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : PageLoader(), PrioritizedPageLoader {

    private val scope = CoroutineScope(SupervisorJob() + mirrorDispatcher)

    private val komikkuByEngine = HashMap<ReaderPage, KomikkuReaderPage>(komikkuPages.size)
    private var launchedMirrorCoroutines = 0

    val pages: List<ReaderPage> =
        komikkuPages.map { komikku ->
            ReaderPage(
                index = komikku.index,
                url = komikku.url,
                imageUrl = komikku.imageUrl,
                stream = komikku.stream,
            ).apply {
                chapter = engineChapter
                facts[komikku]?.applyTo(this)
            }
        }

    init {
        pages.forEachIndexed { position, enginePage ->
            val komikku = komikkuPages[position]
            komikkuByEngine[enginePage] = komikku
            enginePage.stream = komikku.stream
            enginePage.status = komikku.status
            enginePage.progress = komikku.progress
            // Local/downloaded pages are already Ready on open and do not change state unless
            // explicitly retried; skip launching 2*N idle IO coroutines on open.
            if (!loader.isLocal || komikku.status != Page.State.Ready) {
                launchedMirrorCoroutines++
                scope.launch {
                    var progressJob: Job? = null
                    try {
                        komikku.statusFlow.collect { status ->
                            enginePage.stream = komikku.stream
                            enginePage.status = status
                            if (status == Page.State.DownloadImage) {
                                if (progressJob == null) {
                                    progressJob = launch {
                                        komikku.progressFlow.collect { progress ->
                                            enginePage.progress = progress
                                        }
                                    }
                                }
                            } else {
                                progressJob?.cancel()
                                progressJob = null
                                enginePage.progress = komikku.progress
                            }
                        }
                    } finally {
                        progressJob?.cancel()
                    }
                }
            }
        }
    }

    internal fun mirrorCoroutineCount(): Int = launchedMirrorCoroutines

    override suspend fun getPages(): List<ReaderPage> = pages

    override suspend fun loadPage(page: ReaderPage) = loadPage(page, isCurrentPage = false)

    override suspend fun loadPage(page: ReaderPage, isCurrentPage: Boolean) {
        val komikku = komikkuByEngine[page] ?: return
        val priority = if (isCurrentPage) {
            HttpPageLoader.PRIORITY_CURRENT
        } else {
            HttpPageLoader.PRIORITY_NEAR
        }
        coroutineScope {
            val komikkuLoad = launch { loader.loadPage(komikku, priority) }
            try {
                komikku.statusFlow.first { it == Page.State.Ready || it is Page.State.Error }
                page.stream = komikku.stream
                page.status = komikku.status
                page.progress = komikku.progress
            } finally {
                komikkuLoad.cancel()
            }
        }
    }

    override fun retryPage(page: ReaderPage) {
        komikkuByEngine[page]?.let { loader.retryPage(it) }
    }

    /**
     * Stops the mirror flows without recycling the wrapped Komikku loader: when the bridge tears
     * down mirrors the loader stays owned by Komikku's reader (its own ref counting recycles it).
     */
    fun dispose() {
        if (isRecycled) return
        super.recycle()
        scope.cancel()
        komikkuByEngine.forEach { (page, komikku) -> PageFacts.of(page)?.let { facts[komikku] = it } }
    }

    override fun recycle() {
        dispose()
        loader.recycle()
    }

    private companion object {
        /** Kept as long as Komikku keeps the page, which is as long as its chapter is open. */
        val facts: MutableMap<KomikkuReaderPage, PageFacts> = Collections.synchronizedMap(WeakHashMap())
    }
}
