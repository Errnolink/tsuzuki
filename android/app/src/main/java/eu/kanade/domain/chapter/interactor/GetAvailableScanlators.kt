package eu.kanade.domain.chapter.interactor

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.repository.MergeOriginRepository
import tachiyomi.domain.merge.MergeUseSwitch

class GetAvailableScanlators(
    private val repository: ChapterRepository,
    private val mergeOriginRepository: MergeOriginRepository? = null,
) {

    private fun List<String>.cleanupAvailableScanlators(): Set<String> {
        return flatMap { it.split(" & ") }.filter(String::isNotBlank).toSet()
    }

    suspend fun await(mangaId: Long): Set<String> {
        return repository.getScanlatorsByMangaId(mangaId)
            .cleanupAvailableScanlators()
    }

    fun subscribe(mangaId: Long): Flow<Set<String>> {
        return repository.getScanlatorsByMangaIdAsFlow(mangaId)
            .map { it.cleanupAvailableScanlators() }
    }

    // SY -->
    suspend fun awaitMerge(mangaId: Long): Set<String> {
        return repository.getScanlatorsByMergeId(mangaId)
            .cleanupAvailableScanlators()
    }

    fun subscribeMerge(mangaId: Long): Flow<Set<String>> {
        return repository.getScanlatorsByMergeIdAsFlow(mangaId)
            .map { it.cleanupAvailableScanlators() }
    }
    // SY <--

    suspend fun awaitConverted(mangaId: Long): Set<String> {
        if (!MergeUseSwitch.enabled || mergeOriginRepository == null) return emptySet()
        return mergeOriginRepository.getScanlatorsByConvertedMangaId(mangaId)
            .cleanupAvailableScanlators()
    }

    fun subscribeConverted(mangaId: Long): Flow<Set<String>> {
        if (!MergeUseSwitch.enabled || mergeOriginRepository == null) return flowOf(emptySet())
        return mergeOriginRepository.subscribeScanlatorsByConvertedMangaId(mangaId)
            .map { it.cleanupAvailableScanlators() }
    }
}
