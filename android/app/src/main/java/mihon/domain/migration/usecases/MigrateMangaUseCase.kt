package mihon.domain.migration.usecases

import dev.errnolink.tsuzuki.data.merge.edit.MergeEdit
import dev.errnolink.tsuzuki.data.merge.use.asOriginManga
import dev.errnolink.tsuzuki.data.merge.use.isMergeUseEnabled
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.manga.model.hasCustomCover
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.track.EnhancedTracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.source.Source
import exh.source.MERGED_SOURCE_ID
import kotlinx.coroutines.CancellationException
import mihon.domain.migration.models.MigrationFlag
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.GetMergedChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.toChapterUpdate
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.manga.interactor.GetMergedMangaById
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.repository.MergeOriginRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.InsertTrack
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.time.Instant

class MigrateMangaUseCase(
    private val sourcePreferences: SourcePreferences,
    private val trackerManager: TrackerManager,
    private val sourceManager: SourceManager,
    private val downloadManager: DownloadManager,
    private val updateManga: UpdateManga,
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val updateChapter: UpdateChapter,
    private val getCategories: GetCategories,
    private val setMangaCategories: SetMangaCategories,
    private val getTracks: GetTracks,
    private val insertTrack: InsertTrack,
    private val coverCache: CoverCache,
    private val updateMangaFromRemote: UpdateMangaFromRemote,
    // KMK -->
    private val getHistory: GetHistory,
    private val upsertHistory: UpsertHistory,
    // KMK <--
    private val mergeOriginRepository: MergeOriginRepository? = null,
    private val mergeEdit: MergeEdit? = null,
    private val getMergedChaptersByMangaId: GetMergedChaptersByMangaId? = null,
    private val getMergedMangaById: GetMergedMangaById? = null,
) {
    private val enhancedServices by lazy { trackerManager.trackers.filterIsInstance<EnhancedTracker>() }

    private fun originRepoOrNull(): MergeOriginRepository? =
        mergeOriginRepository ?: runCatching { Injekt.get<MergeOriginRepository>() }.getOrNull()

    private fun mergeEditOrNull(): MergeEdit? =
        mergeEdit ?: runCatching { Injekt.get<MergeEdit>() }.getOrNull()

    private fun mergedChaptersOrNull(): GetMergedChaptersByMangaId? =
        getMergedChaptersByMangaId ?: runCatching { Injekt.get<GetMergedChaptersByMangaId>() }.getOrNull()

    private fun mergedMangaOrNull(): GetMergedMangaById? =
        getMergedMangaById ?: runCatching { Injekt.get<GetMergedMangaById>() }.getOrNull()

    suspend operator fun invoke(
        current: Manga,
        target: Manga,
        replace: Boolean,
        // KMK -->
        presetFlags: Set<MigrationFlag>? = null,
        // KMK <--
        // SY -->
        throttleFunc: suspend () -> Unit = {},
        // SY <--
    ) {
        val targetSource = sourceManager.get(target.source) ?: return
        val currentSource = sourceManager.get(current.source)
        val flags = /* KMK --> */ presetFlags ?: /* KMK <-- */ sourcePreferences.migrationFlags().get()
        val originRepo = if (isMergeUseEnabled()) originRepoOrNull() else null
        val convertedInfo = originRepo?.getConvertedInfo(current.id)
        val isLegacyMerged = current.source == MERGED_SOURCE_ID

        try {
            updateMangaFromRemote(
                manga = target,
                fetchChapters = true,
                // SY -->
                throttleFunc = throttleFunc,
                // SY <--
            ).getOrThrow()

            // Update chapters read, bookmark and dateFetch
            if (MigrationFlag.CHAPTER in flags) {
                val prevMangaChapters = when {
                    originRepo != null && convertedInfo != null ->
                        originRepo.getChaptersByConvertedMangaId(current.id, applyFilter = false)
                    isLegacyMerged -> mergedChaptersOrNull()?.await(current.id, dedupe = false, applyFilter = false)
                        ?: getChaptersByMangaId.await(current.id)
                    else -> getChaptersByMangaId.await(current.id)
                }
                val mangaChapters = getChaptersByMangaId.await(target.id)

                val maxChapterRead = prevMangaChapters
                    .filter { it.read }
                    .maxOfOrNull { it.chapterNumber }

                // SY -->
                val historyUpdates = mutableListOf<HistoryUpdate>()
                val prevHistoryMangaIds = prevMangaChapters.mapTo(linkedSetOf(current.id)) { it.mangaId }
                val prevHistoryList = prevHistoryMangaIds
                    .flatMap { getHistory.await(it) }
                    // SY <--
                    // KMK -->
                    .associateBy { it.chapterId }
                // KMK <--

                val prevByNumber = prevMangaChapters
                    .filter { it.isRecognizedNumber }
                    .groupBy { it.chapterNumber }

                val updatedMangaChapters = mangaChapters.map { mangaChapter ->
                    var updatedChapter = mangaChapter
                    if (updatedChapter.isRecognizedNumber) {
                        val matchingPrev = prevByNumber[updatedChapter.chapterNumber]

                        if (!matchingPrev.isNullOrEmpty()) {
                            val furthest = matchingPrev.maxWith(
                                compareBy<Chapter>({ if (it.read) 1 else 0 }, { it.lastPageRead }),
                            )
                            updatedChapter = updatedChapter.copy(
                                // SY -->
                                // Aggregate across all active origins: keep read, bookmark, and furthest page
                                read = matchingPrev.any { it.read },
                                // SY <--
                                dateFetch = matchingPrev.maxOf { it.dateFetch },
                                bookmark = matchingPrev.any { it.bookmark },
                                lastPageRead = furthest.lastPageRead,
                            )
                            // SY -->
                            // KMK -->
                            val histories = matchingPrev.mapNotNull { prevHistoryList[it.id] }
                            val latestReadAt = histories.mapNotNull { it.readAt }.maxOrNull()
                            if (latestReadAt != null) {
                                // KMK <--
                                historyUpdates += HistoryUpdate(
                                    mangaChapter.id,
                                    latestReadAt,
                                    histories.maxOf { it.readDuration },
                                )
                            }
                            // SY <--
                        }
                        // KMK -->
                        // If chapters which only present on new manga then mark read up to latest read chapter number
                        else /* KMK <-- */ if (maxChapterRead != null && updatedChapter.chapterNumber <= maxChapterRead) {
                            updatedChapter = updatedChapter.copy(read = true)
                        }
                    }

                    updatedChapter
                }

                val chapterUpdates = updatedMangaChapters.map { it.toChapterUpdate() }
                updateChapter.awaitAll(chapterUpdates)
                // SY -->
                upsertHistory.awaitAll(historyUpdates)
                // SY <--
            }

            // Update categories
            if (MigrationFlag.CATEGORY in flags) {
                val categoryIds = getCategories.await(current.id).map { it.id }
                setMangaCategories.await(target.id, categoryIds)
            }

            // Update track
            // SY -->
            if (MigrationFlag.TRACK in flags) {
                // SY <--
                val trackSourceCandidates: List<Pair<Manga, Source?>> = when {
                    convertedInfo != null -> convertedInfo.activeOrigins.map { origin ->
                        origin.asOriginManga(current) to sourceManager.get(origin.source)
                    } + (current to currentSource)
                    isLegacyMerged -> mergedMangaOrNull()?.await(current.id).orEmpty().map { child ->
                        child to sourceManager.get(child.source)
                    } + (current to currentSource)
                    else -> listOf(current to currentSource)
                }
                getTracks.await(current.id).mapNotNull { track ->
                    val updatedTrack = track.copy(mangaId = target.id)

                    val service = enhancedServices
                        .firstOrNull { tracker ->
                            trackSourceCandidates.any { (originManga, originSource) ->
                                tracker.isTrackFrom(updatedTrack, originManga, originSource)
                            }
                        }

                    if (service != null) {
                        service.migrateTrack(updatedTrack, target, targetSource)
                    } else {
                        updatedTrack
                    }
                }
                    .takeIf { it.isNotEmpty() }
                    ?.let { insertTrack.awaitAll(it) }
            }

            // Delete downloaded
            if (MigrationFlag.REMOVE_DOWNLOAD in flags) {
                when {
                    convertedInfo != null -> {
                        downloadManager.deleteManga(current, currentSource ?: sourceManager.getOrStub(current.source))
                    }
                    isLegacyMerged -> {
                        mergedMangaOrNull()?.await(current.id).orEmpty().forEach { child ->
                            downloadManager.deleteManga(child, sourceManager.getOrStub(child.source))
                        }
                    }
                    currentSource != null -> {
                        downloadManager.deleteManga(current, currentSource)
                    }
                }
            }

            // Update custom cover (recheck if custom cover exists)
            if (MigrationFlag.CUSTOM_COVER in flags && current.hasCustomCover()) {
                coverCache.setCustomCoverToCache(target, coverCache.getCustomCoverFile(current.id).inputStream())
            }

            val currentMangaUpdate = MangaUpdate(
                id = current.id,
                favorite = false,
                dateAdded = 0,
            )
                .takeIf { replace }
            val targetMangaUpdate = MangaUpdate(
                id = target.id,
                favorite = true,
                chapterFlags = current.chapterFlags
                    // KMK -->
                    .takeIf { MigrationFlag.EXTRA in flags },
                // KMK <--
                viewerFlags = current.viewerFlags
                    // KMK -->
                    .takeIf { MigrationFlag.EXTRA in flags },
                // KMK <--
                dateAdded = if (replace) current.dateAdded else Instant.now().toEpochMilli(),
                notes = if (MigrationFlag.NOTES in flags) current.notes else null,
            )

            updateManga.awaitAll(listOfNotNull(currentMangaUpdate, targetMangaUpdate))
            if (replace && convertedInfo != null) {
                mergeEditOrNull()?.retireForMigration(current.id)
            }
        } catch (e: Throwable) {
            if (e is CancellationException) {
                throw e
            }
        }
    }
}
