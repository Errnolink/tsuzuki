package eu.kanade.tachiyomi.ui.reader

import android.app.Application
import android.net.Uri
import androidx.annotation.ColorInt
import androidx.annotation.IntRange
import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.chapter.model.toDbChapter
import eu.kanade.domain.manga.interactor.SetMangaViewerFlags
import eu.kanade.domain.manga.model.readerOrientation
import eu.kanade.domain.manga.model.readingMode
import eu.kanade.domain.source.interactor.GetIncognitoState
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.track.interactor.TrackChapter
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.presentation.manga.components.ChapterDownloadAction
import eu.kanade.tachiyomi.data.database.models.toDomainChapter
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.saver.Image
import eu.kanade.tachiyomi.data.saver.ImageSaver
import eu.kanade.tachiyomi.data.saver.Location
import eu.kanade.tachiyomi.data.sync.SyncDataJob
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import dev.errnolink.tsuzuki.data.merge.use.asOriginManga
import dev.errnolink.tsuzuki.data.merge.use.isMergeUseEnabled
import eu.kanade.tachiyomi.source.online.MetadataSource
import eu.kanade.tachiyomi.source.online.all.MergedSource
import eu.kanade.tachiyomi.ui.reader.chapter.ReaderChapterItem
import eu.kanade.tachiyomi.ui.reader.loader.ChapterLoader
import eu.kanade.tachiyomi.ui.reader.loader.DownloadPageLoader
import eu.kanade.tachiyomi.ui.reader.loader.HttpPageLoader
import dev.errnolink.tsuzuki.reader.PagePreloadPolicy
import dev.errnolink.tsuzuki.reader.ReaderSyncEvent
import dev.errnolink.tsuzuki.data.library.PageTotals
import eu.kanade.tachiyomi.ui.reader.model.InsertPage
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.setting.ReaderOrientation
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import dev.errnolink.tsuzuki.reader.readerCanvasArgb
import eu.kanade.tachiyomi.util.system.isNightMode
import eu.kanade.tachiyomi.util.chapter.filterDownloaded
import eu.kanade.tachiyomi.util.chapter.removeDuplicates
import eu.kanade.tachiyomi.util.editCover
import eu.kanade.tachiyomi.util.lang.byteSize
import eu.kanade.tachiyomi.util.storage.DiskUtil
import eu.kanade.tachiyomi.util.storage.DiskUtil.MAX_FILE_NAME_BYTES
import eu.kanade.tachiyomi.util.storage.cacheImageDir
import exh.metadata.metadata.RaisedSearchMetadata
import exh.source.MERGED_SOURCE_ID
import exh.source.getMainSource
import exh.source.isEhBasedManga

import exh.util.defaultReaderType
import exh.util.mangaType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import logcat.LogPriority
import android.os.SystemClock
import tachiyomi.core.common.preference.toggle
import tachiyomi.core.common.storage.UniFileTempFileManager
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.decoder.ImageDecoder
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.GetMergedChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.service.getChapterSort
import tachiyomi.domain.chapter.service.resolveMergedChapter
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.history.interactor.GetNextChapters
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetFlatMetadataById
import tachiyomi.domain.manga.interactor.GetConvertedMergeInfo
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.GetMergedMangaById
import tachiyomi.domain.manga.interactor.GetMergedReferencesById
import tachiyomi.domain.manga.model.ConvertedMergeInfo
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MergeOriginRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.time.Instant
import java.util.Date

/**
 * Presenter used by the activity to perform background operations.
 */
