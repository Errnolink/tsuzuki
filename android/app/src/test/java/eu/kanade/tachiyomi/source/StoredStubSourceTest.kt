package eu.kanade.tachiyomi.source

import dev.errnolink.tsuzuki.extension.SourceRegistration
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.repository.StubSourceRepository
import tachiyomi.source.local.image.LocalCoverManager
import tachiyomi.source.local.io.LocalSourceFileSystem
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton

class StoredStubSourceTest {

    private val stored = StubSource(id = 7L, lang = "en", name = "Removed source")

    @Test
    fun `the names of removed sources load from the database when the app starts`() = runBlocking {
        val repository = mockk<StubSourceRepository> { every { subscribeAll() } returns flowOf(listOf(stored)) }
        val extensionManager = mockk<ExtensionManager> {
            every { sourceRegistrations } returns MutableSharedFlow()
            every { currentRegistration() } returns SourceRegistration(emptyList(), false, false, false)
        }
        Injekt.addSingleton(mockk<LocalCoverManager>(relaxed = true))
        Injekt.addSingleton(mockk<LocalSourceFileSystem>(relaxed = true))
        Injekt.addSingleton(mockk<SourcePreferences>(relaxed = true))

        val manager = AndroidSourceManager(mockk(relaxed = true), lazyOf(extensionManager), repository)

        withTimeout(5_000) { while (manager.getStubSources().isEmpty()) delay(10) }
        assertEquals("Removed source (EN)", manager.getOrStub(7L).toString())
        // It came with the rest and wasn't asked for on its own
        coVerify(exactly = 0) { repository.getStubSource(any()) }
    }

    @Test
    fun `a source that hasn't changed equals the stored one, so it isn't written again`() {
        assertEquals(stored, StubSource.from(StubSource(id = 7L, lang = "en", name = "Removed source")))
    }
}
