package eu.kanade.domain.track.interactor

import dev.errnolink.tsuzuki.data.merge.use.isMergeUseEnabled
import dev.errnolink.tsuzuki.data.merge.use.readWithoutGap
import eu.kanade.domain.track.model.toDbTrack
import eu.kanade.tachiyomi.data.track.EnhancedTracker
import eu.kanade.tachiyomi.data.track.Tracker
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.manga.repository.MergeOriginRepository
import tachiyomi.domain.track.interactor.InsertTrack
import tachiyomi.domain.track.model.Track
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.max

class SyncChapterProgressWithTrack(
    private val updateChapter: UpdateChapter,
    private val insertTrack: InsertTrack,
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val mergeOriginRepository: MergeOriginRepository? = runCatching { Injekt.get<MergeOriginRepository>() }.getOrNull(),
) {
    /**
     * Sync chapter progress with the [EnhancedTracker]
     */
    suspend fun await(
        mangaId: Long,
        remoteTrack: Track,
        tracker: Tracker,
    ): Int? {
        if (tracker !is EnhancedTracker) {
            return null
        }
        // KMK -->
        return sync(mangaId, remoteTrack, tracker)
    }

    /**
     * Sync chapter progress with the all trackers.
     */
    suspend fun sync(
        mangaId: Long,
        remoteTrack: Track,
        tracker: Tracker,
    ): Int? {
        // KMK <--
        val isConverted = isMergeUseEnabled() && mergeOriginRepository?.isConverted(mangaId) == true
        val chapterUpdates: List<ChapterUpdate>
        val localLastRead: Double

        if (isConverted) {
            val activeChapters = mergeOriginRepository!!.getChaptersByConvertedMangaId(mangaId, applyFilter = false)
                .filter { it.isRecognizedNumber }
            chapterUpdates = activeChapters
                .groupBy { it.originId }
                .values
                .flatMap { originChapters ->
                    var lastCheckChapter: Double
                    var checkingChapter = 0.0
                    originChapters
                        .sortedByDescending { it.sourceOrder }
                        .takeWhile { chapter ->
                            lastCheckChapter = checkingChapter
                            checkingChapter = chapter.chapterNumber
                            chapter.chapterNumber >= lastCheckChapter && chapter.chapterNumber <= remoteTrack.lastChapterRead
                        }
                        .filter { chapter -> !chapter.read }
                        .map { ChapterUpdate(id = it.id, read = true) }
                }
            localLastRead = activeChapters.readWithoutGap() ?: 0.0
        } else {
            // Current chapters in database, sort by source's order because database's order is a mess
            val dbChapters = getChaptersByMangaId.await(mangaId)
                // KMK -->
                .sortedByDescending { it.sourceOrder }
                // KMK <--
                .filter { it.isRecognizedNumber }

            val sortedChapters = dbChapters
                .sortedBy { it.chapterNumber }

            // KMK -->
            var lastCheckChapter: Double
            var checkingChapter = 0.0

            /**
             * Chapters to update to follow tracker: only continuous incremental chapters
             * any abnormal chapter number will stop it from updating read status further.
             * Some mangas has name such as Volume 2 Chapter 1 which will corrupt the order
             * if we sort by chapterNumber.
             */
            chapterUpdates = dbChapters
                .takeWhile { chapter ->
                    lastCheckChapter = checkingChapter
                    checkingChapter = chapter.chapterNumber
                    chapter.chapterNumber >= lastCheckChapter && chapter.chapterNumber <= remoteTrack.lastChapterRead
                }
                .filter { chapter -> !chapter.read }
                // KMK <--
                .map { ChapterUpdate(id = it.id, read = true) }

            // only take into account continuous reading
            localLastRead = sortedChapters.takeWhile { it.read }.lastOrNull()?.chapterNumber ?: 0.0
        }
        // Tracker will update to latest read chapter
        val lastRead = max(remoteTrack.lastChapterRead, localLastRead)
        val updatedTrack = remoteTrack.copy(lastChapterRead = lastRead)

        try {
            // Update Tracker to localLastRead if needed
            if (lastRead > remoteTrack.lastChapterRead) {
                tracker.update(updatedTrack.toDbTrack())
                // update Track in database
                insertTrack.await(updatedTrack)
            }
            // KMK -->
            // Always update local chapters following Tracker even past chapters
            if (chapterUpdates.isNotEmpty() &&
                !tracker.hasNotStartedReading(remoteTrack.status)
            ) {
                Injekt.get<DatabaseHandler>().await(inTransaction = true) {
                    mangasQueries.setSyncing(mangaId)
                    updateChapter.awaitAll(chapterUpdates)
                    merge_storeQueries.setMangaSyncing(isSyncing = 0, mangaId = mangaId)
                }
                return lastRead.toInt()
            }
            // KMK <--
        } catch (e: Throwable) {
            logcat(LogPriority.WARN, e)
        }
        // KMK -->
        return null
        // KMK <--
    }
}