class ReaderViewModel @JvmOverloads constructor(
    savedState: SavedStateHandle,
    private val sourceManager: SourceManager = Injekt.get(),
    private val downloadManager: DownloadManager = Injekt.get(),
    private val downloadProvider: DownloadProvider = Injekt.get(),
    private val tempFileManager: UniFileTempFileManager = Injekt.get(),
    private val imageSaver: ImageSaver = Injekt.get(),
    val readerPreferences: ReaderPreferences = Injekt.get(),
    private val basePreferences: BasePreferences = Injekt.get(),
    private val downloadPreferences: DownloadPreferences = Injekt.get(),
    private val trackPreferences: TrackPreferences = Injekt.get(),
    private val trackChapter: TrackChapter = Injekt.get(),
    private val getManga: GetManga = Injekt.get(),
    private val getChaptersByMangaId: GetChaptersByMangaId = Injekt.get(),
    private val getNextChapters: GetNextChapters = Injekt.get(),
    private val upsertHistory: UpsertHistory = Injekt.get(),
    private val updateChapter: UpdateChapter = Injekt.get(),
    private val setMangaViewerFlags: SetMangaViewerFlags = Injekt.get(),
    private val getIncognitoState: GetIncognitoState = Injekt.get(),
    private val libraryPreferences: LibraryPreferences = Injekt.get(),
    // SY -->
    private val syncPreferences: SyncPreferences = Injekt.get(),
    private val uiPreferences: UiPreferences = Injekt.get(),
    private val getFlatMetadataById: GetFlatMetadataById = Injekt.get(),
    private val getMergedMangaById: GetMergedMangaById = Injekt.get(),
    private val getMergedReferencesById: GetMergedReferencesById = Injekt.get(),
    private val getMergedChaptersByMangaId: GetMergedChaptersByMangaId = Injekt.get(),
    private val getConvertedMergeInfo: GetConvertedMergeInfo = Injekt.get(),
    private val mergeOriginRepository: MergeOriginRepository? = runCatching { Injekt.get<MergeOriginRepository>() }.getOrNull(),
    private val getChapter: GetChapter? = runCatching { Injekt.get<GetChapter>() }.getOrNull(),
    // SY <--
) : ViewModel() {

    private val pageTotals = PageTotals()

    // KMK -->
    private companion object {
        const val PAGE_SYNC_DEBOUNCE_MS = 1_500L
        const val LIFECYCLE_SYNC_COALESCE_MS = 2_000L
    }
    // KMK <--

    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()

    private val eventChannel = Channel<Event>()
    val eventFlow = eventChannel.receiveAsFlow()

    /**
     * The manga loaded in the reader. It can be null when instantiated for a short time.
     */
    val manga: Manga?
        get() = state.value.manga

    val currentChapter: Chapter?
        get() = state.value.currentChapter?.chapter?.toDomainChapter()

    private val position = ReaderPosition(savedState)
    private var chapterId = position.chapterId ?: -1L

    // KMK -->
    private var progressWriteJob: Job? = null
    private var exiting = false
    private var pageSyncDebounce: Job? = null
    private var lastSyncSignalledChapterUrl: String? = null
    private var lastLifecycleSyncAt = 0L
    // KMK <--

    // KMK -->
    fun handleDownloadAction(chapter: Chapter, action: ChapterDownloadAction) {
        when (action) {
            ChapterDownloadAction.START -> downloadChapter(chapter)
            ChapterDownloadAction.START_NOW -> downloadManager.startDownloadNow(chapter.id)
            ChapterDownloadAction.CANCEL -> cancelDownload(chapter.id)
            ChapterDownloadAction.DELETE -> deleteChapter(chapter)
        }
    }

    /**
     * @param chapter the chapter to download.
     */
    private fun downloadChapter(chapter: Chapter) {
        viewModelScope.launch {
            val currentManga = refreshIfMoved() ?: return@launch
            val manga = if (currentManga.source == MERGED_SOURCE_ID) {
                state.value.mergedManga?.get(chapter.mangaId) ?: return@launch
            } else {
                currentManga
            }
            downloadManager.downloadChapters(manga, listOf(chapter))
            downloadManager.startDownloads(byReader = true)
        }
    }

    private fun cancelDownload(chapterId: Long) {
        viewModelScope.launch {
            val activeDownload = downloadManager.getQueuedDownloadOrNull(chapterId) ?: return@launch
            downloadManager.cancelQueuedDownloads(listOf(activeDownload))
            // TODO: updateDownloadState(activeDownload.apply { status = Download.State.NOT_DOWNLOADED })
        }
    }

    private fun deleteChapter(chapter: Chapter) {
        viewModelScope.launchNonCancellable {
            try {
                val currentManga = refreshIfMoved() ?: return@launchNonCancellable
                val manga = if (currentManga.source == MERGED_SOURCE_ID) {
                    state.value.mergedManga?.get(chapter.mangaId) ?: return@launchNonCancellable
                } else {
                    currentManga
                }
                val source = if (state.value.convertedMerge != null) {
                    sourceManager.getOrStub(manga.source)
                } else {
                    sourceManager.get(manga.source) ?: return@launchNonCancellable
                }
                downloadManager.deleteChapters(
                    listOf(chapter),
                    manga,
                    source,
                    ignoreCategoryExclusion = true,
                )
//                // KMK -->
//                if (source.isLocal()) {
//                    // TODO: Refresh chapters state for Local source
//                    fetchChaptersFromSource()
//                }
//                // KMK <--
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e)
            }
        }
    }
    // KMK <--

    /**
     * The chapter loader for the loaded manga. It'll be null until [manga] is set.
     */
    private var loader: ChapterLoader? = null

    /**
     * The time the chapter was started reading
     */
    private var chapterReadStartTime: Long? = null
    private var readingChapterId: Long? = null

    /** Whether the running interval began in private: nothing of it is ever written, however private mode ends. */
    private var intervalPrivate = false

    private var chapterToDownload: Download? = null

    /**
     * The chapter currently being asynchronously loaded in [onPageSelected]; repeated selection
     * events for the same chapter (rapid page settles around a transition) are ignored until the
     * load settles.
     */
    private var loadingChapterId: Long? = null

    private var unfilteredChapterList: List<Chapter> = emptyList()

    /**
     * Chapter list for the active manga. Preloaded on the IO dispatcher in [init]; empty until
     * then so main-thread reads never block on the database.
     */
    private var chapterList: List<ReaderChapter> = emptyList()

    @Volatile
    private var unfilteredChapterListLoaded = false

    private suspend fun ensureUnfilteredChapterList(manga: Manga): List<Chapter> {
        if (unfilteredChapterListLoaded) return unfilteredChapterList
        val list = if (manga.source == MERGED_SOURCE_ID || state.value.convertedMerge != null) {
            getMergedChaptersByMangaId.await(manga.id, dedupe = false, applyFilter = false)
        } else {
            getChaptersByMangaId.await(manga.id, applyFilter = false)
        }
        unfilteredChapterList = list
        unfilteredChapterListLoaded = true
        return list
    }

    private suspend fun preloadChapterLists(manga: Manga) {
        // KMK -->
        // Only merged manga needs the unfiltered chapter list before chapter 1 can be resolved;
        // regular manga loads it lazily after the initial chapter opens so cold open runs one
        // SQLite chapter query instead of two.
        val convertedMerge = state.value.convertedMerge
        val isMergedTitle = manga.source == MERGED_SOURCE_ID || convertedMerge != null
        val (chapters, mangaMap) = if (isMergedTitle) {
            coroutineScope {
                val unfilteredDeferred = async {
                    getMergedChaptersByMangaId.await(manga.id, dedupe = false, applyFilter = false)
                }
                val filteredDeferred = async {
                    getMergedChaptersByMangaId.await(manga.id, applyFilter = true)
                }
                unfilteredChapterList = unfilteredDeferred.await()
                unfilteredChapterListLoaded = true
                filteredDeferred.await() to state.value.mergedManga
            }
        } else {
            unfilteredChapterListLoaded = false
            getChaptersByMangaId.await(manga.id, applyFilter = true) to null
        }
        // KMK <--

        fun isChapterDownloaded(chapter: Chapter): Boolean {
            val origin = convertedMerge?.originFor(chapter)
            val chapterManga = origin?.asOriginManga(manga)
                ?: mangaMap?.get(chapter.mangaId)
                ?: manga
            return if (origin?.sourceDir != null || origin?.titleDir != null) {
                downloadManager.isChapterDownloaded(
                    chapterName = chapter.name,
                    chapterScanlator = chapter.scanlator,
                    chapterUrl = chapter.url,
                    mangaTitle = chapterManga.ogTitle,
                    sourceId = chapterManga.source,
                    sourceDirName = origin.sourceDir,
                    mangaDirName = origin.titleDir,
                )
            } else {
                downloadManager.isChapterDownloaded(
                    chapterName = chapter.name,
                    chapterScanlator = chapter.scanlator,
                    chapterUrl = chapter.url,
                    mangaTitle = chapterManga.ogTitle,
                    sourceId = chapterManga.source,
                )
            }
        }

        val selectedChapter = if (isMergedTitle) {
            resolveMergedChapter(chapterId, chapters, unfilteredChapterList)
        } else {
            chapters.find { it.id == chapterId }
        } ?: error("Requested chapter of id $chapterId not found in chapter list")
        if (selectedChapter.id != chapterId) chapterId = selectedChapter.id

        val skipRead = readerPreferences.skipRead().get()
        val skipFiltered = readerPreferences.skipFiltered().get()
        val chaptersForReader = when {
            (skipRead || skipFiltered) -> {
                val filteredChapters = chapters.filterNot {
                    when {
                        skipRead && it.read -> true
                        skipFiltered -> {
                            (manga.unreadFilterRaw == Manga.CHAPTER_SHOW_READ && !it.read) ||
                                (manga.unreadFilterRaw == Manga.CHAPTER_SHOW_UNREAD && it.read) ||
                                // SY -->
                                (
                                    manga.downloadedFilterRaw == Manga.CHAPTER_SHOW_DOWNLOADED &&
                                        !isChapterDownloaded(it)
                                    ) ||
                                (
                                    manga.downloadedFilterRaw == Manga.CHAPTER_SHOW_NOT_DOWNLOADED &&
                                        isChapterDownloaded(it)
                                    ) ||
                                // SY <--
                                (manga.bookmarkedFilterRaw == Manga.CHAPTER_SHOW_BOOKMARKED && !it.bookmark) ||
                                (manga.bookmarkedFilterRaw == Manga.CHAPTER_SHOW_NOT_BOOKMARKED && it.bookmark)
                        }
                        else -> false
                    }
                }

                if (filteredChapters.any { it.id == chapterId }) {
                    filteredChapters
                } else {
                    filteredChapters + listOf(selectedChapter)
                }
            }
            else -> chapters
        }

        val comparator = getChapterSort(manga, sortDescending = false)
        chapterList = chaptersForReader
            .sortedWith(comparator)
            .run {
                if (readerPreferences.skipDupe().get()) {
                    removeDuplicates(selectedChapter)
                } else {
                    this
                }
            }
            .run {
                if (basePreferences.downloadedOnly().get()) {
                    val filtered = filterDownloaded(manga, mangaMap)
                    dev.errnolink.tsuzuki.reader.retainSelectedDownloadedChapter(
                        filtered = filtered,
                        selectedChapter = selectedChapter,
                        comparator = comparator,
                    ) { chapter ->
                        val chapterManga = mangaMap?.get(chapter.mangaId) ?: manga
                        downloadManager.isChapterDownloaded(
                            chapterName = chapter.name,
                            chapterScanlator = chapter.scanlator,
                            chapterUrl = chapter.url,
                            mangaTitle = chapterManga.ogTitle,
                            sourceId = chapterManga.source,
                            skipCache = true,
                        )
                    }
                } else {
                    this
                }
            }
            .map { it.toDbChapter() }
            .map(::ReaderChapter)
    }

    val incognitoMode: Boolean
        get() = getIncognitoState.await(manga?.source)
    private val downloadAheadAmount = downloadPreferences.autoDownloadWhileReading().get()

    init {

        // SY -->
        state.mapLatest { it.ehAutoscrollFreq }
            .distinctUntilChanged()
            .drop(1)
            .onEach { text ->
                val parsed = text.toDoubleOrNull()

                if (parsed == null || parsed <= 0 || parsed > 9999) {
                    readerPreferences.autoscrollInterval().set(-1f)
                    mutableState.update { it.copy(isAutoScrollEnabled = false) }
                } else {
                    readerPreferences.autoscrollInterval().set(parsed.toFloat())
                    mutableState.update { it.copy(isAutoScrollEnabled = true) }
                }
            }
            .launchIn(viewModelScope)
        // SY <--
    }

    override fun onCleared() {
        val currentChapters = state.value.viewerChapters
        if (currentChapters != null) {
            currentChapters.unref()
            chapterToDownload?.let {
                downloadManager.addDownloadsToStartOfQueue(listOf(it))
            }
        }
    }

    /**
     * Called when the user pressed the back button and is going to leave the reader. Used to
     * trigger deletion of the downloaded chapters.
     */
    fun onActivityFinish() {
        if (exiting) return
        exiting = true
        flushReaderState(ReaderSyncEvent.Exit)
        deletePendingChapters()
    }

    /**
     * Whether this presenter is initialized yet.
     */
    fun needsInit(): Boolean {
        return manga == null || state.value.viewerChapters == null
    }

    /**
     * Initializes this presenter with the given [mangaId] and [initialChapterId]. This method will
     * fetch the manga from the database and initialize the initial chapter.
     */
    suspend fun init(mangaId: Long, initialChapterId: Long /* SY --> */, page: Int?/* SY <-- */): Result<Boolean> {
        if (!needsInit()) return Result.success(true)
        // The activity can be recreated while the first chapter loads. The load belongs to this
        // view model, so the new activity waits for it instead of starting a second one.
        val load = synchronized(initialLoadLock) {
            initialLoad?.takeIf { it.isActive }
                ?: viewModelScope.async { loadInitially(mangaId, initialChapterId, page) }.also { initialLoad = it }
        }
        return load.await()
    }

    private val initialLoadLock = Any()
    private var initialLoad: Deferred<Result<Boolean>>? = null
    private val moveRefreshMutex = Mutex()

    /**
     * If the open title moved while the reader stayed open (e.g. legacy merge conversion),
     * rebinds state, chapter metadata, and the chapter loader to the title as it is now.
     */
    internal suspend fun refreshIfMoved(): Manga? {
        val current = manga ?: return null
        val repo = mergeOriginRepository ?: return current
        val currentId = repo.currentMangaId(current.id)
        if (currentId == current.id) return current
        return moveRefreshMutex.withLock {
            val latest = manga ?: return@withLock null
            val targetId = repo.currentMangaId(latest.id)
            if (targetId == latest.id) return@withLock latest
            val moved = getManga.await(targetId) ?: return@withLock latest
            val converted = if (moved.source != MERGED_SOURCE_ID && isMergeUseEnabled()) {
                getConvertedMergeInfo.await(moved.id)
            } else {
                null
            }
            val freshChapters = if (converted != null) {
                getMergedChaptersByMangaId.await(moved.id, dedupe = false, applyFilter = false)
            } else {
                getChaptersByMangaId.await(moved.id, applyFilter = false)
            }
            val byId = freshChapters.associateBy { it.id }
            chapterList.forEach { rc ->
                byId[rc.chapter.id]?.let { fresh ->
                    rc.chapter.manga_id = fresh.mangaId
                    rc.chapter.origin_id = fresh.originId
                }
            }
            unfilteredChapterList = freshChapters
            unfilteredChapterListLoaded = true
            val source = sourceManager.getOrStub(moved.source)
            mutableState.update {
                it.copy(
                    manga = moved,
                    mergedManga = if (converted != null) null else it.mergedManga,
                    convertedMerge = converted,
                )
            }
            runCatching { Injekt.get<Application>() }.getOrNull()?.let { context ->
                loader = ChapterLoader(
                    context = context,
                    downloadManager = downloadManager,
                    downloadProvider = downloadProvider,
                    manga = moved,
                    source = source,
                    sourceManager = sourceManager,
                    readerPrefs = readerPreferences,
                    mergedReferences = emptyList(),
                    mergedManga = null,
                    convertedMerge = converted,
                )
            }
            moved
        }
    }

    private suspend fun loadInitially(mangaId: Long, initialChapterId: Long, page: Int?): Result<Boolean> {
        mutableState.update { it.copy(initialLoadError = null) }
        return withIOContext {
            try {
                val resolvedMangaId = mergeOriginRepository?.currentMangaId(mangaId) ?: mangaId
                val manga = getManga.await(resolvedMangaId)
                    ?: getChapter?.await(initialChapterId)?.mangaId
                        ?.takeIf { it != resolvedMangaId }
                        ?.let { getManga.await(it) }
                if (manga != null) {
                    // SY -->
                    sourceManager.isInitialized.first { it }
                    val source = sourceManager.getOrStub(manga.source)
                    val metadataSource = source.getMainSource<MetadataSource<*, *>>()
                    val (metadata, mergedReferences, mergedManga) = coroutineScope {
                        val metadataDeferred = if (metadataSource != null) {
                            async {
                                getFlatMetadataById.await(manga.id)?.raise(metadataSource.metaClass)
                            }
                        } else {
                            null
                        }
                        val refsDeferred = if (source is MergedSource) {
                            async { getMergedReferencesById.await(manga.id) }
                        } else {
                            null
                        }
                        val mergedMangaDeferred = if (source is MergedSource) {
                            async {
                                getMergedMangaById.await(manga.id).associateBy { it.id }
                            }
                        } else {
                            null
                        }
                        val convertedDeferred = if (source !is MergedSource && isMergeUseEnabled()) {
                            async { getConvertedMergeInfo.await(manga.id) }
                        } else {
                            null
                        }
                        val convertedMerge = convertedDeferred?.await()
                        mutableState.update { it.copy(convertedMerge = convertedMerge) }
                        Triple(
                            metadataDeferred?.await(),
                            refsDeferred?.await().orEmpty(),
                            mergedMangaDeferred?.await(),
                        )
                    }
                    val convertedMerge = state.value.convertedMerge
                    val relativeTime = uiPreferences.relativeTime().get()
                    val autoScrollFreq = readerPreferences.autoscrollInterval().get()
                    // SY <--
                    mutableState.update {
                        it.copy(
                            manga = manga,
                            // SY -->
                            meta = metadata,
                            mergedManga = mergedManga,
                            dateRelativeTime = relativeTime,
                            ehAutoscrollFreq = if (autoScrollFreq == -1f) {
                                ""
                            } else {
                                autoScrollFreq.toString()
                            },
                            isAutoScrollEnabled = autoScrollFreq != -1f,
                            // SY <--
                        )
                    }
                    if (chapterId == -1L) chapterId = initialChapterId

                    val context = Injekt.get<Application>()
                    // val source = sourceManager.getOrStub(manga.source)
                    loader = ChapterLoader(
                        context = context,
                        downloadManager = downloadManager,
                        downloadProvider = downloadProvider,
                        manga = manga,
                        source = source,
                        // SY -->
                        sourceManager = sourceManager,
                        readerPrefs = readerPreferences,
                        mergedReferences = mergedReferences,
                        mergedManga = mergedManga,
                        // SY <--
                        convertedMerge = convertedMerge,
                    )

                    preloadChapterLists(manga)

                    loadChapter(
                        loader!!,
                        chapterList.first { chapterId == it.chapter.id },
                        position.initialPage(chapterId, initialChapterId, page),
                    )
                    if (!unfilteredChapterListLoaded) {
                        viewModelScope.launchIO {
                            runCatching { ensureUnfilteredChapterList(manga) }
                        }
                    }
                    Result.success(true)
                } else {
                    // Unlikely but okay
                    Result.success(false)
                }
            } catch (e: Throwable) {
                if (e is CancellationException) {
                    throw e
                }
                Result.failure(e)
            }
        }
    }

    // SY -->
    fun getChapters(): List<ReaderChapterItem> {
        // KMK -->
        val manga = manga ?: return emptyList()
        val mangaList = state.value.mergedManga?.takeIf { it.isNotEmpty() } ?: mapOf(manga.id to manga)
        val convertedMerge = state.value.convertedMerge
        // KMK <--

        val currentChapter = getCurrentChapter()
        val dateFormat = UiPreferences.dateFormat(uiPreferences.dateFormat().get())

        return chapterList.map {
            val domainChapter = it.chapter.toDomainChapter()!!
            ReaderChapterItem(
                chapter = domainChapter,
                // KMK -->
                manga = convertedMerge?.originFor(domainChapter)?.asOriginManga(manga)
                    ?: mangaList[it.chapter.manga_id]
                    ?: manga,
                // KMK <--
                isCurrent = it.chapter.id == currentChapter?.chapter?.id,
                dateFormat = dateFormat,
            )
        }
    }
    // SY <--

    /**
     * Loads the given [chapter] with this [loader] and updates the currently active chapters.
     * Callers must handle errors.
     */
    private suspend fun loadChapter(
        loader: ChapterLoader,
        chapter: ReaderChapter,
        // SY -->
        page: Int? = null,
        // SY <--
        navTarget: dev.errnolink.tsuzuki.reader.engine.model.ChapterNavTarget? = null,
        alreadyOnScreen: Boolean = false,
    ): ViewerChapters {
        refreshIfMoved()
        val activeLoader = this.loader ?: loader
        val left = state.value.viewerChapters?.currChapter
        activeLoader.loadChapter(chapter /* SY --> */, page/* SY <-- */)
        // Only now: when the new chapter fails to load, the reader stays where it is.
        if (left != null && left !== chapter) left.pageLoader?.cancelPrefetch()

        val pages = chapter.pages
        if (navTarget != null && !pages.isNullOrEmpty()) {
            when (navTarget) {
                dev.errnolink.tsuzuki.reader.engine.model.ChapterNavTarget.Start -> {
                    chapter.requestedPage = 0
                }
                dev.errnolink.tsuzuki.reader.engine.model.ChapterNavTarget.End -> {
                    chapter.requestedPage = pages.lastIndex
                }
                dev.errnolink.tsuzuki.reader.engine.model.ChapterNavTarget.Resume -> Unit
            }
        }
        // Start fetching the initial visible page immediately on IO while the UI mounts. When the
        // chapter was scrolled into, the viewer already asked for the page on screen, and the
        // requested page may be another one.
        if (!pages.isNullOrEmpty() && !alreadyOnScreen) {
            val initialPage = pages.getOrNull(chapter.requestedPage.coerceIn(0, pages.lastIndex))
            if (initialPage != null) {
                chapter.pageLoader?.prefetchInitialPage(initialPage)
            }
        }
        chapter.pageLoader?.resumePrefetch()

        val chapterPos = chapterList.indexOf(chapter)
        val newChapters = ViewerChapters(
            chapter,
            chapterList.getOrNull(chapterPos - 1),
            chapterList.getOrNull(chapterPos + 1),
        )

        withUIContext {
            if (left != null && left !== chapter && !alreadyOnScreen) {
                endReadingInterval()
                restartReadTimer()
            }
            chapterId = chapter.chapter.id!!
            position.save(chapterId, chapter.requestedPage)
            mutableState.update {
                // Add new references first to avoid unnecessary recycling
                newChapters.ref()
                it.viewerChapters?.unref()

                chapterToDownload = cancelQueuedDownloads(newChapters.currChapter)
                it.copy(
                    viewerChapters = newChapters,
                    openedByHand = chapterId.takeUnless { alreadyOnScreen },
                    bookmarked = newChapters.currChapter.chapter.bookmark,
                    initialLoadError = null,
                )
            }
        }
        return newChapters
    }

    /**
     * Called when the user changed to the given [chapter] when changing pages from the viewer.
     * It's used only to set this chapter as active.
     */
    private fun loadNewChapter(chapter: ReaderChapter) {
        val loader = loader ?: return

        viewModelScope.launchIO {
            logcat { "Loading ${chapter.chapter.url}" }

            try {
                loadChapter(loader, chapter, alreadyOnScreen = true)
            } catch (e: Throwable) {
                if (e is CancellationException) {
                    throw e
                }
                logcat(LogPriority.ERROR, e)
            } finally {
                if (loadingChapterId == chapter.chapter.id) {
                    loadingChapterId = null
                }
            }
        }
    }

    fun loadNewChapterFromDialog(chapter: Chapter) {
        viewModelScope.launchIO {
            val newChapter = chapterList.firstOrNull { it.chapter.id == chapter.id } ?: return@launchIO
            loadAdjacent(newChapter)
        }
    }

    /**
     * Called when the user is going to load the prev/next chapter through the toolbar buttons or
     * chapter transition navigation. Returns true only when the chapter loaded and became active.
     */
    internal suspend fun loadAdjacent(
        chapter: ReaderChapter,
        navTarget: dev.errnolink.tsuzuki.reader.engine.model.ChapterNavTarget? = null,
    ): Boolean {
        val loader = loader ?: return false

        logcat { "Loading adjacent ${chapter.chapter.url}" }

        mutableState.update { it.copy(isLoadingAdjacentChapter = true) }
        return try {
            withIOContext {
                loadChapter(loader, chapter, navTarget = navTarget)
            }
            true
        } catch (e: Throwable) {
            if (e is CancellationException) {
                throw e
            }
            logcat(LogPriority.ERROR, e)
            false
        } finally {
            mutableState.update { it.copy(isLoadingAdjacentChapter = false) }
        }
    }

    /**
     * Called when the viewers decide it's a good time to preload a [chapter] and improve the UX so
     * that the user doesn't have to wait too long to continue reading.
     */
    suspend fun preload(chapter: ReaderChapter) {
        if (chapter.state is ReaderChapter.State.Loaded || chapter.state == ReaderChapter.State.Loading) {
            return
        }
        refreshIfMoved()

        /*
         * This code is likely deprecated since once `chapter.pageLoader` is initialized with [HttpPageLoader],
         * it would set `chapter.state` to `Loading` or `Loaded` and return early already.
         */
        if (chapter.pageLoader?.isLocal == false) {
            val baseManga = manga ?: return
            val origin = state.value.convertedMerge?.originById(chapter.chapter.origin_id)
            val chapterManga = origin?.asOriginManga(baseManga)
                ?: state.value.mergedManga?.get(chapter.chapter.manga_id)
                ?: baseManga
            val dbChapter = chapter.chapter
            val isDownloaded = if (origin?.sourceDir != null || origin?.titleDir != null) {
                downloadManager.isChapterDownloaded(
                    dbChapter.name,
                    dbChapter.scanlator,
                    dbChapter.url,
                    // SY -->
                    chapterManga.ogTitle,
                    // SY <--
                    chapterManga.source,
                    skipCache = true,
                    sourceDirName = origin.sourceDir,
                    mangaDirName = origin.titleDir,
                )
            } else {
                downloadManager.isChapterDownloaded(
                    dbChapter.name,
                    dbChapter.scanlator,
                    dbChapter.url,
                    // SY -->
                    chapterManga.ogTitle,
                    // SY <--
                    chapterManga.source,
                    skipCache = true,
                )
            }
            if (isDownloaded) {
                chapter.state = ReaderChapter.State.Wait
            }
        }

        if (chapter.state != ReaderChapter.State.Wait && chapter.state !is ReaderChapter.State.Error) {
            return
        }

        val loader = loader ?: return
        try {
            logcat { "Preloading ${chapter.chapter.url}" }
            loader.loadChapter(chapter)
            (chapter.pageLoader as? HttpPageLoader)?.previewPages?.value = PagePreloadPolicy.NEXT_CHAPTER_PAGES
        } catch (e: Throwable) {
            if (e is CancellationException) {
                throw e
            }
            return
        }
        eventChannel.trySend(Event.ReloadViewerChapters)
    }

    /**
     * Called every time a page changes on the reader. Used to mark the flag of chapters being
     * read, update tracking services, enqueue downloaded chapter deletion, and updating the active chapter if this
     * [page]'s chapter is different from the currently active.
     */
    fun onPageSelected(page: ReaderPage, currentPageText: String /* SY --> */, hasExtraPage: Boolean /* SY <-- */) {
        // InsertPage doesn't change page progress
        if (exiting || page is InsertPage) return

        val selectedChapter = page.chapter
        (selectedChapter.pageLoader as? HttpPageLoader)?.previewPages?.value = null
        val pages = selectedChapter.pages ?: return
        val selectedId = selectedChapter.chapter.id!!
        val pageIndex = page.index
        val totalPages = pages.size
        selectedChapter.requestedPage = pageIndex
        position.save(selectedId, pageIndex)
        mutableState.update { it.copy(currentPage = pageIndex + 1, currentPageText = currentPageText) }
        val private = incognitoMode
        if (private != intervalPrivate || (readingChapterId != null && readingChapterId != selectedId)) {
            endReadingInterval()
            restartReadTimer()
        }
        val arrived = page.status !is Page.State.Error && readingChapterId != selectedId
        if (arrived && !private) readingChapterId = selectedId
        enqueueWrite {
            if (private || page.status is Page.State.Error) return@enqueueWrite
            if (arrived) {
                refreshIfMoved()
                upsertHistory.await(HistoryUpdate(selectedId, Date(), 0L))
            }
            updateChapterProgress(selectedChapter, pageIndex, totalPages, hasExtraPage)
        }

        if (selectedChapter != getCurrentChapter() && loadingChapterId != selectedChapter.chapter.id) {
            loadingChapterId = selectedChapter.chapter.id
            logcat { "Setting ${selectedChapter.chapter.url} as active" }
            loadNewChapter(selectedChapter)
        }

        val inDownloadRange = page.number.toDouble() / pages.size > 0.25
        if (inDownloadRange) {
            downloadNextChapters()
        }

        eventChannel.trySend(Event.PageChanged)
    }

    private fun downloadNextChapters() {
        if (downloadAheadAmount == 0) return
        if (manga == null) return

        // Only download ahead if current + next chapter is already downloaded too to avoid jank
        if (getCurrentChapter()?.pageLoader !is DownloadPageLoader) return
        val nextChapter = state.value.viewerChapters?.nextChapter?.chapter ?: return

        viewModelScope.launchIO {
            val manga = refreshIfMoved() ?: return@launchIO
            // KMK -->
            val convertedMerge = state.value.convertedMerge
            val nextOrigin = convertedMerge?.originById(nextChapter.origin_id)
            val mangas = state.value.mergedManga ?: mapOf(manga.id to manga)
            val nextChapterManga = nextOrigin?.asOriginManga(manga) ?: mangas[nextChapter.manga_id] ?: return@launchIO
            // KMK <--
            val isNextChapterDownloaded = if (nextOrigin?.sourceDir != null || nextOrigin?.titleDir != null) {
                downloadManager.isChapterDownloaded(
                    nextChapter.name,
                    nextChapter.scanlator,
                    nextChapter.url,
                    // KMK -->
                    nextChapterManga.ogTitle,
                    nextChapterManga.source,
                    sourceDirName = nextOrigin.sourceDir,
                    mangaDirName = nextOrigin.titleDir,
                    // KMK <--
                )
            } else {
                downloadManager.isChapterDownloaded(
                    nextChapter.name,
                    nextChapter.scanlator,
                    nextChapter.url,
                    // KMK -->
                    nextChapterManga.ogTitle,
                    nextChapterManga.source,
                    // KMK <--
                )
            }
            if (!isNextChapterDownloaded) return@launchIO

            val chaptersToDownload = getNextChapters.await(manga.id, nextChapter.id!!).run {
                if (readerPreferences.skipDupe().get()) {
                    removeDuplicates(nextChapter.toDomainChapter()!!)
                } else {
                    this
                }
            }.take(downloadAheadAmount)

            // KMK -->
            if (convertedMerge != null) {
                downloadManager.downloadChapters(
                    manga,
                    chaptersToDownload,
                    asked = false,
                )
            } else {
                chaptersToDownload.groupBy { it.mangaId }.forEach { (mangaId, chapters) ->
                    val chapterManga = mangas[mangaId] ?: return@forEach
                    downloadManager.downloadChapters(
                        chapterManga,
                        chapters,
                        asked = false,
                    )
                }
            }
            // KMK <--
        }
    }

    /**
     * Removes [currentChapter] from download queue
     * if setting is enabled and [currentChapter] is queued for download
     */
    private fun cancelQueuedDownloads(currentChapter: ReaderChapter): Download? {
        return downloadManager.getQueuedDownloadOrNull(currentChapter.chapter.id!!)?.also {
            downloadManager.cancelQueuedDownloads(listOf(it))
        }
    }

    /**
     * Determines if deleting option is enabled and nth to last chapter actually exists.
     * If both conditions are satisfied enqueues chapter for delete.
     *
     * This deletes chapters from reading list (filtered, unduplicated if any set).
     *
     * @param currentChapter current chapter, which is going to be marked as read.
     */
    private suspend fun deleteChapterIfNeeded(currentChapter: ReaderChapter) {
        val removeAfterReadSlots = downloadPreferences.removeAfterReadSlots().get()
        if (removeAfterReadSlots == -1) return

        // Determine which chapter should be deleted and enqueue
        val currentChapterPosition = chapterList.indexOf(currentChapter)
        val chapterToDelete = chapterList.getOrNull(currentChapterPosition - removeAfterReadSlots)

        // If chapter is completely read, no need to download it
        chapterToDownload = null

        if (chapterToDelete != null) {
            enqueueDeleteReadChapters(chapterToDelete)
        }
    }

    // KMK -->
    /**
     * Deletes duplicate chapters when `removeAfterReadSlots` = "Last read chapter" (0).
     *
     * Ignore the case where `removeAfterReadSlots` > 0 while `skipDupe` = true as we don't know
     * where the chapters to be deleted are in the filtered [chapterList].
     *
     * For the case where `skipDupe` = false, chapters at should be deleted normally by [deleteChapterIfNeeded]
     * based on the `removeAfterReadSlots` offset while the user is reading sequentially.
     */
    private suspend fun deleteDupChapterIfNeeded(chapterToDelete: ReaderChapter) {
        val removeAfterReadSlots = downloadPreferences.removeAfterReadSlots().get()
        if (removeAfterReadSlots != 0) return
        enqueueDeleteReadChapters(chapterToDelete)
    }
    // KMK <--

    /**
     * Saves the chapter progress (last read page and whether it's read)
     * if incognito mode isn't on.
     */
    private suspend fun updateChapterProgress(
        readerChapter: ReaderChapter,
        pageIndex: Int,
        totalPages: Int,
        hasExtraPage: Boolean,
    ) {
        val chapter = readerChapter.chapter
        val id = chapter.id!!
        chapter.last_page_read = pageIndex
        val completed = pageIndex == totalPages - 1 || (hasExtraPage && pageIndex == totalPages - 2)
        if (completed) {
            refreshIfMoved()
            updateChapterProgressOnComplete(readerChapter)
        }

        updateChapter.await(ChapterUpdate(id = id, read = chapter.read, lastPageRead = pageIndex.toLong()))
        pageTotals.record(id, totalPages)

        val syncTriggerOpt = syncPreferences.getSyncTriggerOptions()
        val chapterChanged = lastSyncSignalledChapterUrl != chapter.url
        lastSyncSignalledChapterUrl = chapter.url
        when {
            chapterChanged && syncTriggerOpt.syncOnChapterOpen -> requestSyncNow()
            completed && syncTriggerOpt.syncOnChapterRead -> requestSyncNow()
            else -> schedulePageSync()
        }
    }

    // KMK -->
    /**
     * Requests an immediate sync run. Persisted state is snapshotted by the job,
     * so callers must finish their database writes first.
     */
    private suspend fun requestSyncNow() {
        if (!syncPreferences.isSyncEnabled()) return
        pageSyncDebounce?.cancel()
        pageSyncDebounce = null
        SyncDataJob.startNow(Injekt.get<Application>())
    }

    /**
     * Debounces the network scheduling of a page-change sync; database
     * persistence itself is never debounced or cancelled.
     */
    private fun schedulePageSync() {
        if (!syncPreferences.isSyncEnabled()) return
        if (!syncPreferences.getSyncTriggerOptions().syncOnPageChange) return
        pageSyncDebounce?.cancel()
        pageSyncDebounce = viewModelScope.launch {
            delay(PAGE_SYNC_DEBOUNCE_MS)
            SyncDataJob.startNow(Injekt.get<Application>())
        }
    }

    /**
     * Flushes pending progress and history, then requests a sync. Used by reader
     * pause/exit; duplicate finish+pause requests are coalesced.
     */
    internal fun flushReaderState(event: ReaderSyncEvent): Job {
        if (!needsInit()) endReadingInterval()
        return enqueueWrite { requestReaderLifecycleSync(event) }
    }

    private fun enqueueWrite(write: suspend () -> Unit): Job {
        val previous = progressWriteJob
        return viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable + Dispatchers.IO) {
                previous?.join()
                write()
            }
        }.also { progressWriteJob = it }
    }

    private suspend fun requestReaderLifecycleSync(event: ReaderSyncEvent) {
        if (needsInit() || intervalPrivate || incognitoMode) return
        val syncTriggerOpt = syncPreferences.getSyncTriggerOptions()
        val pendingPageSync = pageSyncDebounce?.isActive == true
        if (!event.shouldSync(syncTriggerOpt, pendingPageSync)) return

        val now = SystemClock.elapsedRealtime()
        if (now - lastLifecycleSyncAt < LIFECYCLE_SYNC_COALESCE_MS) return
        lastLifecycleSyncAt = now

        requestSyncNow()
    }
    // KMK <--

    private suspend fun updateChapterProgressOnComplete(readerChapter: ReaderChapter) {
        readerChapter.chapter.read = true
        val currentManga = manga
        // SY -->
        if (currentManga?.isEhBasedManga() == true) {
            val allChapters = ensureUnfilteredChapterList(currentManga)
            val chapterUpdates = allChapters
                .filter { it.sourceOrder > readerChapter.chapter.source_order }
                .map { ChapterUpdate(id = it.id, read = true) }
            updateChapter.awaitAll(chapterUpdates)
        }
        // SY <--

        updateTrackChapterRead(readerChapter)
        deleteChapterIfNeeded(readerChapter)

        val markDuplicateAsRead = libraryPreferences.markDuplicateReadChapterAsRead().get()
            .contains(LibraryPreferences.MARK_DUPLICATE_CHAPTER_READ_EXISTING)
        if (!markDuplicateAsRead) return

        val allChapters = if (currentManga != null) ensureUnfilteredChapterList(currentManga) else unfilteredChapterList
        val duplicates = allChapters.filter {
            !it.read && it.isRecognizedNumber && it.chapterNumber.toFloat() == readerChapter.chapter.chapter_number
        }
        updateChapter.awaitAll(duplicates.map { ChapterUpdate(id = it.id, read = true) })
        duplicates.forEach { deleteDupChapterIfNeeded(ReaderChapter(it.copy(read = true))) }
    }

    fun restartReadTimer() {
        intervalPrivate = incognitoMode
        chapterReadStartTime = if (intervalPrivate) null else Instant.now().toEpochMilli()
    }

    private fun endReadingInterval() {
        val started = chapterReadStartTime
        val id = readingChapterId ?: getCurrentChapter()?.chapter?.id
        val active = started != null || readingChapterId != null
        chapterReadStartTime = null
        readingChapterId = null
        if (!active || id == null || intervalPrivate || incognitoMode) return
        val now = Date()
        val duration = started?.let { (now.time - it).coerceAtLeast(0L) } ?: 0L
        enqueueWrite {
            refreshIfMoved()
            upsertHistory.await(HistoryUpdate(id, now, duration))
        }
    }

    /**
     * Called from the activity to load and set the next chapter as active.
     * Returns true only when the chapter loaded cleanly.
     */
    suspend fun loadNextChapter(
        navTarget: dev.errnolink.tsuzuki.reader.engine.model.ChapterNavTarget =
            dev.errnolink.tsuzuki.reader.engine.model.ChapterNavTarget.Resume,
    ): Boolean {
        val nextChapter = state.value.viewerChapters?.nextChapter ?: return false
        return loadAdjacent(nextChapter, navTarget)
    }

    /**
     * Called from the activity to load and set the previous chapter as active.
     * Returns true only when the chapter loaded cleanly.
     */
    suspend fun loadPreviousChapter(
        navTarget: dev.errnolink.tsuzuki.reader.engine.model.ChapterNavTarget =
            dev.errnolink.tsuzuki.reader.engine.model.ChapterNavTarget.Resume,
    ): Boolean {
        val prevChapter = state.value.viewerChapters?.prevChapter ?: return false
        return loadAdjacent(prevChapter, navTarget)
    }

    fun setInitialLoadError(error: Throwable) {
        mutableState.update {
            it.copy(initialLoadError = error.message?.takeIf(String::isNotBlank) ?: error.javaClass.simpleName)
        }
    }

    fun clearInitialLoadError() {
        mutableState.update { it.copy(initialLoadError = null) }
    }

    fun getInitialWebViewUrl(): String? {
        getChapterUrl()?.let { return it }
        val currentManga = manga ?: return null
        val source = getSource() ?: return null
        val requestedChapter = chapterList.firstOrNull { it.chapter.id == chapterId }?.chapter
        if (requestedChapter != null) {
            runCatching { source.getChapterUrl(requestedChapter) }.getOrNull()?.let { return it }
        }
        return runCatching {
            val base = source.baseUrl.trimEnd('/')
            val url = currentManga.url
            if (url.startsWith("http://") || url.startsWith("https://")) url else "$base$url"
        }.getOrNull()
    }

    /**
     * Returns the currently active chapter.
     */
    private fun getCurrentChapter(): ReaderChapter? {
        return state.value.currentChapter
    }

    fun getSource(): HttpSource? {
        val converted = state.value.convertedMerge
        if (converted != null) {
            val currentOriginId = getCurrentChapter()?.chapter?.origin_id
                ?: chapterList.firstOrNull { it.chapter.id == chapterId }?.chapter?.origin_id
            converted.originById(currentOriginId)?.source?.let { sourceId ->
                (sourceManager.getOrStub(sourceId) as? HttpSource)?.let { return it }
            }
            (manga?.source?.let { sourceManager.getOrStub(it) } as? HttpSource)?.let { return it }
            return converted.activeOrigins.firstNotNullOfOrNull { sourceManager.getOrStub(it.source) as? HttpSource }
        }
        return manga?.source?.let { sourceManager.getOrStub(it) } as? HttpSource
    }

    fun getChapterUrl(): String? {
        val sChapter = getCurrentChapter()?.chapter ?: return null
        val converted = state.value.convertedMerge
        val source = when {
            converted != null -> converted.originById(sChapter.origin_id)?.source?.let { sourceId ->
                sourceManager.getOrStub(sourceId) as? HttpSource
            }
            manga?.source == MERGED_SOURCE_ID -> {
                state.value.mergedManga?.get(sChapter.manga_id)?.source?.let { sourceId ->
                    sourceManager.getOrStub(sourceId) as? HttpSource
                }
            }
            else -> getSource()
        } ?: return null

        return try {
            source.getChapterUrl(sChapter)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            null
        }
    }

    /**
     * Bookmarks the currently active chapter.
     */
    fun toggleChapterBookmark() {
        val chapter = getCurrentChapter()?.chapter ?: return
        val bookmarked = !chapter.bookmark
        chapter.bookmark = bookmarked

        viewModelScope.launchNonCancellable {
            updateChapter.await(
                ChapterUpdate(
                    id = chapter.id!!,
                    bookmark = bookmarked,
                ),
            )
        }

        mutableState.update {
            it.copy(
                bookmarked = bookmarked,
            )
        }
    }

    // SY -->
    fun toggleBookmark(chapterId: Long, bookmarked: Boolean) {
        val chapter = chapterList.find { it.chapter.id == chapterId }?.chapter ?: return
        chapter.bookmark = bookmarked
        viewModelScope.launchNonCancellable {
            updateChapter.await(
                ChapterUpdate(
                    id = chapterId,
                    bookmark = bookmarked,
                ),
            )
        }
    }
    // SY <--

    /**
     * Returns the viewer position used by this manga or the default one.
     */
    fun getMangaReadingMode(resolveDefault: Boolean = true): Int {
        val default = readerPreferences.defaultReadingMode().get()
        val manga = manga ?: return default
        val readingMode = ReadingMode.fromPreference(manga.readingMode.toInt())
        // SY -->
        return when {
            resolveDefault && readingMode == ReadingMode.DEFAULT && readerPreferences.useAutoWebtoon().get() -> {
                manga.defaultReaderType(manga.mangaType(sourceName = sourceManager.get(manga.source)?.name))
                    ?: default
            }
            resolveDefault && readingMode == ReadingMode.DEFAULT -> default
            else -> manga.readingMode.toInt()
        }
        // SY <--
    }

    /**
     * Updates the viewer position for the open manga.
     */
    fun setMangaReadingMode(readingMode: ReadingMode) {
        val manga = manga ?: return
        // Never blocking: the event below is taken on the main thread, so a second choice would wait for itself.
        viewModelScope.launch {
            // One after the other, so the last choice is the one that stays, and saved even if the reader closes meanwhile.
            val changed = withContext(NonCancellable) {
                readingModeChange.withLock {
                    withIOContext {
                        val currentManga = refreshIfMoved() ?: manga
                        setMangaViewerFlags.awaitSetReadingMode(currentManga.id, readingMode.flagValue.toLong())
                        getManga.await(currentManga.id)
                    }
                }
            }
            val currChapters = state.value.viewerChapters ?: return@launch
            // Save current page
            val currChapter = currChapters.currChapter
            currChapter.requestedPage = currChapter.chapter.last_page_read

            mutableState.update { it.copy(manga = changed, viewerChapters = currChapters) }
            eventChannel.send(Event.ReloadViewerChapters)
        }
    }

    private val readingModeChange = Mutex()

    /**
     * Returns the orientation type used by this manga or the default one.
     */
    fun getMangaOrientation(resolveDefault: Boolean = true): Int {
        val default = readerPreferences.defaultOrientationType().get()
        val orientation = ReaderOrientation.fromPreference(manga?.readerOrientation?.toInt())
        return when {
            resolveDefault && orientation == ReaderOrientation.DEFAULT -> default
            else -> manga?.readerOrientation?.toInt() ?: default
        }
    }

    /**
     * Updates the orientation type for the open manga.
     */
    fun setMangaOrientationType(orientation: ReaderOrientation) {
        val manga = manga ?: return
        viewModelScope.launchIO {
            val currentManga = refreshIfMoved() ?: manga
            setMangaViewerFlags.awaitSetOrientation(currentManga.id, orientation.flagValue.toLong())
            val currChapters = state.value.viewerChapters
            if (currChapters != null) {
                // Save current page
                val currChapter = currChapters.currChapter
                currChapter.requestedPage = currChapter.chapter.last_page_read

                mutableState.update {
                    it.copy(
                        manga = getManga.await(currentManga.id),
                        viewerChapters = currChapters,
                    )
                }
                eventChannel.send(Event.SetOrientation(getMangaOrientation()))
                eventChannel.send(Event.ReloadViewerChapters)
            }
        }
    }

    // SY -->
    fun toggleCropBorders(): Boolean {
        val readingMode = getMangaReadingMode()
        val isPagerType = ReadingMode.isPagerType(readingMode)
        val isWebtoon = ReadingMode.WEBTOON.flagValue == readingMode
        return if (isPagerType) {
            readerPreferences.cropBorders().toggle()
        } else if (isWebtoon) {
            readerPreferences.cropBordersWebtoon().toggle()
        } else {
            readerPreferences.cropBordersContinuousVertical().toggle()
        }
    }
    // SY <--

    /**
     * Generate a filename for the given [manga] and [page]
     */
    private fun generateFilename(
        manga: Manga,
        page: ReaderPage,
    ): String {
        val chapter = page.chapter.chapter
        val filenameSuffix = " - ${page.number}"
        return DiskUtil.buildValidFilename(
            "${manga.title} - ${chapter.name}",
            MAX_FILE_NAME_BYTES - filenameSuffix.byteSize(),
        ) + filenameSuffix
    }

    fun showMenus(visible: Boolean) {
        mutableState.update { it.copy(menuVisible = visible) }
    }

    // SY -->
    fun showEhUtils(visible: Boolean) {
        mutableState.update { it.copy(ehUtilsVisible = visible) }
    }

    fun setIndexChapterToShift(index: Long?) {
        mutableState.update { it.copy(indexChapterToShift = index) }
    }

    fun setIndexPageToShift(index: Int?) {
        mutableState.update { it.copy(indexPageToShift = index) }
    }

    fun openChapterListDialog() {
        mutableState.update { it.copy(dialog = Dialog.ChapterList) }
    }

    fun setDoublePages(doublePages: Boolean) {
        mutableState.update { it.copy(doublePages = doublePages) }
    }

    fun openAutoScrollHelpDialog() {
        mutableState.update { it.copy(dialog = Dialog.AutoScrollHelp) }
    }

    fun openBoostPageHelp() {
        mutableState.update { it.copy(dialog = Dialog.BoostPageHelp) }
    }

    fun openRetryAllHelp() {
        mutableState.update { it.copy(dialog = Dialog.RetryAllHelp) }
    }

    fun toggleAutoScroll(enabled: Boolean) {
        mutableState.update { it.copy(autoScroll = enabled) }
    }

    fun setAutoScrollFrequency(frequency: String) {
        mutableState.update { it.copy(ehAutoscrollFreq = frequency) }
    }
    // SY <--

    fun showLoadingDialog() {
        mutableState.update { it.copy(dialog = Dialog.Loading) }
    }

    fun openReadingModeSelectDialog() {
        mutableState.update { it.copy(dialog = Dialog.ReadingModeSelect) }
    }

    fun openOrientationModeSelectDialog() {
        mutableState.update { it.copy(dialog = Dialog.OrientationModeSelect) }
    }

    fun openPageDialog(page: ReaderPage/* SY --> */, extraPage: ReaderPage? = null/* SY <-- */) {
        mutableState.update { it.copy(dialog = Dialog.PageActions(page, extraPage)) }
    }

    fun openSettingsDialog() {
        mutableState.update { it.copy(dialog = Dialog.Settings) }
    }

    fun closeDialog() {
        mutableState.update { it.copy(dialog = null) }
    }

    fun setBrightnessOverlayValue(value: Int) {
        mutableState.update { it.copy(brightnessOverlayValue = value) }
    }

    /**
     * Saves the image of the selected page on the pictures directory and notifies the UI of the result.
     * There's also a notification to allow sharing the image somewhere else or deleting it.
     */
    fun saveImage(useExtraPage: Boolean) {
        // SY -->
        val page = if (useExtraPage) {
            (state.value.dialog as? Dialog.PageActions)?.extraPage
        } else {
            (state.value.dialog as? Dialog.PageActions)?.page
        }
        // SY <--
        if (page?.status != Page.State.Ready) return
        val manga = manga ?: return

        val context = Injekt.get<Application>()
        val notifier = SaveImageNotifier(context)
        notifier.onClear()

        val filename = generateFilename(manga, page)

        // Pictures directory.
        val relativePath = if (readerPreferences.folderPerManga().get()) {
            DiskUtil.buildValidFilename(manga.title)
        } else {
            ""
        }

        // Copy file in background.
        viewModelScope.launchNonCancellable {
            try {
                val uri = imageSaver.save(
                    image = Image.Page(
                        inputStream = page.stream!!,
                        name = filename,
                        location = Location.Pictures.create(relativePath),
                    ),
                )
                withUIContext {
                    notifier.onComplete(uri)
                    eventChannel.send(Event.SavedImage(SaveImageResult.Success(uri)))
                }
            } catch (e: Throwable) {
                notifier.onError(e.message)
                eventChannel.send(Event.SavedImage(SaveImageResult.Error(e)))
            }
        }
    }

    // SY -->
    fun saveImages() {
        val (firstPage, secondPage) = (state.value.dialog as? Dialog.PageActions ?: return)
        val isRtl = ReadingMode.fromPreference(getMangaReadingMode()) == ReadingMode.RIGHT_TO_LEFT
        val isLTR = (!isRtl) xor readerPreferences.invertDoublePages().get()
        val context = Injekt.get<Application>()
        val bg = readerCanvasArgb(readerPreferences.readerTheme().get(), context.isNightMode())

        if (firstPage.status != Page.State.Ready) return
        if (secondPage?.status != Page.State.Ready) return

        val manga = manga ?: return

        val notifier = SaveImageNotifier(context)
        notifier.onClear()

        // Copy file in background.
        viewModelScope.launchNonCancellable {
            try {
                val uri = saveImages(
                    page1 = firstPage,
                    page2 = secondPage,
                    isLTR = isLTR,
                    bg = bg,
                    location = Location.Pictures.create(DiskUtil.buildValidFilename(manga.title)),
                    manga = manga,
                )
                eventChannel.send(Event.SavedImage(SaveImageResult.Success(uri)))
            } catch (e: Throwable) {
                notifier.onError(e.message)
                eventChannel.send(Event.SavedImage(SaveImageResult.Error(e)))
            }
        }
    }

    private fun saveImages(
        page1: ReaderPage,
        page2: ReaderPage,
        isLTR: Boolean,
        @ColorInt bg: Int,
        location: Location,
        manga: Manga,
    ): Uri {
        val stream1 = page1.stream!!
        ImageUtil.findImageType(stream1) ?: throw Exception("Not an image")
        val stream2 = page2.stream!!
        ImageUtil.findImageType(stream2) ?: throw Exception("Not an image")
        val imageBitmap = ImageDecoder.newInstance(stream1())?.decode()!!
        val imageBitmap2 = ImageDecoder.newInstance(stream2())?.decode()!!

        val chapter = page1.chapter.chapter

        // Build destination file.
        val filenameSuffix = " - ${page1.number}-${page2.number}.jpg"
        val filename = DiskUtil.buildValidFilename(
            "${manga.title} - ${chapter.name}",
            MAX_FILE_NAME_BYTES - filenameSuffix.byteSize(),
        ) + filenameSuffix

        return imageSaver.save(
            image = Image.Page(
                inputStream = { ImageUtil.mergeBitmaps(imageBitmap, imageBitmap2, isLTR, 0, bg).inputStream() },
                name = filename,
                location = location,
            ),
        )
    }
    // SY <--

    /**
     * Shares the image of the selected page and notifies the UI with the path of the file to share.
     * The image must be first copied to the internal partition because there are many possible
     * formats it can come from, like a zipped chapter, in which case it's not possible to directly
     * get a path to the file and it has to be decompressed somewhere first. Only the last shared
     * image will be kept so it won't be taking lots of internal disk space.
     */
    fun shareImage(
        copyToClipboard: Boolean,
        // SY -->
        useExtraPage: Boolean,
        // SY <--
    ) {
        // SY -->
        val page = if (useExtraPage) {
            (state.value.dialog as? Dialog.PageActions)?.extraPage
        } else {
            (state.value.dialog as? Dialog.PageActions)?.page
        }
        // SY <--
        if (page?.status != Page.State.Ready) return
        val manga = manga ?: return

        val context = Injekt.get<Application>()
        val destDir = context.cacheImageDir

        val filename = generateFilename(manga, page)

        try {
            viewModelScope.launchNonCancellable {
                destDir.deleteRecursively()
                val uri = imageSaver.save(
                    image = Image.Page(
                        inputStream = page.stream!!,
                        name = filename,
                        location = Location.Cache,
                    ),
                )
                eventChannel.send(if (copyToClipboard) Event.CopyImage(uri) else Event.ShareImage(uri, page))
            }
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e)
        }
    }

    // SY -->
    fun shareImages(copyToClipboard: Boolean) {
        val (firstPage, secondPage) = (state.value.dialog as? Dialog.PageActions ?: return)
        val isRtl = ReadingMode.fromPreference(getMangaReadingMode()) == ReadingMode.RIGHT_TO_LEFT
        val isLTR = (!isRtl) xor readerPreferences.invertDoublePages().get()
        val context = Injekt.get<Application>()
        val bg = readerCanvasArgb(readerPreferences.readerTheme().get(), context.isNightMode())

        if (firstPage.status != Page.State.Ready) return
        if (secondPage?.status != Page.State.Ready) return
        val manga = manga ?: return

        val destDir = context.cacheImageDir

        try {
            viewModelScope.launchNonCancellable {
                destDir.deleteRecursively()
                val uri = saveImages(
                    page1 = firstPage,
                    page2 = secondPage,
                    isLTR = isLTR,
                    bg = bg,
                    location = Location.Cache,
                    manga = manga,
                )
                eventChannel.send(if (copyToClipboard) Event.CopyImage(uri) else Event.ShareImage(uri, firstPage, secondPage))
            }
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e)
        }
    }
    // SY <--

    /** Saves a captured PNG region or full page from ReaderCaptureOverlay to Pictures. */
    fun saveCapturedBitmap(page: ReaderPage, pngBytes: ByteArray) {
        val manga = manga ?: return
        val context = Injekt.get<Application>()
        val notifier = SaveImageNotifier(context)
        notifier.onClear()

        val filename = "${generateFilename(manga, page)}-capture"
        val relativePath = if (readerPreferences.folderPerManga().get()) {
            DiskUtil.buildValidFilename(manga.title)
        } else {
            ""
        }

        viewModelScope.launchNonCancellable {
            try {
                val uri = imageSaver.save(
                    image = Image.Page(
                        inputStream = { pngBytes.inputStream() },
                        name = filename,
                        location = Location.Pictures.create(relativePath),
                    ),
                )
                withUIContext {
                    notifier.onComplete(uri)
                    eventChannel.send(Event.SavedImage(SaveImageResult.Success(uri)))
                }
            } catch (e: Throwable) {
                notifier.onError(e.message)
                eventChannel.send(Event.SavedImage(SaveImageResult.Error(e)))
            }
        }
    }

    /** Writes a captured PNG region or full page to cache and opens the system share sheet. */
    fun shareCapturedBitmap(page: ReaderPage, pngBytes: ByteArray) {
        val manga = manga ?: return
        val context = Injekt.get<Application>()
        val destDir = context.cacheImageDir
        val filename = "${generateFilename(manga, page)}-capture"

        try {
            viewModelScope.launchNonCancellable {
                destDir.deleteRecursively()
                val uri = imageSaver.save(
                    image = Image.Page(
                        inputStream = { pngBytes.inputStream() },
                        name = filename,
                        location = Location.Cache,
                    ),
                )
                eventChannel.send(Event.ShareImage(uri, page))
            }
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e)
        }
    }

    /**
     * Sets the image of the selected page as cover and notifies the UI of the result.
     */
    fun setAsCover(useExtraPage: Boolean) {
        // SY -->
        val page = if (useExtraPage) {
            (state.value.dialog as? Dialog.PageActions)?.extraPage
        } else {
            (state.value.dialog as? Dialog.PageActions)?.page
        }
        // SY <--
        if (page?.status != Page.State.Ready) return
        val manga = manga ?: return
        val stream = page.stream ?: return

        viewModelScope.launchNonCancellable {
            val currentManga = refreshIfMoved() ?: manga
            val result = try {
                currentManga.editCover(Injekt.get(), stream())
                if (currentManga.isLocal() || currentManga.favorite) {
                    SetAsCoverResult.Success
                } else {
                    SetAsCoverResult.AddToLibraryFirst
                }
            } catch (_: Exception) {
                SetAsCoverResult.Error
            }
            eventChannel.send(Event.SetCoverResult(result))
        }
    }

    enum class SetAsCoverResult {
        Success,
        AddToLibraryFirst,
        Error,
    }

    sealed interface SaveImageResult {
        class Success(val uri: Uri) : SaveImageResult
        class Error(val error: Throwable) : SaveImageResult
    }

    /**
     * Starts the service that updates the last chapter read in sync services. This operation
     * will run in a background thread and errors are ignored.
     */
    private fun updateTrackChapterRead(readerChapter: ReaderChapter) {
        if (!trackPreferences.autoUpdateTrack().get()) return

        val manga = manga ?: return
        val context = Injekt.get<Application>()

        viewModelScope.launch(NonCancellable + Dispatchers.IO) {
            val currentManga = refreshIfMoved() ?: manga
            trackChapter.await(context, currentManga.id, readerChapter.chapter.chapter_number.toDouble())
        }
    }

    /**
     * Enqueues this [chapter] to be deleted when [deletePendingChapters] is called. The download
     * manager handles persisting it across process deaths.
     */
    private suspend fun enqueueDeleteReadChapters(chapter: ReaderChapter) {
        if (!chapter.chapter.read) return
        val currentManga = refreshIfMoved() ?: return
        val mergedManga = state.value.mergedManga
        // SY -->
        val targetManga = if (mergedManga.isNullOrEmpty()) {
            currentManga
        } else {
            mergedManga[chapter.chapter.manga_id]
        } ?: return
        // SY <--
        downloadManager.enqueueChaptersToDelete(listOf(chapter.chapter.toDomainChapter()!!), targetManga)
    }

    /** Drains the pending deletions after every write the reader queued, the last enqueues included. */
    private fun deletePendingChapters() {
        enqueueWrite {
            downloadManager.deletePendingChapters()
            tempFileManager.deleteTempFiles()
        }
    }

    @Immutable
    data class State(
        val manga: Manga? = null,
        val viewerChapters: ViewerChapters? = null,
        /** The current chapter when the reader chose it; null when it was scrolled into. */
        val openedByHand: Long? = null,
        val bookmarked: Boolean = false,
        val isLoadingAdjacentChapter: Boolean = false,
        val initialLoadError: String? = null,
        val currentPage: Int = -1,
        val dialog: Dialog? = null,
        val menuVisible: Boolean = false,
        @field:IntRange(from = -100, to = 100) val brightnessOverlayValue: Int = 0,

        // SY -->
        /** for display page number in double-page mode */
        val currentPageText: String = "",
        val meta: RaisedSearchMetadata? = null,
        val mergedManga: Map<Long, Manga>? = null,
        val convertedMerge: ConvertedMergeInfo? = null,
        val ehUtilsVisible: Boolean = false,
        val lastShiftDoubleState: Boolean? = null,
        val indexPageToShift: Int? = null,
        val indexChapterToShift: Long? = null,
        val doublePages: Boolean = false,
        val dateRelativeTime: Boolean = true,
        val autoScroll: Boolean = false,
        val isAutoScrollEnabled: Boolean = false,
        val ehAutoscrollFreq: String = "",
        // SY <--
    ) {
        val currentChapter: ReaderChapter?
            get() = viewerChapters?.currChapter

        val totalPages: Int
            get() = currentChapter?.pages?.size ?: -1
    }

    sealed interface Dialog {
        data object Loading : Dialog
        data object Settings : Dialog
        data object ReadingModeSelect : Dialog
        data object OrientationModeSelect : Dialog

        // SY -->
        data object ChapterList : Dialog
        // SY <--

        data class PageActions(
            val page: ReaderPage,
            // SY -->
            val extraPage: ReaderPage? = null,
            // SY <--
        ) : Dialog

        // SY -->
        data object AutoScrollHelp : Dialog
        data object RetryAllHelp : Dialog
        data object BoostPageHelp : Dialog
        // SY <--
    }

    sealed interface Event {
        data object ReloadViewerChapters : Event
        data object PageChanged : Event
        data class SetOrientation(val orientation: Int) : Event
        data class SetCoverResult(val result: SetAsCoverResult) : Event

        data class SavedImage(val result: SaveImageResult) : Event
        data class ShareImage(
            val uri: Uri,
            val page: ReaderPage,
            // SY -->
            val secondPage: ReaderPage? = null,
            // SY <--
        ) : Event
        data class CopyImage(val uri: Uri) : Event
    }
}
