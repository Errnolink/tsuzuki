package eu.kanade.domain.manga.interactor

import dev.errnolink.tsuzuki.data.merge.edit.AttachResult
import dev.errnolink.tsuzuki.data.merge.edit.DetachResult
import dev.errnolink.tsuzuki.data.merge.edit.MergeEdit
import dev.errnolink.tsuzuki.data.merge.edit.MergeEditRefusedException
import dev.errnolink.tsuzuki.data.merge.use.isMergeUseEnabled
import exh.source.MERGED_SOURCE_ID
import tachiyomi.data.Database
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.Mangas
import tachiyomi.data.manga.MangaMapper
import tachiyomi.data.manga.MergedMangaMapper
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MergedMangaReference
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class SmartSearchMerge(
    private val handler: DatabaseHandler,
    private val mergeEdit: MergeEdit? = null,
) {
    private fun editorOrNull(): MergeEdit? = mergeEdit ?: runCatching { Injekt.get<MergeEdit>() }.getOrNull()

    suspend fun smartSearchMerge(manga: Manga, originalMangaId: Long): Manga {
        val id = attach(originalMangaId, listOf(manga.id))
        return handler.awaitOne { mangasQueries.getMangaById(id, MangaMapper::mapManga) }
    }

    // Read ownership inside the write transaction: a second tap can carry an old child ID.
    suspend fun attach(originalId: Long, candidates: List<Long>): Long {
        if (isMergeUseEnabled()) {
            val editor = editorOrNull()
            if (editor != null && editor.shouldHandleAttach(originalId)) {
                return when (val result = editor.attach(originalId, candidates)) {
                    is AttachResult.Success -> result.ownerId
                    is AttachResult.Refused -> throw MergeEditRefusedException(result.reason)
                }
            }
        }
        return handler.await(inTransaction = true) {
        val original = mangasQueries.getMangaById(originalId).executeAsOne()
        val additions = candidates.distinct().filterNot { it == originalId }
        if (additions.isEmpty()) return@await originalId
        val parent = if (original.source == MERGED_SOURCE_ID) {
            original
        } else {
            val owner = mergedQueries.activeParent(originalId).executeAsOneOrNull()
            if (owner != null) mangasQueries.getMangaById(owner).executeAsOne() else containerFor(original)
        }
        val refs = mergedQueries.selectByMergeId(parent._id, MergedMangaMapper::map).executeAsList()
        if (refs.none { it.mangaSourceId == MERGED_SOURCE_ID }) {
            addReference(parent, parent, main = false, priority = -1)
        }
        val children = refs.filterNot { it.mangaSourceId == MERGED_SOURCE_ID }
        val keys = children.mapTo(mutableSetOf()) { it.mangaSourceId to it.mangaUrl }
        var priority = (children.maxOfOrNull { it.chapterPriority } ?: -1) + 1L
        val childIds = children.mapNotNullTo(mutableSetOf()) { it.mangaId }
        fun attachChild(child: Mangas) {
            if (isMergeUseEnabled()) {
                val hasLiveJournal = merge_editQueries.journalByMangaId(child._id).executeAsOneOrNull() != null &&
                    merge_editQueries.hasActiveOrigin(child._id).executeAsOne()
                val liveOrigin = merge_storeQueries.liveOriginByKey(child.source, child.url).executeAsOneOrNull()
                if (hasLiveJournal || liveOrigin != null) {
                    throw MergeEditRefusedException(MergeEdit.UPDATE_MERGED_FIRST_REASON)
                }
            }
            if (child.source == MERGED_SOURCE_ID) {
                throw MergeEditRefusedException("Cannot merge two merged titles.")
            }
            val owner = mergedQueries.activeParent(child._id).executeAsOneOrNull()
            if (owner != null && owner != parent._id) {
                throw MergeEditRefusedException("This title already belongs to another merged title.")
            }
            if (keys.add(child.source to child.url)) {
                addReference(parent, child, main = keys.size == 1, priority = priority++)
            }
            childIds.add(child._id)
        }
        if (original.source != MERGED_SOURCE_ID) attachChild(original)
        additions.forEach { attachChild(mangasQueries.getMangaById(it).executeAsOne()) }
        if (!parent.favorite) {
            mergedQueries.setMembership(true, original.date_added.takeIf { it > 0 } ?: System.currentTimeMillis(), parent._id)
        }
        if (original.source != MERGED_SOURCE_ID) {
            mergedQueries.transferTrackers(target = parent._id, origin = originalId)
        }
        childIds.forEach { id -> hideChild(id, parent._id) }
        parent._id
        }
    }

    /** A non-null result is the original title the details screen should now display. */
    suspend fun detach(reference: MergedMangaReference): Long? {
        if (isMergeUseEnabled()) {
            val editor = editorOrNull()
            val ownerId = reference.mergeId
            if (editor != null && ownerId != null && editor.isConverted(ownerId)) {
                return when (val result = editor.detach(ownerId, reference.id)) {
                    is DetachResult.Success -> null
                    is DetachResult.Refused -> throw MergeEditRefusedException(result.reason)
                }
            }
        }
        return handler.await(inTransaction = true) {
        val id = reference.mergeId ?: return@await null
        val children = mergedQueries.selectByMergeId(id, MergedMangaMapper::map).executeAsList()
            .filterNot { it.mangaSourceId == MERGED_SOURCE_ID }.sortedBy { it.chapterPriority }
        val removed = children.firstOrNull { it.id == reference.id && it.mangaSourceId == reference.mangaSourceId && it.mangaUrl == reference.mangaUrl }
            ?: return@await null
        val parent = mangasQueries.getMangaById(id).executeAsOne()
        val remaining = children.filterNot { it.mangaSourceId == removed.mangaSourceId && it.mangaUrl == removed.mangaUrl }
        require(remaining.isNotEmpty())
        if (parent.favorite) children.mapNotNull { it.mangaId }.distinct().forEach { hideChild(it, id) }
        if (remaining.size == 1) {
            val survivor = requireNotNull(remaining.single().mangaId)
            mergedQueries.deleteByMergeId(id)
            mangasQueries.archiveMerged(id)
            if (parent.favorite) {
                mergedQueries.setMembership(true, parent.date_added, survivor)
                transferCategories(id, survivor)
            }
            mergedQueries.transferTrackers(target = survivor, origin = id)
            return@await survivor
        }
        children.filterNot { it in remaining }.forEach { mergedQueries.deleteById(it.id) }
        if (remaining.none { it.isInfoManga }) {
            val main = remaining.firstOrNull { it.mangaId != null } ?: remaining.first()
            mergedQueries.updateSettingsById(
                id = main.id, infoManga = true, getChapterUpdates = null,
                downloadChapters = null, chapterPriority = null, chapterSortMode = null,
            )
        }
        null
        }
    }

    private fun Database.containerFor(original: Mangas): Mangas {
        // Dissolution deliberately keeps the aggregate as a sync tombstone. Reuse its identity.
        val existing = mangasQueries.getMangaByUrlAndSource(original.url, MERGED_SOURCE_ID).executeAsOneOrNull()
        if (existing != null) {
            val refs = mergedQueries.selectByMergeId(existing._id).executeAsList()
            require(refs.isEmpty() || refs.any { it.manga_id == original._id })
            return existing
        }
        mangasQueries.insert(
            source = MERGED_SOURCE_ID, url = original.url, artist = original.artist, author = original.author,
            description = original.description, genre = original.genre, title = original.title, status = original.status,
            thumbnailUrl = original.thumbnail_url, favorite = true, lastUpdate = original.last_update,
            nextUpdate = original.next_update, initialized = original.initialized, viewerFlags = original.viewer,
            chapterFlags = original.chapter_flags, coverLastModified = original.cover_last_modified,
            dateAdded = original.date_added.takeIf { it > 0 } ?: System.currentTimeMillis(),
            updateStrategy = original.update_strategy, calculateInterval = original.calculate_interval,
            version = 0, notes = original.notes, memo = original.memo,
        )
        return mangasQueries.getMangaById(mangasQueries.selectLastInsertedRowId().executeAsOne()).executeAsOne()
    }

    private fun Database.addReference(parent: Mangas, child: Mangas, main: Boolean, priority: Long) {
        val self = parent._id == child._id
        mergedQueries.insert(
            infoManga = main, getChapterUpdates = !self,
            chapterSortMode = if (self) MergedMangaReference.CHAPTER_SORT_PRIORITY.toLong() else 0L,
            chapterPriority = priority,
            downloadChapters = !self, mergeId = parent._id, mergeUrl = parent.url,
            mangaId = child._id, mangaUrl = child.url, mangaSource = child.source,
        )
    }

    private fun Database.hideChild(id: Long, parent: Long) {
        val child = mangasQueries.getMangaById(id).executeAsOneOrNull() ?: return
        if (child.favorite) {
            transferCategories(id, parent)
            mergedQueries.setMembership(false, child.date_added, id)
        }
    }

    private fun Database.transferCategories(origin: Long, target: Long) {
        mergedQueries.transferCategories(target = target, origin = origin)
        mangas_categoriesQueries.deleteMangaCategoryByMangaId(origin)
    }
}
