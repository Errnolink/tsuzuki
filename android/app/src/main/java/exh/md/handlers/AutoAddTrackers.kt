// Adapted from Neko (https://github.com/nekomangaorg/Neko), Apache License 2.0. Modified for Tsuzuki.
package exh.md.handlers

import android.app.Application
import dev.errnolink.tsuzuki.data.merge.use.asOriginManga
import dev.errnolink.tsuzuki.data.merge.use.isMergeUseEnabled
import dev.errnolink.tsuzuki.data.track.TrackerSignIn
import dev.errnolink.tsuzuki.data.track.TrackerTrouble
import dev.errnolink.tsuzuki.data.track.nullIfNotFound
import dev.errnolink.tsuzuki.mangadex.AddedTitles
import dev.errnolink.tsuzuki.mangadex.AutoTrackAddedJob
import dev.errnolink.tsuzuki.mangadex.AutoTrackLibrary
import dev.errnolink.tsuzuki.mangadex.AutoTrackPacer
import dev.errnolink.tsuzuki.mangadex.UnlinkedTrackers
import eu.kanade.domain.track.interactor.AddTracks
import eu.kanade.domain.track.model.toDbTrack
import eu.kanade.domain.track.model.toDomainTrack
import eu.kanade.tachiyomi.data.track.BaseTracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.track.model.TrackSearch
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.online.all.MangaDex
import exh.md.MangaDexPreferences
import exh.md.service.MangaDexFeatureRequests
import exh.md.service.MangaDexService
import exh.md.utils.FollowStatus
import exh.md.utils.MdUtil
import exh.source.MERGED_SOURCE_ID
import exh.source.getMainSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import logcat.LogPriority
import okhttp3.OkHttpClient
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaMergeRepository
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.manga.repository.MergeOriginRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.repository.TrackRepository
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy

