package eu.kanade.domain.source.interactor

import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.download.TestPreference
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.domain.source.model.Source
import tachiyomi.domain.source.repository.SourceRepository
import tachiyomi.source.local.LocalSource

class GetLanguagesWithSourcesTest {

    private fun source(id: Long, lang: String) = Source(id, lang, "Source $id", supportsLatest = false, isStub = false)

    @Test
    fun `every installed source is listed under its language, the local one is not`() {
        val repository = mockk<SourceRepository> {
            every { getSources() } returns flowOf(listOf(source(1, "en"), source(2, "ja"), source(LocalSource.ID, "other")))
        }
        val preferences = mockk<SourcePreferences> {
            every { enabledLanguages() } returns TestPreference(setOf("en"))
            every { disabledSources() } returns TestPreference(emptySet())
        }

        val languages = runBlocking { GetLanguagesWithSources(repository, preferences).subscribe().first() }

        assertEquals(mapOf("en" to listOf(1L), "ja" to listOf(2L)), languages.mapValues { (_, all) -> all.map { it.id } })
    }
}
