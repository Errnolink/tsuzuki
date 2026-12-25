package dev.errnolink.tsuzuki.ui.feed

import android.app.Application
import androidx.compose.runtime.Immutable
import cafe.adriel.voyager.core.model.StateScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import dev.errnolink.tsuzuki.data.library.PageTotals
import dev.errnolink.tsuzuki.data.library.chapterPageProgress
import dev.errnolink.tsuzuki.data.merge.use.isMergeUseEnabled
import eu.kanade.domain.chapter.interactor.SetReadStatus
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.source.online.all.MangaDex
import exh.md.handlers.MangaDexFeatures
import exh.md.handlers.MangaDexFeedEntry
import exh.md.utils.MdUtil
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import eu.kanade.presentation.manga.components.ChapterDownloadAction
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import logcat.LogPriority
import mihon.domain.manga.model.toDomainManga
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.preference.getEnum
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.interactor.GetNextChapters
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.updates.interactor.GetUpdates
import tachiyomi.domain.updates.model.UpdatesWithRelations
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime

data class UpNextCard(
    val mangaId: Long,
    val chapterId: Long,
    val mangaTitle: String,
    val chapterName: String,
    val lastPageRead: Long,
    val pageTotal: Int?,
    val progressFraction: Float?,
    val coverData: tachiyomi.domain.manga.model.MangaCover,
    val isResume: Boolean,
)

@Immutable
data class UnifiedFeedState(
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val upNext: ImmutableList<UpNextCard> = persistentListOf(),
    val upNextLoaded: Boolean = false,
    val dayGroups: Map<LocalDate, List<FeedTitleGroup>> = emptyMap(),
    val totalUnreadCount: Int = 0,
    val selectedChip: FeedChip = FeedChip.ALL,
    val searchQuery: String? = null,
    val isMangaDexLoggedIn: Boolean = false,
    val mangaDexUsername: String? = null,
    val mangaDexLastChecked: Instant? = null,
    val followsError: Boolean = false,
    val loadError: Boolean = false,
)

sealed interface FeedNavigation {
    data class Title(val id: Long) : FeedNavigation
    data class Chapter(val mangaId: Long, val chapterId: Long) : FeedNavigation
}

data class FeedMarkReadUndo(
    val title: String,
    val chapterIds: List<Long>,
)

private class FeedQuery(val after: Instant, val hideExcludedScanlators: Boolean)

private data class FeedSources(
    val updates: List<UpdatesWithRelations>,
    val follows: List<MangaDexFeedEntry>,
    val favorites: List<Manga>,
    val convertedOriginUrlsBySource: Map<Long, Set<String>> = emptyMap(),
)

class UnifiedFeedScreenModel : StateScreenModel<UnifiedFeedState>(UnifiedFeedState()) {

    private val preferenceStore: PreferenceStore by injectLazy()
    private val getHistory: GetHistory by injectLazy()
    private val getNextChapters: GetNextChapters by injectLazy()
    private val getUpdates: GetUpdates by injectLazy()
    private val getManga: GetManga by injectLazy()
    private val getChapter: GetChapter by injectLazy()
    private val setReadStatus: SetReadStatus by injectLazy()
    private val updateChapter: UpdateChapter by injectLazy()
    private val refreshManga: UpdateMangaFromRemote by injectLazy()
    private val importManga: NetworkToLocalManga by injectLazy()
    private val sources: SourceManager by injectLazy()
    private val mangaRepository: MangaRepository by injectLazy()
    private val chapterRepository: ChapterRepository by injectLazy()
    private val getConvertedMergeInfo: tachiyomi.domain.manga.interactor.GetConvertedMergeInfo by injectLazy()
    private val downloadManager: DownloadManager by injectLazy()
    private val sourcePreferences: SourcePreferences by injectLazy()
    private val pageTotals = PageTotals()
    private val chipPref: Preference<FeedChip> =
        preferenceStore.getEnum("pref_feed_selected_chip", FeedChip.ALL)

