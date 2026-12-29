package eu.kanade.domain.chapter.interactor

import dev.errnolink.tsuzuki.backup.kotatsu.KotatsuProgress
import dev.errnolink.tsuzuki.data.merge.use.asOriginManga
import dev.errnolink.tsuzuki.mangadex.TakenDownChapters
import eu.kanade.domain.chapter.model.copyFromSChapter
import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.domain.manga.interactor.GetExcludedScanlators
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.HttpSource
import exh.md.handlers.StatusHandler
import exh.source.isEhBasedManga
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.chapter.ChapterSanitizer
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.ShouldUpdateDbChapter
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.NoChaptersException
import tachiyomi.domain.chapter.model.toChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.chapter.service.ChapterRecognition
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MergeOrigin
import tachiyomi.domain.manga.model.isOriginRemoved
import tachiyomi.domain.manga.repository.MergeOriginRepository
import tachiyomi.source.local.isLocal
import java.lang.Long.max
import java.time.ZonedDateTime
import java.util.TreeSet

class SyncChaptersWithSource(
    private val downloadManager: DownloadManager,
    private val downloadProvider: DownloadProvider,
    private val chapterRepository: ChapterRepository,
    private val shouldUpdateDbChapter: ShouldUpdateDbChapter,
    private val updateManga: UpdateManga,
    private val updateChapter: UpdateChapter,
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val getExcludedScanlators: GetExcludedScanlators,
    private val libraryPreferences: LibraryPreferences,
    private val mangaDexStatus: StatusHandler,
    private val handler: DatabaseHandler,
    private val mergeOriginRepository: MergeOriginRepository? = null,
    private val takenDownChapters: TakenDownChapters = TakenDownChapters(),
) {

    /**
     * Method to synchronize db chapters with source ones
     *
     * @param rawSourceChapters the chapters from the source.
     * @param manga the manga the chapters belong to.
     * @param source the source the manga belongs to.
     * @return Newly added chapters
     */
    suspend fun await(
        rawSourceChapters: List<SChapter>,
        manga: Manga,
        source: Source,
        manualFetch: Boolean = false,
        fetchWindow: Pair<Long, Long> = Pair(0, 0),
    ): List<Chapter> {
        if (rawSourceChapters.isEmpty() && !source.isLocal()) {
            throw NoChaptersException()
        }

        val now = ZonedDateTime.now()
        val nowMillis = now.toInstant().toEpochMilli()

        val sourceChapters = rawSourceChapters
            .distinctBy { it.url }
            .mapIndexed { i, sChapter ->
                Chapter.create()
                    .copyFromSChapter(sChapter)
                    .copy(name = with(ChapterSanitizer) { sChapter.name.sanitize(manga.title) })
                    .copy(mangaId = manga.id, sourceOrder = i.toLong())
            }

        val dbChapters = getChaptersByMangaId.await(manga.id)

        val newChapters = mutableListOf<Chapter>()
        val updatedChapters = mutableListOf<Chapter>()
        val missingChapters = dbChapters.filterNot { dbChapter ->
            dev.errnolink.tsuzuki.mangadex.backup.NekoBackupMapper.UNRESOLVED_SOURCE in dbChapter.memo ||
                sourceChapters.any { sourceChapter -> dbChapter.url == sourceChapter.url }
        }

        // Used to not set upload date of older chapters
        // to a higher value than newer chapters
        var maxSeenUploadDate = 0L

        val preparedSourceChapters = dev.errnolink.tsuzuki.domain.VolumeAwareChapterRecognition.resolveWithNeighbours(
            sourceChapters.map { sourceChapter ->
                var chapter = sourceChapter

                // Update metadata from source if necessary.
                if (source is HttpSource) {
                    val sChapter = chapter.toSChapter()
                    @Suppress("DEPRECATION")
                    source.prepareNewChapter(sChapter, manga.toSManga())
                    chapter = chapter.copyFromSChapter(sChapter)
                }

                // Recognize chapter number for the chapter.
                val chapterNumber = ChapterRecognition.parseChapterNumber(
                    manga.title,
                    chapter.name,
                    chapter.chapterNumber,
                )
                chapter.copy(chapterNumber = chapterNumber)
            },
        )

        // What the reader has read stays when the source takes it down, in its place among the others.
        val knownUrls = dbChapters.mapTo(hashSetOf()) { it.url }
        val keptChapters = takenDownChapters.keep(
            missing = missingChapters,
            arriving = preparedSourceChapters.filterNot { it.url in knownUrls },
            source = source,
        )
        val keptIds = keptChapters.mapTo(hashSetOf()) { it.id }
        val removedChapters = missingChapters.filterNot { it.id in keptIds }
        val (placedChapters, sourceChaptersInOrder) = TakenDownChapters.place(keptChapters, preparedSourceChapters)
            .partition { it.id in keptIds }
        val dbChaptersById = missingChapters.associateBy { it.id }
        placedChapters.filterTo(updatedChapters) { it != dbChaptersById[it.id] }

        for (chapter in sourceChaptersInOrder) {
            val dbChapter = dbChapters.find { it.url == chapter.url }

            if (dbChapter == null) {
                val toAddChapter = if (chapter.dateUpload == 0L) {
                    val altDateUpload = if (maxSeenUploadDate == 0L) nowMillis else maxSeenUploadDate
                    chapter.copy(dateUpload = altDateUpload)
                } else {
                    maxSeenUploadDate = max(maxSeenUploadDate, chapter.dateUpload)
                    chapter
                }
                newChapters.add(toAddChapter)
            } else {
                if (shouldUpdateDbChapter.await(dbChapter, chapter)) {
                    val shouldRenameChapter = downloadProvider.isChapterDirNameChanged(dbChapter, chapter) &&
                        downloadManager.isChapterDownloaded(
                            dbChapter.name,
                            dbChapter.scanlator,
                            dbChapter.url,
                            // SY -->
                            // manga.title,
                            manga.ogTitle,
                            // SY <--
                            manga.source,
                        )

                    if (shouldRenameChapter) {
                        downloadManager.renameChapter(source, manga, dbChapter, chapter)
                    }

                    var toChangeChapter = dbChapter.copy(
                        name = chapter.name,
                        chapterNumber = chapter.chapterNumber,
                        scanlator = chapter.scanlator,
                        sourceOrder = chapter.sourceOrder,
                        memo = chapter.memo,
                    )

                    if (chapter.dateUpload != 0L) {
                        toChangeChapter = toChangeChapter.copy(dateUpload = chapter.dateUpload)
                    }
                    updatedChapters.add(toChangeChapter)
                }
            }
        }

        // Return if there's nothing to add, delete, or update to avoid unnecessary db transactions.
        if (newChapters.isEmpty() && removedChapters.isEmpty() && updatedChapters.isEmpty()) {
            if (manualFetch || manga.fetchInterval == 0 || manga.nextUpdate < fetchWindow.first) {
                updateManga.awaitUpdateFetchInterval(
                    manga,
                    now,
                    fetchWindow,
                )
            }
            if (KotatsuProgress.KEY in manga.memo) {
                handler.await(inTransaction = true) { KotatsuProgress.applyPending(this, manga.id) }
            }
            mangaDexStatus.pull(manga)
            return emptyList()
        }

        val changedOrDuplicateReadUrls = mutableSetOf<String>()

        // [dbChapters] may be old by now: a sync runs beside the update, and the reader turns pages. What is written
        // goes by the chapters as they are inside this transaction, or it would undo a reading place that has just come.
        val updatedToAdd = handler.await(inTransaction = true) {
            writeChapters(manga, newChapters, removedChapters, updatedChapters, changedOrDuplicateReadUrls, nowMillis).also {
                if (KotatsuProgress.KEY in manga.memo) KotatsuProgress.applyPending(this, manga.id)
            }
        }
        updateManga.awaitUpdateFetchIntervalAndLastUpdate(manga, now, fetchWindow)
        mangaDexStatus.pull(manga)

        val excludedScanlators = getExcludedScanlators.awaitFilteredCombinations(manga.id)

        return updatedToAdd.filterNot { it.url in changedOrDuplicateReadUrls || it.scanlator in excludedScanlators }
    }

    /** Returns the chapters that were added. [changedOrDuplicateReadUrls] receives those of them that are no news. */
    private suspend fun writeChapters(
        manga: Manga,
        new: List<Chapter>,
        removed: List<Chapter>,
        updatedChapters: List<Chapter>,
        changedOrDuplicateReadUrls: MutableSet<String>,
        nowMillis: Long,
    ): List<Chapter> {
        val current = getChaptersByMangaId.await(manga.id)
        val currentUrls = current.mapTo(hashSetOf()) { it.url }
        val newChapters = new.filterNot { it.url in currentUrls }
        val removedIds = removed.mapTo(hashSetOf()) { it.id }
        val removedChapters = current.filter { it.id in removedIds }

        val deletedChapterNumbers = TreeSet<Double>()
        val deletedReadChapterNumbers = TreeSet<Double>()
        val deletedBookmarkedChapterNumbers = TreeSet<Double>()

        val readChapterNumbers = current
            .asSequence()
            .filter { it.read && it.isRecognizedNumber }
            .map { it.chapterNumber }
            .toSet()

        removedChapters.forEach { chapter ->
            if (chapter.read) deletedReadChapterNumbers.add(chapter.chapterNumber)
            if (chapter.bookmark) deletedBookmarkedChapterNumbers.add(chapter.chapterNumber)
            deletedChapterNumbers.add(chapter.chapterNumber)
        }

        val deletedChapterNumberDateFetchMap = removedChapters.sortedByDescending { it.dateFetch }
            .associate { it.chapterNumber to it.dateFetch }

        val markDuplicateAsRead = libraryPreferences.markDuplicateReadChapterAsRead().get()
            .contains(LibraryPreferences.MARK_DUPLICATE_CHAPTER_READ_NEW)

        // Date fetch is set in such a way that the upper ones will have bigger value than the lower ones
        // Sources MUST return the chapters from most to less recent, which is common.
        var itemCount = newChapters.size
        var updatedToAdd = newChapters.map { toAddItem ->
            var chapter = toAddItem.copy(dateFetch = nowMillis + itemCount--)

            if (chapter.chapterNumber in readChapterNumbers && markDuplicateAsRead) {
                changedOrDuplicateReadUrls.add(chapter.url)
                chapter = chapter.copy(read = true)
            }

            if (!chapter.isRecognizedNumber || chapter.chapterNumber !in deletedChapterNumbers) return@map chapter

            chapter = chapter.copy(
                read = chapter.chapterNumber in deletedReadChapterNumbers,
                bookmark = chapter.chapterNumber in deletedBookmarkedChapterNumbers,
            )

            // Try to use the fetch date of the original entry to not pollute 'Updates' tab
            deletedChapterNumberDateFetchMap[chapter.chapterNumber]?.let {
                chapter = chapter.copy(dateFetch = it)
            }

            changedOrDuplicateReadUrls.add(chapter.url)

            chapter
        }

        // --> EXH (carry over reading progress)
        if (manga.isEhBasedManga()) {
            val hasNewChapters = updatedToAdd.any { it.url !in changedOrDuplicateReadUrls }
            if (hasNewChapters) {
                val max = current.maxOfOrNull { it.lastPageRead }
                if (max != null && max > 0) {
                    updatedToAdd = updatedToAdd.map {
                        if (it.url !in changedOrDuplicateReadUrls) {
                            it.copy(lastPageRead = max)
                        } else {
                            it
                        }
                    }
                }
            }
        }
        // <-- EXH

        if (removedChapters.isNotEmpty()) {
            val toDeleteIds = removedChapters.map { it.id }
            chapterRepository.removeChaptersWithIds(toDeleteIds)
        }

        if (updatedToAdd.isNotEmpty()) {
            updatedToAdd = chapterRepository.addAll(updatedToAdd)
        }

        if (updatedChapters.isNotEmpty()) {
            // A source knows nothing about reading, so nothing about it is written.
            val chapterUpdates = updatedChapters.map {
                it.toChapterUpdate().copy(read = null, bookmark = null, lastPageRead = null, version = null)
            }
            updateChapter.awaitAll(chapterUpdates)
        }
        return updatedToAdd
    }

    /**
     * Synchronizes chapters for a single [origin] of a converted merged title [owner].
     * Never touches chapters of other origins or parent recovery rows.
     * Chapters with reading progress, bookmarks, or history that disappear from [source] are parked
     * (preserving their row id and history FK) so when they return they keep read mark, place,
     * bookmark, and history intact.
     */
    suspend fun awaitOrigin(
        rawSourceChapters: List<SChapter>,
        owner: Manga,
        origin: MergeOrigin,
        source: Source,
    ): List<Chapter> {
        val originRepo = requireNotNull(mergeOriginRepository) { "MergeOriginRepository is required for origin sync" }
        if (rawSourceChapters.isEmpty() && !source.isLocal()) {
            throw NoChaptersException()
        }

        val originManga = origin.asOriginManga(owner)
        val nowMillis = ZonedDateTime.now().toInstant().toEpochMilli()

        val sourceChapters = rawSourceChapters
            .distinctBy { it.url }
            .mapIndexed { i, sChapter ->
                Chapter.create()
                    .copyFromSChapter(sChapter)
                    .copy(name = with(ChapterSanitizer) { sChapter.name.sanitize(originManga.title) })
                    .copy(mangaId = owner.id, originId = origin.id, sourceOrder = i.toLong())
            }

        val dbChapters = originRepo.getChaptersByOriginId(owner.id, origin.id)

        val newChapters = mutableListOf<Chapter>()
        val updatedChapters = mutableListOf<Chapter>()
        val missingFromSource = dbChapters.filterNot { dbChapter ->
            dbChapter.isOriginRemoved ||
                dev.errnolink.tsuzuki.mangadex.backup.NekoBackupMapper.UNRESOLVED_SOURCE in dbChapter.memo ||
                sourceChapters.any { sourceChapter -> dbChapter.url == sourceChapter.url }
        }

        var maxSeenUploadDate = 0L

        val preparedSourceChapters = dev.errnolink.tsuzuki.domain.VolumeAwareChapterRecognition.resolveWithNeighbours(
            sourceChapters.map { sourceChapter ->
                var chapter = sourceChapter
                if (source is HttpSource) {
                    val sChapter = chapter.toSChapter()
                    @Suppress("DEPRECATION")
                    source.prepareNewChapter(sChapter, originManga.toSManga())
                    chapter = chapter.copyFromSChapter(sChapter)
                }
                val chapterNumber = ChapterRecognition.parseChapterNumber(
                    originManga.title,
                    chapter.name,
                    chapter.chapterNumber,
                )
                chapter.copy(chapterNumber = chapterNumber)
            },
        )

        for (chapter in preparedSourceChapters) {
            val dbChapter = dbChapters.find { it.url == chapter.url }
            if (dbChapter == null) {
                val toAdd = if (chapter.dateUpload == 0L) {
                    val altDateUpload = if (maxSeenUploadDate == 0L) nowMillis else maxSeenUploadDate
                    chapter.copy(dateUpload = altDateUpload)
                } else {
                    maxSeenUploadDate = max(maxSeenUploadDate, chapter.dateUpload)
                    chapter
                }
                newChapters.add(toAdd)
            } else {
                val wasRemoved = dbChapter.isOriginRemoved
                val needsUpdate = wasRemoved || shouldUpdateDbChapter.await(dbChapter, chapter)
                if (needsUpdate) {
                    val shouldRenameChapter = !wasRemoved &&
                        downloadProvider.isChapterDirNameChanged(dbChapter, chapter) &&
                        downloadManager.isChapterDownloaded(
                            dbChapter.name,
                            dbChapter.scanlator,
                            dbChapter.url,
                            originManga.ogTitle,
                            originManga.source,
                            sourceDirName = origin.sourceDir,
                            mangaDirName = origin.titleDir,
                        )
                    if (shouldRenameChapter) {
                        downloadManager.renameChapter(source, originManga, dbChapter, chapter, origin.sourceDir, origin.titleDir)
                    }
                    val restoredMemo = if (wasRemoved) {
                        JsonObject((chapter.memo + (dbChapter.memo - MergeOrigin.REMOVED_MEMO_KEY)))
                    } else {
                        chapter.memo
                    }
                    var toChange = dbChapter.copy(
                        name = chapter.name,
                        chapterNumber = chapter.chapterNumber,
                        scanlator = chapter.scanlator,
                        sourceOrder = chapter.sourceOrder,
                        memo = restoredMemo,
                    )
                    if (chapter.dateUpload != 0L) {
                        toChange = toChange.copy(dateUpload = chapter.dateUpload)
                    }
                    updatedChapters.add(toChange)
                }
            }
        }

        if (newChapters.isEmpty() && missingFromSource.isEmpty() && updatedChapters.isEmpty()) {
            originRepo.updateOriginLastFetch(origin.id, nowMillis)
            return emptyList()
        }

        val changedOrDuplicateReadUrls = mutableSetOf<String>()
        val added = handler.await(inTransaction = true) {
            writeOriginChapters(
                originRepo = originRepo,
                owner = owner,
                origin = origin,
                new = newChapters,
                missingFromSource = missingFromSource,
                updatedChapters = updatedChapters,
                changedOrDuplicateReadUrls = changedOrDuplicateReadUrls,
                nowMillis = nowMillis,
            )
        }
        originRepo.updateOriginLastFetch(origin.id, nowMillis)
        val excludedScanlators = getExcludedScanlators.awaitFilteredCombinations(owner.id)
        return added.filterNot { it.url in changedOrDuplicateReadUrls || it.scanlator in excludedScanlators }
    }

    private suspend fun writeOriginChapters(
        originRepo: MergeOriginRepository,
        owner: Manga,
        origin: MergeOrigin,
        new: List<Chapter>,
        missingFromSource: List<Chapter>,
        updatedChapters: List<Chapter>,
        changedOrDuplicateReadUrls: MutableSet<String>,
        nowMillis: Long,
    ): List<Chapter> {
        val current = originRepo.getChaptersByOriginId(owner.id, origin.id)
        val currentUrls = current.mapTo(hashSetOf()) { it.url }
        val newChapters = new.filterNot { it.url in currentUrls }
        val missingIds = missingFromSource.mapTo(hashSetOf()) { it.id }
        val currentMissing = current.filter { it.id in missingIds }

        val historyIds = originRepo.getChapterIdsWithHistory(currentMissing.map { it.id })
        val (toPark, toDelete) = currentMissing.partition { ch ->
            ch.read || ch.bookmark || ch.lastPageRead > 0L || ch.id in historyIds
        }

        // Chapters replaced by a different URL in the same refresh carry over read, bookmark, place & history.
        val missingByNumber = currentMissing
            .filter { it.isRecognizedNumber }
            .groupBy { it.chapterNumber }

        val readChapterNumbers = originRepo.getChaptersByConvertedMangaId(owner.id)
            .asSequence()
            .filter { it.read && it.isRecognizedNumber }
            .map { it.chapterNumber }
            .toSet()

        val markDuplicateAsRead = libraryPreferences.markDuplicateReadChapterAsRead().get()
            .contains(LibraryPreferences.MARK_DUPLICATE_CHAPTER_READ_NEW)

        var itemCount = newChapters.size
        val historyCopies = mutableListOf<Pair<Long, String>>()
        var toAdd = newChapters.map { toAddItem ->
            var chapter = toAddItem.copy(dateFetch = nowMillis + itemCount--, originId = origin.id)

            if (chapter.chapterNumber in readChapterNumbers && markDuplicateAsRead) {
                changedOrDuplicateReadUrls.add(chapter.url)
                chapter = chapter.copy(read = true)
            }

            val replaced = if (chapter.isRecognizedNumber) missingByNumber[chapter.chapterNumber] else null
            if (!replaced.isNullOrEmpty()) {
                val read = replaced.any { it.read }
                val bookmark = replaced.any { it.bookmark }
                val lastPage = replaced.maxOf { it.lastPageRead }
                val latestFetch = replaced.maxOf { it.dateFetch }
                chapter = chapter.copy(
                    read = chapter.read || read,
                    bookmark = chapter.bookmark || bookmark,
                    lastPageRead = max(chapter.lastPageRead, lastPage),
                    dateFetch = latestFetch,
                )
                replaced.filter { it.id in historyIds }.forEach { old ->
                    historyCopies += old.id to chapter.url
                }
                changedOrDuplicateReadUrls.add(chapter.url)
            }

            chapter
        }

        if (toDelete.isNotEmpty()) {
            chapterRepository.removeChaptersWithIds(toDelete.map { it.id })
        }

        if (toAdd.isNotEmpty()) {
            toAdd = chapterRepository.addAll(toAdd)
            if (historyCopies.isNotEmpty()) {
                val addedByUrl = toAdd.associateBy { it.url }
                historyCopies.forEach { (oldId, url) ->
                    addedByUrl[url]?.let { inserted ->
                        originRepo.moveHistoryToChapter(oldId, inserted.id)
                    }
                }
            }
        }

        val parkUpdates = toPark.map { ch ->
            val parkedMemo = JsonObject(ch.memo + (MergeOrigin.REMOVED_MEMO_KEY to JsonPrimitive(true)))
            ch.toChapterUpdate().copy(
                read = null,
                bookmark = null,
                lastPageRead = null,
                version = null,
                memo = parkedMemo,
            )
        }
        val metadataUpdates = updatedChapters.map { ch ->
            ch.toChapterUpdate().copy(
                read = null,
                bookmark = null,
                lastPageRead = null,
                version = null,
            )
        }
        val allUpdates = metadataUpdates + parkUpdates
        if (allUpdates.isNotEmpty()) {
            updateChapter.awaitAll(allUpdates)
        }
        return toAdd
    }
}
