package dev.errnolink.tsuzuki.ui.browse

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import cafe.adriel.voyager.core.model.StateScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import dev.errnolink.tsuzuki.data.library.MissReason
import dev.errnolink.tsuzuki.ui.shell.PullLoad
import dev.errnolink.tsuzuki.ui.shell.words
import eu.kanade.domain.extension.interactor.GetExtensionsByType
import eu.kanade.domain.source.interactor.GetEnabledSources
import eu.kanade.domain.source.interactor.ToggleSource
import eu.kanade.domain.source.interactor.ToggleSourcePin
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.all.MangaDex
import eu.kanade.tachiyomi.ui.browse.feed.FeedScreenModel
import eu.kanade.tachiyomi.ui.browse.feed.FeedScreenState
import eu.kanade.tachiyomi.util.system.isOnline
import exh.source.isMdBasedSource
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mihon.domain.manga.model.toDomainManga
import dev.errnolink.tsuzuki.data.listing.ListingCache
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.Pin
import tachiyomi.domain.source.model.Source as DomainSource
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

data class BrowseSourceItem(
    val source: DomainSource,
    val isPinned: Boolean,
    val hasUpdate: Boolean = false,
    val isEnabled: Boolean = true,
)

@Immutable
data class BrowseHomeState(
    val isLoadingSources: Boolean = true,
    val pinnedSources: ImmutableList<DomainSource> = persistentListOf(),
    val allSources: ImmutableList<BrowseSourceItem> = persistentListOf(),
    val untrustedExtensions: ImmutableList<Extension.Untrusted> = persistentListOf(),
    val selectedSourceId: Long? = null,
    val isLoadingPopular: Boolean = false,
    val popularManga: ImmutableList<Manga> = persistentListOf(),
    val isLoadingRecent: Boolean = false,
    val recentManga: ImmutableList<Manga> = persistentListOf(),
    val extensionUpdatesCount: Int = 0,
    val loadError: Boolean = false,
    /** Why, as far as a reader can use it. */
    val loadFault: MissReason? = null,
    val isRefreshing: Boolean = false,
) {
    /** The load of a source that was picked goes on whatever the reader does; one that was pulled for can be stopped. */
    internal val cancels: Boolean get() = isRefreshing || !isLoadingPopular && !isLoadingRecent
}

