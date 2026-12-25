package dev.errnolink.tsuzuki.data.library

import dev.errnolink.tsuzuki.data.merge.use.isMergeUseEnabled
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.online.all.MergedSource
import eu.kanade.tachiyomi.util.removeCovers
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.GetMergedMangaById
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.repository.MergeOriginRepository
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** What the answer to "Remove" does, in the Library. */
class RemoveFromLibrary(
    private val updateManga: UpdateManga = Injekt.get(),
    private val coverCache: CoverCache = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val downloadManager: DownloadManager = Injekt.get(),
    private val getMergedMangaById: GetMergedMangaById = Injekt.get(),
    private val mergeOriginRepository: MergeOriginRepository? = runCatching { Injekt.get<MergeOriginRepository>() }.getOrNull(),
    private val getManga: GetManga? = runCatching { Injekt.get<GetManga>() }.getOrNull(),
) {
    suspend fun await(mangas: List<Manga>, fromLibrary: Boolean, downloads: Boolean) {
        if (fromLibrary) {
            updateManga.awaitAll(
                mangas.distinctBy { it.id }.map {
                    it.removeCovers(coverCache)
                    MangaUpdate(id = it.id, favorite = false)
                },
            )
        }
        if (downloads) mangas.forEach { deleteDownloads(it) }
    }

    /** The downloads of a merged title lie with the titles it is made of. */
    private suspend fun deleteDownloads(manga: Manga) {
        if (isMergeUseEnabled() && mergeOriginRepository != null) {
            val liveOrigin = mergeOriginRepository.getLiveOriginByKey(manga.source, manga.url)
            if (liveOrigin != null && liveOrigin.mangaId != manga.id) {
                val owner = getManga?.await(liveOrigin.mangaId)
                if (owner?.favorite == true) {
                    return
                }
            }
            if (mergeOriginRepository.isConverted(manga.id)) {
                downloadManager.deleteManga(manga, sourceManager.getOrStub(manga.source))
                return
            }
        }
        val source = sourceManager.get(manga.source) as? HttpSource ?: return
        if (source !is MergedSource) {
            downloadManager.deleteManga(manga, source)
            return
        }
        getMergedMangaById.await(manga.id).forEach { part ->
            (sourceManager.getOrStub(part.source) as? HttpSource)?.let { downloadManager.deleteManga(part, it) }
        }
    }
}
