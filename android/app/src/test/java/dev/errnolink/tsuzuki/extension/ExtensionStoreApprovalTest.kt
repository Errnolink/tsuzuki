package dev.errnolink.tsuzuki.extension

import eu.kanade.domain.extension.interactor.RefreshExtensionStores
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.presentation.more.settings.screen.browse.ExtensionStoreDialog
import eu.kanade.presentation.more.settings.screen.browse.ExtensionStoreScreenState
import eu.kanade.presentation.more.settings.screen.browse.ExtensionStoresScreenModel
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import mihon.domain.extension.interactor.ApproveExtensionStore
import mihon.domain.extension.interactor.GetExtensionStores
import mihon.domain.extension.interactor.UpdateExtensionStores
import mihon.domain.extension.model.ExtensionStore
import mihon.domain.extension.model.NO_SIGNING_KEY
import mihon.domain.extension.repository.ExtensionStoreKeyChangedException
import mihon.domain.extension.repository.ExtensionStoreRepository
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ExtensionStoreApprovalTest {

    private val shown = ExtensionStore(
        indexUrl = "https://restored.invalid/index.json",
        name = "Restored Store",
        badgeLabel = "Restored",
        signingKey = "a".repeat(64),
        contact = ExtensionStore.Contact("https://restored.invalid", null),
        isLegacy = false,
        extensionListUrl = null,
        isApproved = false,
    )

    private val stores = MutableStateFlow(listOf(shown))
    private val repository = mockk<ExtensionStoreRepository> {
        every { getAllAsFlow() } returns stores
        coEvery { getAll() } answers { stores.value }
    }

    @BeforeEach
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterEach
    fun tearDown() = Dispatchers.resetMain()

    private fun screenModel() = ExtensionStoresScreenModel(
        getExtensionStores = GetExtensionStores(repository),
        addExtensionStore = mockk(),
        approveExtensionStore = ApproveExtensionStore(repository),
        removeExtensionStore = mockk(),
        refreshExtensionStores = RefreshExtensionStores(UpdateExtensionStores(repository), mockk(relaxed = true)),
        extensionManager = mockk(relaxed = true),
        sourcePreferences = SourcePreferences(MutableTestPreferenceStore()),
    )

    private suspend fun ExtensionStoresScreenModel.awaitApproveDialog(): ExtensionStoreDialog.Approve =
        withTimeout(5_000) {
            state.filterIsInstance<ExtensionStoreScreenState.Success>()
                .mapNotNull { it.dialog as? ExtensionStoreDialog.Approve }
                .first()
        }

    private suspend fun ExtensionStoresScreenModel.awaitLoaded() = withTimeout(5_000) {
        state.first { it is ExtensionStoreScreenState.Success }
    }

    @Test
    fun `a key that changed before approval is shown for a new decision`() = runBlocking {
        val replaced = shown.copy(signingKey = "b".repeat(64))
        coEvery { repository.approve(shown.indexUrl, shown.signingKey) } returns
            Result.failure(ExtensionStoreKeyChangedException(replaced))
        val model = screenModel()
        model.awaitLoaded()

        model.approveRepo(shown)

        val dialog = model.awaitApproveDialog()
        assertEquals(replaced, dialog.store)
        assertTrue(dialog.notice!!.contains("changed"))
    }

    @Test
    fun `a failed approval says why`() = runBlocking {
        coEvery { repository.approve(any(), any()) } returns Result.failure(IllegalStateException("database is locked"))
        val model = screenModel()
        model.awaitLoaded()

        model.approveRepo(shown)

        val dialog = model.awaitApproveDialog()
        assertEquals(shown, dialog.store)
        assertTrue(dialog.notice!!.contains("database is locked"))
    }

    @Test
    fun `approving a store without a key gets the key first and then asks`() = runBlocking {
        val keyless = shown.copy(signingKey = NO_SIGNING_KEY)
        stores.value = listOf(keyless)
        coEvery { repository.refreshAll() } answers {
            stores.value = listOf(shown)
            emptyMap()
        }
        val model = screenModel()
        model.awaitLoaded()

        model.approveRepo(keyless)

        val dialog = model.awaitApproveDialog()
        assertEquals(shown, dialog.store)
        assertNull(dialog.notice)
        coVerify(exactly = 0) { repository.approve(any(), any()) }
    }

    @Test
    fun `a store that still has no key after a refresh says so`() = runBlocking {
        val keyless = shown.copy(signingKey = NO_SIGNING_KEY)
        stores.value = listOf(keyless)
        coEvery { repository.refreshAll() } returns emptyMap()
        val model = screenModel()
        model.awaitLoaded()

        model.approveRepo(keyless)

        assertTrue(model.awaitApproveDialog().notice!!.contains("Couldn't get a signing key"))
    }
}
