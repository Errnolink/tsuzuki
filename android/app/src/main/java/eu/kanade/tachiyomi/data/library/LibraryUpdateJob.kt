package eu.kanade.tachiyomi.data.library

import dev.errnolink.tsuzuki.data.merge.store.MergeConversionStart
import android.content.Context
import dev.errnolink.tsuzuki.data.library.LibraryUpdateRun
import dev.errnolink.tsuzuki.data.library.MissReason
import dev.errnolink.tsuzuki.data.library.PartialMergeUpdate
import dev.errnolink.tsuzuki.data.merge.use.asOriginManga
import dev.errnolink.tsuzuki.data.merge.use.isMergeUseEnabled
import dev.errnolink.tsuzuki.data.library.UpdateFind
import dev.errnolink.tsuzuki.data.library.UpdateMiss
import dev.errnolink.tsuzuki.data.library.forUpdateGroup
import dev.errnolink.tsuzuki.data.library.queueMergedDownloads
import android.content.pm.ServiceInfo
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkQuery
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.errnolink.tsuzuki.work.holdOnLowBattery
import dev.errnolink.tsuzuki.work.isHeldByLowBattery
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.track.model.toDbTrack
import eu.kanade.domain.track.model.toDomainTrack
import eu.kanade.tachiyomi.data.LibraryUpdateStatus
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.data.sync.SyncDataJob
import eu.kanade.tachiyomi.data.track.TrackStatus
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import eu.kanade.tachiyomi.util.system.isConnectedToWifi
import eu.kanade.tachiyomi.util.system.isRunning
import eu.kanade.tachiyomi.util.system.isOnline
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import eu.kanade.tachiyomi.util.system.workManager
import exh.log.xLogE
import exh.md.utils.FollowStatus
import exh.md.utils.MdUtil
import exh.source.LIBRARY_UPDATE_EXCLUDED_SOURCES
import exh.source.MERGED_SOURCE_ID
import exh.source.mangaDexSourceIds
import exh.source.getMainSource
import eu.kanade.tachiyomi.source.online.all.MangaDex
import exh.util.WorkerUtil
import kotlinx.coroutines.CancellationException
import dev.errnolink.tsuzuki.data.SmartUpdate
import dev.errnolink.tsuzuki.data.SmartUpdatePlanner
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import dev.errnolink.tsuzuki.mangadex.MangaDexBackground
import logcat.LogPriority
import mihon.domain.chapter.interactor.FilterChaptersForDownload
import mihon.domain.source.interactor.UpdateMangaFromRemote
import dev.icerock.moko.resources.StringResource
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.getAndSet
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.NoChaptersException
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.library.model.GroupLibraryMode
import tachiyomi.domain.library.model.LibraryGroup
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.library.service.LibraryPreferences.Companion.DEVICE_CHARGING
import tachiyomi.domain.library.service.LibraryPreferences.Companion.DEVICE_NETWORK_NOT_METERED
import tachiyomi.domain.library.service.LibraryPreferences.Companion.DEVICE_ONLY_ON_WIFI
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_HAS_UNREAD
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_NON_COMPLETED
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_NON_READ
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_OUTSIDE_RELEASE_PERIOD
import tachiyomi.domain.libraryUpdateError.interactor.DeleteLibraryUpdateErrors
import tachiyomi.domain.libraryUpdateError.interactor.InsertLibraryUpdateErrors
import tachiyomi.domain.libraryUpdateError.model.LibraryUpdateError
import tachiyomi.domain.libraryUpdateErrorMessage.interactor.InsertLibraryUpdateErrorMessages
import tachiyomi.domain.libraryUpdateErrorMessage.model.LibraryUpdateErrorMessage
import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.GetMergedMangaForDownloading
import tachiyomi.domain.manga.interactor.InsertFlatMetadata
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.SourceNotInstalledException
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.InsertTrack
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import tachiyomi.data.DatabaseHandler
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi

