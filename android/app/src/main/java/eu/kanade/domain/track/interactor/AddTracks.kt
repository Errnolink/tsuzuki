package eu.kanade.domain.track.interactor

import android.app.Application
import dev.errnolink.tsuzuki.data.merge.use.asOriginManga
import dev.errnolink.tsuzuki.data.merge.use.isMergeUseEnabled
import dev.errnolink.tsuzuki.data.merge.use.readWithoutGap
import eu.kanade.domain.track.model.toDbTrack
import eu.kanade.domain.track.model.toDomainTrack
import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.data.track.EnhancedTracker
import eu.kanade.tachiyomi.data.track.Tracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.util.lang.convertEpochMillisZone
import eu.kanade.tachiyomi.util.system.toast
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.lang.withNonCancellableContext
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MergeOriginRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.InsertTrack
import tachiyomi.i18n.kmk.KMR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.time.ZoneOffset

class AddTracks(
    private val insertTrack: InsertTrack,
    private val syncChapterProgressWithTrack: SyncChapterProgressWithTrack,
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val trackerManager: TrackerManager,
    private val mergeOriginRepository: MergeOriginRepository? = runCatching { Injekt.get<MergeOriginRepository>() }.getOrNull(),
) {

    // TODO: update all trackers based on common data
    suspend fun bind(tracker: Tracker, item: Track, mangaId: Long, userEdit: Boolean = false) = withNonCancellableContext {
        withIOContext {
            val isConverted = isMergeUseEnabled() && mergeOriginRepository?.isConverted(mangaId) == true
            val allChapters = if (isConverted) {
                mergeOriginRepository!!.getChaptersByConvertedMangaId(mangaId, applyFilter = false)
            } else {
                getChaptersByMangaId.await(mangaId)
            }
            val hasReadChapters = allChapters.any { it.read }
            tracker.bind(item, hasReadChapters)

            var track = item.toDomainTrack(idRequired = false) ?: return@withIOContext

            insertTrack.await(track, userEdit = userEdit)

            // TODO: merge into [SyncChapterProgressWithTrack]?
            // Update chapter progress if newer chapters marked read locally
            if (hasReadChapters) {
                val latestLocalReadChapterNumber = if (isConverted) {
                    allChapters.readWithoutGap() ?: -1.0
                } else {
                    allChapters
                        .sortedBy { it.chapterNumber }
                        .takeWhile { it.read }
                        .lastOrNull()
                        ?.chapterNumber ?: -1.0
                }

                // Tsuzuki: only whole chapters are sent, so 10.5 read here must not take 10.2 on the site back to 10
                if (latestLocalReadChapterNumber > track.lastChapterRead && latestLocalReadChapterNumber.toInt() >= track.lastChapterRead) {
                    /* KMK -->
                    // This code causes issue NOT settings remote-track's status
                    track = track.copy(
                        lastChapterRead = latestLocalReadChapterNumber,
                    )
                    KMK <-- */
                    tracker.setRemoteLastChapterRead(track.toDbTrack(), latestLocalReadChapterNumber.toInt())
                        // KMK -->
                        .toDomainTrack(idRequired = false)
                        ?.let { track = it }
                    // KMK <--
                }

                if (track.startDate <= 0) {
                    val firstReadChapterDate = Injekt.get<GetHistory>().await(mangaId)
                        .sortedBy { it.readAt }
                        .firstOrNull()
                        ?.readAt

                    firstReadChapterDate?.let {
                        val startDate = firstReadChapterDate.time.convertEpochMillisZone(
                            ZoneOffset.systemDefault(),
                            ZoneOffset.UTC,
                        )
                        track = track.copy(
                            startDate = startDate,
                        )
                        tracker.setRemoteStartDate(track.toDbTrack(), startDate)
                    }
                }
            }

            syncChapterProgressWithTrack.await(mangaId, track, tracker)
                // KMK -->
                ?.let {
                    val context = Injekt.get<Application>()
                    withUIContext {
                        context.toast(context.stringResource(KMR.strings.sync_progress_from_trackers_up_to_chapter, it))
                    }
                }
            // KMK <--
        }
    }

    suspend fun bindEnhancedTrackers(manga: Manga, source: Source) = withNonCancellableContext {
        withIOContext {
            val activeOrigins = if (isMergeUseEnabled() && mergeOriginRepository != null) {
                mergeOriginRepository.getActiveOrigins(manga.id)
            } else {
                emptyList()
            }
            val existingServiceIds = if (activeOrigins.isNotEmpty()) {
                runCatching { Injekt.get<GetTracks>().await(manga.id).mapTo(HashSet()) { it.trackerId } }
                    .getOrDefault(mutableSetOf())
            } else {
                mutableSetOf()
            }
            val candidates: List<Pair<Manga, Source>> = if (activeOrigins.isNotEmpty()) {
                val sourceManager = runCatching { Injekt.get<SourceManager>() }.getOrNull()
                activeOrigins.mapNotNull { origin ->
                    val originSource = sourceManager?.get(origin.source) ?: if (origin.source == source.id) source else null
                    originSource?.let { origin.asOriginManga(manga) to it }
                }.ifEmpty { listOf(manga to source) }
            } else {
                listOf(manga to source)
            }
            trackerManager.loggedInTrackers()
                .filterIsInstance<EnhancedTracker>()
                .forEach { service ->
                    val tracker = service as Tracker
                    if (activeOrigins.isNotEmpty() && tracker.id in existingServiceIds) return@forEach
                    val (matchManga, _) = candidates.firstOrNull { (_, candidateSource) -> service.accept(candidateSource) }
                        ?: return@forEach
                    try {
                        service.match(matchManga)?.let { track ->
                            track.manga_id = manga.id
                            tracker.bind(track)
                            insertTrack.await(track.toDomainTrack(idRequired = false)!!)
                            existingServiceIds += tracker.id

                            syncChapterProgressWithTrack.await(
                                manga.id,
                                track.toDomainTrack(idRequired = false)!!,
                                service,
                            )
                                // KMK -->
                                ?.let {
                                    val context = Injekt.get<Application>()
                                    withUIContext {
                                        context.toast(context.stringResource(KMR.strings.sync_progress_from_trackers_up_to_chapter, it))
                                    }
                                }
                            // KMK <--
                        }
                    } catch (e: Exception) {
                        logcat(
                            LogPriority.WARN,
                            e,
                        ) { "Could not match manga: ${manga.title} with service $service" }
                    }
                }
        }
    }
}
