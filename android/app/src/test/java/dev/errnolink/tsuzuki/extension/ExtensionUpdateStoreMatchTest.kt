package dev.errnolink.tsuzuki.extension

import android.app.Application
import android.os.Looper
import dev.errnolink.tsuzuki.mangadex.backup.NekoMergeReconciler
import dev.errnolink.tsuzuki.sync.ExtensionSync
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.extension.interactor.RefreshExtensionStores
import eu.kanade.domain.extension.interactor.GetExtensionsByType
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.api.ExtensionApi
import eu.kanade.tachiyomi.extension.api.ExtensionUpdateNotifier
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.model.LoadResult
import eu.kanade.tachiyomi.extension.model.withApkPackageName
import eu.kanade.tachiyomi.extension.util.ExtensionInstallReceiver
import eu.kanade.tachiyomi.extension.util.ExtensionInstaller
import eu.kanade.tachiyomi.extension.util.ExtensionLoader
import eu.kanade.tachiyomi.network.NetworkHelper
import exh.source.ExhPreferences
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.unmockkConstructor
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mihon.domain.extension.interactor.UpdateExtensionStores
import mihon.domain.extension.model.ExtensionStore
import mihon.domain.extension.repository.ExtensionStoreRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.api.addSingletonFactory
import uy.kohesive.injekt.registry.default.DefaultRegistrar