    private val navChannel = Channel<FeedNavigation>(Channel.BUFFERED)
    val navigation = navChannel.receiveAsFlow()
    private val undoChannel = Channel<FeedMarkReadUndo>(Channel.BUFFERED)
    private val readFailureChannel = Channel<Unit>(Channel.BUFFERED)
    val markReadUndo = undoChannel.receiveAsFlow()
    val markReadFailure = readFailureChannel.receiveAsFlow()
    private val followsSource = MutableStateFlow<List<MangaDexFeedEntry>>(emptyList())
    private var mangaDexSource: MangaDex? = null
    @Volatile private var latestSources: FeedSources? = null
    private var upNextJob: Job? = null
    private var feedJob: Job? = null
    private var rebuildJob: Job? = null
    /** What the Feed's library query selects. Mark all read uses the same arguments, without the row limit. */
    /** One rule for the list and for "Mark all read": chapters of scanlators the owner blocked are not in the Feed. */
    private val feedQuery = FeedQuery(after = ZonedDateTime.now().minusMonths(3).toInstant(), hideExcludedScanlators = true)

    /** What is chosen in the Feed, by [FeedChapterItem.id]. Nothing is chosen while it is empty. */
    private val chosenItems = MutableStateFlow<Set<String>>(emptySet())
    val chosen = chosenItems.asStateFlow()

    /** The stored chapters behind what is chosen, as the database has them now. Nothing while nothing is chosen. */
    private val chosenStored = MutableStateFlow<List<tachiyomi.domain.chapter.model.Chapter>>(emptyList())
    val chosenChapters = chosenStored.asStateFlow()

    init {
        val savedChip = chipPref.get()
        mutableState.update { it.copy(selectedChip = savedChip) }

        upNextJob = observeUpNext()
        feedJob = observeFeed()
        refreshMangaDexState()
        observeChoice()
    }

    /** A chapter that leaves the page leaves the choice; the stored chapters follow what is chosen. */
    private fun observeChoice(): Job = screenModelScope.launchIO {
        combine(chosenItems, state) { ids, now -> ids to shownItems(now.dayGroups).filter { it.id in ids } }
            .distinctUntilChanged()
            .collectLatest { (ids, items) ->
                // A chosen chapter that left the page is gone from the choice; the last one ends it. A choice made
                // since then is newer than [ids] and stays: it comes through here by itself.
                val left = items.map { it.id }.toSet()
                if (left != ids) {
                    chosenItems.compareAndSet(ids, left)
                } else {
                    chosenStored.value = chapterRepository.getChaptersByIds(items.mapNotNull { it.chapterId })
                }
            }
    }

    fun retryObservations() {
        upNextJob?.cancel()
        feedJob?.cancel()
        mutableState.update { it.copy(loadError = false, isLoading = true) }
        upNextJob = observeUpNext()
        feedJob = observeFeed()
    }

