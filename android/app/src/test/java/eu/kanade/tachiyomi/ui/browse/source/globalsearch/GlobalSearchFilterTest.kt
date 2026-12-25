package eu.kanade.tachiyomi.ui.browse.source.globalsearch

import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.source.Source
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference
import tachiyomi.domain.source.service.SourceManager

class GlobalSearchFilterTest {
    @Test fun `none pinned defaults to all`() {
        assertEquals(SourceFilter.All, effectiveGlobalSearchFilter(false, SourceFilter.PinnedOnly))
    }

    @Test fun `one pinned keeps saved pinned choice`() {
        assertEquals(SourceFilter.PinnedOnly, effectiveGlobalSearchFilter(true, SourceFilter.PinnedOnly))
    }

    @Test fun `saved all wins when a source is pinned`() {
        assertEquals(SourceFilter.All, effectiveGlobalSearchFilter(true, SourceFilter.All))
    }

    @Test fun `the local source is searched whatever languages are on`() {
        assertEquals(listOf("English", "Local source"), searched().getEnabledSources().map { it.name })
    }

    @Test fun `a local source that is switched off stays off`() {
        assertEquals(listOf("English"), searched(disabled = setOf("0")).getEnabledSources().map { it.name })
    }

    @Test fun `only a pinned local source counts toward the pinned default`() {
        assertEquals(false, searched().hasPinnedSources())
        assertEquals(true, searched(pinned = setOf("0")).hasPinnedSources())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun searched(disabled: Set<String> = emptySet(), pinned: Set<String> = emptySet()): SearchScreenModel {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            val preferences = mockk<SourcePreferences> {
                every { enabledLanguages() } returns InMemoryPreference("languages", setOf("en"), emptySet())
                every { disabledSources() } returns InMemoryPreference("disabled", disabled, emptySet())
                every { pinnedSources() } returns InMemoryPreference("pinned", pinned, emptySet())
                every { globalSearchFilterState() } returns InMemoryPreference("results", false, false)
                every { globalSearchPinnedState() } returns InMemoryPreference("filter", SourceFilter.All, SourceFilter.All)
            }
            val manager = mockk<SourceManager> {
                every { getVisibleSources() } returns listOf(source(0, "Local source", "other"), source(1, "English", "en"), source(2, "French", "fr"))
            }
            return object : SearchScreenModel(State(), preferences, manager, mockk(), mockk(), mockk(), preferences) {}
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun source(id: Long, name: String, lang: String) = mockk<Source> {
        every { this@mockk.id } returns id
        every { this@mockk.name } returns name
        every { this@mockk.lang } returns lang
    }
}