@OptIn(ExperimentalAtomicApi::class)
class LibraryUpdateJob(private val context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    private val sourceManager: SourceManager = Injekt.get()
    private val libraryPreferences: LibraryPreferences = Injekt.get()
    private val downloadManager: DownloadManager = Injekt.get()
    private val getLibraryManga: GetLibraryManga = Injekt.get()
    private val getManga: GetManga = Injekt.get()
    private val fetchInterval: FetchInterval = Injekt.get()
    private val filterChaptersForDownload: FilterChaptersForDownload = Injekt.get()
    private val updateMangaFromRemote: UpdateMangaFromRemote = Injekt.get()
    private val chapterRepository: ChapterRepository = Injekt.get()

    // SY -->
    private val updateManga: UpdateManga = Injekt.get()
    private val getFavorites: GetFavorites = Injekt.get()
    private val databaseHandler: DatabaseHandler = Injekt.get()
    private val insertFlatMetadata: InsertFlatMetadata = Injekt.get()
    private val networkToLocalManga: NetworkToLocalManga = Injekt.get()
    private val getMergedMangaForDownloading: GetMergedMangaForDownloading = Injekt.get()
    private val mergeOriginRepository: tachiyomi.domain.manga.repository.MergeOriginRepository = Injekt.get()
    private val getTracks: GetTracks = Injekt.get()
    private val insertTrack: InsertTrack = Injekt.get()
    private val trackerManager: TrackerManager = Injekt.get()
    private val mdList = trackerManager.mdList
    // SY <--

    private val notifier = LibraryUpdateNotifier(context)

    // KMK -->
    private val libraryUpdateStatus: LibraryUpdateStatus = Injekt.get()
    private val deleteLibraryUpdateErrors: DeleteLibraryUpdateErrors = Injekt.get()
    private val insertLibraryUpdateErrors: InsertLibraryUpdateErrors = Injekt.get()
    private val insertLibraryUpdateErrorMessages: InsertLibraryUpdateErrorMessages = Injekt.get()
    // KMK <--

    private var mangaToUpdate: List<LibraryManga> = emptyList()

    private val smartUpdate by lazy { dev.errnolink.tsuzuki.data.SmartUpdate.of(context) }
    private val smartRun by lazy {
        tags.contains(WORK_NAME_AUTO) && Injekt.get<dev.errnolink.tsuzuki.preference.TsuzukiPreferences>().smartUpdate().get()
    }

    override suspend fun doWork(): Result {
        if (isHeldByLowBattery() || MergeConversionStart.running) return Result.retry()
        if (tags.contains(WORK_NAME_AUTO)) {
            if (WORK_NAME_SMART in tags && !smartRun) return Result.success()
            if (smartRun && WORK_NAME_SMART !in tags) {
                // The periodic task only plans. It never contacts a source. It also plans when work is
                // pending: a title that was read up since then may be due earlier.
                SmartUpdatePlanner.request(context)
                return Result.success()
            }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
                val preferences = Injekt.get<LibraryPreferences>()
                val restrictions = preferences.autoUpdateDeviceRestrictions().get()
                if ((DEVICE_ONLY_ON_WIFI in restrictions) && !context.isConnectedToWifi()) {
                    return Result.retry()
                }
            }

            // A manual refresh may still be waiting for a preceding selection batch.
            if (context.workManager.getWorkInfosByTag(WORK_NAME_MANUAL).await().any { !it.state.isFinished }) {
                return Result.retry()
            }
        }

        // A long selection comes in batches, one after the other under one status: only the last of them says how it ended.
        val last = inputData.getBoolean(KEY_BATCH_LAST, true)
        val before = inputData.getInt(KEY_DONE_BEFORE, 0)
        var handedOn = false
        return try {
            val target = inputData.getString(KEY_TARGET)?.let { Target.valueOf(it) } ?: Target.CHAPTERS
            if (before == 0) {
                libraryUpdateStatus.start(userStarted = WORK_NAME_MANUAL in tags, chapters = target == Target.CHAPTERS)
            } else {
                libraryUpdateStatus.handOn(before)
            }
            deleteLibraryUpdateErrors.cleanUnrelevantMangaErrors()
            setForegroundSafely()

            var missed = 0
            withIOContext {
                when (target) {
                    Target.CHAPTERS -> {
                        Injekt.get<dev.errnolink.tsuzuki.data.SmartUpdateDates>().refresh()
                        addMangaToQueue(
                            inputData.getLong(KEY_CATEGORY, -1L),
                            inputData.getInt(KEY_GROUP, LibraryGroup.BY_DEFAULT),
                            inputData.getString(KEY_GROUP_EXTRA),
                        )
                        if (smartRun && mangaToUpdate.isEmpty()) return@withIOContext
                        libraryPreferences.lastUpdatedTimestamp().set(Instant.now().toEpochMilli())
                        // Pace open screens' queries while titles are written.
                        databaseHandler.pacingSubscriptions { missed = updateChapterList() }
                    }
                    Target.SYNC_FOLLOWS -> syncFollows()
                    Target.PUSH_FAVORITES -> pushFavorites()
                }
            }
            if (last) {
                // What the batches before this one missed is still in the status.
                val every = (libraryUpdateStatus.run.value as? LibraryUpdateStatus.Run.Working)?.misses?.size ?: missed
                libraryUpdateStatus.finish(failed = false, missed = maxOf(missed, every))
                Result.success()
            } else {
                handedOn = true
                Result.success(workDataOf(KEY_DONE_BEFORE to before + mangaToUpdate.size))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            // The reader gets the kind of failure, never the exception's own words.
            libraryUpdateStatus.finish(failed = true, reason = MissReason.ofRun(e, context.isOnline()))
            Result.failure()
        } finally {
            // A batch that hands on leaves the status to the next one.
            if (!handedOn) libraryUpdateStatus.stop()
            notifier.cancelProgressNotification()
            if (smartRun || WORK_NAME_MANUAL in tags) SmartUpdatePlanner.request(context)
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val notifier = LibraryUpdateNotifier(context)
        return ForegroundInfo(
            Notifications.ID_LIBRARY_PROGRESS,
            notifier.progressNotificationBuilder.build(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            },
        )
    }

    /**
     * Adds list of manga to be updated.
     *
     * @param categoryId the ID of the category to update, or -1 if no category specified.
     */
    private suspend fun addMangaToQueue(categoryId: Long, group: Int, groupExtra: String?) {
        val libraryManga = getLibraryManga.await()
        // SY -->
        val groupLibraryUpdateType = libraryPreferences.groupLibraryUpdateType().get()
        // SY <--

        // KMK -->
        // Check if specific manga IDs are provided for targeted update
        val targetMangaIds = inputData.getLongArray(KEY_MANGA_IDS)?.toSet()
        if (targetMangaIds != null) {
            // A selection bypasses preference filters, not the source's update strategy.
            mangaToUpdate = libraryManga.filter {
                it.id in targetMangaIds &&
                    it.manga.source !in LIBRARY_UPDATE_EXCLUDED_SOURCES &&
                    !(it.manga.updateStrategy == UpdateStrategy.ONLY_FETCH_ONCE && it.totalChapters > 0L)
            }

            notifier.showQueueSizeWarningNotificationIfNeeded(mangaToUpdate)
            return
        }
        // KMK <--

        val listToUpdate = if (categoryId != -1L) {
            libraryManga.filter { categoryId in it.categories }
            // SY -->
        } else if (
            group == LibraryGroup.BY_DEFAULT ||
            groupLibraryUpdateType == GroupLibraryMode.GLOBAL ||
            (groupLibraryUpdateType == GroupLibraryMode.ALL_BUT_UNGROUPED && group == LibraryGroup.UNGROUPED)
        ) {
            // SY <--
            val includedCategories = libraryPreferences.updateCategories().get().map { it.toLong() }.toSet()
            val excludedCategories = libraryPreferences.updateCategoriesExclude().get().map { it.toLong() }.toSet()

            libraryManga.filter {
                (includedCategories.isEmpty() || it.categories.any(includedCategories::contains)) &&
                    it.categories.none(excludedCategories::contains)
            }
            // SY -->
        } else {
            val trackStatuses = if (group == LibraryGroup.BY_TRACK_STATUS) {
                val statuses = mutableMapOf<Long, MutableSet<TrackStatus>>()
                for (track in getTracks.await()) {
                    val status = TrackStatus.parseTrackerStatus(trackerManager, track.trackerId, track.status) ?: continue
                    statuses.getOrPut(track.mangaId) { mutableSetOf() }.add(status)
                }
                statuses
            } else {
                emptyMap()
            }
            libraryManga.forUpdateGroup(group, groupExtra, trackStatuses)
            // SY <--
        }

        // The rules spare the sites during automatic updates. Who asks for an update means every title.
        val restrictions = if (WORK_NAME_MANUAL in tags) emptySet() else libraryPreferences.autoUpdateMangaRestrictions().get()
        val skippedUpdates = mutableListOf<Pair<Manga, String?>>()
        val (_, fetchWindowUpperBound) = fetchInterval.getWindow(ZonedDateTime.now())

        mangaToUpdate = listToUpdate
            // SY -->
            .distinctBy { it.manga.id }
            // SY <--
            .filter {
                if (it.manga.source in LIBRARY_UPDATE_EXCLUDED_SOURCES) return@filter false
                val reason = it.skipReason(restrictions, if (smartRun) null else fetchWindowUpperBound)
                if (reason != null) skippedUpdates.add(it.manga to context.stringResource(reason))
                reason == null
            }
            .sortedWith(
                compareByDescending<LibraryManga> {
                    // Prefer manga updating today
                    it.manga.nextUpdate <= fetchWindowUpperBound
                }.thenByDescending {
                    // Prefer manga the user has started
                    it.lastRead > 0L
                }.thenByDescending {
                    // Prefer manga that the user has most recently read
                    it.lastRead
                }.thenByDescending {
                    // Default sorting
                    it.manga.title
                },
            )
        if (smartRun) {
            val now = System.currentTimeMillis()
            mangaToUpdate = mangaToUpdate.filter {
                smartUpdate.isDue(it.smartTitle(restrictions), now)
            }
        }

        notifier.showQueueSizeWarningNotificationIfNeeded(mangaToUpdate)

        // Only titles whose source never adds a chapter are left out here.
        if (WORK_NAME_MANUAL in tags) libraryUpdateStatus.leftOut(skippedUpdates.size)

        if (skippedUpdates.isNotEmpty()) {
            // TODO: surface skipped reasons to user?
            logcat {
                skippedUpdates
                    .groupBy { it.second }
                    .map { (reason, entries) ->
                        "$reason: [${entries.map { it.first.title }.sorted().joinToString()}]"
                    }
                    .joinToString()
            }
        }
    }

    /** Returns how many titles failed. */
    private suspend fun updateChapterList(): Int {
        val newUpdatesCount = libraryPreferences.newUpdatesCount()
        val run = LibraryUpdateRun(
            total = mangaToUpdate.size,
            smartUpdate = smartUpdate.takeIf { Injekt.get<dev.errnolink.tsuzuki.preference.TsuzukiPreferences>().smartUpdate().get() },
            showProgress = notifier::showProgressNotification,
            addNewChapters = { count -> newUpdatesCount.getAndSet { it + count } },
            onError = ::recordError,
            stillInLibrary = { id -> databaseHandler.awaitOneOrNull { mangasQueries.favoriteById(id) } == true },
            onFound = { manga, count -> libraryUpdateStatus.found(UpdateFind(manga, count)) },
        )
        val hasDownloads = AtomicBoolean(false)
        // SY -->
        val mdlistLogged = mdList.isLoggedIn
        // SY <--

        val fetchWindow = fetchInterval.getWindow(ZonedDateTime.now())

        coroutineScope {
            mangaToUpdate.groupBy { it.manga.source }.values
                // Every source updates at once: rate limits are per site, so sources never share a
                // budget. Each site's politeness is its own title window below.
                .map { mangaInSource ->
                    async {
                        coroutineScope {
                            val mangaDex = sourceManager.get(mangaInSource.first().manga.source)?.getMainSource<MangaDex>()
                            if (mdlistLogged && mangaDex != null) {
                                // MDList tracks for titles that have none: every followed title's status in
                                // one request and personal ratings in batches (MangaDex API: GET /manga/status,
                                // GET /rating), not two requests per title.
                                launch {
                                    try {
                                        val untracked = mangaInSource.map { it.manga }.filter { manga ->
                                            getTracks.await(manga.id).none { it.trackerId == TrackerManager.MDLIST }
                                        }
                                        val initial = untracked.map { manga -> manga to mdList.createInitialTracker(manga) }
                                        val remote = withContext(MangaDexBackground) {
                                            mangaDex.fetchTrackingInfo(initial.map { it.second.tracking_url })
                                        }
                                        initial.forEach { (manga, track) ->
                                            remote[track.tracking_url]?.let { track.copyPersonalFrom(it) }
                                            try {
                                                insertTrack.await(track.toDomainTrack(false)!!)
                                            } catch (e: Exception) {
                                                if (e is CancellationException) throw e
                                                xLogE("Error adding initial track for ${manga.title}", e)
                                            }
                                        }
                                    } catch (e: Exception) {
                                        if (e is CancellationException) throw e
                                        xLogE("Error adding initial MDList tracks", e)
                                    }
                                }
                            }
                            val updateOne: suspend (LibraryManga) -> Unit = { libraryManga ->
                                val manga = libraryManga.manga
                                ensureActive()

                                run.update(manga) {
                                    var partial: PartialMergeUpdate? = null
                                    val newChapters = try {
                                        withContext(MangaDexBackground) { updateManga(manga, fetchWindow) }
                                    } catch (e: PartialMergeUpdate) {
                                        partial = e
                                        e.chapters
                                    } catch (e: NoChaptersException) {
                                        // Nothing there and nothing kept here: the title was checked, it just has no chapter yet.
                                        if (holdsChapters(manga)) throw e
                                        emptyList()
                                    }.sortedByDescending { it.sourceOrder }
                                    if (newChapters.isNotEmpty()) {
                                        val chaptersToDownload = filterChaptersForDownload.await(manga, newChapters)
                                        if (chaptersToDownload.isNotEmpty() && downloadChapters(manga, chaptersToDownload)) {
                                            hasDownloads.store(true)
                                        }
                                    }
                                    partial?.let { throw it }
                                    clearErrorFromDB(mangaId = manga.id)
                                    newChapters
                                }
                            }
                            // Every source updates several titles at once. MangaDex rides our shared API
                            // limiter; other sources keep a smaller window on top of their own client limits.
                            val titleGate = Semaphore(if (mangaDex != null) MANGADEX_PARALLEL_TITLES else SOURCE_PARALLEL_TITLES)
                            val updateAll: suspend () -> Unit = {
                                coroutineScope {
                                    mangaInSource
                                        .map { libraryManga -> async { titleGate.withPermit { updateOne(libraryManga) } } }
                                        .awaitAll()
                                }
                            }
                            if (mangaDex != null && libraryPreferences.autoUpdateMetadata().get()) {
                                // Details and statistics for 100 titles per request instead of per title.
                                withContext(MangaDexBackground) {
                                    mangaDex.prefetchForUpdate(mangaInSource.map { it.manga.url }) { updateAll() }
                                }
                            } else {
                                updateAll()
                            }
                        }
                    }
                }
                .awaitAll()
        }

        if (run.newUpdates.isNotEmpty()) {
            notifier.showUpdateNotifications(run.newUpdates)
            if (hasDownloads.load()) {
                downloadManager.startDownloads()
            }
        }

        notifier.showUpdateErrorNotification(run.failedCount)
        return run.failedCount
    }

    /** Of a merged title, whether any of its parts holds one. */
    private suspend fun holdsChapters(manga: Manga): Boolean = when {
        manga.source == MERGED_SOURCE_ID -> chapterRepository.getMergedChapterByMangaId(manga.id).isNotEmpty()
        isMergeUseEnabled() && mergeOriginRepository.isConverted(manga.id) ->
            mergeOriginRepository.getChaptersByConvertedMangaId(manga.id).isNotEmpty()
        else -> chapterRepository.getChapterByMangaId(manga.id).isNotEmpty()
    }

    private suspend fun downloadChapters(manga: Manga, chapters: List<Chapter>): Boolean {
        // Start downloads only once the update is done, so they don't compete for the site's budget.
        if (manga.source == MERGED_SOURCE_ID) {
            return queueMergedDownloads(getMergedMangaForDownloading.await(manga.id), chapters) { owner, batch ->
                downloadManager.downloadChapters(owner, batch, autoStart = false)
            }
        }
        if (isMergeUseEnabled()) {
            val converted = mergeOriginRepository.getConvertedInfo(manga.id)
            if (converted != null) {
                val downloadableOriginIds = converted.activeOrigins.filter { it.download }.mapTo(hashSetOf()) { it.id }
                val allowed = chapters.filter { it.originId != null && it.originId in downloadableOriginIds }
                if (allowed.isEmpty()) return false
                downloadManager.downloadChapters(manga, allowed, autoStart = false)
                return true
            }
        }
        downloadManager.downloadChapters(manga, chapters, autoStart = false)
        return true
    }

    /**
     * Updates the chapters for the given manga and adds them to the database.
     *
     * @param manga the manga to update.
     * @return a pair of the inserted and removed chapters.
     */
    private suspend fun updateManga(manga: Manga, fetchWindow: Pair<Long, Long>): List<Chapter> {
        val source = sourceManager.getOrStub(manga.source)

        val update = updateMangaFromRemote(
            source = source,
            manga = manga,
            fetchDetails = libraryPreferences.autoUpdateMetadata().get(),
            fetchChapters = true,
            fetchWindow = fetchWindow,
        )
            .getOrThrow()

        return if (update.manga.favorite) update.newChapters else emptyList()
    }

    // SY -->
    /**
     * filter all follows from Mangadex and only add reading or rereading manga to library
     */
    private suspend fun syncFollows() = coroutineScope {
        val preferences = Injekt.get<SourcePreferences>()
        var count = 0
        val mangaDex = MdUtil.getEnabledMangaDex(preferences, sourceManager = sourceManager)
            ?: return@coroutineScope
        val syncFollowStatusInts = preferences.mangadexSyncToLibraryIndexes().get().map { it.toInt() }

        val size: Int
        mangaDex.fetchAllFollows()
            .filter { (_, metadata) ->
                syncFollowStatusInts.contains(metadata.followStatus)
            }
            .also { size = it.size }
            .forEach { (networkManga, metadata) ->
                ensureActive()

                count++
                notifier.showProgressNotification(
                    listOf(Manga.create().copy(ogTitle = networkManga.title)),
                    count,
                    size,
                )

                val liveOriginOwner = if (isMergeUseEnabled()) {
                    mergeOriginRepository.getLiveOriginByKey(mangaDex.id, networkManga.url)?.mangaId?.let { getManga.await(it) }
                } else {
                    null
                }
                var dbManga = liveOriginOwner ?: getManga.await(networkManga.url, mangaDex.id)

                if (dbManga == null) {
                    dbManga = networkToLocalManga(
                        Manga.create().copy(
                            url = networkManga.url,
                            ogTitle = networkManga.title,
                            source = mangaDex.id,
                            favorite = true,
                            dateAdded = System.currentTimeMillis(),
                        ),
                    )
                } else if (!dbManga.favorite) {
                    updateManga.awaitUpdateFavorite(dbManga.id, true)
                }

                updateMangaFromRemote(
                    manga = dbManga,
                    // KMK -->
                    // Update cover & fetchInterval
                    manualFetch = true,
                    // KMK <--
                )

                metadata.mangaId = dbManga.id
                insertFlatMetadata.await(metadata)
            }
    }

    /**
     * Method that updates the all mangas which are not tracked as "reading" on mangadex
     */
    private suspend fun pushFavorites() = coroutineScope {
        var count = 0
        val listManga = getFavorites.await().filter { it.source in mangaDexSourceIds }

        // filter all follows from Mangadex and only add reading or rereading manga to library
        if (mdList.isLoggedIn) {
            listManga.forEach { manga ->
                ensureActive()

                count++
                notifier.showProgressNotification(listOf(manga), count, listManga.size)

                // Get this manga's trackers from the database
                val dbTracks = getTracks.await(manga.id)

                // find the mdlist entry if its unfollowed the follow it
                var tracker = dbTracks.firstOrNull { it.trackerId == TrackerManager.MDLIST }
                    ?: mdList.createInitialTracker(manga).toDomainTrack(idRequired = false)

                if (tracker?.status == FollowStatus.UNFOLLOWED.long) {
                    tracker = tracker.copy(
                        status = FollowStatus.READING.long,
                    )
                    val updatedTrack = mdList.update(tracker.toDbTrack())
                    insertTrack.await(updatedTrack.toDomainTrack(false)!!)
                }
            }
        }
    }
    // SY <--

    private suspend fun recordError(manga: Manga, error: Throwable) {
        val message = when (error) {
            is NoChaptersException -> context.stringResource(MR.strings.no_chapters_error)
            is SourceNotInstalledException -> context.stringResource(MR.strings.loader_not_implemented_error)
            else -> error.message
        }
        writeErrorToDB(manga to message)
        val source = sourceManager.getOrStub(manga.source)
        libraryUpdateStatus.missed(UpdateMiss(manga, source.name, MissReason.of(error, context.isOnline())))
    }

    // KMK -->
    private suspend fun clearErrorFromDB(mangaId: Long) {
        deleteLibraryUpdateErrors.deleteMangaError(mangaIds = listOf(mangaId))
    }

    private suspend fun writeErrorToDB(error: Pair<Manga, String?>) {
        val errorMessage = error.second ?: context.stringResource(MR.strings.unknown_error)
        val errorMessageId = insertLibraryUpdateErrorMessages.insert(
            libraryUpdateErrorMessage = LibraryUpdateErrorMessage(-1L, errorMessage),
        )

        insertLibraryUpdateErrors.upsert(
            LibraryUpdateError(id = -1L, mangaId = error.first.id, messageId = errorMessageId),
        )
    }

    private suspend fun writeErrorsToDB(errors: List<Pair<Manga, String?>>) {
        val libraryErrors = errors.groupBy({ it.second }, { it.first })
        val errorMessages = insertLibraryUpdateErrorMessages.insertAll(
            libraryUpdateErrorMessages = libraryErrors.keys.map { errorMessage ->
                LibraryUpdateErrorMessage(-1L, errorMessage.orEmpty())
            },
        )
        val errorList = mutableListOf<LibraryUpdateError>()
        errorMessages.forEach {
            libraryErrors[it.second]?.forEach { manga ->
                errorList.add(LibraryUpdateError(id = -1L, mangaId = manga.id, messageId = it.first))
            }
        }
        insertLibraryUpdateErrors.insertAll(errorList)
    }
    // KMK <--

    /**
     * Defines what should be updated within a service execution.
     */
    enum class Target {
        CHAPTERS, // Manga chapters

        // SY -->
        SYNC_FOLLOWS, // MangaDex specific, pull mangadex manga in reading, rereading

        PUSH_FAVORITES, // MangaDex specific, push mangadex manga to mangadex
        // SY <--
    }

    companion object {
        private const val TAG = "LibraryUpdate"
        internal const val WORK_NAME_SMART = "LibraryUpdate-smart"
        private const val MANGADEX_PARALLEL_TITLES = 4
        private const val SOURCE_PARALLEL_TITLES = 2
        private const val WORK_NAME_AUTO = "LibraryUpdate-auto"
        private const val WORK_NAME_MANUAL = "LibraryUpdate-manual"
        // WorkManager limits each Data payload to 10 KiB. Leave room for the keys and other fields.
        private const val IDS_PER_REQUEST = 1_000

        private const val ERROR_LOG_HELP_URL = "https://komikku-app.github.io/docs/guides/troubleshooting/"

        /**
         * Key for category to update.
         */
        private const val KEY_CATEGORY = "category"

        /**
         * Key that defines what should be updated.
         */
        private const val KEY_TARGET = "target"

        // SY -->
        /**
         * Key for group to update.
         */
        const val KEY_GROUP = "group"
        const val KEY_GROUP_EXTRA = "group_extra"
        // SY <--

        // KMK -->
        /**
         * Key for specific manga IDs to update.
         */
        private const val KEY_MANGA_IDS = "manga_ids"
        // KMK <--

        /** Whether this request is the last batch of a selection; the ones before it hand their count on in [KEY_DONE_BEFORE]. */
        private const val KEY_BATCH_LAST = "batch_last"
        private const val KEY_DONE_BEFORE = "done_before"

        fun setupTask(
            context: Context,
            prefInterval: Int? = null,
        ) {
            val preferences = Injekt.get<LibraryPreferences>()
            val tsuzukiPreferences = Injekt.get<dev.errnolink.tsuzuki.preference.TsuzukiPreferences>()
            val smart = tsuzukiPreferences.smartUpdate().get()
            val interval = if (smart) SmartUpdate.RUN_EVERY_HOURS else prefInterval ?: preferences.autoUpdateInterval().get()
            if (!smart) {
                context.workManager.cancelUniqueWork(WORK_NAME_SMART)
                tsuzukiPreferences.nextSmartCheck().set(0L)
            }
            if (interval > 0) {
                val constraints = constraints(preferences)
                val request = PeriodicWorkRequestBuilder<LibraryUpdateJob>(
                    interval.toLong(),
                    TimeUnit.HOURS,
                    10,
                    TimeUnit.MINUTES,
                )
                    .addTag(TAG)
                    .addTag(WORK_NAME_AUTO)
                    .setConstraints(constraints)
                    .holdOnLowBattery()
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.MINUTES)
                    .build()

                context.workManager.enqueueUniquePeriodicWork(
                    WORK_NAME_AUTO,
                    ExistingPeriodicWorkPolicy.UPDATE,
                    request,
                )
                if (smart) tsuzukiPreferences.nextSmartCheck().set(0L)
            } else {
                context.workManager.cancelUniqueWork(WORK_NAME_AUTO)
            }
            SmartUpdatePlanner.request(context)
        }

        private fun constraints(preferences: LibraryPreferences): Constraints {
            val restrictions = preferences.autoUpdateDeviceRestrictions().get()
            val networkType = if (DEVICE_NETWORK_NOT_METERED in restrictions) NetworkType.UNMETERED else NetworkType.CONNECTED
            val networkRequest = NetworkRequest.Builder().apply {
                removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                if (DEVICE_ONLY_ON_WIFI in restrictions) addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                if (DEVICE_NETWORK_NOT_METERED in restrictions) addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            }.build()
            return Constraints.Builder()
                .setRequiredNetworkRequest(networkRequest, networkType)
                .setRequiresCharging(DEVICE_CHARGING in restrictions)
                .build()
        }

        /**
         * The queue and the planner share this: a title only one of them admits would wake the app for
         * nothing. A smart run has no [windowEnd], it times each title itself.
         */
        internal fun LibraryManga.skipReason(rules: Set<String>, windowEnd: Long?): StringResource? = when {
            manga.updateStrategy == UpdateStrategy.ONLY_FETCH_ONCE && totalChapters > 0L ->
                MR.strings.skipped_reason_not_always_update
            MANGA_NON_COMPLETED in rules && manga.status.toInt() == SManga.COMPLETED -> MR.strings.skipped_reason_completed
            MANGA_HAS_UNREAD in rules && unreadCount != 0L -> MR.strings.skipped_reason_not_caught_up
            MANGA_NON_READ in rules && totalChapters > 0L && !hasStarted -> MR.strings.skipped_reason_not_started
            MANGA_OUTSIDE_RELEASE_PERIOD in rules &&
                (if (windowEnd == null) manga.fetchInterval == -FetchInterval.MANUAL_DISABLE else manga.nextUpdate > windowEnd) ->
                MR.strings.skipped_reason_not_in_release_period
            else -> null
        }

        /** A fixed interval holds under the same setting that makes the ordinary schedule keep it. */
        internal fun LibraryManga.smartTitle(rules: Set<String>, zone: ZoneId = ZoneId.systemDefault()): SmartUpdate.Title {
            val fixed = manga.fetchInterval < 0 && manga.nextUpdate > 0L && MANGA_OUTSIDE_RELEASE_PERIOD in rules
            val notBefore = if (fixed) {
                Instant.ofEpochMilli(manga.nextUpdate).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
            } else {
                0L
            }
            return SmartUpdate.Title(id, manga.nextUpdate, notBefore)
        }

        internal suspend fun smartDelay(context: Context, now: Long): Long? {
            val prefs = Injekt.get<LibraryPreferences>()
            val include = prefs.updateCategories().get().map { it.toLong() }.toSet()
            val exclude = prefs.updateCategoriesExclude().get().map { it.toLong() }.toSet()
            val rules = prefs.autoUpdateMangaRestrictions().get()
            val titles = Injekt.get<GetLibraryManga>().await().asSequence().filter {
                (include.isEmpty() || it.categories.any(include::contains)) && it.categories.none(exclude::contains) &&
                    it.manga.source !in LIBRARY_UPDATE_EXCLUDED_SOURCES &&
                    it.skipReason(rules, null) == null
            }.map { it.smartTitle(rules) }
            return SmartUpdate.of(context).nextDelay(titles, now, kotlin.random.Random.nextLong(5, 16) * 60_000L)
        }

        internal fun smartRequest(delay: Long, id: UUID? = null) = OneTimeWorkRequestBuilder<LibraryUpdateJob>()
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setConstraints(constraints(Injekt.get()))
            .addTag(TAG)
            .addTag(WORK_NAME_AUTO)
            .addTag(WORK_NAME_SMART)
            .holdOnLowBattery()
            .apply { id?.let(::setId) }
            .build()

        internal fun manualInputs(
            categoryId: Long?,
            target: Target,
            group: Int,
            groupExtra: String?,
            mangaIds: List<Long>?,
        ): List<Data> {
            fun input(ids: LongArray?, last: Boolean = true) = workDataOf(
                KEY_CATEGORY to categoryId,
                KEY_TARGET to target.name,
                KEY_GROUP to group,
                KEY_GROUP_EXTRA to groupExtra,
                KEY_MANGA_IDS to ids,
                KEY_BATCH_LAST to last,
            )

            if (mangaIds == null || mangaIds.size <= IDS_PER_REQUEST) {
                return listOf(input(mangaIds?.toLongArray()))
            }
            val batches = mangaIds.chunked(IDS_PER_REQUEST)
            return batches.mapIndexed { index, ids -> input(ids.toLongArray(), last = index == batches.lastIndex) }
        }

        suspend fun startNow(
            context: Context,
            category: Category? = null,
            target: Target = Target.CHAPTERS,
            // SY -->
            group: Int = LibraryGroup.BY_DEFAULT,
            groupExtra: String? = null,
            // SY <--
            // KMK -->
            mangaIds: List<Long>? = null,
            // KMK <--
        ): Boolean {
            val wm = context.workManager
            val busy = wm.getWorkInfosByTag(TAG).await().any {
                it.state == WorkInfo.State.RUNNING || (WORK_NAME_MANUAL in it.tags && !it.state.isFinished)
            }
            if (busy) {
                Injekt.get<LibraryUpdateStatus>().refuse()
                return false
            }

            val requests = manualInputs(category?.id, target, group, groupExtra, mangaIds).map { data ->
                OneTimeWorkRequestBuilder<LibraryUpdateJob>()
                    .addTag(TAG)
                    .addTag(WORK_NAME_MANUAL)
                    .setInputData(data)
                    .build()
            }
            // Large selections go serially under the same unique work name.
            var chain = wm.beginUniqueWork(WORK_NAME_MANUAL, ExistingWorkPolicy.KEEP, requests.first())
            for (index in 1 until requests.size) {
                chain = chain.then(requests[index])
            }
            chain.enqueue().result.await()
            // KEEP also returns success when another caller won the enqueue race.
            val started = wm.getWorkInfoById(requests.first().id).await() != null
            // Beside the update and as quiet as every automatic sync: with the PC off, slow or away nobody waits for it.
            if (started && Injekt.get<SyncPreferences>().isSyncEnabled()) SyncDataJob.startNow(context)
            return started
        }

        suspend fun isRunning(context: Context): Boolean = context.workManager.isRunning(TAG)

        /** Also takes back what the user asked for and has not begun. */
        suspend fun cancel(context: Context) {
            context.workManager.cancelUniqueWork(WORK_NAME_MANUAL).result.await()
            stop(context)
        }

        suspend fun stop(context: Context) {
            val wm = context.workManager
            withIOContext {
                val workQuery = WorkQuery.Builder.fromTags(listOf(TAG))
                    .addStates(listOf(WorkInfo.State.RUNNING))
                    .build()
                wm.getWorkInfos(workQuery).get()
                    // Should only return one work but just in case
                    .forEach {
                        wm.cancelWorkById(it.id)
                        // KMK -->
                        val libraryUpdateStatus: LibraryUpdateStatus = Injekt.get()
                        libraryUpdateStatus.stop()
                        // KMK <--

                        // Re-enqueue cancelled scheduled work
                        if (it.tags.contains(WORK_NAME_AUTO)) {
                            setupTask(context)
                        }
                    }
            }
        }

        // KMK -->
        /**
         * Returns true if a periodic job is currently scheduled.
         * @param context The application context.
         * @return True if a periodic job is scheduled, false otherwise.
         * @throws Exception If there is an error retrieving the work info.
         */
        suspend fun isPeriodicUpdateScheduled(context: Context): Boolean {
            return WorkerUtil.isPeriodicJobScheduled(context, WORK_NAME_AUTO)
        }
        // KMK <--
    }
}
