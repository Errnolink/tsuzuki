package dev.errnolink.tsuzuki.extension

import android.app.Application
import android.os.Looper
import dev.errnolink.tsuzuki.mangadex.backup.NekoMergeReconciler
import dev.errnolink.tsuzuki.sync.ExtensionSync
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.model.LoadResult
import eu.kanade.tachiyomi.extension.util.ExtensionInstallReceiver
import eu.kanade.tachiyomi.extension.util.ExtensionLoader
import exh.source.ExhPreferences
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar

/** Only an install may clear a held uninstall, so the manager must report the two apart. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class ExtensionManagerSyncRecordTest {

    private val app: Application by lazy { RuntimeEnvironment.getApplication() }
    private val previousInjekt = Injekt

    @Before
    fun setUp() {
        val store = MutableTestPreferenceStore()
        Injekt = InjektScope(DefaultRegistrar())
        Injekt.addSingleton(ExhPreferences(store))
        Injekt.addSingleton(SecurityPreferences(store))

        mockkObject(ExtensionLoader, ExtensionSync, NekoMergeReconciler)
        every { ExtensionLoader.loadExtensions(any()) } returns emptyList()
        coEvery { ExtensionLoader.loadExtensionFromPkgName(any(), PKG) } returns LoadResult.Success(extension)
        every { ExtensionSync.recordInstall(any()) } just Runs
        every { ExtensionSync.recordUpdate(any()) } just Runs
        every { NekoMergeReconciler.enqueueAfterExtensionChange() } just Runs

        ExtensionManager(app, SourcePreferences(store), mockk())
    }

    @After
    fun tearDown() {
        unmockkObject(ExtensionLoader, ExtensionSync, NekoMergeReconciler)
        Injekt = previousInjekt
    }

    @Test
    fun `an update is recorded as an update`() {
        ExtensionInstallReceiver.notifyReplaced(app, PKG)
        shadowOf(Looper.getMainLooper()).idle()

        verify(timeout = 5_000, exactly = 1) { ExtensionSync.recordUpdate(PKG) }
        verify(exactly = 0) { ExtensionSync.recordInstall(any()) }
    }

    @Test
    fun `an install is recorded as an install`() {
        ExtensionInstallReceiver.notifyAdded(app, PKG)
        shadowOf(Looper.getMainLooper()).idle()

        verify(timeout = 5_000, exactly = 1) { ExtensionSync.recordInstall(PKG) }
        verify(exactly = 0) { ExtensionSync.recordUpdate(any()) }
    }

    private val extension = Extension.Installed(
        name = "Sample",
        pkgName = PKG,
        versionName = "1.4.1",
        versionCode = 1,
        libVersion = 1.4,
        lang = "en",
        isNsfw = false,
        sources = emptyList(),
        pkgFactory = null,
        icon = null,
        isShared = false,
        signatureHash = "a",
    )

    private companion object {
        const val PKG = "eu.kanade.tachiyomi.extension.en.sample"
    }
}