    private fun observeUpNext(): Job {
        return screenModelScope.launchIO {
            getHistory.subscribeRecent(
                limit = 6,
                unfinishedChapter = null,
                nonLibraryEntries = null,
            )
                .distinctUntilChanged()
                .catch { e ->
                    if (e is CancellationException) throw e
                    logcat(LogPriority.ERROR, e) { "Feed up-next flow failed" }
                    mutableState.update {
                        it.copy(upNext = persistentListOf(), upNextLoaded = true, loadError = true)
                    }
                }
                .collectLatest { histories ->
                    try {
                        val targets = coroutineScope {
                            histories.map { entry ->
                                async {
                                    val next = getNextChapters.await(entry.mangaId, entry.chapterId, onlyUnread = false)
                                    val target = next.firstOrNull() ?: return@async null
                                    Triple(entry, target, target.id == entry.chapterId && !entry.read)
                                }
                            }.awaitAll().filterNotNull()
                        }
                        val totals = pageTotals.totals(targets.map { it.second.id })
                        val cards = targets.map { (entry, target, isCurrent) ->
                            val lastPage = if (isCurrent) entry.lastPageRead else 0L
                            val totalPages = totals[target.id]
                            UpNextCard(
                                mangaId = entry.mangaId,
                                chapterId = target.id,
                                mangaTitle = entry.title,
                                chapterName = if (target.chapterNumber >= 0) "Ch. ${eu.kanade.presentation.util.formatChapterNumber(target.chapterNumber)}" else target.name,
                                lastPageRead = lastPage,
                                pageTotal = totalPages,
                                progressFraction = chapterPageProgress(lastPage, totalPages, read = false),
                                coverData = entry.coverData,
                                isResume = isCurrent,
                            )
                        }
                        mutableState.update { it.copy(upNext = cards.toImmutableList(), upNextLoaded = true) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logcat(LogPriority.ERROR, e) { "Feed up-next mapping failed" }
                        mutableState.update { it.copy(upNext = persistentListOf(), upNextLoaded = true) }
                    }
                }
        }
    }

    private fun observeFeed(): Job {
        return screenModelScope.launchIO {
            val updatesFlow = getUpdates.subscribe(
                feedQuery.after,
                unread = null,
                started = null,
                bookmarked = null,
                hideExcludedScanlators = feedQuery.hideExcludedScanlators,
            ).distinctUntilChanged()
            val favoritesFlow = mangaRepository.getFavoritesAsFlow()
            combine(updatesFlow, followsSource, favoritesFlow) { updates, follows, favorites ->
                val originUrlsBySource = if (isMergeUseEnabled()) {
                    val favIds = favorites.mapTo(HashSet()) { it.id }
                    val bySource = mutableMapOf<Long, MutableSet<String>>()
                    getConvertedMergeInfo.activeOriginsByMangaId().forEach { (mangaId, origins) ->
                        if (mangaId in favIds) {
                            origins.forEach { origin ->
                                bySource.getOrPut(origin.source) { HashSet() }.add(origin.url)
                            }
                        }
                    }
                    bySource
                } else {
                    emptyMap()
                }
                FeedSources(updates, follows, favorites, originUrlsBySource)
            }
                .catch { e ->
                    if (e is CancellationException) throw e
                    logcat(LogPriority.ERROR, e) { "Feed sources flow failed" }
                    mutableState.update {
                        it.copy(isLoading = false, isRefreshing = false, loadError = true)
                    }
                }
                .collectLatest { sources ->
                    latestSources = sources
                    rebuildJob?.cancel()
                    try {
                        withContext(Dispatchers.Default) {
                            rebuildFeed(sources)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logcat(LogPriority.ERROR, e) { "Feed rebuild failed" }
                        mutableState.update {
                            it.copy(
                                isLoading = false,
                                isRefreshing = false,
                                dayGroups = emptyMap(),
                                totalUnreadCount = 0,
                            )
                        }
                    }
                }
        }
    }

    fun refreshMangaDexState() {
        screenModelScope.launchIO {
            sources.isInitialized.first { it }
            mangaDexSource = MdUtil.getEnabledMangaDex(sourceManager = sources)
            val current = mangaDexSource
            val loggedIn = current?.isLogged() == true
            val username = if (loggedIn) current?.getUsername()?.takeIf { it.isNotBlank() } else null

            if (!loggedIn && state.value.selectedChip == FeedChip.MANGADEX) {
                chipPref.set(FeedChip.ALL)
                mutableState.update {
                    it.copy(
                        selectedChip = FeedChip.ALL,
                        isMangaDexLoggedIn = false,
                        mangaDexUsername = null,
                    )
                }
            } else {
                mutableState.update {
                    it.copy(
                        isMangaDexLoggedIn = loggedIn,
                        mangaDexUsername = username,
                    )
                }
            }

            if (loggedIn && current != null) {
                mutableState.update { it.copy(followsError = false) }
                try {
                    val features = MangaDexFeatures(current)
                    val feedPage = features.feed(0)
                    followsSource.value = feedPage.entries
                    mutableState.update { it.copy(mangaDexLastChecked = Instant.now()) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logcat(LogPriority.WARN, e) { "Failed to fetch follows feed" }
                    mutableState.update { it.copy(followsError = true) }
                }
            } else {
                followsSource.value = emptyList()
            }
            val currentSources = latestSources
            if (currentSources != null) {
                scheduleRebuild(currentSources.copy(follows = followsSource.value))
            } else {
                mutableState.update { it.copy(isRefreshing = false) }
            }
        }
    }

    private fun scheduleRebuild(sources: FeedSources, debounceMs: Long = 0L) {
        rebuildJob?.cancel()
        rebuildJob = screenModelScope.launch(Dispatchers.Default) {
            if (debounceMs > 0L) delay(debounceMs)
            rebuildFeed(sources)
        }
    }

    private fun rebuildFeed(sources: FeedSources) {
        val libItems = sources.updates.map { u ->
            FeedChapterItem(
                id = "lib-${u.mangaId}-${u.chapterId}",
                mangaId = u.mangaId,
                chapterId = u.chapterId,
                mangaTitle = u.mangaTitle,
                chapterName = u.chapterName,
                chapterNumber = parseChapterNumber(u.chapterName),
                dateFetch = u.dateFetch,
                coverUrl = u.coverData.url,
                isLibrary = true,
                isRead = u.read,
                scanlator = u.scanlator,
                sourceId = u.sourceId,
                chapterUrl = u.chapterUrl,
                coverLastModified = u.coverData.lastModified,
            )
        }

        val mdSourceId = mangaDexSource?.id ?: 0L
        val followsItems = sources.follows.map { f ->
            FeedChapterItem(
                id = "md-${f.chapter.id}",
                mangaId = -1L,
                chapterId = null,
                mangaTitle = f.mangaTitle,
                chapterName = f.chapterName,
                chapterNumber = f.chapter.attributes.chapter?.toDoubleOrNull() ?: parseChapterNumber(f.chapterName),
                dateFetch = f.publishedAt.toEpochMilli(),
                coverUrl = f.coverUrl,
                isLibrary = false,
                isRead = false,
                scanlator = f.groups,
                pageCount = f.chapter.attributes.pages,
                mangaDexId = f.manga.id,
                sourceId = mdSourceId,
                chapterUrl = "/chapter/${f.chapter.id}",
            )
        }

        val favUuids = buildSet {
            sources.favorites.forEach {
                if (it.source == mdSourceId) add(MdUtil.getMangaId(it.url))
            }
            sources.convertedOriginUrlsBySource[mdSourceId].orEmpty().forEach { url ->
                add(MdUtil.getMangaId(url))
            }
        }
        val favMangaIds = sources.favorites.map { it.id }.toSet()

        val merged = FeedMerger.merge(libItems, followsItems, favMangaIds, favUuids)
        val chipped = FeedMerger.filter(merged, state.value.selectedChip, state.value.isMangaDexLoggedIn, sourcePreferences.hideInLibraryFeedItems().get())
        val filtered = FeedMerger.filterByQuery(chipped, state.value.searchQuery)
        val groups = FeedMerger.groupByDayAndTitle(filtered, java.time.ZoneId.systemDefault())

        mutableState.update {
            it.copy(
                isLoading = false,
                isRefreshing = false,
                dayGroups = groups,
                totalUnreadCount = merged.count { c -> !c.isRead },
            )
        }
    }

    internal fun regroup() {
        latestSources?.let { scheduleRebuild(it) }
    }

    private suspend fun resolveFollowManga(entry: MangaDexFeedEntry, source: MangaDex): Manga {
        val domain = MdUtil.createMangaEntry(entry.manga, MangaDexFeatures(source).language).toDomainManga(source.id)
        if (isMergeUseEnabled()) {
            getConvertedMergeInfo.liveOriginByKey(source.id, domain.url)?.let { origin ->
                getManga.await(origin.mangaId)?.let { return it }
            }
        }
        return importManga(domain, updateInfo = false)
    }

    internal suspend fun resolveUpdates(group: FeedTitleGroup): FeedDownloads? = withContext(Dispatchers.IO) {
        val manga = if (group.mangaId > 0) {
            getManga.await(group.mangaId) ?: return@withContext null
        } else {
            val source = mangaDexSource ?: return@withContext null
            val entry = followsSource.value.firstOrNull { it.manga.id == group.mangaDexId } ?: return@withContext null
            resolveFollowManga(entry, source)
        }
        var chapters = chapterRepository.feedChapters(manga, group.chapters)
        if (group.mangaId <= 0 && chapters.size < group.chapters.size) {
            refreshManga(manga, fetchDetails = true, fetchChapters = true).getOrNull()
            chapters = chapterRepository.feedChapters(manga, group.chapters)
        }
        FeedDownloads(manga, chapters, getNextChapters.await(manga.id).firstOrNull(), downloadManager, sources, screenModelScope)
    }

    fun setChip(chip: FeedChip) {
        chipPref.set(chip)
        mutableState.update { it.copy(selectedChip = chip) }
        latestSources?.let { scheduleRebuild(it) }
    }

    fun setQuery(query: String?) {
        if (state.value.searchQuery == query) return
        mutableState.update { it.copy(searchQuery = query) }
        latestSources?.let { scheduleRebuild(it, debounceMs = if (query.isNullOrBlank()) 0L else 120L) }
    }

    fun refreshAll() {
        mutableState.update { it.copy(isRefreshing = true) }
        screenModelScope.launchNonCancellable {
            LibraryUpdateJob.startNow(Injekt.get<Application>())
        }
        refreshMangaDexState()
    }

    /** Every chapter the page shows now. */
    private fun shownItems(days: Map<LocalDate, List<FeedTitleGroup>> = state.value.dayGroups): List<FeedChapterItem> =
        days.values.flatten().flatMap { it.chapters }

    /** The chosen chapters as the page shows them; one that left is not among them. */
    fun chosenItems(): List<FeedChapterItem> = shownItems().filter { it.id in chosenItems.value }

    /** Takes or leaves exactly [items], each by itself. A hold starts choosing with what it is given. */
    fun change(items: Collection<FeedChapterItem>) {
        val ids = items.map { it.id }.toSet()
        chosenItems.update { now -> if (ids.all { it in now }) now - ids else now + ids }
    }

    fun chooseChapter(chapter: FeedChapterItem) = change(listOf(chapter))

    fun selectAll() {
        chosenItems.value = shownItems().map { it.id }.toSet()
    }

    fun invertSelection() {
        val shown = shownItems().map { it.id }.toSet()
        chosenItems.value = shown - chosenItems.value
    }

    fun endChoosing() {
        chosenItems.value = emptySet()
    }

    /** Does something to the chosen stored chapters by title; the action ends the choosing. */
    private fun withStored(act: suspend (manga: Manga, chapters: List<tachiyomi.domain.chapter.model.Chapter>) -> Unit) {
        // Taken before the choice ends, which empties [chosenStored] while this still starts.
        val ids = chosenItems().mapNotNull { it.chapterId }
        screenModelScope.launchNonCancellable {
            for ((mangaId, chapters) in chapterRepository.getChaptersByIds(ids).groupBy { it.mangaId }) {
                val manga = getManga.await(mangaId) ?: continue
                act(manga, chapters)
            }
        }
        endChoosing()
    }

    /** The chosen chapters as read, with the page's own toast and Undo. */
    fun markChosenRead(undoTitle: String) {
        val items = chosenItems()
        markRead(undoTitle) { items.mapNotNull(FeedChapterItem::chapterId) }
        endChoosing()
    }

    /** The chosen chapters as unread; those begun are begun no longer, as in Undo. */
    fun markChosenUnread() = withStored { _, chapters ->
        setReadStatus.await(read = false, chapters = chapters.filter { it.read || it.lastPageRead > 0 }.toTypedArray())
    }

    fun bookmarkChosen(bookmark: Boolean) {
        val ids = chosenItems().mapNotNull { it.chapterId }
        screenModelScope.launchNonCancellable {
            updateChapter.awaitAll(chapterRepository.getChaptersByIds(ids).filterNot { it.bookmark == bookmark }.map { ChapterUpdate(id = it.id, bookmark = bookmark) })
        }
        endChoosing()
    }

    /** Downloads the chosen stored chapters. Download next puts each at the head of the queue; Delete takes their files. */
    fun downloadChosen(action: ChapterDownloadAction) = withStored { manga, chapters ->
        when (action) {
            ChapterDownloadAction.START -> downloadManager.downloadChapters(manga, chapters)
            ChapterDownloadAction.START_NOW -> chapters.forEach { downloadManager.startDownloadNow(it.id) }
            ChapterDownloadAction.DELETE -> downloadManager.deleteChapters(chapters, manga, sources.getOrStub(manga.source), ignoreCategoryExclusion = true)
            ChapterDownloadAction.CANCEL -> Unit
        }
    }

    fun markGroupAsRead(group: FeedTitleGroup) {
        markGroupsAsRead(listOf(group), group.mangaTitle)
    }

    fun markGroupsAsRead(groups: Collection<FeedTitleGroup>, undoTitle: String) {
        markRead(undoTitle) { markableChapterIds(groups) }
    }

    private suspend fun currentFeedIds(): List<Long> {
        val current = state.value
        val ids = getUpdates.awaitFeedChapterIds(feedQuery.after.toEpochMilli(), current.searchQuery.orEmpty(), feedQuery.hideExcludedScanlators)
        return feedMarkAllIds(current.selectedChip, current.isMangaDexLoggedIn, sourcePreferences.hideInLibraryFeedItems().get(), ids)
    }

    suspend fun markAllCount(): Int? = try {
        withContext(Dispatchers.IO) { currentFeedIds().size }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logcat(LogPriority.ERROR, e) { "Feed unread count failed" }
        readFailureChannel.trySend(Unit)
        null
    }

    fun markAllAsRead(undoTitle: String) {
        // Do not reuse the ids from the question: a chapter may have changed meanwhile.
        markRead(undoTitle, ::currentFeedIds)
    }

    private fun markRead(undoTitle: String, ids: suspend () -> List<Long>) {
        screenModelScope.launchIO {
            try {
                val chapters = chapterRepository.getChaptersByIds(ids()).filterNot { it.read }
                if (chapters.isEmpty()) return@launchIO
                when (setReadStatus.await(read = true, chapters = chapters.toTypedArray())) {
                    SetReadStatus.Result.Success -> undoChannel.trySend(FeedMarkReadUndo(undoTitle, chapters.map { it.id }))
                    SetReadStatus.Result.NoChapters -> Unit
                    is SetReadStatus.Result.InternalError -> readFailureChannel.trySend(Unit)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Feed mark read failed" }
                readFailureChannel.trySend(Unit)
            }
        }
    }

    fun markChapterAsRead(chapter: FeedChapterItem) {
        val chapterId = chapter.chapterId ?: return
        if (chapter.isRead) return
        screenModelScope.launchIO {
            val domainChapter = getChapter.await(chapterId) ?: return@launchIO
            if (!domainChapter.read) {
                setReadStatus.await(read = true, chapters = arrayOf(domainChapter))
                undoChannel.trySend(FeedMarkReadUndo(chapter.chapterName, listOf(domainChapter.id)))
            }
        }
    }

    fun undoMarkRead(chapterIds: List<Long>) {
        if (chapterIds.isEmpty()) return
        screenModelScope.launchIO {
            val chapters = chapterRepository.getChaptersByIds(chapterIds).filter { it.read || it.lastPageRead > 0 }
            if (chapters.isNotEmpty()) {
                setReadStatus.await(read = false, chapters = chapters.toTypedArray())
            }
        }
    }

    fun downloadChapter(chapterItem: FeedChapterItem) {
        val cid = chapterItem.chapterId ?: return
        val mid = chapterItem.mangaId.takeIf { it > 0 } ?: return
        screenModelScope.launchIO {
            val manga = getManga.await(mid) ?: return@launchIO
            val chapter = getChapter.await(cid) ?: return@launchIO
            downloadManager.downloadChapters(manga, listOf(chapter))
        }
    }

    fun openTitle(group: FeedTitleGroup) {
        if (group.mangaId > 0) {
            navChannel.trySend(FeedNavigation.Title(group.mangaId))
        } else if (group.mangaDexId != null) {
            screenModelScope.launchIO {
                val current = mangaDexSource ?: return@launchIO
                val mdEntry = followsSource.value.firstOrNull { it.manga.id == group.mangaDexId } ?: return@launchIO
                val domainManga = resolveFollowManga(mdEntry, current)
                navChannel.send(FeedNavigation.Title(domainManga.id))
            }
        }
    }

    internal fun readChapter(chapter: tachiyomi.domain.chapter.model.Chapter) {
        navChannel.trySend(FeedNavigation.Chapter(chapter.mangaId, chapter.id))
    }

    fun openChapter(group: FeedTitleGroup, target: FeedChapterItem) {
        if (target.chapterId != null && target.mangaId > 0) {
            navChannel.trySend(FeedNavigation.Chapter(target.mangaId, target.chapterId))
        } else if (group.mangaDexId != null) {
            screenModelScope.launchIO {
                val current = mangaDexSource ?: return@launchIO
                val mdEntry = followsSource.value.firstOrNull { it.manga.id == group.mangaDexId } ?: return@launchIO
                val title = resolveFollowManga(mdEntry, current)
                refreshManga(title, fetchDetails = true, fetchChapters = true).getOrNull()
                val local = chapterRepository.feedChapters(title, listOf(target)).firstOrNull()
                    ?: chapterRepository.getChapterByUrlAndMangaId(target.chapterUrl, title.id)
                if (local != null) {
                    navChannel.send(FeedNavigation.Chapter(title.id, local.id))
                } else {
                    navChannel.send(FeedNavigation.Title(title.id))
                }
            }
        }
    }

    private fun parseChapterNumber(name: String): Double {
        val match = Regex("""(?:Ch\.|Chapter)\s*([0-9]+(?:\.[0-9]+)?)""", RegexOption.IGNORE_CASE).find(name)
        return match?.groupValues?.get(1)?.toDoubleOrNull() ?: -1.0
    }
}
