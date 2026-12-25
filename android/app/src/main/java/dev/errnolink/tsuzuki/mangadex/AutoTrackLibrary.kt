package dev.errnolink.tsuzuki.mangadex

import dev.errnolink.tsuzuki.data.merge.use.isMergeUseEnabled
import exh.source.MANGADEX_IDS
import exh.source.MERGED_SOURCE_ID
import exh.source.mangaDexSourceIds
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.manga.repository.MangaMergeRepository
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.manga.repository.MergeOriginRepository
import tachiyomi.domain.track.repository.TrackRepository
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** What automatic linking knows about the library. */
class AutoTrackLibrary(
    private val trackerIds: Map<String, Long>,
    private val mangaRepository: MangaRepository = Injekt.get(),
    private val merges: MangaMergeRepository = Injekt.get(),
    private val trackRepository: TrackRepository = Injekt.get(),
    store: PreferenceStore = Injekt.get(),
    private val now: () -> Long = System::currentTimeMillis,
    private val mergeOriginRepository: MergeOriginRepository? = runCatching { Injekt.get<MergeOriginRepository>() }.getOrNull(),
) {
    private val state = AutoTrackState(store)
    private val unlinked = UnlinkedTrackers(store)

    /** The trackers that are settled for a title: linked, or unlinked by the reader. */
    suspend fun trackersOf(mangaId: Long): Set<Long> =
        trackRepository.getTracksByMangaId(mangaId).map { it.trackerId }.toSet() +
            unlinked.lookup()(mangaRepository.getMangaById(mangaId))

    suspend fun candidates(services: Set<String>): List<AutoTrackCandidate> {
        val favorites = mangaRepository.getFavorites()
        val mdSourceIds = mangaDexSourceIds.toSet() + MANGADEX_IDS
        val mergedMdChildIds = favorites
            .filter { it.source == MERGED_SOURCE_ID }
            .filter { merged -> merges.getMergedMangaById(merged.id).any { it.source in mdSourceIds } }
            .map { it.id }
            .toSet()
        val convertedMdOwnerIds = if (isMergeUseEnabled() && mergeOriginRepository != null) {
            val activeOrigins = mergeOriginRepository.getAllActiveOriginsByMangaId()
            favorites
                .filter { fav -> activeOrigins[fav.id].orEmpty().any { it.source in mdSourceIds } }
                .map { it.id }
                .toSet()
        } else {
            emptySet()
        }
        val tracks = trackRepository.getTracks().groupBy({ it.mangaId }, { it.trackerId })
        val unlinked = unlinked.lookup()
        val tracksByMangaId = favorites.associate { it.id to tracks[it.id].orEmpty().toSet() + unlinked(it) }
        val fallbackMdSourceId = mdSourceIds.first()
        return buildCandidates(
            favorites = favorites.map { fav ->
                val effectiveSource = if (fav.id in convertedMdOwnerIds && fav.source !in mdSourceIds) {
                    fallbackMdSourceId
                } else {
                    fav.source
                }
                fav.id to effectiveSource
            },
            mergedMdChildIds = mergedMdChildIds,
            mdSourceIds = mdSourceIds,
            mergedSourceId = MERGED_SOURCE_ID,
            tracksByMangaId = tracksByMangaId,
            trackerIdsByService = trackerIds,
            signedIn = services,
            disabled = emptySet(),
            activeNoLink = state.activeNoLink(now()),
        )
    }
}
