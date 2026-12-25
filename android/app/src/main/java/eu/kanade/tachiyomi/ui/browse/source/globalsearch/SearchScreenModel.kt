package eu.kanade.tachiyomi.ui.browse.source.globalsearch

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.produceState
import cafe.adriel.voyager.core.model.StateScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.presentation.util.ioCoroutineScope
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.source.Source
import exh.log.xLogE
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mihon.domain.manga.model.toDomainManga
import tachiyomi.core.common.preference.toggle
import tachiyomi.core.common.util.QuerySanitizer.sanitize
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds

abstract class SearchScreenModel(
    initialState: State = State(),
    sourcePreferences: SourcePreferences = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val extensionManager: ExtensionManager = Injekt.get(),
    private val networkToLocalManga: NetworkToLocalManga = Injekt.get(),
    private val getManga: GetManga = Injekt.get(),
    private val preferences: SourcePreferences = Injekt.get(),
) : StateScreenModel<SearchScreenModel.State>(initialState) {

    private val coroutineDispatcher = Dispatchers.IO.limitedParallelism(5)
    private var searchJob: Job? = null

    // KMK -->
    // Numbers the searches, so a result from one that a newer search replaced is never written into its items
    private var lastSearchId = 0
    // KMK <--

    private val enabledLanguages = sourcePreferences.enabledLanguages().get()
    private val disabledSources = sourcePreferences.disabledSources().get()
    protected val pinnedSources = sourcePreferences.pinnedSources().get()

    // KMK -->
    // Sort keys are built once per source: building them on every comparison of every sort pinned
    // the CPU when hundreds of sources returned results
    private val pinnedSourceIds = pinnedSources.mapNotNullTo(HashSet()) { it.toLongOrNull() }
    // Keyed by instance, not ID, so a source replaced by an extension update gets its new name
    private val sourceSortNames = ConcurrentHashMap<Source, String>()

    private val Source.isPinned: Boolean
        get() = id in pinnedSourceIds

    private val Source.sortName: String
        get() = sourceSortNames.getOrPut(this) { "${name.lowercase()} ($lang)" }
    // KMK <--

    private var lastQuery: String? = null
    private var lastSourceFilter: SourceFilter? = null

    protected var extensionFilter: String? = null

    open val sortComparator = { map: Map<Source, SearchItemResult> ->
        compareBy<Source>(
            { (map[it] as? SearchItemResult.Success)?.isEmpty ?: true },
            // KMK -->
            { !it.isPinned },
            { it.sortName },
            // KMK <--
            // Two sources can share a name and a language. Without this the one that answers first stays in front.
            { it.id },
        )
    }

    init {
        screenModelScope.launch {
            preferences.globalSearchFilterState().changes().collectLatest { state ->
                mutableState.update { it.copy(onlyShowHasResults = state) }
            }
        }
        // KMK -->
        screenModelScope.launch {
            preferences.globalSearchPinnedState().changes().collectLatest { state ->
                mutableState.update { it.copy(sourceFilter = state) }
            }
        }
        // KMK <--
    }

    @Composable
    fun getManga(initialManga: Manga): androidx.compose.runtime.State<Manga> {
        return produceState(initialValue = initialManga) {
            getManga.subscribe(initialManga.url, initialManga.source)
                .filterNotNull()
                .collectLatest { manga ->
                    value = manga
                }
        }
    }

    open fun getEnabledSources(): List<Source> {
        return sourceManager.getVisibleSources()
            .filter { (it.lang in enabledLanguages || it.isLocal()) && "${it.id}" !in disabledSources }
            .sortedWith(
                compareBy(
                    // KMK -->
                    // Runs on the main thread each time the search screen recomposes, through hasPinnedSources()
                    { !it.isPinned },
                    { it.sortName },
                    // KMK <--
                ),
            )
    }

    // KMK -->
    fun hasPinnedSources(): Boolean = getEnabledSources().any { "${it.id}" in pinnedSources }

    fun shouldPinnedSourcesHidden() {
        val saved = preferences.globalSearchPinnedState().get()
        val effective = effectiveGlobalSearchFilter(hasPinnedSources(), saved)
        if (effective != saved) preferences.globalSearchPinnedState().set(effective)
    }
    // KMK <--

    private fun getSelectedSources(): List<Source> {
        val enabledSources = getEnabledSources()

        val filter = extensionFilter
        if (filter.isNullOrEmpty()) {
            return enabledSources
        }

        // SY -->
        val filteredSourceIds = extensionManager.installedExtensionsFlow.value
            .filter { it.pkgName == filter }
            .flatMap { it.sources }
            .map { it.id }
        return enabledSources.filter { it.id in filteredSourceIds }
        // SY <--
    }

    fun updateSearchQuery(query: String?) {
        mutableState.update { it.copy(searchQuery = query) }
    }

    fun setSourceFilter(filter: SourceFilter) {
        preferences.globalSearchPinnedState().set(filter)
        search()
    }

    fun toggleFilterResults() {
        preferences.globalSearchFilterState().toggle()
    }

    fun search() {
        val query = state.value.searchQuery
        val sourceFilter = state.value.sourceFilter

        if (query.isNullOrBlank()) return

        val sameQuery = this.lastQuery == query
        if (sameQuery && this.lastSourceFilter == sourceFilter) return

        this.lastQuery = query
        this.lastSourceFilter = sourceFilter

        searchJob?.cancel()
        // KMK -->
        val searchId = ++lastSearchId
        // KMK <--

        val sources = getSelectedSources()

        // Reuse previous results if possible
        if (sameQuery) {
            val existingResults = state.value.items
            updateItems(
                sources
                    .associateWith { existingResults[it] ?: SearchItemResult.Loading }
                    .toPersistentMap(),
                searchId,
            )
        } else {
            updateItems(
                sources
                    .associateWith { SearchItemResult.Loading }
                    .toPersistentMap(),
                searchId,
            )
        }

        searchJob = ioCoroutineScope.launch {
            // KMK -->
            // Sources hand their results to a single collector, which adds them to the state in batches
            val results = Channel<Pair<Source, SearchItemResult>>(Channel.UNLIMITED)
            launch { collectResults(results, searchId) }
            // KMK <--
            sources.map { source ->
                async {
                    if (state.value.items[source] !is SearchItemResult.Loading) {
                        return@async
                    }
                    fetch(source, query)?.let { results.send(source to it) }
                }
            }
                .awaitAll()
            // KMK -->
            results.close()
            // KMK <--
        }
    }

    fun retry(source: Source) {
        val query = lastQuery ?: return
        val searchId = lastSearchId
        putItems(mapOf(source to SearchItemResult.Loading), searchId)
        ioCoroutineScope.launch {
            fetch(source, query)?.let { putItems(mapOf(source to it), searchId) }
        }
    }

    /** The answer of [source], or null when the search was cancelled meanwhile. */
    private suspend fun fetch(source: Source, query: String): SearchItemResult? {
        val result = try {
            val page = withContext(coroutineDispatcher) {
                source.getSearchManga(1, query.sanitize(), source.getFilterList())
            }

            val titles = page.mangas
                .map { it.toDomainManga(source.id) }
                .distinctBy { it.url }
                .let { networkToLocalManga(it) }
                .distinctBy { it.id.takeIf { id -> id > 0L } ?: (it.source to it.url) }

            SearchItemResult.Success(titles)
            // KMK -->
            // Throwable, not Exception: an Error from an extension (TODO(), a class missing from the app) would fail the
            // whole search and crash the app. A CancellationException can be the extension's own timeout, so only the
            // check below tells whether this search was cancelled.
        } catch (e: Throwable) {
            // Only its message is shown, so log an Error's stack trace
            if (e is Error) {
                xLogE("Search failed in ${source.name} (${source.lang}, ${source.id})", e)
            }
            SearchItemResult.Error(e)
        }
        return result.takeIf { currentCoroutineContext().isActive }
        // KMK <--
    }

    private fun updateItems(items: Map<Source, SearchItemResult>, searchId: Int) {
        mutableState.update {
            it.copy(items = items.sorted(), searchId = searchId)
        }
    }

    // KMK -->
    /**
     * Adds each search result from [results] to the state until the channel is closed. Results that
     * arrive together are sorted into the list at once, and the list changes at most once per
     * [RESULTS_BATCH_INTERVAL]. [searchId] is the search the results belong to.
     *
     * Adding and sorting each result in its own `mutableState.update` made hundreds of sources finishing
     * together retry the sort on every IO thread, pinning the CPU, and recomposed the list once per source.
     */
    private suspend fun collectResults(results: ReceiveChannel<Pair<Source, SearchItemResult>>, searchId: Int) {
        for ((source, result) in results) {
            val batch = mutableMapOf(source to result)
            while (true) {
                batch += results.tryReceive().getOrNull() ?: break
            }
            putItems(batch, searchId)
            delay(RESULTS_BATCH_INTERVAL)
        }
    }

    private fun putItems(results: Map<Source, SearchItemResult>, searchId: Int) {
        // Several writers can meet here, so the items are read inside update {}; reading them before let one
        // answer drop another, which then searched for ever.
        mutableState.update { state ->
            // A batch from a search that a newer one replaced is dropped instead of being mixed into its results.
            // Checking the state's search ID inside update {} holds even when the new search wrote items equal to
            // the ones this batch read, which leaves the compare-and-set nothing to conflict with.
            if (state.searchId != searchId) return@update state
            state.copy(items = state.items.putAll(results).sorted())
        }
    }

    /** A sorted list, not a sorted map, which would drop a source that shares its name and language with another. */
    private fun Map<Source, SearchItemResult>.sorted(): PersistentMap<Source, SearchItemResult> {
        return toList()
            .sortedWith(compareBy(sortComparator(this)) { it.first })
            .toMap()
            .toPersistentMap()
    }
    // KMK <--

    fun setMigrateDialog(currentId: Long, target: Manga) {
        screenModelScope.launchIO {
            val current = getManga.await(currentId) ?: return@launchIO
            mutableState.update { it.copy(dialog = Dialog.Migrate(target, current)) }
        }
    }

    fun clearDialog() {
        mutableState.update { it.copy(dialog = null) }
    }

    @Immutable
    data class State(
        val from: Manga? = null,
        val searchQuery: String? = null,
        val sourceFilter: SourceFilter = SourceFilter.PinnedOnly,
        val onlyShowHasResults: Boolean = false,
        val items: PersistentMap<Source, SearchItemResult> = persistentMapOf(),
        val dialog: Dialog? = null,
        // KMK -->
        // The search the items belong to
        val searchId: Int = 0,
        // KMK <--
    ) {
        val progress: Int = items.count { it.value !is SearchItemResult.Loading }
        val total: Int = items.size
        val filteredItems = items.filter { (_, result) -> result.isVisible(onlyShowHasResults) }
            .toImmutableMap()
    }

    sealed interface Dialog {
        data class Migrate(val target: Manga, val current: Manga) : Dialog
    }

    // KMK -->
    internal companion object {
        val RESULTS_BATCH_INTERVAL = 200.milliseconds
    }
    // KMK <--
}

enum class SourceFilter {
    All,
    PinnedOnly,
}

sealed interface SearchItemResult {
    data object Loading : SearchItemResult

    data class Error(
        val throwable: Throwable,
    ) : SearchItemResult

    data class Success(
        val result: List<Manga>,
    ) : SearchItemResult {
        val isEmpty: Boolean
            get() = result.isEmpty()
    }

    fun isVisible(onlyShowHasResults: Boolean): Boolean {
        return !onlyShowHasResults || (this is Success && !this.isEmpty)
    }
}
