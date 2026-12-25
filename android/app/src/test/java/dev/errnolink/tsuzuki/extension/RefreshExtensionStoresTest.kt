package dev.errnolink.tsuzuki.extension

import eu.kanade.domain.extension.interactor.RefreshExtensionStores
import eu.kanade.domain.source.service.SourcePreferences
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import mihon.domain.extension.interactor.UpdateExtensionStores
import mihon.domain.extension.repository.ExtensionStoreRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RefreshExtensionStoresTest {

    @Test
    fun `a switched off store stays off when a refresh moves it`() = runBlocking {
        val preferences = SourcePreferences(MutableTestPreferenceStore())
        val repository = mockk<ExtensionStoreRepository> {
            coEvery { refreshAll() } returns mapOf("old" to "new", "on-old" to "on-new")
        }
        preferences.disabledRepos().set(setOf("old", "other"))

        RefreshExtensionStores(UpdateExtensionStores(repository), preferences)()

        assertEquals(setOf("new", "other"), preferences.disabledRepos().get())
    }
}
