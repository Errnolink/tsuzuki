package eu.kanade.tachiyomi.data.download

import android.content.Context
import com.hippo.unifile.UniFile
import dev.errnolink.tsuzuki.data.merge.use.asOriginManga
import dev.errnolink.tsuzuki.data.merge.use.isMergeUseEnabled
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.util.system.toast
import exh.log.xLogE
import exh.source.MERGED_SOURCE_ID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.runBlocking
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.storage.extension
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.isOriginRemoved
import tachiyomi.domain.manga.repository.MergeOriginRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * This class is used to manage chapter downloads in the application. It must be instantiated once
 * and retrieved through dependency injection. You can use this class to queue new chapters or query
 * downloaded chapters.
 */
class DownloadManager(
    private val context: Context,
    private val provider: DownloadProvider = Injekt.get(),
    private val cache: DownloadCache = Injekt.get(),
    private val getCategories: GetCategories = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val downloadPreferences: DownloadPreferences = Injekt.get(),
    private val getManga: GetManga = Injekt.get(),
    private val mergeOriginRepository: MergeOriginRepository? = null,
) {

    /**
     * Downloader whose only task is to download chapters.
     */
    private val downloader = Downloader(context, provider, cache)

    val isRunning: Boolean
        get() = downloader.isRunning

    /**
     * Queue to delay the deletion of a list of chapters until triggered.
     */
    private val pendingDeleter = DownloadPendingDeleter(context)

    val queueState
        get() = downloader.queueState

    // For use by DownloadService only
    fun downloaderStart() = downloader.start()
    suspend fun awaitRestored() = downloader.awaitRestored()
    fun progressNotification() = downloader.progressNotification()
    fun downloaderStop(reason: String? = null) = downloader.stop(reason)

    val isDownloaderRunning
        get() = DownloadJob.isRunningFlow(context)

    /**
     * Tells the downloader to begin downloads.
     */
    // Tsuzuki: a long queue a reader started may run as a transfer, one the app started may not
    fun startDownloads(byReader: Boolean = false) {
        // Tsuzuki: only the reader ends their own pause, see [resumeDownloads]
        if (downloader.isPausedByReader) return
        // The system can end the foreground job by itself, and then Play has to bring it back
        if (downloader.isRunning && DownloadJob.isRunning(context)) {
            if (byReader) downloader.protectJob()
            return
        }

        downloader.startJob(byReader)
    }

    // Tsuzuki -->
    /** A reader asks for downloads to go on: also those of paused sources when there are no others. */
    fun resumeDownloads(onScreen: Boolean = true) {
        downloader.setPausedByReader(false)
        downloader.resumeSourcesIfAllPaused()
        startDownloads(byReader = onScreen)
    }

    fun pauseSource(sourceId: Long) = downloader.pauseSource(sourceId)

    fun resumeSource(sourceId: Long) {
        downloader.setPausedByReader(false)
        downloader.resumeSource(sourceId)
        startDownloads(byReader = true)
    }

    fun retry(download: Download) {
        downloader.setPausedByReader(false)
        downloader.retry(download)
        startDownloads(byReader = true)
    }

    /** The system ended the job, which comes back by itself: the downloads wait for it in the queue. */
    fun interruptDownloads() = downloader.interrupt()

    /** The same while there is no network, with the reason. */
    fun waitForNetwork(reason: String) = downloader.waitForNetwork(reason)

    val isPausedByReader
        get() = downloader.isPausedByReader

    /** The reader pauses everything, which stays so until they resume it. */
    fun pauseDownloadsByReader() {
        downloader.setPausedByReader(true)
        pauseDownloads()
    }
    // Tsuzuki <--

    /**
     * Tells the downloader to pause downloads.
     */
    fun pauseDownloads() {
        downloader.pause()
        downloader.stop()
    }

    /**
     * Empties the download queue.
     */
    fun clearQueue() {
        downloader.clearQueue()
        downloader.stop()
    }

    /**
     * Returns the download from queue if the chapter is queued for download
     * else it will return null which means that the chapter is not queued for download
     *
     * @param chapterId the chapter to check.
     */
    fun getQueuedDownloadOrNull(chapterId: Long): Download? {
        return queueState.value.find { it.chapter.id == chapterId }
    }

    fun getQueuedDownloadsByChapterId(): Map<Long, Download> {
        return queueState.value.associateBy { it.chapter.id }
    }

    // Tsuzuki -->
    private data class DownloadTarget(
        val manga: Manga,
        val chapters: List<Chapter>,
        val sourceDirName: String? = null,
        val titleDirName: String? = null,
    )

    private fun originRepoOrNull(): MergeOriginRepository? =
        if (!isMergeUseEnabled()) null else mergeOriginRepository ?: runCatching { Injekt.get<MergeOriginRepository>() }.getOrNull()

    suspend fun getDownloadedChapterIds(chapters: List<Chapter>, manga: Manga): Set<Long> {
        return targetsOf(manga, chapters).flatMapTo(HashSet()) { target ->
            if (target.sourceDirName == null && target.titleDirName == null) {
                cache.getDownloadedChapterIds(target.chapters, target.manga.ogTitle, target.manga.source)
            } else {
                cache.getDownloadedChapterIds(
                    target.chapters,
                    target.manga.ogTitle,
                    target.manga.source,
                    target.sourceDirName,
                    target.titleDirName,
                )
            }
        }
    }

    /** The titles and folder tokens [chapters] are stored under. A merged title has no files of its own, only its sources/origins do. */
    private suspend fun targetsOf(manga: Manga, chapters: List<Chapter>): List<DownloadTarget> {
        if (manga.source == MERGED_SOURCE_ID) {
            return chapters.groupBy { it.mangaId }.mapNotNull { (id, owned) ->
                getManga.await(id)?.let { DownloadTarget(it, owned) }
            }
        }
        val originRepo = originRepoOrNull()
        if (originRepo != null && chapters.any { it.originId != null }) {
            val converted = originRepo.getConvertedInfo(manga.id)
            return chapters.groupBy { it.originId }.map { (originId, owned) ->
                val origin = converted?.originById(originId) ?: originId?.let { originRepo.getOriginById(it) }
                if (origin != null) {
                    DownloadTarget(
                        manga = origin.asOriginManga(manga),
                        chapters = owned,
                        sourceDirName = origin.sourceDir,
                        titleDirName = origin.titleDir,
                    )
                } else {
                    DownloadTarget(manga, owned)
                }
            }
        }
        return listOf(DownloadTarget(manga, chapters))
    }
    // Tsuzuki <--

    fun startDownloadNow(chapterId: Long) {
        // If not in queue try to start a new download
        val toAdd =
            getQueuedDownloadOrNull(chapterId) ?: runBlocking { Download.fromChapterId(chapterId) } ?: return
        reorderQueue { queue -> queue.withDownloadsFirst(listOf(toAdd)) }
        downloader.setPausedByReader(false)
        // Tsuzuki: "now" ends the pause of its source, and only of that one
        if (toAdd.source.id.toString() in downloadPreferences.pausedSources().get()) return resumeSource(toAdd.source.id)
        startDownloads(byReader = true)
    }

    /**
     * Reorders the download queue.
     */
    fun reorderQueue(reorder: (List<Download>) -> List<Download>?) {
        downloader.updateQueue(reorder)
    }

    /**
     * Tells the downloader to enqueue the given list of chapters.
     *
     * @param manga the manga of the chapters.
     * @param chapters the list of chapters to enqueue.
     * @param autoStart whether to start the downloader after enqueing the chapters.
     * @param asked whether a reader asked for exactly these chapters, who then hears when a pause keeps them waiting.
     */
    suspend fun downloadChapters(
        manga: Manga,
        chapters: List<Chapter>,
        autoStart: Boolean = true,
        asked: Boolean = autoStart,
    ) {
        // Tsuzuki -->
        val pause = targetsOf(manga, chapters).mapNotNull { target ->
            downloader.queueChapters(
                target.manga,
                target.chapters,
                autoStart,
                retryFailed = asked,
                sourceDirName = target.sourceDirName,
                titleDirName = target.titleDirName,
            )
        }.firstOrNull()
        if (!asked || pause == null) return
        val message = when (pause) {
            Downloader.Pause.All -> context.stringResource(MR.strings.tsuzuki_download_waits)
            is Downloader.Pause.Source -> context.stringResource(MR.strings.tsuzuki_download_waits_source, pause.name)
        }
        withUIContext { context.toast(message) }
        // Tsuzuki <--
    }

    /**
     * Tells the downloader to enqueue the given list of downloads at the start of the queue.
     *
     * @param downloads the list of downloads to enqueue.
     */
    fun addDownloadsToStartOfQueue(downloads: List<Download>) {
        if (downloads.isEmpty()) return
        reorderQueue { queue -> queue.withDownloadsFirst(downloads) }
        if (!DownloadJob.isRunning(context)) startDownloads()
    }

    /**
     * Builds the page list of a downloaded chapter.
     *
     * @param source the source of the chapter.
     * @param manga the manga of the chapter.
     * @param chapter the downloaded chapter.
     * @return the list of pages from the chapter.
     */
    fun buildPageList(
        source: Source,
        manga: Manga,
        chapter: Chapter,
        sourceDirName: String? = null,
        mangaDirName: String? = null,
    ): List<Page> {
        val chapterDir = provider.findChapterDir(
            chapter.name,
            chapter.scanlator,
            chapter.url,
            // SY -->
            manga.ogTitle,
            // SY <--
            source,
            sourceDirName,
            mangaDirName,
        )
        val files = chapterDir?.listFiles().orEmpty()
            .filter { it.isFile && ImageUtil.isImage(it.name) { it.openInputStream() } }

        if (files.isEmpty()) {
            throw Exception(context.stringResource(MR.strings.page_list_empty_error))
        }

        return files.sortedBy { it.name }
            .mapIndexed { i, file ->
                Page(i, uri = file.uri).apply { status = Page.State.Ready }
            }
    }

    /**
     * Returns true if the chapter is downloaded.
     *
     * @param chapterName the name of the chapter to query.
     * @param chapterScanlator scanlator of the chapter to query
     * @param mangaTitle the title of the manga to query.
     * @param sourceId the id of the source of the chapter.
     * @param skipCache whether to skip the directory cache and check in the filesystem.
     */
    fun isChapterDownloaded(
        chapterName: String,
        chapterScanlator: String?,
        chapterUrl: String,
        mangaTitle: String,
        sourceId: Long,
        skipCache: Boolean = false,
    ): Boolean {
        return cache.isChapterDownloaded(chapterName, chapterScanlator, chapterUrl, mangaTitle, sourceId, skipCache)
    }

    fun isChapterDownloaded(
        chapterName: String,
        chapterScanlator: String?,
        chapterUrl: String,
        mangaTitle: String,
        sourceId: Long,
        skipCache: Boolean = false,
        sourceDirName: String?,
        mangaDirName: String?,
    ): Boolean {
        if (sourceDirName == null && mangaDirName == null) {
            return cache.isChapterDownloaded(chapterName, chapterScanlator, chapterUrl, mangaTitle, sourceId, skipCache)
        }
        return cache.isChapterDownloaded(
            chapterName,
            chapterScanlator,
            chapterUrl,
            mangaTitle,
            sourceId,
            skipCache,
            sourceDirName,
            mangaDirName,
        )
    }

    /**
     * Returns the amount of downloaded chapters.
     */
    fun getDownloadCount(): Int {
        return cache.getTotalDownloadCount()
    }

    /**
     * Returns the amount of downloaded chapters for a manga without blocking the calling thread.
     */
    suspend fun awaitDownloadCount(manga: Manga): Int = withIOContext {
        val originRepo = originRepoOrNull()
        if (originRepo != null) {
            val origins = originRepo.getActiveOrigins(manga.id)
            if (origins.isNotEmpty()) {
                return@withIOContext origins
                    .distinctBy { origin ->
                        val originTitle = origin.asOriginManga(manga).ogTitle
                        (origin.sourceDir?.takeIf { it.isNotBlank() } ?: origin.source.toString()) to
                            (origin.titleDir?.takeIf { it.isNotBlank() } ?: originTitle)
                    }
                    .sumOf { origin ->
                        val originManga = origin.asOriginManga(manga)
                        cache.getDownloadCount(
                            originManga.ogTitle,
                            origin.source,
                            origin.sourceDir,
                            origin.titleDir,
                        )
                    }
            }
        }
        cache.getDownloadCount(manga)
    }

    /**
     * Returns the amount of downloaded chapters for a manga.
     * Prefer [awaitDownloadCount] from coroutines so the calling thread is never blocked.
     *
     * @param manga the manga to check.
     */
    fun getDownloadCount(manga: Manga): Int = runBlocking(Dispatchers.IO) {
        awaitDownloadCount(manga)
    }

    fun cancelQueuedDownloads(downloads: List<Download>) {
        removeFromDownloadQueue(downloads.map { it.chapter })
    }

    /**
     * Deletes the directories of a list of downloaded chapters.
     *
     * @param chapters the list of chapters to delete.
     * @param manga the manga of the chapters.
     * @param source the source of the chapters.
     */
    fun deleteChapters(
        chapters: List<Chapter>,
        manga: Manga,
        source: Source,
        // KMK -->
        /** Ignore categories exclusion */
        ignoreCategoryExclusion: Boolean = false,
        // KMK <--
    ) {
        launchIO {
            val filteredChapters = getChaptersToDelete(
                chapters,
                manga,
                // KMK -->
                ignoreCategoryExclusion,
                // KMK <--
            )
            if (filteredChapters.isEmpty()) {
                return@launchIO
            }

            removeFromDownloadQueue(filteredChapters)

            // Tsuzuki: a merged title's chapters are deleted from their own sources/origins
            targetsOf(manga, filteredChapters).forEach { target ->
                val owner = target.manga
                val owned = target.chapters
                val ownerSource = if (owner === manga && target.sourceDirName == null) {
                    source
                } else {
                    sourceManager.getOrStub(owner.source)
                }
                val (mangaDir, chapterDirs) = provider.findChapterDirs(
                    owned,
                    owner,
                    ownerSource,
                    target.sourceDirName,
                    target.titleDirName,
                )
                chapterDirs.forEach { it.delete() }
                cache.removeChapters(owned, owner, target.sourceDirName, target.titleDirName)

                // Delete manga directory if empty
                if (mangaDir?.listFiles()?.isEmpty() == true) {
                    deleteManga(
                        owner,
                        ownerSource,
                        removeQueued = false,
                        sourceDirName = target.sourceDirName,
                        mangaDirName = target.titleDirName,
                        // Only this folder is empty; the title's other sources keep theirs.
                        onlyThisFolder = true,
                    )
                }
            }
        }
    }

    /**
     * Deletes the directory of a downloaded manga.
     *
     * @param manga the manga to delete.
     * @param source the source of the manga.
     * @param removeQueued whether to also remove queued downloads.
     */
    fun deleteManga(
        manga: Manga,
        source: Source,
        removeQueued: Boolean = true,
        sourceDirName: String? = null,
        mangaDirName: String? = null,
        onlyThisFolder: Boolean = false,
    ) {
        launchIO {
            if (removeQueued) {
                downloader.removeFromQueueAndRestart(manga)
            }
            if (!onlyThisFolder && sourceDirName == null && mangaDirName == null) {
                val converted = originRepoOrNull()?.getConvertedInfo(manga.id)
                if (converted != null) {
                    converted.activeOrigins.forEach { origin ->
                        val originManga = origin.asOriginManga(manga)
                        val originSource = sourceManager.getOrStub(origin.source)
                        provider.findMangaDir(originManga.ogTitle, originSource, origin.sourceDir, origin.titleDir)?.delete()
                        cache.removeManga(originManga, origin.sourceDir, origin.titleDir)
                        if (!originSource.isLocal()) {
                            val originSourceDir = provider.findSourceDir(originSource, origin.sourceDir)
                            if (originSourceDir?.listFiles()?.isEmpty() == true) {
                                originSourceDir.delete()
                                cache.removeSource(originSource, origin.sourceDir)
                            }
                        }
                    }
                    return@launchIO
                }
            }
            provider.findMangaDir(/* SY --> */ manga.ogTitle /* SY <-- */, source, sourceDirName, mangaDirName)?.delete()
            cache.removeManga(manga, sourceDirName, mangaDirName)

            // KMK -->
            if (source.isLocal()) return@launchIO
            // KMK <--

            // Delete source directory if empty
            val sourceDir = provider.findSourceDir(source, sourceDirName)
            if (sourceDir?.listFiles()?.isEmpty() == true) {
                sourceDir.delete()
                cache.removeSource(source, sourceDirName)
            }
        }
    }

    private fun removeFromDownloadQueue(chapters: List<Chapter>) {
        downloader.removeFromQueueAndRestart(chapters)
    }

    // SY -->
    /**
     * return the list of all manga folders
     */
    fun getMangaFolders(source: Source): List<UniFile> {
        return provider.findSourceDir(source)?.listFiles()?.toList().orEmpty()
    }

    /**
     * Deletes the directories of chapters that were read or have no match
     *
     * @param allChapters the list of chapters to delete.
     * @param manga the manga of the chapters.
     * @param source the source of the chapters.
     */
    suspend fun cleanupChapters(
        allChapters: List<Chapter>,
        manga: Manga,
        source: Source,
        removeRead: Boolean,
        removeNonFavorite: Boolean,
    ): Int {
        val originRepo = originRepoOrNull()
        if (originRepo != null) {
            val converted = originRepo.getConvertedInfo(manga.id)
            if (converted != null) {
                var cleaned = 0
                // Two listings may keep their files in one folder; it is cleaned once, with the chapters of both.
                val folders = converted.activeOrigins.groupBy { (it.sourceDir ?: "${it.source}") to (it.titleDir ?: it.title) }
                for (sharing in folders.values) {
                    val origin = sharing.first()
                    val originIds = sharing.map { it.id }
                    val originManga = origin.asOriginManga(manga)
                    val originSource = sourceManager.getOrStub(origin.source)
                    val originChapters = allChapters.filter { it.originId in originIds && !it.isOriginRemoved }
                    cleaned += cleanupOriginFolder(
                        allChapters = originChapters,
                        owner = manga,
                        originManga = originManga,
                        source = originSource,
                        sourceDirName = origin.sourceDir,
                        mangaDirName = origin.titleDir,
                        removeRead = removeRead,
                        removeNonFavorite = removeNonFavorite,
                    )
                }
                return cleaned
            }
            val liveOrigin = originRepo.getLiveOriginByKey(manga.source, manga.url)
            if (liveOrigin != null && liveOrigin.mangaId != manga.id && getManga.await(liveOrigin.mangaId)?.favorite == true) {
                return 0
            }
        }

        return cleanupOriginFolder(
            allChapters = allChapters,
            owner = manga,
            originManga = manga,
            source = source,
            sourceDirName = null,
            mangaDirName = null,
            removeRead = removeRead,
            removeNonFavorite = removeNonFavorite,
        )
    }

    /**
     * Scans download folders for [sources] and cleans unmatched/read/non-favorite entries without
     * treating live `merge_origin` folders as orphaned.
     */
    suspend fun cleanupSourceDownloads(
        mangaList: List<Manga>,
        sources: List<Source>,
        getChapters: suspend (Long) -> List<Chapter>,
        removeRead: Boolean,
        removeNonFavorite: Boolean,
    ): Int {
        var foldersCleared = 0
        val mangaById = mangaList.associateBy { it.id }
        val activeOriginsByManga = originRepoOrNull()?.getAllActiveOriginsByMangaId().orEmpty()
        val liveOrigins = activeOriginsByManga.values.flatten()
        val chaptersCache = mutableMapOf<Long, List<Chapter>>()

        sources.forEach { source ->
            val sourceDirName = provider.getSourceDirName(source)
            val mangaFolders = getMangaFolders(source)
            val sourceManga = mangaList
                .asSequence()
                .filter { it.source == source.id }
                .map { it to provider.getMangaDirName(it.ogTitle) }
                .toList()
            val sourceOrigins = liveOrigins.filter { origin ->
                origin.source == source.id ||
                    (!origin.sourceDir.isNullOrBlank() && origin.sourceDir.equals(sourceDirName, ignoreCase = true))
            }

            mangaFolders.forEach mangaFolder@{ mangaFolder ->
                val folderName = mangaFolder.name ?: return@mangaFolder
                val matchedOrigins = sourceOrigins.filter { origin ->
                    val owner = mangaById[origin.mangaId]
                    val expectedDir = origin.titleDir?.takeIf { it.isNotBlank() }
                        ?: provider.getMangaDirName(origin.title?.takeIf { it.isNotBlank() } ?: owner?.ogTitle.orEmpty())
                    expectedDir == folderName
                }
                val matchedOrigin = matchedOrigins.firstOrNull()
                if (matchedOrigin != null) {
                    val owner = mangaById[matchedOrigin.mangaId] ?: return@mangaFolder
                    // Another title keeps its files here too, and which file is whose is not known.
                    val shared = matchedOrigins.any { it.mangaId != owner.id } ||
                        sourceManga.any { (manga, dirName) -> dirName == folderName && manga.favorite && manga.id != owner.id }
                    if (shared) return@mangaFolder
                    val originIds = matchedOrigins.map { it.id }
                    val allOwnerChapters = chaptersCache.getOrPut(owner.id) { getChapters(owner.id) }
                    val originChapters = allOwnerChapters.filter { it.originId in originIds && !it.isOriginRemoved }
                    foldersCleared += cleanupOriginFolder(
                        allChapters = originChapters,
                        owner = owner,
                        originManga = matchedOrigin.asOriginManga(owner),
                        source = sourceManager.getOrStub(matchedOrigin.source),
                        sourceDirName = matchedOrigin.sourceDir ?: sourceDirName,
                        mangaDirName = matchedOrigin.titleDir ?: folderName,
                        removeRead = removeRead,
                        removeNonFavorite = removeNonFavorite,
                    )
                    return@mangaFolder
                }

                val manga = sourceManga.find { (_, dirName) -> dirName == folderName }?.first
                if (manga == null) {
                    foldersCleared += 1 + mangaFolder.listFiles().orEmpty().size
                    mangaFolder.delete()
                } else {
                    val chapterList = chaptersCache.getOrPut(manga.id) { getChapters(manga.id) }
                    foldersCleared += cleanupChapters(
                        chapterList,
                        manga,
                        source,
                        removeRead,
                        removeNonFavorite,
                    )
                }
            }
        }
        return foldersCleared
    }

    private suspend fun cleanupOriginFolder(
        allChapters: List<Chapter>,
        owner: Manga,
        originManga: Manga,
        source: Source,
        sourceDirName: String?,
        mangaDirName: String?,
        removeRead: Boolean,
        removeNonFavorite: Boolean,
    ): Int {
        var cleaned = 0

        if (removeNonFavorite && !owner.favorite && queuedChapterIds(owner).isEmpty()) {
            val mangaFolder = provider.findMangaDir(originManga.ogTitle, source, sourceDirName, mangaDirName)
                ?: return 0
            cleaned += 1 + mangaFolder.listFiles().orEmpty().size
            mangaFolder.delete()
            cache.removeManga(originManga, sourceDirName, mangaDirName)
            return cleaned
        }

        val filesWithNoChapter = provider.findUnmatchedChapterDirs(
            allChapters,
            originManga,
            source,
            sourceDirName,
            mangaDirName,
        ) {
            val queued = queueState.value
                .filter { it.manga.id == owner.id }
                .map { it.chapter }
            val queuedIds = queued.map { it.id }.toSet()
            queued + allChapters.filter { it.id in queuedIds }
        }
        cleaned += filesWithNoChapter.size
        cache.removeFolders(filesWithNoChapter.mapNotNull { it.name }, originManga, sourceDirName, mangaDirName)
        filesWithNoChapter.forEach { it.delete() }

        if (removeRead) {
            val readChapters = allChapters.filter { it.read }
            val readChapterDirs = provider.findChapterDirs(readChapters, originManga, source, sourceDirName, mangaDirName)
            readChapterDirs.second.forEach { it.delete() }
            cleaned += readChapterDirs.second.size
            cache.removeChapters(readChapters, originManga, sourceDirName, mangaDirName)
        }

        val remainingDownloads = if (sourceDirName == null && mangaDirName == null) {
            cache.getDownloadCount(originManga)
        } else {
            cache.getDownloadCount(originManga.ogTitle, originManga.source, sourceDirName, mangaDirName)
        }
        if (remainingDownloads == 0 && queuedChapterIds(owner).isEmpty()) {
            val mangaFolder = provider.findMangaDir(originManga.ogTitle, source, sourceDirName, mangaDirName)
                ?: return cleaned
            if (mangaFolder.listFiles().isNullOrEmpty()) {
                mangaFolder.delete()
                cache.removeManga(originManga, sourceDirName, mangaDirName)
            } else {
                xLogE("Cache and download folder doesn't match for " + /* SY --> */ originManga.ogTitle /* SY <-- */)
            }
        }
        return cleaned
    }
    // SY <--

    private fun queuedChapterIds(manga: Manga): Set<Long> =
        queueState.value.filter { it.manga.id == manga.id }.map { it.chapter.id }.toSet()

    /**
     * Adds a list of chapters to be deleted later.
     *
     * @param chapters the list of chapters to delete.
     * @param manga the manga of the chapters.
     */
    suspend fun enqueueChaptersToDelete(chapters: List<Chapter>, manga: Manga) {
        pendingDeleter.addChapters(getChaptersToDelete(chapters, manga), manga)
    }

    /**
     * Triggers the execution of the deletion of pending chapters.
     */
    fun deletePendingChapters() {
        val pendingChapters = pendingDeleter.getPendingChapters()
        for ((manga, chapters) in pendingChapters) {
            // Tsuzuki: a merged title has no extension, and an attached source's can be gone: its folders are known by name
            val source = sourceManager.getOrStub(manga.source)
            deleteChapters(chapters, manga, source)
        }
    }

    /**
     * Renames source download folder
     *
     * @param oldSource the old source.
     * @param newSource the new source.
     */
    fun renameSource(oldSource: Source, newSource: Source) {
        val oldFolder = provider.findSourceDir(oldSource) ?: return
        val newName = provider.getSourceDirName(newSource)

        if (oldFolder.name == newName) return

        val capitalizationChanged = oldFolder.name.equals(newName, ignoreCase = true)
        if (capitalizationChanged) {
            val tempName = newName + Downloader.TMP_DIR_SUFFIX
            if (!oldFolder.renameTo(tempName)) {
                logcat(LogPriority.ERROR) { "Failed to rename source download folder: ${oldFolder.name}" }
                return
            }
        }

        if (!oldFolder.renameTo(newName)) {
            logcat(LogPriority.ERROR) { "Failed to rename source download folder: ${oldFolder.name}" }
        }
    }

    /**
     * Renames manga download folder
     *
     * @param manga the manga
     * @param newTitle the new manga title.
     */
    suspend fun renameManga(manga: Manga, newTitle: String) {
        // Converted merged titles keep downloads under each origin's preserved merge_origin folder names.
        if (originRepoOrNull()?.getActiveOrigins(manga.id)?.isNotEmpty() == true) return
        val source = sourceManager.getOrStub(manga.source)
        val oldFolder = provider.findMangaDir(/* KMK --> */ manga.ogTitle /* KMK --> */, source) ?: return
        val newName = provider.getMangaDirName(newTitle)

        if (oldFolder.name == newName) return

        // just to be safe, don't allow downloads for this manga while renaming it
        // Tsuzuki: and stop the downloader when nothing else is left to run
        downloader.removeFromQueueAndRestart(manga)

        val capitalizationChanged = oldFolder.name.equals(newName, ignoreCase = true)
        if (capitalizationChanged) {
            val tempName = newName + Downloader.TMP_DIR_SUFFIX
            if (!oldFolder.renameTo(tempName)) {
                logcat(LogPriority.ERROR) { "Failed to rename manga download folder: ${oldFolder.name}" }
                return
            }
        }

        if (oldFolder.renameTo(newName)) {
            cache.renameManga(manga, oldFolder, newTitle)
        } else {
            logcat(LogPriority.ERROR) { "Failed to rename manga download folder: ${oldFolder.name}" }
        }
    }

    /**
     * Renames an already downloaded chapter
     *
     * @param source the source of the manga.
     * @param manga the manga of the chapter.
     * @param oldChapter the existing chapter with the old name.
     * @param newChapter the target chapter with the new name.
     */
    suspend fun renameChapter(
        source: Source,
        manga: Manga,
        oldChapter: Chapter,
        newChapter: Chapter,
        sourceDirName: String? = null,
        mangaDirName: String? = null,
    ) {
        val oldNames = provider.getValidChapterDirNames(oldChapter.name, oldChapter.scanlator, oldChapter.url)
        val mangaDir = provider.getMangaDir(/* SY --> */ manga.ogTitle /* SY <-- */, source, sourceDirName, mangaDirName).getOrElse { e ->
            logcat(LogPriority.ERROR, e) { "Manga download folder doesn't exist. Skipping renaming after source sync" }
            return
        }

        // Assume there's only 1 version of the chapter name formats present
        val oldDownload = oldNames.asSequence()
            .mapNotNull { mangaDir.findFile(it) }
            .firstOrNull() ?: return

        var newName = provider.getChapterDirName(newChapter.name, newChapter.scanlator, newChapter.url)
        if (oldDownload.isFile && oldDownload.extension == "cbz") {
            newName += ".cbz"
        }

        if (oldDownload.name == newName) return

        if (oldDownload.renameTo(newName)) {
            cache.removeChapter(oldChapter, manga, sourceDirName, mangaDirName)
            cache.addChapter(newName, mangaDir, manga, sourceDirName, mangaDirName)
        } else {
            logcat(LogPriority.ERROR) { "Could not rename downloaded chapter: ${oldNames.joinToString()}" }
        }
    }

    private suspend fun getChaptersToDelete(
        chapters: List<Chapter>,
        manga: Manga,
        // KMK -->
        /** Ignore categories exclusion */
        ignoreCategoryExclusion: Boolean = false,
        // KMK <--
    ): List<Chapter> {
        // KMK -->
        val filteredCategoryManga = if (ignoreCategoryExclusion) {
            chapters
        } else {
            // KMK <--
            // Retrieve the categories that are set to exclude from being deleted on read
            val categoriesToExclude = downloadPreferences.removeExcludeCategories().get().map(String::toLong).toSet()

            val categoriesForManga = getCategories.await(manga.id)
                .map { it.id }
                .ifEmpty { listOf(0) }
            if (categoriesForManga.intersect(categoriesToExclude).isNotEmpty()) {
                chapters.filterNot { it.read }
            } else {
                chapters
            }
        }

        return if (!downloadPreferences.removeBookmarkedChapters().get() &&
            // KMK -->
            // if manually deleting single chapter then will allow deleting bookmark chapter
            (chapters.size > 1 || !ignoreCategoryExclusion)
            // KMK <--
        ) {
            filteredCategoryManga.filterNot { it.bookmark }
        } else {
            filteredCategoryManga
        }
    }

    // Tsuzuki --> a screen that shows some of the queue listens to those downloads only
    fun statusFlow(): Flow<Download> = statusFlow { true }

    fun progressFlow(): Flow<Download> = progressFlow { true }

    /** The queue changes with every download that ends; these start listening anew only when a download [of] theirs does. */
    private fun queueOf(of: (Download) -> Boolean): Flow<List<Download>> = queueState
        .map { downloads -> downloads.filter(of) }
        .distinctUntilChanged { old, new -> old.size == new.size && old.indices.all { old[it] === new[it] } }
    // Tsuzuki <--

    fun statusFlow(of: (Download) -> Boolean): Flow<Download> = queueOf(of)
        .flatMapLatest { downloads ->
            downloads
                .map { download ->
                    download.statusFlow.drop(1).map { download }
                }
                .merge()
        }
        .onStart {
            emitAll(
                queueState.value.filter { download -> of(download) && download.status == Download.State.DOWNLOADING }.asFlow(),
            )
        }

    fun progressFlow(of: (Download) -> Boolean): Flow<Download> = queueOf(of)
        .flatMapLatest { downloads ->
            downloads
                .map { download ->
                    download.progressFlow.drop(1).map { download }
                }
                .merge()
        }
        .onStart {
            emitAll(
                queueState.value.filter { download -> of(download) && download.status == Download.State.DOWNLOADING }
                    .asFlow(),
            )
        }
}

internal fun List<Download>.withDownloadsFirst(downloads: List<Download>): List<Download> {
    val queued = associateBy { it.chapter.id }
    val first = downloads.map { queued[it.chapter.id] ?: it }.distinctBy { it.chapter.id }
    val firstIds = first.mapTo(HashSet()) { it.chapter.id }
    return first + filterNot { it.chapter.id in firstIds }
}
