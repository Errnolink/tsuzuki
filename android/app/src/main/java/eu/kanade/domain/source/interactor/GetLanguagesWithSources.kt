package eu.kanade.domain.source.interactor

import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.util.system.LocaleHelper
import exh.source.BlacklistedSources
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import tachiyomi.domain.source.model.Source
import tachiyomi.domain.source.repository.SourceRepository
import java.util.SortedMap
import tachiyomi.source.local.LocalSource

class GetLanguagesWithSources(
    private val repository: SourceRepository,
    private val preferences: SourcePreferences,
) {

    fun subscribe(): Flow<SortedMap<String, List<Source>>> {
        return combine(
            preferences.enabledLanguages().changes(),
            preferences.disabledSources().changes(),
            // Not the online ones only: an extension can implement Source directly
            repository.getSources(),
        ) { enabledLanguage, disabledSource, sources ->
            val sortedSources = sources
                .filterNot { it.id == LocalSource.ID || it.id in BlacklistedSources.HIDDEN_SOURCES }
                .sortedWith(
                    compareBy<Source> { it.id.toString() in disabledSource }
                        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
                )

            sortedSources
                .groupBy { it.lang }
                .toSortedMap(
                    compareBy<String> { it !in enabledLanguage }.then(LocaleHelper.comparator),
                )
        }
    }
}
