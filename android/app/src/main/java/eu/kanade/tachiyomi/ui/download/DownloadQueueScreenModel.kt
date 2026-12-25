package eu.kanade.tachiyomi.ui.download

import cafe.adriel.voyager.core.model.ScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import cafe.adriel.voyager.navigator.Navigator
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tachiyomi.domain.download.service.DownloadPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** What waits for one source, in the order it is downloaded. Each reading of the queue is a new one, never equal to the last. */
class SourceQueue(val id: Long, val name: String, val downloads: List<Download>)

class DownloadQueueScreenModel(
    private val downloadManager: DownloadManager = Injekt.get(),
    // KMK -->
    private val navigator: Navigator? = null,
    // KMK <--
) : ScreenModel {

    private val _state = MutableStateFlow(emptyList<SourceQueue>())
    val state = _state.asStateFlow()
    private val _loaded = MutableStateFlow(false)
    val loaded = _loaded.asStateFlow()

    init {
        screenModelScope.launch {
            downloadManager.queueState
                .map { downloads ->
                    downloads
                        .groupBy { it.source }
                        .map { (source, queued) -> SourceQueue(source.id, source.name, queued) }
                }
                // Tsuzuki: a long queue is grouped away from the screen it is shown on
                .flowOn(Dispatchers.Default)
                .collect { newList ->
                    _state.update { newList }
                    _loaded.value = true
                }
        }
    }

    val isDownloaderRunning = downloadManager.isDownloaderRunning
        .stateIn(screenModelScope, SharingStarted.WhileSubscribed(5000), false)

    fun startDownloads() {
        // Tsuzuki: also for paused sources when there are no others
        downloadManager.resumeDownloads()
    }

    // Tsuzuki -->
    val pausedSources = Injekt.get<DownloadPreferences>().pausedSources().stateIn(screenModelScope)

    fun pauseSource(sourceId: Long) = downloadManager.pauseSource(sourceId)

    fun resumeSource(sourceId: Long) = downloadManager.resumeSource(sourceId)

    /** Goes on with what ran before, paused sources stay so. */
    fun continueDownloads() = downloadManager.startDownloads(byReader = true)

    fun retry(download: Download) = downloadManager.retry(download)
    // Tsuzuki <--

    fun pauseDownloads() {
        downloadManager.pauseDownloadsByReader()
    }

    fun clearQueue() {
        downloadManager.clearQueue()
    }

    fun reorder(reorder: (List<Download>) -> List<Download>?) {
        downloadManager.reorderQueue(reorder)
    }

    fun cancel(downloads: List<Download>) {
        downloadManager.cancelQueuedDownloads(downloads)
    }

    // KMK -->
    fun showManga(mangaId: Long) {
        navigator?.push(MangaScreen(mangaId))
    }
    // KMK <--
}
