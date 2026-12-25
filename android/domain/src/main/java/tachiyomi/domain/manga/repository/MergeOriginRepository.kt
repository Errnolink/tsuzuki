package tachiyomi.domain.manga.repository

import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.ConvertedMergeInfo
import tachiyomi.domain.manga.model.MergeOrigin

interface MergeOriginRepository {
    suspend fun isConverted(mangaId: Long): Boolean
    suspend fun getConvertedMangaIds(): Set<Long>
    suspend fun getConvertedInfo(mangaId: Long): ConvertedMergeInfo?
    /** [getConvertedInfo] of several titles read in one batch; a title without a journal is left out. */
    suspend fun getConvertedInfos(mangaIds: List<Long>): Map<Long, ConvertedMergeInfo>
    fun subscribeConvertedInfo(mangaId: Long): Flow<ConvertedMergeInfo?>
    suspend fun getOriginById(originId: Long): MergeOrigin?
    suspend fun getActiveOrigins(mangaId: Long): List<MergeOrigin>
    suspend fun getAllActiveOriginsByMangaId(): Map<Long, List<MergeOrigin>>
    suspend fun getLiveOriginByKey(source: Long, url: String): MergeOrigin?
    suspend fun getLiveOriginsByKeys(source: Long, urls: Collection<String>): Map<String, MergeOrigin>

    /** The title an id from before now belongs to: a shortcut, notification or pin may name an old merged title or a taken-in listing. */
    suspend fun currentMangaId(mangaId: Long): Long
    suspend fun getChaptersByConvertedMangaId(mangaId: Long, applyFilter: Boolean = false): List<Chapter>
    /** [getChaptersByConvertedMangaId] of several titles read in one batch. */
    suspend fun getChaptersByConvertedMangaIds(mangaIds: List<Long>, applyFilter: Boolean = false): Map<Long, List<Chapter>>
    fun subscribeChaptersByConvertedMangaId(mangaId: Long, applyFilter: Boolean = false): Flow<List<Chapter>>
    suspend fun getChaptersByOriginId(mangaId: Long, originId: Long): List<Chapter>
    suspend fun getScanlatorsByConvertedMangaId(mangaId: Long): List<String>
    fun subscribeScanlatorsByConvertedMangaId(mangaId: Long): Flow<List<String>>
    suspend fun updateOriginLastFetch(originId: Long, lastFetch: Long)
    suspend fun updateOriginTitle(originId: Long, title: String)
    suspend fun updateOriginDirs(originId: Long, sourceDir: String?, titleDir: String?)
    suspend fun getChapterIdsWithHistory(chapterIds: List<Long>): Set<Long>
    suspend fun moveHistoryToChapter(fromChapterId: Long, toChapterId: Long)
}
