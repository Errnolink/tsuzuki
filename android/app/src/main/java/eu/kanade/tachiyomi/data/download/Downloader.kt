package eu.kanade.tachiyomi.data.download

import android.app.Notification
import android.content.Context
import com.hippo.unifile.UniFile
import dev.errnolink.tsuzuki.data.download.DownloadProgress
import dev.errnolink.tsuzuki.ehentai.EhStoppedException
import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.domain.manga.model.getComicInfo
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.library.LibraryUpdateNotifier
import eu.kanade.tachiyomi.data.notification.NotificationHandler
import eu.kanade.tachiyomi.source.UnmeteredSource
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.storage.DiskUtil
import eu.kanade.tachiyomi.util.storage.DiskUtil.NOMEDIA_FILE
import eu.kanade.tachiyomi.util.storage.saveTo
import exh.source.MERGED_SOURCE_ID
import exh.source.isEhBasedSource

import exh.util.DataSaver
import exh.util.DataSaver.Companion.getImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import mihon.core.archive.CbzCrypto
import mihon.core.archive.ZipWriter
import nl.adaptivity.xmlutil.serialization.XML
import okhttp3.Response
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.storage.extension
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.core.metadata.comicinfo.COMIC_INFO_FILE
import tachiyomi.core.metadata.comicinfo.ComicInfo
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.Locale
import kotlin.time.Duration.Companion.seconds

/**
 * This class is the one in charge of downloading chapters.
 *
 * Its queue contains the list of chapters to download.
 */
