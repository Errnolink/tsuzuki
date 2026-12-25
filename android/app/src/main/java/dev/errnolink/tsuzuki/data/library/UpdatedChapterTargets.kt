package dev.errnolink.tsuzuki.data.library

import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.repository.MergeOriginRepository
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The displayed title may be a merge. Relative chapter URLs are unique only within each origin. */
internal class UpdatedChapterTargets(
    val urls: Array<String>,
    val ownerIds: LongArray,
    val chapterIds: LongArray = LongArray(0),
) {
    constructor(chapters: Array<Chapter>) : this(
        Array(chapters.size) { chapters[it].url },
        LongArray(chapters.size) { chapters[it].mangaId },
        LongArray(chapters.size) { chapters[it].id },
    )

    suspend fun resolve(
        getChapter: GetChapter,
        mergeOriginRepository: MergeOriginRepository? = runCatching { Injekt.get<MergeOriginRepository>() }.getOrNull(),
    ): List<Chapter> = urls.indices.mapNotNull { index ->
        val chapterId = chapterIds.getOrNull(index) ?: 0L
        if (chapterId > 0L) {
            getChapter.await(chapterId)
        } else {
            val ownerId = mergeOriginRepository?.currentMangaId(ownerIds[index]) ?: ownerIds[index]
            getChapter.await(urls[index], ownerId)
        }
    }
}