class BrowseHomeScreenModel(
    private val getEnabledSources: GetEnabledSources = Injekt.get(),
    private val sourcePreferences: SourcePreferences = Injekt.get(),
    private val toggleSourcePin: ToggleSourcePin = Injekt.get(),
    private val toggleSource: ToggleSource = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val networkToLocalManga: NetworkToLocalManga = Injekt.get(),
    private val getExtensions: GetExtensionsByType = Injekt.get(),
    private val extensionManager: ExtensionManager = Injekt.get(),
    private val listingCache: ListingCache = Injekt.get(),
) : StateScreenModel<BrowseHomeState>(BrowseHomeState()) {

    private var refreshJob: Job? = null
    private var refreshes = 0

    /** The source picked for the covers is gone and Browse shows another; said once, until the pick is back. */
    private val pickedSourceGone = Channel<DomainSource>(Channel.CONFLATED)
    val coverSourceFallback: Flow<DomainSource> = pickedSourceGone.receiveAsFlow()
    private var toldGone: Long? = null

    init {
        combine(
            getEnabledSources.subscribe(),
            sourcePreferences.pinnedSources().changes(),
            extensionManager.installedExtensionsFlow,
            sourcePreferences.browseCoverSource().changes(),
        ) { sources, pinnedSet, installedExts, picked ->
            val extMap = installedExts.associateBy { it.pkgName }
            val uniqueSources = sources.distinctBy { it.id }
            val items = uniqueSources.map { src ->
                val ext = extMap.values.firstOrNull { it.sources.any { s -> s.id == src.id } }
                BrowseSourceItem(
                    source = src,
                    isPinned = Pin.Pinned in src.pin || "${src.id}" in pinnedSet,
                    hasUpdate = ext?.hasUpdate == true,
                    isEnabled = true,
                )
            }
            val pinned = items.filter { it.isPinned }.map { it.source }
            Triple(items, pinned, picked.takeIf { it >= 0 })
        }
            .flowOn(Dispatchers.IO)
            .onEach { (items, pinned, picked) ->
                val chosen = coverSourceId(picked, sourcePreferences.lastUsedSource().get(), state.value.selectedSourceId, items)
                mutableState.update { state ->
                    state.copy(
                        isLoadingSources = false,
                        allSources = items.toImmutableList(),
                        pinnedSources = pinned.toImmutableList(),
                        selectedSourceId = chosen,
                    )
                }
                // His pick is gone: the covers come from another source, and it is said once until his pick is back.
                val shown = items.firstOrNull { it.source.id == chosen }?.source
                if (picked == null || picked == chosen) {
                    toldGone = null
                } else if (shown != null && toldGone != picked) {
                    toldGone = picked
                    pickedSourceGone.trySend(shown)
                }
            }
            .launchIn(screenModelScope)

        extensionManager.untrustedExtensionsFlow
            .onEach { untrusted ->
                mutableState.update { it.copy(untrustedExtensions = untrusted.toImmutableList()) }
            }
            .launchIn(screenModelScope)

        sourcePreferences.extensionUpdatesCount().changes()
            .onEach { count ->
                mutableState.update { it.copy(extensionUpdatesCount = count) }
            }
            .launchIn(screenModelScope)

        screenModelScope.launch {
            state.distinctUntilChanged { old, new -> old.selectedSourceId == new.selectedSourceId }
                .collectLatest { cur ->
                    val sourceId = cur.selectedSourceId ?: return@collectLatest
                    loadSourceShelves(sourceId)
                }
        }
    }

    /** Shows the list of [sourceId] on Browse from now on, until another one is picked. Opening a source changes nothing. */
    fun selectSource(sourceId: Long) {
        refreshJob?.cancel()
        sourcePreferences.browseCoverSource().set(sourceId)
        mutableState.update { applySelectedSource(it, sourceId) }
    }

    fun retryShelves() {
        val sourceId = state.value.selectedSourceId ?: return
        refreshJob?.cancel()
        listingCache.forget(sourceId)
        screenModelScope.launch {
            loadSourceShelves(sourceId)
        }
    }

    fun refreshShelves() {
        val sourceId = state.value.selectedSourceId ?: return
        if (refreshJob?.isActive == true) return
        listingCache.forget(sourceId)
        val mine = ++refreshes
        mutableState.update { it.copy(isRefreshing = true) }
        refreshJob = screenModelScope.launch {
            try {
                val showSkeletons = state.value.popularManga.isEmpty() && state.value.recentManga.isEmpty()
                loadSourceShelves(sourceId, showSkeletons = showSkeletons)
            } finally {
                // One that was cancelled ends late, and may not speak for the next.
                if (mine == refreshes) mutableState.update { it.copy(isRefreshing = false) }
            }
        }
    }

    /** What was there stays. */
    fun cancelRefresh() {
        refreshJob?.cancel()
        mutableState.update { it.copy(isRefreshing = false, isLoadingPopular = false, isLoadingRecent = false) }
    }

    fun togglePin(source: DomainSource) {
        screenModelScope.launchIO {
            toggleSourcePin.await(source)
        }
    }

    fun toggleDisable(source: DomainSource) {
        screenModelScope.launchIO {
            toggleSource.await(source)
        }
    }

    fun updateExtension(extension: Extension.Installed) {
        screenModelScope.launchIO {
            extensionManager.updateExtension(extension).collect { }
        }
    }

    fun uninstallExtension(extension: Extension) {
        extensionManager.uninstallExtension(extension)
    }

    fun trustExtension(extension: Extension.Untrusted) {
        screenModelScope.launch { extensionManager.trust(extension) }
    }

    private fun fault(error: Throwable) = MissReason.of(error, online = Injekt.get<Application>().isOnline())

    /** Without skeletons what is there stays until the new arrives, also when it never does. */
    private suspend fun loadSourceShelves(sourceId: Long, showSkeletons: Boolean = true) = kotlinx.coroutines.coroutineScope {
        mutableState.update {
            it.copy(
                isLoadingPopular = showSkeletons,
                isLoadingRecent = showSkeletons,
                loadError = false,
                loadFault = null,
            )
        }
        val source = withContext(Dispatchers.IO) {
            sourceManager.isInitialized.first { it }
            sourceManager.getOrStub(sourceId)
        }
        if (source is tachiyomi.domain.source.model.StubSource) {
            mutableState.update {
                it.copy(
                    isLoadingPopular = false,
                    isLoadingRecent = false,
                    popularManga = persistentListOf(),
                    recentManga = persistentListOf(),
                )
            }
            return@coroutineScope
        }

        launch(Dispatchers.IO) {
            try {
                val mangaDex = if (source.isMdBasedSource()) exh.md.utils.MdUtil.getEnabledMangaDex(sourceManager = sourceManager) else null
                val popPage = if (mangaDex != null) {
                    val features = exh.md.handlers.MangaDexFeatures(mangaDex)
                    val since = java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).minusMonths(1)
                        .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"))
                    features.request<exh.md.dto.MangaListDto>(exh.md.service.MangaDexFeatureRequests.popularNew(features.ratings, since))
                        .data.map { exh.md.utils.MdUtil.createMangaEntry(it, features.language) }
                } else {
                    listingCache.page(ListingCache.Key(sourceId, ListingCache.Kind.Popular, 1)) { source.getPopularManga(1) }.mangas
                }
                val domainManga = popPage.map { it.toDomainManga(mangaDex?.id ?: sourceId) }.distinctBy { it.url }
                val localManga = networkToLocalManga(domainManga, updateInfo = false)
                    .distinctBy { it.id.takeIf { id -> id > 0L } ?: (it.source to it.url) }
                mutableState.update { it.copy(isLoadingPopular = false, popularManga = localManga.toImmutableList()) }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                // A source that was stopped may give any error.
                ensureActive()
                mutableState.update { it.copy(isLoadingPopular = false, popularManga = if (showSkeletons) persistentListOf() else it.popularManga, loadError = true, loadFault = fault(e)) }
            }
        }

        launch(Dispatchers.IO) {
            try {
                val latestPage = if (source.supportsLatest) {
                    listingCache.page(ListingCache.Key(sourceId, ListingCache.Kind.Latest, 1)) { source.getLatestUpdates(1) }.mangas
                } else {
                    emptyList()
                }
                val domainManga = latestPage.map { it.toDomainManga(sourceId) }.distinctBy { it.url }
                val localManga = networkToLocalManga(domainManga, updateInfo = false)
                    .distinctBy { it.id.takeIf { id -> id > 0L } ?: (it.source to it.url) }
                mutableState.update { it.copy(isLoadingRecent = false, recentManga = localManga.toImmutableList()) }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                // A source that was stopped may give any error.
                ensureActive()
                mutableState.update { it.copy(isLoadingRecent = false, recentManga = if (showSkeletons) persistentListOf() else it.recentManga, loadError = true, loadFault = fault(e)) }
            }
        }
    }
}