@OptIn(DelicateCoroutinesApi::class)
class Downloader(
    private val context: Context,
    private val provider: DownloadProvider,
    private val cache: DownloadCache,
    private val sourceManager: SourceManager = Injekt.get(),
    private val chapterCache: ChapterCache = Injekt.get(),
    private val downloadPreferences: DownloadPreferences = Injekt.get(),
    private val getCategories: GetCategories = Injekt.get(),
    private val getTracks: GetTracks = Injekt.get(),
    // SY -->
    private val sourcePreferences: SourcePreferences = Injekt.get(),
    // SY <--
) {

    private val xml: XML by injectLazy()

    /**
     * Store for persisting downloads across restarts.
     */
    private val store = DownloadStore(context)

    /**
     * Queue where active downloads are kept.
     */
    private val _queueState = MutableStateFlow<List<Download>>(emptyList())
    val queueState = _queueState.asStateFlow()

    /**
     * Notifier for the downloader state and progress.
     */
    private val notifier by lazy { DownloadNotifier(context) }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var downloaderJob: Job? = null

    private val queueLock = Any()

    /**
     * Whether the downloader is running.
     */
    val isRunning: Boolean
        get() = synchronized(queueLock) { downloaderJob?.isActive ?: false }

    /**
     * Whether the downloader is paused
     */
    @Volatile
    var isPaused: Boolean = false

    // Tsuzuki -->
    /** Sources that wait while the others download. Kept in preferences, so it survives a restart. */
    private val pausedSources = downloadPreferences.pausedSources()

    /** The reader paused everything, as opposed to a queue that stopped by itself. Ends with the last download. */
    private val pausedByReader = downloadPreferences.pausedByReader()

    /** The chapters that are done since the queue began to run. Only for the notification. */
    @Volatile
    private var finished = 0

    /** Not [queueLock]: the notifier asks for the progress, and whoever holds that one may be waiting for the notifier. */
    private val progressLock = Any()

    /** Counts up when a failed download may run again, since a status alone doesn't wake the running job. */
    private val retries = MutableStateFlow(0)

    private val Download.isSourcePaused: Boolean
        get() = source.id.toString() in pausedSources.get()
    // Tsuzuki <--

    // Tsuzuki -->
    private val restored = MutableStateFlow(false)

    init {
        scope.launch {
            // The sources load after the app started, and one can be installed at any time
            sourceManager.sources.collect {
                if (!restoreQueue()) restored.value = true
            }
        }
    }

    /** Suspends until the queue holds a download, or its sources had [SOURCES_WAIT] to load. */
    suspend fun awaitRestored() {
        withTimeoutOrNull(SOURCES_WAIT) {
            combine(queueState, restored) { queue, restored -> restored || queue.isNotEmpty() }.first { it }
        } ?: run { restored.value = true } // The next job doesn't wait for them again
    }

    /** Puts the stored downloads whose source is there into the queue. True while others wait for theirs. */
    private suspend fun restoreQueue(): Boolean {
        val stored = store.restore(queueState.value.mapTo(HashSet()) { it.chapter.id })
        if (stored.downloads.isNotEmpty()) {
            synchronized(queueLock) {
                val orders = store.orders()
                _queueState.update { queue ->
                    val queued = queue.mapTo(HashSet()) { it.chapter.id }
                    // One may have been queued or canceled in the meantime
                    val back = stored.downloads.filter { it.chapter.id !in queued && it.chapter.id in orders }
                    back.forEach { it.status = Download.State.QUEUE }
                    (queue + back).sortedBy { orders[it.chapter.id] ?: Int.MAX_VALUE }
                }
            }
        }
        return stored.missingSource
    }
    // Tsuzuki <--

    /**
     * Starts the downloader. It doesn't do anything if it's already running or there isn't anything
     * to download.
     *
     * @return true if the downloader is started, false otherwise.
     */
    fun start(): Boolean {
        if (isRunning || queueState.value.isEmpty()) {
            return false
        }

        val pending = queueState.value.filter { it.status != Download.State.DOWNLOADED }
        // Tsuzuki: nothing to do while every source that has downloads is paused
        if (pending.isNotEmpty() && pending.all { it.isSourcePaused }) return false

        // KMK -->
        notifier.dismissPaused()
        // KMK <--

        pending.forEach { if (it.status != Download.State.QUEUE) it.status = Download.State.QUEUE }

        isPaused = false

        // Tsuzuki: under the lock, so the new job finds itself in [downloaderJob] when it asks whether to stop
        synchronized(queueLock) { launchDownloaderJob() }

        return pending.isNotEmpty()
    }

    /**
     * Stops the downloader.
     */
    fun stop(reason: String? = null) {
        cancelDownloaderJob()
        queueState.value
            .filter { it.status == Download.State.DOWNLOADING }
            // Tsuzuki: a source paused a moment ago didn't fail
            .forEach { it.status = if (it.isSourcePaused) Download.State.QUEUE else Download.State.ERROR }

        // Tsuzuki: nothing left to do, so the next chapters are counted anew
        if (areAllDownloadsFinished()) finished = 0

        if (reason != null) {
            notifier.dismissProgress()
            notifier.onWarning(reason)
            return
        }

        if (isPaused && queueState.value.isNotEmpty()) {
            notifier.onPaused()
        } else {
            notifier.onComplete()
        }

        isPaused = false

        DownloadJob.stop(context)
    }

    /**
     * Pauses the downloader
     */
    fun pause() {
        cancelDownloaderJob()
        queueState.value
            .filter { it.status == Download.State.DOWNLOADING }
            .forEach { it.status = Download.State.QUEUE }
        isPaused = true
    }

    // Tsuzuki -->
    /**
     * Ends the running downloads because the system ended the job they run in. Unlike [stop] this leaves the job alone:
     * WorkManager has queued it again and starts it when the system allows, which [stop] would call off.
     */
    fun interrupt() {
        pause()
        notifier.dismissProgress()
    }

    /** The same while there is no network. The chapters keep their place and nothing counts as failed. */
    fun waitForNetwork(reason: String): Notification {
        interrupt()
        return notifier.onWaiting(reason)
    }

    /** Starts the job that runs the queue. A long one a reader asked for is a transfer, if the system has that. */
    fun startJob(byReader: Boolean) = DownloadJob.start(context, transfer = byReader && isLong())

    /** A reader asked for more while an ordinary job runs. */
    fun protectJob() {
        if (isLong()) DownloadJob.protect(context)
    }

    private fun isLong() = queueState.value.count { it.status != Download.State.DOWNLOADED && !it.isSourcePaused } >= LONG_QUEUE

    /**
     * Pauses the downloads of one source and lets the others run. The downloader stops when no other has any left.
     */
    fun pauseSource(sourceId: Long) {
        synchronized(queueLock) {
            pausedSources.set(pausedSources.get() + sourceId.toString())
            if (isRunning && areAllDownloadsFinished()) {
                pause()
                stop()
            }
        }
    }

    /**
     * Lets one source download again, its failed chapters included. While the downloader stands still every source
     * does, so the others then stay paused instead of starting along.
     */
    fun resumeSource(sourceId: Long) {
        synchronized(queueLock) {
            val others = if (isRunning) emptyList() else queueState.value.map { it.source.id }.filter { it != sourceId }
            pausedSources.set(pausedSources.get() + others.map(Long::toString) - sourceId.toString())
            queueState.value
                .filter { it.source.id == sourceId && it.status == Download.State.ERROR }
                .forEach { it.status = Download.State.QUEUE }
            retries.value++
        }
    }

    /**
     * Queues a failed download again without disturbing the ones that run.
     */
    fun retry(download: Download) {
        synchronized(queueLock) {
            if (!isRunning || download.isSourcePaused) return resumeSource(download.source.id)
            if (download.status == Download.State.ERROR) download.status = Download.State.QUEUE
            retries.value++
        }
    }

    /**
     * Ends the pause of the sources when nothing else is left to start.
     */
    fun resumeSourcesIfAllPaused() {
        synchronized(queueLock) {
            if (queueState.value.all { it.isSourcePaused }) pausedSources.set(emptySet())
        }
    }
    // Tsuzuki <--

    /**
     * Removes everything from the queue.
     */
    fun clearQueue() {
        cancelDownloaderJob()

        internalClearQueue()
        notifier.dismissProgress()
    }

    /**
     * Prepares the subscriptions to start downloading.
     */
    private fun launchDownloaderJob() {
        if (isRunning) return

        val previousJob = downloaderJob
        downloaderJob = scope.launch {
            // Page writes block, so a canceled job can still be writing the pages this one would start on. Not
            // cancelable, so a job canceled while waiting still finishes after the one before it.
            withContext(NonCancellable) { previousJob?.join() }
            val downloader = currentCoroutineContext().job
            // Tsuzuki: the job before this one may have finished the last chapter, and it can't stop this one
            downloader.stopIfCurrent { areAllDownloadsFinished() }
            downloader.ensureActive()

            val activeDownloadsFlow = combine(
                queueState,
                downloadPreferences.parallelSourceLimit().changes(),
                // Tsuzuki -->
                pausedSources.changes(),
                retries,
            ) { a, b, paused, _ -> a.filter { it.source.id.toString() !in paused } to b }.transformLatest { (queue, parallelCount) ->
                while (true) {
                    val activeDownloads = queue.asSequence()
                        // Ignore completed downloads, leave them in the queue
                        .filter { it.status.value <= Download.State.DOWNLOADING.value }
                        .groupBy { it.source }
                        .toList()
                        .take(parallelCount)
                        .map { (_, downloads) -> downloads.first() }
                    emit(activeDownloads)

                    if (activeDownloads.isEmpty()) break
                    // Suspend until a download enters the ERROR state
                    val activeDownloadsErroredFlow =
                        combine(activeDownloads.map(Download::statusFlow)) { states ->
                            states.contains(Download.State.ERROR)
                        }.filter { it }
                    activeDownloadsErroredFlow.first()
                }
            }
                .distinctUntilChanged()

            // Use supervisorScope to cancel child jobs when the downloader job is cancelled
            supervisorScope {
                val sourceJobs = mutableMapOf<HttpSource, Job>()
                // Tsuzuki: jobs that were canceled but may still be writing a page
                val endingJobs = mutableMapOf<HttpSource, Job>()
                val downloadJobs = ConcurrentHashMap<Download, Job>()

                // A source runs several of its chapters at once, so a removed one is stopped by itself
                launch {
                    queueState.collect { queue ->
                        downloadJobs.keys.filter { it !in queue }.forEach { downloadJobs.remove(it)?.cancel() }
                    }
                }

                activeDownloadsFlow.collectLatest { activeDownloads ->
                    val activeSources = activeDownloads.map { it.source }
                    val sourceJobsToStop = sourceJobs.filter { it.key !in activeSources }
                    sourceJobsToStop.forEach { (source, job) ->
                        // Tsuzuki: what the job had begun waits again
                        job.invokeOnCompletion {
                            queueState.value
                                .filter { it.source == source && it.status == Download.State.DOWNLOADING }
                                .forEach { it.status = Download.State.QUEUE }
                        }
                        endingJobs[source] = job
                        job.cancel()
                        sourceJobs.remove(source)
                    }

                    val sourcesToStart = activeSources.filter { it !in sourceJobs }
                    sourcesToStart.forEach { source ->
                        sourceJobs[source] = launchSourceJob(source, downloadJobs, endingJobs.remove(source), downloader)
                    }
                }
            }
        }
    }

    /**
     * Downloads the queued chapters of [source] in queue order. They share the source's page slots, and the next
     * chapter starts once every page of the current one has a slot, so slots don't sit idle while a chapter's last
     * pages finish and it's archived.
     */
    private fun CoroutineScope.launchSourceJob(
        source: HttpSource,
        downloadJobs: MutableMap<Download, Job>,
        // Tsuzuki: the canceled job of the same source, which has to end first so the source never serves both
        previousJob: Job?,
        downloader: Job,
    ) = launchIO {
        withContext(NonCancellable) { previousJob?.join() }
        val slots = Semaphore(downloadPreferences.parallelPageLimit().get())
        while (true) {
            // A canceled job can mark a chapter as downloading after it's been reset, so that counts as waiting too
            // Tsuzuki: a retry changes a status only, so it is waited for as well
            val download = combine(queueState, retries) { queue, _ -> queue }
                .map { queue ->
                    queue.firstOrNull {
                        it.source == source &&
                            (it.status == Download.State.QUEUE || it.status == Download.State.DOWNLOADING) &&
                            it !in downloadJobs
                    }
                }
                .filterNotNull()
                .first()
            val pagesStarted = CompletableDeferred<Unit>()
            val job = launchDownloadJob(download, slots, pagesStarted, downloader)
            downloadJobs[download] = job
            job.invokeOnCompletion { downloadJobs.remove(download, job) }
            pagesStarted.await()
        }
    }

    private fun CoroutineScope.launchDownloadJob(
        download: Download,
        slots: Semaphore,
        pagesStarted: CompletableDeferred<Unit>,
        downloader: Job,
    ) = launchIO {
        try {
            downloadChapter(download, slots, pagesStarted)

            // Remove successful download from queue
            if (download.status == Download.State.DOWNLOADED) {
                // Tsuzuki: in one step, so the bar never misses it
                synchronized(progressLock) {
                    finished++
                    removeFromQueue(download)
                }
            }
            downloader.stopIfCurrent { areAllDownloadsFinished() }
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            logcat(LogPriority.ERROR, e)
            downloader.stopIfCurrent {
                notifier.onError(e.message)
                true
            }
        } finally {
            // Also when the chapter fails before its pages, so the source moves on to the next one
            pagesStarted.complete(Unit)
        }
    }

    // Tsuzuki -->
    /**
     * Stops the downloader when this is still its job. A chapter of a job that a reorder or a cancel replaced can end
     * after the next one began, and must not stop that one or the foreground job. Whether the chapter's own job was
     * canceled says nothing, since that also happens when the last chapter of a source fails.
     */
    private fun Job.stopIfCurrent(condition: () -> Boolean) {
        synchronized(queueLock) {
            if (downloaderJob === this && isActive && condition()) stop()
        }
    }

    /** Marks a download as failed. Not from a canceled job, since its successor starts the download again. */
    private suspend fun Download.fail() {
        currentCoroutineContext().ensureActive()
        status = Download.State.ERROR
    }
    // Tsuzuki <--

    /**
     * Destroys the downloader subscriptions.
     */
    private fun cancelDownloaderJob() {
        downloaderJob?.cancel()
    }

    /**
     * Creates a download object for every chapter and adds them to the downloads queue.
     *
     * @param manga the manga of the chapters to download.
     * @param chapters the list of chapters to download.
     * @param autoStart whether to start the downloader after enqueing the chapters.
     * @param retryFailed whether chapters that failed before wait for another try.
     * @return Tsuzuki: what keeps the chapters from starting, null when nothing does.
     */
    suspend fun queueChapters(
        manga: Manga,
        chapters: List<Chapter>,
        autoStart: Boolean,
        retryFailed: Boolean = false,
        sourceDirName: String? = null,
        titleDirName: String? = null,
    ): Pause? {
        if (chapters.isEmpty()) return null

        val source = sourceManager.get(manga.source) as? HttpSource ?: return null

        // KMK -->
        if (source.id == MERGED_SOURCE_ID) return null
        // KMK <--

        val downloadedChapterIds = provider.findDownloadedChapterIds(chapters, manga, source, sourceDirName, titleDirName)

        synchronized(queueLock) {
            // Tsuzuki: paused downloads don't keep new ones of another source waiting, and a pause ends with its last download
            if (queueState.value.none { it.source.id == source.id }) {
                val sourceId = source.id.toString()
                if (sourceId in pausedSources.get()) pausedSources.set(pausedSources.get() - sourceId)
            }
            if (queueState.value.isEmpty()) pausedByReader.set(false)
            val queuedChapterIds = queueState.value.mapTo(HashSet()) { it.chapter.id }
            val chaptersToQueue = chapters.asSequence()
                // Filter out those already downloaded.
                .filter { it.id !in downloadedChapterIds }
                // Add chapters to queue from the start.
                .sortedByDescending { it.sourceOrder }
                // Filter out those already enqueued.
                .filter { it.id !in queuedChapterIds }
                // Create a download for each one.
                .map { Download(source, manga, it, sourceDirName = sourceDirName, titleDirName = titleDirName) }
                .toList()

            // Tsuzuki -->
            val failed = if (!retryFailed) {
                emptyList()
            } else {
                val chapterIds = chapters.mapTo(HashSet()) { it.id }
                queueState.value.filter { it.chapter.id in chapterIds && it.status == Download.State.ERROR }
            }
            if (failed.isNotEmpty()) {
                failed.forEach { it.status = Download.State.QUEUE }
                retries.value++
            }
            // Tsuzuki <--

            if (chaptersToQueue.isNotEmpty() || failed.isNotEmpty()) {
                addAllToQueue(chaptersToQueue)

                // Tsuzuki -->
                if (pausedByReader.get()) return Pause.All
                if (source.id.toString() in pausedSources.get()) return Pause.Source(source.name)
                // Tsuzuki <--

                // Start downloader if needed
                // Tsuzuki: also one that stopped by itself, because of the network, a failure or a restart
                if (autoStart && !isRunning) {
                    val queuedDownloads = queueState.value.count { it.source !is UnmeteredSource }
                    val maxDownloadsFromSource = queueState.value
                        .groupBy { it.source }
                        .filterKeys { it !is UnmeteredSource }
                        .maxOfOrNull { it.value.size }
                        ?: 0
                    if (
                        queuedDownloads > DOWNLOADS_QUEUED_WARNING_THRESHOLD ||
                        maxDownloadsFromSource > CHAPTERS_PER_SOURCE_QUEUE_WARNING_THRESHOLD
                    ) {
                        notifier.onWarning(
                            context.stringResource(
                                MR.strings.download_queue_size_warning,
                                context.stringResource(MR.strings.app_name),
                            ),
                            WARNING_NOTIF_TIMEOUT_MS,
                            NotificationHandler.openUrl(context, LibraryUpdateNotifier.HELP_WARNING_URL),
                        )
                    }
                    startJob(byReader = retryFailed)
                } else if (autoStart && retryFailed) {
                    protectJob()
                }
            }
        }
        return null
    }

    // Tsuzuki -->
    /** What a reader paused. */
    sealed interface Pause {
        data object All : Pause
        class Source(val name: String) : Pause
    }

    /** Remembers whether the reader wants nothing to download, also after a restart. */
    fun setPausedByReader(paused: Boolean) = pausedByReader.set(paused)

    val isPausedByReader: Boolean
        get() = pausedByReader.get() && queueState.value.isNotEmpty()
    // Tsuzuki <--

    /**
     * Downloads a chapter.
     *
     * @param download the chapter to be downloaded.
     * @param slots the page download slots of the chapter's source.
     * @param pagesStarted completed once every page has a slot.
     */
    private suspend fun downloadChapter(
        download: Download,
        slots: Semaphore,
        pagesStarted: CompletableDeferred<Unit>,
    ) {
        // KMK -->
        if (download.source.id == MERGED_SOURCE_ID) return
        // KMK <--

        val mangaDir = provider.getMangaDir(
            /* SY --> */ download.manga.ogTitle /* SY <-- */,
            download.source,
            download.sourceDirName,
            download.titleDirName,
        ).getOrElse { e ->
            download.fail()
            notifier.onError(e.message, download.chapter.name, download.manga.title, download.manga.id)
            return
        }

        val availSpace = DiskUtil.getAvailableStorageSpace(mangaDir)
        if (availSpace != -1L && availSpace < MIN_DISK_SPACE) {
            download.fail()
            notifier.onError(
                context.stringResource(MR.strings.download_insufficient_space),
                download.chapter.name,
                download.manga.title,
                download.manga.id,
            )
            return
        }

        val chapterDirname = provider.getChapterDirName(
            download.chapter.name,
            download.chapter.scanlator,
            download.chapter.url,
        )
        try {
            val tmpDir = mangaDir.createDirectory(chapterDirname + TMP_DIR_SUFFIX)
                ?: throw IOException("Failed to create download directory")
            // If the page list already exists, start from the file
            // Tsuzuki: a failed one gets a new list, since the addresses may be what failed
            val knownPages = download.pages
            val pageList = knownPages?.takeUnless { download.pagesExpired } ?: run {
                // Otherwise, pull page list from network and add them to download object
                val pages = download.source.getPageList(download.chapter.toSChapter())

                if (pages.isEmpty()) {
                    throw Exception(context.stringResource(MR.strings.page_list_empty_error))
                }
                // Don't trust index from source
                val reIndexedPages = pages.mapIndexed { index, page -> Page(index, page.url, page.imageUrl, page.uri) }
                // Tsuzuki: pages on disk are found by number, which means nothing in a list of another length
                if (knownPages != null && knownPages.size != reIndexedPages.size) {
                    tmpDir.listFiles()?.forEach { it.delete() }
                }
                download.pages = reIndexedPages
                reIndexedPages
            }

            val dataSaver = if (sourcePreferences.dataSaverDownloader().get()) {
                DataSaver(download.source, sourcePreferences)
            } else {
                DataSaver.NoOp
            }

            // Delete all temporary (unfinished) files
            tmpDir.listFiles()
                ?.filter { it.extension == "tmp" }
                ?.forEach { it.delete() }

            currentCoroutineContext().ensureActive()
            download.status = Download.State.DOWNLOADING

            // Start downloading images, consider we can have downloaded images already
            coroutineScope {
                pageList.forEach { page ->
                    slots.acquire()
                    // Released on completion, since a page canceled before it starts never runs its body
                    launch(Dispatchers.IO) {
                        // Fetch image URL if necessary
                        if (page.imageUrl.isNullOrEmpty()) {
                            page.status = Page.State.LoadPage
                            try {
                                page.imageUrl = download.source.getImageUrl(page)
                            } catch (e: Throwable) {
                                page.status = Page.State.Error(e)
                            }
                        }

                        getOrDownloadImage(page, download, tmpDir, dataSaver)
                        // Tsuzuki: not from a chapter that was stopped while its page was being written
                        ensureActive()
                        notifier.onProgressChange(now = download.downloadedImages == pageList.size) { runningProgress() }
                    }.invokeOnCompletion { slots.release() }
                }
                pagesStarted.complete(Unit)
            }

            // Do after download completes

            if (!isDownloadSuccessful(download, tmpDir)) {
                download.fail()
                return
            }

            createComicInfoFile(
                tmpDir,
                download.manga,
                download.chapter,
                download.source,
            )

            // Only rename the directory if it's downloaded
            if (downloadPreferences.saveChaptersAsCBZ().get()) {
                archiveChapter(mangaDir, chapterDirname, tmpDir)
            } else {
                // Tsuzuki: the pages stay in the temporary folder, so another try only renames them
                if (!tmpDir.renameTo(chapterDirname)) throw Exception("Failed to rename the downloaded chapter")
            }
            cache.addChapter(chapterDirname, mangaDir, download.manga, download.sourceDirName, download.titleDirName)

            DiskUtil.createNoMediaFile(tmpDir, context)

            download.status = Download.State.DOWNLOADED
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            // If the page list threw, it will resume here
            download.fail()
            logcat(LogPriority.ERROR, error)
            notifier.onError(error.message, download.chapter.name, download.manga.title, download.manga.id)
        }
    }

    /**
     * Gets the image from the filesystem if it exists or downloads it otherwise.
     *
     * @param page the page to download.
     * @param download the download of the page.
     * @param tmpDir the temporary directory of the download.
     */
    private suspend fun getOrDownloadImage(page: Page, download: Download, tmpDir: UniFile, dataSaver: DataSaver) {
        // If the image URL is empty, do nothing
        if (page.imageUrl == null) {
            return
        }

        val digitCount = (download.pages?.size ?: 0).toString().length.coerceAtLeast(3)
        val filename = "%0${digitCount}d".format(Locale.ENGLISH, page.number)
        val tmpFile = tmpDir.findFile("$filename.tmp")

        // Delete temp file if it exists
        tmpFile?.delete()

        // Try to find the image file
        val imageFile = tmpDir.listFiles()?.firstOrNull {
            it.name!!.startsWith("$filename.") || it.name!!.startsWith("${filename}__001")
        }

        try {
            // If the image is already downloaded, do nothing. Otherwise download from network
            val file = when {
                imageFile != null -> imageFile
                chapterCache.isImageInCache(page.imageUrl!!) ->
                    copyImageFromCache(chapterCache.getImageFile(page.imageUrl!!), tmpDir, filename)
                        ?: downloadImage(page, download.source, tmpDir, filename, dataSaver)
                else -> downloadImage(page, download.source, tmpDir, filename, dataSaver)
            }

            // When the page is ready, set page path, progress (just in case) and status
            splitTallImageIfNeeded(page, tmpDir)

            page.uri = file.uri
            page.progress = 100
            page.status = Page.State.Ready
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            // Mark this page as error and allow to download the remaining
            page.progress = 0
            page.status = Page.State.Error(e)
            notifier.onError(e.message, download.chapter.name, download.manga.title, download.manga.id)
        }
    }

    /**
     * Downloads the image from network to a file in tmpDir.
     *
     * @param page the page to download.
     * @param source the source of the page.
     * @param tmpDir the temporary directory of the download.
     * @param filename the filename of the image.
     */
    private suspend fun downloadImage(
        page: Page,
        source: HttpSource,
        tmpDir: UniFile,
        filename: String,
        dataSaver: DataSaver,
    ): UniFile {
        page.status = Page.State.DownloadImage
        page.progress = 0
        return flow {
            val response = dev.errnolink.tsuzuki.network.HostGate.pages.pass(page.imageUrl) { source.getImage(page, dataSaver) }
            emit(saveImage(response, tmpDir, filename))
        }
            // Retry 3 times, waiting 2, 4 and 8 seconds between attempts.
            // Tsuzuki: the E-Hentai source has tried again already when it says stop
            .retryWhen { cause, attempt ->
                if (attempt < 3 && cause !is EhStoppedException) {
                    delay((2L shl attempt.toInt()) * 1000)
                    // SY -->
                    if (source.isEhBasedSource()) {
                        page.imageUrl = source.getImageUrl(page)
                    }
                    // SY <--
                    true
                } else {
                    false
                }
            }
            .first()
    }

    /**
     * Saves the image in the network response to a file in tmpDir.
     */
    private fun saveImage(
        response: Response,
        tmpDir: UniFile,
        filename: String,
    ): UniFile = response.use {
        if (!response.isSuccessful) {
            throw Exception("HTTP ${response.code} from ${response.request.url.host}")
        }
        val file = tmpDir.createFile("$filename.tmp")
            ?: throw IOException("Failed to create temporary page file")
        try {
            response.body.source().saveTo(file.openOutputStream())
            val extension = ImageUtil.findImageType { file.openInputStream() }?.extension
                ?: throw Exception("The page is not an image")
            if (!file.renameTo("$filename.$extension")) {
                throw Exception("Failed to rename the downloaded page")
            }
        } catch (e: Exception) {
            file.delete()
            throw e
        }
        file
    }

    /**
     * Copies the image from cache to file in tmpDir.
     */
    private fun copyImageFromCache(cacheFile: File, tmpDir: UniFile, filename: String): UniFile? {
        val extension = ImageUtil.findImageType { cacheFile.inputStream() } ?: run {
            cacheFile.delete()
            return null
        }
        val tmpFile = tmpDir.createFile("$filename.tmp")
            ?: throw IOException("Failed to create temporary page file")
        try {
            cacheFile.inputStream().use { input ->
                tmpFile.openOutputStream().use { output ->
                    input.copyTo(output)
                }
            }
            if (!tmpFile.renameTo("$filename.${extension.extension}")) {
                throw IOException("Failed to rename cached page")
            }
        } catch (e: Exception) {
            tmpFile.delete()
            throw e
        }
        cacheFile.delete()
        return tmpFile
    }

    private fun splitTallImageIfNeeded(page: Page, tmpDir: UniFile) {
        if (!downloadPreferences.splitTallImages().get()) return

        try {
            val filenamePrefix = "%03d".format(Locale.ENGLISH, page.number)
            val imageFile = tmpDir.listFiles()?.firstOrNull { it.name.orEmpty().startsWith(filenamePrefix) }
                ?: error(context.stringResource(MR.strings.download_notifier_split_page_not_found, page.number))

            // If the original page was previously split, then skip
            if (imageFile.name.orEmpty().startsWith("${filenamePrefix}__")) return

            ImageUtil.splitTallImage(
                tmpDir,
                imageFile,
                filenamePrefix,
            )
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to split downloaded image" }
        }
    }

    /**
     * Checks if the download was successful.
     *
     * @param download the download to check.
     * @param tmpDir the directory where the download is currently stored.
     */
    private fun isDownloadSuccessful(
        download: Download,
        tmpDir: UniFile,
    ): Boolean {
        // Page list hasn't been initialized
        val downloadPageCount = download.pages?.size ?: return false

        // Ensure that all pages have been downloaded
        if (download.downloadedImages != downloadPageCount) {
            return false
        }

        // Ensure that the chapter folder has all the pages
        val downloadedImagesCount = tmpDir.listFiles().orEmpty().count {
            val fileName = it.name.orEmpty()
            when {
                fileName in listOf(COMIC_INFO_FILE, NOMEDIA_FILE) -> false
                fileName.endsWith(".tmp") -> false
                // Only count the first split page and not the others
                fileName.contains("__") && !fileName.endsWith("__001.jpg") -> false
                else -> true
            }
        }
        return downloadedImagesCount == downloadPageCount
    }

    /**
     * Archive the chapter pages as a CBZ.
     */
    private fun archiveChapter(
        mangaDir: UniFile,
        dirname: String,
        tmpDir: UniFile,
    ) {
        // SY -->
        val encrypt = CbzCrypto.getPasswordProtectDlPref() && CbzCrypto.isPasswordSet()
        // SY <--

        val zipName = "$dirname.cbz$TMP_DIR_SUFFIX"
        mangaDir.findFile(zipName)?.takeIf { it.isFile }?.delete()
        val zip = mangaDir.createFile(zipName)
        if (zip?.isFile != true) throw Exception("Failed to create CBZ file for downloaded chapter")
        try {
            ZipWriter(context, zip, /* SY --> */ encrypt /* SY <-- */).use { writer ->
                tmpDir.listFiles()?.forEach { file ->
                    writer.write(file)
                }
            }
            if (!zip.renameTo("$dirname.cbz")) {
                throw Exception("Failed to create CBZ file for downloaded chapter")
            }
        } catch (e: Exception) {
            zip.delete()
            throw e
        }
        tmpDir.delete()
    }

    /**
     * Creates a ComicInfo.xml file inside the given directory.
     */
    private suspend fun createComicInfoFile(
        dir: UniFile,
        manga: Manga,
        chapter: Chapter,
        source: HttpSource,
    ) {
        val categories = getCategories.await(manga.id).map { it.name.trim() }.takeUnless { it.isEmpty() }
        val urls = getTracks.await(manga.id)
            .mapNotNull { track ->
                track.remoteUrl.takeUnless { url -> url.isBlank() }?.trim()
            }
            .plus(source.getChapterUrl(chapter.toSChapter()).trim())
            .distinct()

        val comicInfo = getComicInfo(
            manga,
            chapter,
            urls,
            categories,
            source.name,
        )

        // Remove the old file
        dir.findFile(COMIC_INFO_FILE)?.delete()
        (dir.createFile(COMIC_INFO_FILE) ?: throw IOException("Failed to create ComicInfo file")).openOutputStream().use {
            val comicInfoString = xml.encodeToString(ComicInfo.serializer(), comicInfo)
            it.write(comicInfoString.toByteArray())
        }
    }

    /**
     * Returns true if all the queued downloads are in DOWNLOADED or ERROR state.
     */
    private fun areAllDownloadsFinished(): Boolean {
        // Tsuzuki: those of a paused source wait for it, not for the downloader
        return queueState.value.none { it.status.value <= Download.State.DOWNLOADING.value && !it.isSourcePaused }
    }

    // Tsuzuki -->
    /** How far the queue is, without the sources that are paused. Null when nothing runs or waits. */
    private fun progress(): DownloadProgress? = synchronized(progressLock) {
        DownloadProgress.of(queueState.value.filter { !it.isSourcePaused }, finished)
    }

    /** The same, or null when nothing runs, as after a pause. */
    private fun runningProgress(): DownloadProgress? = progress()?.takeIf { it.current.status == Download.State.DOWNLOADING }

    /** What the job that runs the downloads shows when it begins. */
    fun progressNotification(): Notification = notifier.progressNotification(progress())
    // Tsuzuki <--

    private fun addAllToQueue(downloads: List<Download>) {
        _queueState.update {
            // Callers filter off the queue's thread, so a chapter may have been queued in the meantime
            val queuedChapterIds = it.mapTo(HashSet()) { download -> download.chapter.id }
            val toAdd = downloads.filter { download -> download.chapter.id !in queuedChapterIds }
            toAdd.forEach { download ->
                download.status = Download.State.QUEUE
            }
            store.addAll(toAdd)
            it + toAdd
        }
    }

    // Tsuzuki: in one step, so nobody finds the queue empty in between and stops the download job
    private fun replaceQueue(downloads: List<Download>) {
        val new = downloads.distinctBy { it.chapter.id }
        _queueState.update { queue ->
            (queue - new.toSet()).forEach {
                if (it.status == Download.State.DOWNLOADING || it.status == Download.State.QUEUE) {
                    it.status = Download.State.NOT_DOWNLOADED
                }
            }
            new.forEach { it.status = Download.State.QUEUE }
            store.replace(queue, new)
            new
        }
    }

    private fun removeFromQueue(download: Download) {
        _queueState.update {
            store.remove(download)
            if (download.status == Download.State.DOWNLOADING || download.status == Download.State.QUEUE) {
                download.status = Download.State.NOT_DOWNLOADED
            }
            it - download
        }
    }

    private inline fun removeFromQueueIf(predicate: (Download) -> Boolean) {
        _queueState.update { queue ->
            val downloads = queue.filter { predicate(it) }
            store.removeAll(downloads)
            downloads.forEach { download ->
                if (download.status == Download.State.DOWNLOADING || download.status == Download.State.QUEUE) {
                    download.status = Download.State.NOT_DOWNLOADED
                }
            }
            queue - downloads.toSet()
        }
    }

    fun removeFromQueue(chapters: List<Chapter>) {
        val chapterIds = chapters.map { it.id }
        store.forget { _, chapterId -> chapterId in chapterIds }
        removeFromQueueIf { it.chapter.id in chapterIds }
    }

    /**
     * Removes [chapters] from the queue. A running downloader is paused and started again, or
     * stopped when the queue is left empty.
     */
    fun removeFromQueueAndRestart(chapters: List<Chapter>) {
        if (chapters.isEmpty()) return
        val chapterIds = chapters.mapTo(HashSet(chapters.size)) { it.id }
        store.forget { _, chapterId -> chapterId in chapterIds }
        removeFromQueueAndRestartIf { it.chapter.id in chapterIds }
    }

    /**
     * Removes every download of [manga] from the queue. A running downloader is paused and started
     * again, or stopped when the queue is left empty.
     */
    fun removeFromQueueAndRestart(manga: Manga) {
        store.forget { mangaId, _ -> mangaId == manga.id }
        removeFromQueueAndRestartIf { it.manga.id == manga.id }
    }

    private inline fun removeFromQueueAndRestartIf(predicate: (Download) -> Boolean) {
        synchronized(queueLock) {
            if (queueState.value.none(predicate)) return

            val wasRunning = isRunning
            if (wasRunning) {
                pause()
            }

            removeFromQueueIf(predicate)

            if (queueState.value.isEmpty()) {
                stop()
            } else if (wasRunning && !start()) {
                // Tsuzuki: only paused sources are left
                stop()
            }
        }
    }

    private fun internalClearQueue() {
        _queueState.update {
            it.forEach { download ->
                if (download.status == Download.State.DOWNLOADING || download.status == Download.State.QUEUE) {
                    download.status = Download.State.NOT_DOWNLOADED
                }
            }
            store.clear()
            emptyList()
        }
        finished = 0
    }

    /**
     * Replaces the queue with the list [reorder] builds from the current queue, or leaves it alone
     * when [reorder] returns null.
     */
    fun updateQueue(reorder: (List<Download>) -> List<Download>?) {
        synchronized(queueLock) {
            val downloads =
                reorder(queueState.value)?.filter { it.status != Download.State.DOWNLOADED }
                    ?: return
            val wasRunning = isRunning

            if (downloads.isEmpty()) {
                // Tsuzuki: clearing the queue would also drop what waits for its source
                cancelDownloaderJob()
                removeFromQueueIf { true }
                notifier.dismissProgress()
                stop()
                return
            }

            pause()
            replaceQueue(downloads)

            // Tsuzuki: false when only paused sources are left
            if (wasRunning && !start()) stop()
        }
    }

    companion object {
        const val TMP_DIR_SUFFIX = "_tmp"

        // Tsuzuki: how long the download job waits for the sources of the stored queue
        private val SOURCES_WAIT = 15.seconds
        const val WARNING_NOTIF_TIMEOUT_MS = 30_000L
        const val CHAPTERS_PER_SOURCE_QUEUE_WARNING_THRESHOLD = 15
        private const val DOWNLOADS_QUEUED_WARNING_THRESHOLD = 30

        /** Tsuzuki: fewer chapters are done before the system would interrupt them. */
        internal const val LONG_QUEUE = 5
    }
}

// Arbitrary minimum required space to start a download: 200 MB
private const val MIN_DISK_SPACE = 200L * 1024 * 1024