object AutoAddTrackers {
    private const val REQUEST_INTERVAL_MS = 1000L
    private val merges: MangaMergeRepository by injectLazy()
    private val mergeOriginRepository: MergeOriginRepository by injectLazy()
    private val mangaRepository: MangaRepository by injectLazy()
    private val trackRepository: TrackRepository by injectLazy()
    private val sourceManager: SourceManager by injectLazy()
    private val trackerManager: TrackerManager by injectLazy()
    private val addTracks: AddTracks by injectLazy()
    private val network: NetworkHelper by injectLazy()
    private val preferences = MangaDexPreferences()
    private val unlinked = UnlinkedTrackers()
    private val queue = Channel<Unit>(Channel.CONFLATED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val eventBus = MutableSharedFlow<AutoTrackLinkedEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<AutoTrackLinkedEvent> = eventBus

    /** One for everything here, so that a run and a title that is added share the one request a second. */
    private val pacer = AutoTrackPacer(REQUEST_INTERVAL_MS)
    private val binder = newBinder()
    private val added = AddedTitles(Injekt.get(), ::bind)

    init {
        scope.launch {
            for (signal in queue) {
                try {
                    if (!added.link()) AutoTrackAddedJob.start(Injekt.get<Application>())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logcat(LogPriority.WARN, e) { "Could not auto-bind MangaDex tracker links" }
                }
            }
        }
    }

    fun onAddedToLibrary(mangaId: Long) {
        if (effectiveServicesNow().isEmpty() && !trackerManager.mdList.isLoggedIn) return
        added.add(mangaId)
        queue.trySend(Unit)
    }

    /** False when some titles that were added have to be tried again later. */
    suspend fun linkAdded(): Boolean = added.link()

    fun hasAdded(): Boolean = !added.isEmpty()

    fun serviceTrackers(): Map<String, BaseTracker> = mapOf(
        "al" to trackerManager.aniList,
        "mal" to trackerManager.myAnimeList,
        "kt" to trackerManager.kitsu,
        "mu" to trackerManager.mangaUpdates,
    )

    fun serviceTrackerIds() = mapOf(
        "al" to trackerManager.aniList.id,
        "mal" to trackerManager.myAnimeList.id,
        "kt" to trackerManager.kitsu.id,
        "mu" to trackerManager.mangaUpdates.id,
    )

    /** Without those whose site wants a new sign-in: they answer nothing until then. */
    fun signedInServiceCodes(): Set<String> =
        serviceTrackers().filterValues { it.isLoggedIn && !TrackerSignIn.isNeeded(it) }.keys

    fun effectiveServicesNow(): Set<String> = MangaDexPreferences.effectiveServices(
        signedInServiceCodes(),
        preferences.autoTrackDisabled().get(),
    )

    private suspend fun bind(mangaId: Long): AutoTrackResult {
        val manga = mangaRepository.getMangaById(mangaId)
        if (!manga.favorite) return AutoTrackResult.NotMangaDex
        val mdManga = resolveMdManga(manga) ?: return AutoTrackResult.NotMangaDex
        val source = sourceManager.mangaDex(mdManga.source) ?: return AutoTrackResult.NotMangaDex
        val mdList = bindMdList(manga, mdManga, source)
        val result = binder.bind(mangaId, effectiveServicesNow())
        if (mdList == null) return result
        return AutoTrackResult.Failed(result.failed + ("md" to mdList), result is AutoTrackResult.Failed && result.mangaDex)
    }

    private suspend fun resolveMdManga(manga: Manga): Manga? {
        val mdManga = when {
            manga.source == MERGED_SOURCE_ID -> {
                merges.getMergedMangaById(manga.id)
                    .firstOrNull { sourceManager.mangaDex(it.source) != null }
                    ?: return null
            }
            isMergeUseEnabled() -> {
                val origins = mergeOriginRepository.getActiveOrigins(manga.id)
                if (origins.isNotEmpty()) {
                    origins.firstOrNull { sourceManager.mangaDex(it.source) != null }
                        ?.asOriginManga(manga)
                        ?: return null
                } else {
                    manga
                }
            }
            else -> manga
        }
        return mdManga.takeIf { sourceManager.mangaDex(it.source) != null }
    }

    /** Why the MangaDex library could not take the title, or null. */
    private suspend fun bindMdList(manga: Manga, mdManga: Manga, source: MangaDex): TrackerTrouble? {
        val existing = trackRepository.getTracksByMangaId(manga.id)
        val mdList = trackerManager.mdList
        if (mdList.isLoggedIn && mdList.id !in unlinked.lookup()(manga)) {
            val track = existing.firstOrNull { it.trackerId == mdList.id }?.toDbTrack()
                ?: mdList.createInitialTracker(manga, mdManga)
            if (existing.none { it.trackerId == mdList.id }) {
                trackRepository.insert(requireNotNull(track.toDomainTrack(idRequired = false)))
            }
            try {
                pacer.gate()
                mdList.refresh(track)
                val status = MangaDexPreferences.autoFollowStatus(preferences.autoAddToLibrary().get())
                if (status != null && track.status == FollowStatus.UNFOLLOWED.long) {
                    check(source.updateFollowStatus(MdUtil.getMangaId(mdManga.url), status)) {
                        "MangaDex follow update failed"
                    }
                    track.status = status.long
                }
                trackRepository.insert(requireNotNull(track.toDomainTrack(idRequired = false)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "Could not auto-add the MangaDex library track" }
                return if (TrackerSignIn.isNeeded(mdList)) TrackerTrouble.SignIn else TrackerTrouble.of(e)
            }
        }
        return null
    }

    internal fun newBinder(): AutoTrackBinder =
        AutoTrackBinder(
            resolveTitle = ::resolveTitle,
            viewManga = { title ->
                pacer.gate()
                fetchTitleInfo(title)
            },
            searchById = ::searchTrackerId,
            tracksOf = AutoTrackLibrary(serviceTrackerIds())::trackersOf,
            trackerIds = serviceTrackerIds(),
            ratings = { preferences.autoTrackRatings().get() },
            bind = ::bindTracker,
            onBound = ::emitEvent,
            // Not the text of the failure: it can quote an answer with a token in it
            logFailure = { what, e -> logcat(LogPriority.WARN) { "Auto-track could not $what: ${TrackerTrouble.of(e)}, ${e.javaClass.simpleName}" } },
        )

    private suspend fun resolveTitle(mangaId: Long): AutoTrackTitle? {
        val manga = mangaRepository.getMangaById(mangaId)
        if (!manga.favorite) return null
        val mdManga = resolveMdManga(manga) ?: return null
        val source = sourceManager.mangaDex(mdManga.source) ?: return null
        return AutoTrackTitle(mangaId, mdManga.url, source)
    }

    private suspend fun fetchTitleInfo(title: AutoTrackTitle): AutoTrackTitleInfo {
        val source = requireNotNull(title.source)
        val attributes = MangaDexService(source.client, MangaDexFeatureRequests.headers)
            .viewManga(MdUtil.getMangaId(title.mdUrl)).data.attributes
        return AutoTrackTitleInfo(attributes.contentRating.orEmpty(), attributes.links)
    }

    private suspend fun searchTrackerId(key: String, id: String): TrackSearch? =
        if (key == "kt") kitsuTrackById(network.client, id) else serviceTrackers()[key]?.searchById(id)

    private suspend fun bindTracker(key: String, track: TrackSearch, mangaId: Long) {
        val tracker = serviceTrackers()[key] ?: return
        if (mangaRepository.getMangaById(mangaId).favorite &&
            trackRepository.getTracksByMangaId(mangaId).none { it.trackerId == tracker.id }
        ) {
            track.manga_id = mangaId
            addTracks.bind(tracker, track, mangaId)
        }
    }

    private suspend fun emitEvent(mangaId: Long, key: String) {
        eventBus.emit(
            AutoTrackLinkedEvent(
                mangaId = mangaId,
                service = key,
                trackerName = MangaDexPreferences.serviceNames.getValue(key),
                trackerId = serviceTrackerIds().getValue(key),
            ),
        )
    }
}

internal suspend fun SourceManager.mangaDex(sourceId: Long): MangaDex? {
    // A job can start before the sources are there, and would then take every title for one of another source
    isInitialized.first { it }
    return get(sourceId)?.getMainSource<MangaDex>()
}

internal suspend fun kitsuTrackById(client: OkHttpClient, id: String): TrackSearch? =
    nullIfNotFound {
        client.newCall(MangaDexFeatureRequests.kitsu(id)).awaitSuccess().use { response ->
            MangaDexFeatureMapper.kitsuTrack(response.body.string())
        }
    }

data class AutoTrackTitle(
    val mangaId: Long,
    val mdUrl: String,
    val source: MangaDex?,
)

data class AutoTrackTitleInfo(
    val contentRating: String,
    val links: JsonElement?,
)

data class AutoTrackLinkedEvent(
    val mangaId: Long,
    val service: String,
    val trackerName: String,
    val trackerId: Long,
)

sealed interface AutoTrackResult {
    /** The services that failed, and why. The others are settled. */
    val failed: Map<String, TrackerTrouble> get() = emptyMap()

    data class Linked(
        val services: Set<String>,
        val noLink: Set<String>,
        override val failed: Map<String, TrackerTrouble> = emptyMap(),
    ) : AutoTrackResult

    /** MangaDex names no title for these services, or one that the service does not have. */
    data class NoLink(val services: Set<String>, override val failed: Map<String, TrackerTrouble> = emptyMap()) : AutoTrackResult
    data object SkippedByRating : AutoTrackResult
    data object NotMangaDex : AutoTrackResult

    /** Nothing is settled. With [mangaDex] the trackers were not even asked. */
    data class Failed(override val failed: Map<String, TrackerTrouble>, val mangaDex: Boolean = false) : AutoTrackResult
}

class AutoTrackBinder(
    private val resolveTitle: suspend (Long) -> AutoTrackTitle?,
    private val viewManga: suspend (AutoTrackTitle) -> AutoTrackTitleInfo,
    private val searchById: suspend (String, String) -> TrackSearch?,
    private val tracksOf: suspend (Long) -> Set<Long>,
    private val trackerIds: Map<String, Long>,
    private val ratings: () -> Set<String>,
    private val bind: suspend (String, TrackSearch, Long) -> Unit,
    private val onBound: suspend (Long, String) -> Unit = { _, _ -> },
    private val logFailure: (String, Throwable) -> Unit = { _, _ -> },
) {
    suspend fun bind(mangaId: Long, services: Set<String>): AutoTrackResult {
        val title = try {
            resolveTitle(mangaId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logFailure("resolve title $mangaId", e)
            return AutoTrackResult.Failed(services.associateWith { TrackerTrouble.Title })
        } ?: return AutoTrackResult.NotMangaDex
        val bindId = title.mangaId
        val tracked = tracksOf(bindId)
        val missing = services.filter { key -> trackerIds[key] !in tracked }
        if (missing.isEmpty()) return AutoTrackResult.Linked(emptySet(), emptySet())
        val info = try {
            viewManga(title)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logFailure("view manga $mangaId", e)
            // MangaDex answered that the title is gone
            if (TrackerTrouble.isNotFound(e)) return AutoTrackResult.NoLink(missing.toSet())
            val trouble = TrackerTrouble.of(e)
            return AutoTrackResult.Failed(missing.associateWith { trouble }, mangaDex = true)
        }
        if (info.contentRating !in ratings()) return AutoTrackResult.SkippedByRating
        val links = MangaDexFeatureMapper.trackerLinks(info.links)
        val linked = mutableSetOf<String>()
        val noLink = mutableSetOf<String>()
        val failed = mutableMapOf<String, TrackerTrouble>()
        for (key in missing) {
            val id = links[key]
            if (id == null) {
                noLink += key
                continue
            }
            val track = try {
                searchById(key, id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logFailure("search ${MangaDexPreferences.serviceNames[key]} for $mangaId", e)
                failed[key] = TrackerTrouble.of(e)
                continue
            }
            if (track == null) {
                noLink += key
                continue
            }
            try {
                bind(key, track, bindId)
                linked += key
                onBound(bindId, key)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logFailure("bind ${MangaDexPreferences.serviceNames[key]} for $mangaId", e)
                failed[key] = TrackerTrouble.of(e)
            }
        }
        return when {
            linked.isNotEmpty() -> AutoTrackResult.Linked(linked, noLink, failed)
            noLink.isNotEmpty() -> AutoTrackResult.NoLink(noLink, failed)
            else -> AutoTrackResult.Failed(failed)
        }
    }
}
