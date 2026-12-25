package tachiyomi.domain.manga.interactor

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import tachiyomi.domain.manga.model.ConvertedMergeInfo
import tachiyomi.domain.manga.model.MergeOrigin
import tachiyomi.domain.manga.repository.MergeOriginRepository
import tachiyomi.domain.merge.MergeUseSwitch

class GetConvertedMergeInfo(
    private val repository: MergeOriginRepository,
) {
    suspend fun isConverted(mangaId: Long): Boolean {
        if (!MergeUseSwitch.enabled) return false
        return repository.isConverted(mangaId)
    }

    suspend fun convertedMangaIds(): Set<Long> {
        if (!MergeUseSwitch.enabled) return emptySet()
        return repository.getConvertedMangaIds()
    }

    suspend fun activeOriginsByMangaId(): Map<Long, List<MergeOrigin>> {
        if (!MergeUseSwitch.enabled) return emptyMap()
        return repository.getAllActiveOriginsByMangaId()
    }

    suspend fun liveOriginByKey(source: Long, url: String): MergeOrigin? {
        if (!MergeUseSwitch.enabled) return null
        return repository.getLiveOriginByKey(source, url)
    }

    suspend fun await(mangaId: Long): ConvertedMergeInfo? {
        if (!MergeUseSwitch.enabled) return null
        return repository.getConvertedInfo(mangaId)
    }

    fun subscribe(mangaId: Long): Flow<ConvertedMergeInfo?> {
        if (!MergeUseSwitch.enabled) return flowOf(null)
        return repository.subscribeConvertedInfo(mangaId)
    }
}