/** How what Browse loads stands, for the gap above the page. */
@Composable
internal fun BrowseHomeState.pullLoad(source: String): PullLoad = when {
    isRefreshing || isLoadingPopular || isLoadingRecent -> PullLoad.Working
    loadError -> PullLoad.Failed(loadFault?.words(source) ?: stringResource(MR.strings.tsuzuki_source_failed_body))
    else -> PullLoad.Idle
}

/**
 * The source whose list feeds the covers of Browse: the one picked, while it is still there. Without a pick, or
 * when the picked one is gone, the first favourite. Without one, what Browse shows by itself: what it shows now
 * while that is still there, else the source opened last, else the first one.
 */
internal fun coverSourceId(picked: Long?, remembered: Long?, current: Long?, items: List<BrowseSourceItem>): Long? {
    fun there(id: Long?) = id != null && items.any { it.source.id == id }
    if (there(picked)) return picked
    items.firstOrNull { it.isPinned && !it.source.isLocal() }?.let { return it.source.id }
    if (there(current)) return current
    if (there(remembered)) return remembered
    return (items.firstOrNull { !it.source.isLocal() } ?: items.firstOrNull { it.isPinned } ?: items.firstOrNull())?.source?.id
}

internal fun applySelectedSource(state: BrowseHomeState, sourceId: Long): BrowseHomeState {
    if (state.selectedSourceId == sourceId) return state
    return state.copy(
        selectedSourceId = sourceId,
        isLoadingPopular = true,
        isLoadingRecent = true,
        popularManga = persistentListOf(),
        recentManga = persistentListOf(),
        loadError = false,
        loadFault = null,
    )
}