/** Two stores publish the same package name; an installed extension only follows the one that signed it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class ExtensionUpdateStoreMatchTest {

    private val app: Application by lazy { RuntimeEnvironment.getApplication() }
    private val previousInjekt = Injekt
    private val repository = mockk<ExtensionStoreRepository>()
    private lateinit var manager: ExtensionManager
    private lateinit var sourcePreferences: SourcePreferences

    @Before
    fun setUp() {
        val store = MutableTestPreferenceStore()
        sourcePreferences = SourcePreferences(store)
        coEvery { repository.refreshAll() } returns emptyMap()
        Injekt = InjektScope(DefaultRegistrar())
        Injekt.addSingleton<PreferenceStore>(store)
        Injekt.addSingleton(sourcePreferences)
        Injekt.addSingleton(ExhPreferences(store))
        Injekt.addSingleton(SecurityPreferences(store))
        Injekt.addSingleton(BasePreferences(app, store))
        Injekt.addSingleton(mockk<NetworkHelper>(relaxed = true))
        Injekt.addSingleton(repository)
        Injekt.addSingleton(RefreshExtensionStores(UpdateExtensionStores(repository), sourcePreferences))
        Injekt.addSingletonFactory { manager }

        mockkObject(ExtensionLoader, ExtensionSync, NekoMergeReconciler)
        mockkConstructor(ExtensionUpdateNotifier::class, ExtensionInstaller::class)
        every { anyConstructed<ExtensionUpdateNotifier>().promptUpdates(any()) } just Runs
        every { anyConstructed<ExtensionUpdateNotifier>().dismiss() } just Runs
        every { anyConstructed<ExtensionInstaller>().downloadAndInstall(any(), any()) } returns emptyFlow()
        every { ExtensionLoader.loadExtensions(any()) } returns listOf(LoadResult.Success(installed))
        every { ExtensionSync.recordUpdate(any()) } just Runs
        every { NekoMergeReconciler.enqueueAfterExtensionChange() } just Runs

        manager = ExtensionManager(app, sourcePreferences, mockk())
    }

    @After
    fun tearDown() {
        unmockkConstructor(ExtensionUpdateNotifier::class, ExtensionInstaller::class)
        unmockkObject(ExtensionLoader, ExtensionSync, NekoMergeReconciler)
        Injekt = previousInjekt
    }

    @Test
    fun `the daily check reads the packages loaded at the start and none again`() = runBlocking {
        offer(available(KEY_A, versionCode = 6))
        verify(exactly = 1) { ExtensionLoader.loadExtensions(any()) }

        assertEquals(listOf(installed), ExtensionApi().checkForUpdates(app))

        verify(exactly = 1) { ExtensionLoader.loadExtensions(any()) }
    }

    @Test
    fun `the daily check does not offer another store's update`() = runBlocking {
        offer(available(KEY_B, versionCode = 900))

        assertEquals(emptyList<Extension.Installed>(), ExtensionApi().checkForUpdates(app))
        verify(exactly = 0) { anyConstructed<ExtensionUpdateNotifier>().promptUpdates(any()) }
    }

    @Test
    fun `the daily check finds the own update behind another store's older one`() = runBlocking {
        offer(available(KEY_B, versionCode = 1), available(KEY_A, versionCode = 6))

        assertEquals(listOf(installed), ExtensionApi().checkForUpdates(app))
    }

    @Test
    fun `an offered update installs the newest one signed by the same key`() = runBlocking {
        // A store may write its key in capitals.
        val newest = available(KEY_A.uppercase(), versionCode = 8, url = "https://mirror.invalid")
        offer(newest, available(KEY_A, versionCode = 7), available(KEY_B, versionCode = 900))

        manager.findAvailableExtensions(force = true)
        val shown = withTimeout(5_000) { manager.installedExtensionsFlow.first { it.singleOrNull()?.hasUpdate == true } }.single()
        manager.updateExtension(shown).collect {}

        verify(exactly = 1) { anyConstructed<ExtensionInstaller>().downloadAndInstall(newest.apkUrl, newest) }
    }

    @Test
    fun `an extension that is still outdated after an install keeps its update`() = runBlocking {
        offer(available(KEY_A, versionCode = 8))
        manager.findAvailableExtensions(force = true)
        coEvery { ExtensionLoader.loadExtensionFromPkgName(any(), PKG) } returns
            LoadResult.Success(installed.copy(versionCode = 7))

        ExtensionInstallReceiver.notifyReplaced(app, PKG)
        shadowOf(Looper.getMainLooper()).idle()

        val updated = withTimeout(5_000) { manager.installedExtensionsFlow.first { it.singleOrNull()?.versionCode == 7L } }
        assertTrue(updated.single().hasUpdate)
    }

    @Test
    fun `checking offline without a warning callback keeps an installed update available`() = runBlocking {
        val update = available(KEY_A, versionCode = 8)
        offer(update)
        manager.findAvailableExtensions(force = true)
        val shown = withTimeout(5_000) { manager.installedExtensionsFlow.first { it.singleOrNull()?.hasUpdate == true } }.single()
        coEvery { repository.fetchExtensions(any(), any()) } answers {
            secondArg<(Throwable) -> Unit>()(java.io.IOException("offline"))
            emptyList()
        }
        manager.findAvailableExtensions(force = true)
        manager.updateExtension(shown).collect {}
        verify(exactly = 1) { anyConstructed<ExtensionInstaller>().downloadAndInstall(update.apkUrl, update) }
    }

    @Test
    fun `another store alone cannot offer an update or declare the package obsolete`() = runBlocking {
        val other = available(KEY_B, versionCode = 900)
        coEvery { repository.getAll() } returns listOf(other.store)
        offer(other)
        manager.findAvailableExtensions(force = true)

        val shown = withTimeout(5_000) { manager.installedExtensionsFlow.first { it.isNotEmpty() } }.single()
        assertFalse(shown.isObsolete)
        assertFalse(shown.hasUpdate)
    }

    @Test
    fun `only an answer from the original store can retire its last update`() = runBlocking {
        val own = available(KEY_A, versionCode = 8)
        val other = available(KEY_B, versionCode = 900)
        coEvery { repository.getAll() } returns listOf(own.store, other.store)
        offer(own)
        manager.findAvailableExtensions(force = true)
        val shown = withTimeout(5_000) { manager.installedExtensionsFlow.first { it.singleOrNull()?.hasUpdate == true } }.single()
        coEvery { repository.fetchExtensions(any(), any()) } answers {
            secondArg<(Throwable) -> Unit>()(mihon.domain.extension.repository.ExtensionIndexFailure(own.store, java.io.IOException()))
            listOf(other)
        }
        manager.findAvailableExtensions(force = true)
        manager.updateExtension(shown).collect {}
        verify(exactly = 1) { anyConstructed<ExtensionInstaller>().downloadAndInstall(own.apkUrl, own) }

        offer(other)
        manager.findAvailableExtensions(force = true)
        val retired = withTimeout(5_000) { manager.installedExtensionsFlow.first { it.singleOrNull()?.isObsolete == true } }
        assertFalse(retired.single().hasUpdate)
    }

    /** 0.4.0 checked the APK against the row's name, so no source could be added. */
    @Test
    fun `every row of the source list installs under the name in the APK`() = runBlocking {
        val sources = listOf(1L, 2L).map { Extension.Available.Source(it, "en", "Source $it", "https://$it.invalid") }
        offer(available(KEY_B, versionCode = 1).copy(sources = sources))
        manager.findAvailableExtensions(force = true)

        val rows = withTimeout(5_000) {
            GetExtensionsByType(sourcePreferences, manager).subscribe().first { it.available.isNotEmpty() }
        }.available

        assertEquals(2, rows.map { it.pkgName }.distinct().size)
        assertEquals(listOf(PKG, PKG), rows.map { it.withApkPackageName().pkgName })
        assertEquals(installed, installed.withApkPackageName())
    }

    private fun offer(vararg extensions: Extension.Available) {
        coEvery { repository.fetchExtensions(any(), any()) } returns extensions.toList()
    }

    private val installed = Extension.Installed(
        name = "Sample",
        pkgName = PKG,
        versionName = "1.4.5",
        versionCode = 5,
        libVersion = 1.4,
        lang = "en",
        isNsfw = false,
        sources = emptyList(),
        pkgFactory = null,
        icon = null,
        isShared = false,
        signatureHash = KEY_A,
    )

    private fun available(key: String, versionCode: Long, url: String = "https://${key.first()}.invalid") =
        Extension.Available(
            name = "Sample",
            pkgName = PKG,
            versionName = "1.4.$versionCode",
            versionCode = versionCode,
            libVersion = 1.4,
            lang = "en",
            isNsfw = false,
            signatureHash = key,
            storeName = url,
            sources = emptyList(),
            apkUrl = "$url/$versionCode.apk",
            iconUrl = "$url/icon.png",
            store = ExtensionStore(
                indexUrl = url,
                name = url,
                badgeLabel = "",
                signingKey = key,
                contact = ExtensionStore.Contact(url, null),
                isLegacy = false,
                extensionListUrl = null,
            ),
        )

    private companion object {
        const val PKG = "eu.kanade.tachiyomi.extension.en.sample"
        val KEY_A = "a".repeat(64)
        val KEY_B = "b".repeat(64)
    }
}
