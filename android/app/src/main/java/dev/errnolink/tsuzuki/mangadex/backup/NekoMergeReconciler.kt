package dev.errnolink.tsuzuki.mangadex.backup

import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.builtins.ListSerializer
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Database
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.chapter.ChapterMapper
import tachiyomi.data.manga.MangaMapper
import tachiyomi.data.manga.MergedMangaMapper
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MergedMangaReference
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.net.URI

object NekoMergeReconciler {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun enqueueAfterExtensionChange() {
        scope.launch { reconcileOnce() }
    }

    data class Summary(val linkedChapters: Int, val touchedTitles: Int)

    private val handler: DatabaseHandler get() = Injekt.get()
    private val sourceManager: SourceManager get() = Injekt.get()

    suspend fun reconcileOnce(): Summary {
        val repaired = try {
            repairMergeDuplicates()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Neko merge duplicate repair failed" }
            0
        }
        val candidates = handler.awaitList { mangasQueries.getPendingNekoMerges(MangaMapper::mapManga) }
            .filter { NekoBackupMapper.UNRESOLVED_CHAPTERS in it.memo.keys }
        if (candidates.isEmpty()) return Summary(0, repaired)

        sourceManager.isInitialized.first { it }
        val sources = (sourceManager.getAll() + sourceManager.getStubSources()).distinctBy { it.id }.map {
            NekoBackupMapper.SourceIdentity(it.id, it.name, it.lang, (it as? eu.kanade.tachiyomi.source.online.HttpSource)?.baseUrl)
        }
        if (sources.isEmpty()) return Summary(0, repaired)

        var linkedChapters = 0
        var touchedTitles = 0
        for (manga in candidates) {
            try {
                val count = reconcileManga(manga, sources)
                if (count > 0) {
                    linkedChapters += count
                    touchedTitles += 1
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Neko merge reconcile failed for ${manga.title}" }
            }
        }
        return Summary(linkedChapters, touchedTitles + repaired)
    }

    private suspend fun repairMergeDuplicates(): Int {
        if (!handler.awaitOne { mergedQueries.hasAny() }) return 0
        return handler.await(inTransaction = true) {
            val ids = mergedQueries.getFavoriteMergeChildren(exh.source.MERGED_SOURCE_ID).executeAsList()
            if (ids.isEmpty()) return@await 0
            ids.forEach { id ->
                val parent = mergedQueries.activeParent(id).executeAsOne()
                mergedQueries.transferCategories(target = parent, origin = id)
                mangas_categoriesQueries.deleteMangaCategoryByMangaId(id)
            }
            mangasQueries.clearFavoriteByIds(ids)
            ids.size
        }
    }

    /**
     * Links the sources of one title that are installed by now. Everything for one source is a single transaction:
     * the title, its link, the chapters with their progress, the old rows and the note of what is left. A stop at any
     * moment leaves the source as it was before, and the next run starts it again.
     */
    private suspend fun reconcileManga(manga: Manga, sources: List<NekoBackupMapper.SourceIdentity>): Int {
        val names = manga.memo.unresolved().mapNotNullTo(linkedSetOf()) { it.unresolvedSource() }
        val merges = manga.memo[NekoBackupMapper.MERGE_MANGA_LIST]
            ?.let { runCatching { Json.decodeFromJsonElement(ListSerializer(BackupMergeManga.serializer()), it) }.getOrNull() }
            .orEmpty()

        var linked = 0
        for (name in names) {
            val merge = merges.lastOrNull { NekoBackupMapper.sourceName(it.mergeType) == name } ?: continue
            val mergeHost = runCatching { URI(merge.url).host?.lowercase() }.getOrNull()
            val source = NekoBackupMapper.resolveSource(name, mergeHost, sources) ?: continue
            val childUrl = NekoBackupMapper.relativeUrl(merge.url, source.baseUrl)
            linked += handler.await(inTransaction = true) { linkSource(manga.id, name, merge, source.id, childUrl) }
        }
        return linked
    }

    private suspend fun Database.linkSource(
        id: Long,
        name: String,
        merge: BackupMergeManga,
        sourceId: Long,
        childUrl: String,
    ): Int {
        // Read again: another run or a sync may have come between.
        val manga = mangaById(id) ?: return 0
        val mergeId = if (manga.source == exh.source.MERGED_SOURCE_ID) {
            manga.id
        } else {
            mergedQueries.infoParent(manga.id, manga.url).executeAsList().singleOrNull() ?: return 0
        }
        val references = mergedQueries.selectByMergeId(mergeId, MergedMangaMapper::map).executeAsList()
        val parent = references.firstOrNull() ?: return 0

        // The import writes the same note on the merged title and on its MangaDex title, which holds the old rows.
        val mangaDex = references.firstOrNull { it.isInfoManga }?.mangaId?.let { mangaById(it) }
            ?.takeIf { NekoBackupMapper.MERGE_MANGA_LIST in it.memo }
        val noted = listOfNotNull(manga, mangaDex, mangaById(mergeId)).distinctBy { it.id }
            .filter { NekoBackupMapper.UNRESOLVED_CHAPTERS in it.memo }

        // What the MangaDex title no longer notes was linked by an earlier run that forgot the merged title's copy.
        val chapters = (mangaDex ?: manga).memo.unresolved()
            .filter { it.unresolvedSource() == name }
            .distinctBy { it.url }
        val moved = if (chapters.isEmpty()) {
            0
        } else {
            val child = linkChild(manga, merge, references, mergeId, parent.mergeUrl, sourceId, childUrl)
            check(noted.none { it.id == child.id }) { "The linked title is the imported title itself" }
            chapters.forEach { moveChapter(it, noted.map(Manga::id), child.id) }
            Injekt.get<UpdateManga>().awaitUpdateFetchInterval(child)
            chapters.size
        }

        noted.forEach { title ->
            val left = title.memo.unresolved().filter { it.unresolvedSource() != name }
            val memo = title.memo.toMutableMap()
            if (left.isEmpty()) {
                memo -= NekoBackupMapper.UNRESOLVED_CHAPTERS
            } else {
                memo[NekoBackupMapper.UNRESOLVED_CHAPTERS] = Json.encodeToJsonElement(ListSerializer(BackupChapter.serializer()), left)
            }
            mangasQueries.updateMemoById(JsonObject(memo), title.id)
        }
        return moved
    }

    private suspend fun Database.linkChild(
        manga: Manga,
        merge: BackupMergeManga,
        references: List<MergedMangaReference>,
        mergeId: Long,
        mergeUrl: String,
        sourceId: Long,
        childUrl: String,
    ): Manga {
        fun child() = mangasQueries.getMangaByUrlAndSource(childUrl, sourceId, MangaMapper::mapManga).executeAsList().firstOrNull()

        val isLinked = references.any { it.mangaSourceId == sourceId && it.mangaUrl == childUrl }
        if (!isLinked || child() == null) {
            MangaRestorer().restore(
                BackupManga(
                    source = sourceId,
                    url = childUrl,
                    title = merge.title.ifBlank { manga.title },
                    thumbnailUrl = merge.coverUrl.takeIf(String::isNotBlank),
                    favorite = false,
                ),
                emptyList(),
            )
        }
        // Rows still marked as arriving from a backup get no stamp, and the next sync would leave them out.
        mangasQueries.resetIsSyncing()
        chaptersQueries.resetIsSyncing()
        val child = checkNotNull(child()) { "The linked title was not saved" }
        if (!isLinked) {
            mergedQueries.insert(
                infoManga = false,
                getChapterUpdates = true,
                chapterSortMode = 0,
                chapterPriority = 0,
                downloadChapters = true,
                mergeId = mergeId,
                mergeUrl = mergeUrl,
                mangaId = child.id,
                mangaUrl = childUrl,
                mangaSource = sourceId,
            )
        }
        return child
    }

    /**
     * Brings one chapter to the linked title. The old row moves as it is, with its history. Where the linked title has
     * the chapter already, both are joined, and the old row goes only after its progress was found there.
     */
    private fun Database.moveChapter(noted: BackupChapter, owners: List<Long>, childId: Long) {
        fun target() = chaptersQueries.getChapterByUrlAndMangaId(noted.url, childId, ChapterMapper::mapChapter).executeAsList().firstOrNull()
        fun history(chapterId: Long, mangaId: Long) =
            historyQueries.getRestoreHistoryTargets(mangaId).executeAsList().firstOrNull { it.chapterId == chapterId && it.historyId != null }

        val old = owners.flatMap { chaptersQueries.getChapterByUrlAndMangaId(noted.url, it, ChapterMapper::mapChapter).executeAsList() }
        if (old.isEmpty()) {
            // An update of the MangaDex title removes rows that MangaDex doesn't know; the note still has their progress.
            val chapter = noted.toChapterImpl()
            val there = target()
            if (there == null) {
                chaptersQueries.insert(
                    childId, chapter.url, chapter.name, chapter.scanlator, chapter.read, chapter.bookmark, chapter.lastPageRead,
                    chapter.chapterNumber, chapter.sourceOrder, chapter.dateFetch, chapter.dateUpload, chapter.version,
                    JsonObject(chapter.memo - NekoBackupMapper.UNRESOLVED_SOURCE),
                )
            } else {
                addProgress(there, chapter)
            }
        }
        old.forEach { chapter ->
            val there = target()
            if (there == null) {
                chaptersQueries.update(
                    mangaId = childId, url = null, name = null, scanlator = null, read = null, bookmark = null,
                    lastPageRead = null, chapterNumber = null, sourceOrder = null, dateFetch = null, dateUpload = null,
                    version = null, isSyncing = null,
                    memo = MemoColumnAdapter.encode(JsonObject(chapter.memo - NekoBackupMapper.UNRESOLVED_SOURCE)),
                    chapterId = chapter.id,
                )
                return@forEach
            }
            addProgress(there, chapter)
            val read = history(chapter.id, chapter.mangaId)
            if (read != null) {
                val known = history(there.id, childId)
                val duration = known?.time_read ?: 0L
                historyQueries.upsert(
                    there.id,
                    listOfNotNull(read.last_read, known?.last_read).maxOrNull(),
                    maxOf(read.time_read ?: 0L, duration) - duration,
                )
            }
            tsuzuki_page_totalsQueries.totalsByChapterIds(listOf(chapter.id, there.id)).executeAsList()
                .singleOrNull { it.chapter_id == chapter.id }
                ?.let { tsuzuki_page_totalsQueries.upsert(there.id, it.total_pages) }

            val after = checkNotNull(target()) { "The chapter is not at the linked title" }
            val afterRead = history(after.id, childId)
            check(
                (after.read || !chapter.read) && (after.bookmark || !chapter.bookmark) && after.lastPageRead >= chapter.lastPageRead &&
                    (
                        read == null || afterRead != null && (afterRead.last_read?.time ?: 0L) >= (read.last_read?.time ?: 0L) &&
                            (afterRead.time_read ?: 0L) >= (read.time_read ?: 0L)
                        ),
            ) { "The progress is not at the linked title" }
            chaptersQueries.removeChaptersWithIds(listOf(chapter.id))
        }
    }

    private fun Database.addProgress(there: Chapter, from: Chapter) {
        chaptersQueries.update(
            mangaId = null, url = null, name = null, scanlator = null,
            read = there.read || from.read,
            bookmark = there.bookmark || from.bookmark,
            lastPageRead = maxOf(there.lastPageRead, from.lastPageRead),
            chapterNumber = null, sourceOrder = null, dateFetch = null, dateUpload = null,
            version = null, isSyncing = null, memo = null, chapterId = there.id,
        )
    }

    private fun Database.mangaById(id: Long) = mangasQueries.getMangaById(id, MangaMapper::mapManga).executeAsOneOrNull()

    private fun JsonObject.unresolved(): List<BackupChapter> = this[NekoBackupMapper.UNRESOLVED_CHAPTERS]
        ?.let { runCatching { Json.decodeFromJsonElement(ListSerializer(BackupChapter.serializer()), it) }.getOrNull() }
        .orEmpty()

    private fun BackupChapter.unresolvedSource() =
        MemoColumnAdapter.decode(memo)[NekoBackupMapper.UNRESOLVED_SOURCE]?.jsonPrimitive?.content
}
