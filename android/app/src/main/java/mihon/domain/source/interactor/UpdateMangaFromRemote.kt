package mihon.domain.source.interactor

import dev.errnolink.tsuzuki.backup.kotatsu.KotatsuProgress
import dev.errnolink.tsuzuki.data.library.PartialMergeUpdate
import dev.errnolink.tsuzuki.data.merge.store.MergeFolders
import dev.errnolink.tsuzuki.data.merge.use.asOriginManga
import dev.errnolink.tsuzuki.data.merge.use.isMergeUseEnabled
import eu.kanade.domain.chapter.interactor.SyncChaptersWithSource
import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.manga.model.hasCustomCover
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.copy
import eu.kanade.tachiyomi.source.online.all.MergedSource
import exh.md.handlers.MangaDexDynamicCovers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonObject
import logcat.LogPriority
import mihon.domain.source.models.RemoteMangaUpdate
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.NoChaptersException
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.ConvertedMergeInfo
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.model.MergeOrigin
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.manga.repository.MergeOriginRepository
import tachiyomi.domain.source.model.SourceNotInstalledException
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.isLocal
import java.time.Instant
import java.time.ZonedDateTime
import java.util.concurrent.ConcurrentLinkedQueue

class UpdateMangaFromRemote(
    private val sourceManager: SourceManager,
    private val chapterRepository: ChapterRepository,
    private val mangaRepository: MangaRepository,
    private val syncChaptersWithSource: SyncChaptersWithSource,
    private val coverCache: CoverCache,
    private val libraryPreferences: LibraryPreferences,
    private val downloadManager: DownloadManager,
    private val mergeOriginRepository: MergeOriginRepository? = null,
    private val updateManga: UpdateManga? = null,
) {
    /**
     * @param manualFetch Default: `false`. If `true`, it will update cover's last modified date & fetchInterval.
     * It will also mean `downloadChapters = true` if source is [MergedSource].
     *
     * If neither [fetchDetails] nor [fetchChapters] is `true`, it will only update cover's last modified date & fetchInterval,
     * and also perform renaming downloaded folders.
     */
    suspend operator fun invoke(
        manga: Manga,
        fetchDetails: Boolean = false,
        fetchChapters: Boolean = false,
        manualFetch: Boolean = false,
        fetchWindow: Pair<Long, Long> = Pair(0, 0),
        // SY -->
        throttleFunc: suspend () -> Unit = {},
        // SY <--
    ): Result<RemoteMangaUpdate> {
        val source = sourceManager.getOrStub(manga.source)
        return invoke(
            source = source,
            manga = manga,
            fetchDetails = fetchDetails,
            fetchChapters = fetchChapters,
            manualFetch = manualFetch,
            // KMK -->
            fetchWindow = fetchWindow,
            // KMK <--
            // SY -->
            throttleFunc = throttleFunc,
            // SY <--
        )
    }

    /**
     * @param source Manually specify a source instead of getting it from `manga.source`.
     *
     * @param manualFetch Default: `false`. If `true`, it will update cover's last modified date & fetchInterval.
     * It will also mean `downloadChapters = true` if source is [MergedSource].
     *
     * If neither [fetchDetails] nor [fetchChapters] is `true`, it will only update cover's last modified date & fetchInterval,
     * and also perform renaming downloaded folders.
     */
    suspend operator fun invoke(
        source: Source,
        manga: Manga,
        fetchDetails: Boolean = false,
        fetchChapters: Boolean = false,
        manualFetch: Boolean = false,
        fetchWindow: Pair<Long, Long> = Pair(0, 0),
        // SY -->
        throttleFunc: suspend () -> Unit = {},
        // SY <--
    ): Result<RemoteMangaUpdate> {
        return try {
            if (isMergeUseEnabled() && source !is MergedSource && mergeOriginRepository != null) {
                val converted = mergeOriginRepository.getConvertedInfo(manga.id)
                if (converted != null) {
                    val result = updateConvertedManga(
                        manga = manga,
                        converted = converted,
                        fetchDetails = fetchDetails,
                        fetchChapters = fetchChapters,
                        manualFetch = manualFetch,
                        fetchWindow = fetchWindow,
                        throttleFunc = throttleFunc,
                    )
                    return Result.success(result)
                }
            }
            val chapters = chapterRepository.getChapterByMangaId(manga.id)
                .sortedBy { it.sourceOrder }
            val update = withIOContext {
                throttleFunc()
                source.getMangaUpdate(
                    manga = manga.toSManga(),
                    chapters = chapters.map(Chapter::toSChapter),
                    fetchDetails = fetchDetails,
                    fetchChapters = fetchChapters,
                )
            }
            // KMK -->
            val updateResult = withIOContext {
                // KMK <--
                awaitUpdateFromSource(manga, update.manga, manualFetch)
                // SY -->
                val newChapters = if (source is MergedSource) {
                    source.fetchChaptersAndSync(manga, downloadChapters = manualFetch)
                } else {
                    // SY <--
                    syncChaptersWithSource.await(
                        rawSourceChapters = update.chapters,
                        manga = manga,
                        source = source,
                        manualFetch = manualFetch,
                        fetchWindow = fetchWindow,
                    )
                }
                val updatedManga = mangaRepository.getMangaById(manga.id)
                // KMK -->
                RemoteMangaUpdate(manga = updatedManga, newChapters = newChapters)
            }
            Result.success(updateResult)
            // Throwable, not Exception: an Error from the extension (TODO(), a class missing from the app) would escape
            // the Result and crash the callers that only read it, such as adding a title to the library from browse
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // KMK <--
            logcat(LogPriority.ERROR, e)
            Result.failure(e)
        }
    }

    private suspend fun awaitUpdateFromSource(
        localManga: Manga,
        remoteManga: SManga,
        manualFetch: Boolean,
        renameDownloads: Boolean = true,
    ): Boolean {
        val remoteTitle = try {
            remoteManga.title
        } catch (_: UninitializedPropertyAccessException) {
            ""
        }

        // if the manga isn't a favorite (or 'update titles' preference is enabled), set its title from source and update in db
        val title =
            if (remoteTitle.isNotEmpty() && (!localManga.favorite || libraryPreferences.updateMangaTitles().get())) {
                remoteTitle
            } else {
                null
            }

        val coverLastModified = when {
            // Never refresh covers if the url is empty to avoid "losing" existing covers
            remoteManga.thumbnail_url.isNullOrEmpty() -> null
            !manualFetch && localManga.thumbnailUrl == remoteManga.thumbnail_url -> null
            localManga.isLocal() -> Instant.now().toEpochMilli()
            localManga.hasCustomCover(coverCache) -> {
                coverCache.deleteFromCache(localManga, false)
                null
            }
            else -> {
                coverCache.deleteFromCache(localManga, false)
                Instant.now().toEpochMilli()
            }
        }

        val thumbnailUrl = remoteManga.thumbnail_url?.takeIf { it.isNotEmpty() }

        // A freshly parsed details page knows nothing about waiting import history. Leave an
        // empty memo out of the write, and merge nonempty source metadata with the live marker.
        val memo = remoteManga.memo.takeIf { it.isNotEmpty() }?.let { source ->
            val pending = mangaRepository.getMangaById(localManga.id).memo[KotatsuProgress.KEY]
            when {
                pending != null -> JsonObject(source + (KotatsuProgress.KEY to pending))
                KotatsuProgress.KEY in source -> JsonObject(source - KotatsuProgress.KEY)
                else -> source
            }
        }

        val success = mangaRepository.update(
            MangaUpdate(
                id = localManga.id,
                title = title,
                coverLastModified = coverLastModified,
                author = remoteManga.author,
                artist = remoteManga.artist,
                description = remoteManga.description,
                genre = remoteManga.getGenres(),
                thumbnailUrl = thumbnailUrl,
                status = remoteManga.status.toLong(),
                updateStrategy = remoteManga.update_strategy,
                initialized = true,
                memo = memo,
            ),
        )
        if (renameDownloads && success && title != null) {
            downloadManager.renameManga(localManga, title)
        }
        return success
    }

    private suspend fun updateConvertedManga(
        manga: Manga,
        converted: ConvertedMergeInfo,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
        manualFetch: Boolean,
        fetchWindow: Pair<Long, Long>,
        throttleFunc: suspend () -> Unit,
    ): RemoteMangaUpdate {
        val originRepo = requireNotNull(mergeOriginRepository)
        val failures = ConcurrentLinkedQueue<Exception>()
        val pinnedOrigins = converted.activeOrigins.associateByTo(HashMap()) { it.id }
        val infoOrigin = if (fetchDetails) converted.infoOrigin() else null
        if (infoOrigin != null) {
            try {
                val infoSource = sourceManager.getOrStub(infoOrigin.source)
                if (infoSource !is StubSource) {
                    // The files stay under the name they have now for every origin (primary, info,
                    // and attached), also when the source renames the title.
                    for (origin in converted.activeOrigins) {
                        pinnedOrigins[origin.id] = originRepo.withFolders(origin, manga)
                    }
                    val pinnedInfo = pinnedOrigins[infoOrigin.id] ?: infoOrigin
                    val infoManga = pinnedInfo.asOriginManga(manga)
                    val remoteInfo = withIOContext {
                        throttleFunc()
                        infoSource.getMangaUpdate(
                            manga = infoManga.toSManga(),
                            chapters = emptyList(),
                            fetchDetails = true,
                            fetchChapters = false,
                        ).manga
                    }.copy(url = manga.url).also { info ->
                        MangaDexDynamicCovers.followed(manga.id)?.let { info.thumbnail_url = it }
                    }
                    awaitUpdateFromSource(manga, remoteInfo, manualFetch, renameDownloads = false)
                    val remoteTitle = runCatching { remoteInfo.title }.getOrDefault("")
                    if (remoteTitle.isNotEmpty() && remoteTitle != pinnedInfo.title) {
                        originRepo.updateOriginTitle(pinnedInfo.id, remoteTitle)
                        pinnedOrigins[pinnedInfo.id] = pinnedInfo.copy(title = remoteTitle)
                    }
                }
            } catch (e: Exception) {
                // The source of the details is one of several: the others still look for chapters.
                if (e is CancellationException || !fetchChapters) throw e
                failures.add(e)
            }
        }

        val newChapters = if (fetchChapters) {
            val activeToUpdate = converted.activeOrigins.filter { it.update }
            val semaphore = Semaphore(5)
            val writeLock = Mutex()
            val succeededAny = java.util.concurrent.atomic.AtomicBoolean(false)

            val collected = supervisorScope {
                activeToUpdate.groupBy { it.source }.map { (_, originsForSource) ->
                    async {
                        semaphore.withPermit {
                            originsForSource.flatMap { listed ->
                                try {
                                    val originSource = sourceManager.getOrStub(listed.source)
                                    if (originSource is StubSource) {
                                        throw SourceNotInstalledException()
                                    }
                                    val origin = originRepo.withFolders(pinnedOrigins[listed.id] ?: listed, manga)
                                    val originManga = origin.asOriginManga(manga)
                                    val existing = originRepo.getChaptersByOriginId(manga.id, origin.id)
                                        .sortedBy { it.sourceOrder }
                                    val remote = withIOContext {
                                        throttleFunc()
                                        originSource.getMangaUpdate(
                                            manga = originManga.toSManga(),
                                            chapters = existing.map(Chapter::toSChapter),
                                            fetchDetails = false,
                                            fetchChapters = true,
                                        )
                                    }
                                    val synced = writeLock.withLock {
                                        syncChaptersWithSource.awaitOrigin(
                                            rawSourceChapters = remote.chapters,
                                            owner = manga,
                                            origin = origin,
                                            source = originSource,
                                        )
                                    }
                                    succeededAny.set(true)
                                    synced
                                } catch (e: Exception) {
                                    if (e is CancellationException) throw e
                                    failures.add(e)
                                    emptyList()
                                }
                            }
                        }
                    }
                }.awaitAll().flatten()
            }

            if (succeededAny.get()) {
                val now = ZonedDateTime.now()
                if (collected.isNotEmpty()) {
                    updateManga?.awaitUpdateFetchIntervalAndLastUpdate(manga, now, fetchWindow)
                } else if (manualFetch || manga.fetchInterval == 0 || manga.nextUpdate < fetchWindow.first) {
                    updateManga?.awaitUpdateFetchInterval(manga, now, fetchWindow)
                }
            }

            (failures.firstOrNull { it !is NoChaptersException } ?: failures.peek())?.let { error ->
                if (collected.isEmpty()) throw error
                throw PartialMergeUpdate(collected, error)
            }
            collected
        } else {
            emptyList()
        }

        val updatedManga = mangaRepository.getMangaById(manga.id)
        return RemoteMangaUpdate(manga = updatedManga, newChapters = newChapters)
    }

    /** A listing whose source was missing when the title was merged has no folder names yet. They are noted once it is back. */
    private suspend fun MergeOriginRepository.withFolders(origin: MergeOrigin, owner: Manga): MergeOrigin {
        if (origin.sourceDir != null && origin.titleDir != null) return origin
        val (sourceDir, titleDir) = MergeFolders.tokens.of(origin.source, origin.asOriginManga(owner).ogTitle)
        val named = origin.copy(sourceDir = origin.sourceDir ?: sourceDir, titleDir = origin.titleDir ?: titleDir)
        if (named != origin) updateOriginDirs(origin.id, named.sourceDir, named.titleDir)
        return named
    }
}
