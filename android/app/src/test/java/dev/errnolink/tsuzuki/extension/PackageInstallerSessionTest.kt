package dev.errnolink.tsuzuki.extension

import android.app.Application
import android.app.Service
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.installer.PackageInstallerInstaller
import eu.kanade.tachiyomi.extension.model.InstallStep
import eu.kanade.tachiyomi.util.system.getUriSize
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** Two extensions in one "update all": what Android reports about the first must not decide the second. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class PackageInstallerSessionTest {

    private val app: Application by lazy { RuntimeEnvironment.getApplication() }
    private val previousInjekt = Injekt
    private val manager = mockk<ExtensionManager>(relaxed = true)
    private val packageInstaller = mockk<PackageInstaller>(relaxed = true)
    private val service = mockk<Service>(relaxed = true)
    private val receivers = mutableListOf<BroadcastReceiver>()
    private lateinit var installer: PackageInstallerInstaller

    @Before
    fun setUp() {
        Injekt = InjektScope(DefaultRegistrar())
        Injekt.addSingleton(manager)
        mockkStatic(GET_URI_SIZE)

        val resolver = mockk<ContentResolver>(relaxed = true)
        every { resolver.openInputStream(any()) } answers { ByteArrayInputStream(ByteArray(4)) }
        every { service.applicationContext } returns app
        every { service.packageName } returns app.packageName
        every { service.packageManager.packageInstaller } returns packageInstaller
        every { service.contentResolver } returns resolver
        every { service.getUriSize(any()) } returns 4L
        every { service.registerReceiver(capture(receivers), any(), any<Int>()) } returns null
        every { service.registerReceiver(capture(receivers), any(), any(), any(), any()) } returns null
        every { packageInstaller.createSession(any()) } returnsMany listOf(FIRST_SESSION, SECOND_SESSION)
        every { packageInstaller.openSession(any()) } answers {
            mockk<PackageInstaller.Session>(relaxed = true) {
                every { openWrite(any(), any(), any()) } returns ByteArrayOutputStream()
            }
        }

        installer = PackageInstallerInstaller(service)
        installer.addToQueue(FIRST, Uri.parse("content://test/1"))
        installer.addToQueue(SECOND, Uri.parse("content://test/2"))
    }

    @After
    fun tearDown() {
        unmockkStatic(GET_URI_SIZE)
        Injekt = previousInjekt
    }

    @Test
    fun `a confirmation without a screen closes its session`() {
        report(FIRST_SESSION, PackageInstaller.STATUS_PENDING_USER_ACTION)

        verify(exactly = 1) { packageInstaller.abandonSession(FIRST_SESSION) }
        verify(exactly = 1) { manager.updateInstallStep(FIRST, InstallStep.Error) }
        verify(exactly = 1) { manager.setInstalling(SECOND) }
    }

    @Test
    fun `a confirmation screen the phone does not have fails the install and closes its session`() {
        every { service.startActivity(any()) } throws ActivityNotFoundException()

        report(FIRST_SESSION, PackageInstaller.STATUS_PENDING_USER_ACTION, Intent("confirm"))

        verify(exactly = 1) { packageInstaller.abandonSession(FIRST_SESSION) }
        verify(exactly = 1) { manager.updateInstallStep(FIRST, InstallStep.Error) }
    }

    @Test
    fun `a late report about a closed session leaves the next install alone`() {
        report(FIRST_SESSION, PackageInstaller.STATUS_PENDING_USER_ACTION)
        report(FIRST_SESSION, PackageInstaller.STATUS_FAILURE_ABORTED)
        verify(exactly = 0) { manager.updateInstallStep(SECOND, any()) }

        report(SECOND_SESSION, PackageInstaller.STATUS_SUCCESS)
        verify(exactly = 1) { manager.updateInstallStep(SECOND, InstallStep.Installed) }
    }

    @Test
    fun `ordinary reports still finish their own install`() {
        report(FIRST_SESSION, PackageInstaller.STATUS_SUCCESS)
        report(SECOND_SESSION, PackageInstaller.STATUS_FAILURE_ABORTED)

        verify(exactly = 1) { manager.updateInstallStep(FIRST, InstallStep.Installed) }
        verify(exactly = 1) { manager.updateInstallStep(SECOND, InstallStep.Idle) }
        verify(exactly = 0) { packageInstaller.abandonSession(any()) }
    }

    private fun report(session: Int, status: Int, confirmation: Intent? = null) {
        val intent = Intent("PackageInstallerInstaller.INSTALL_ACTION")
            .putExtra(PackageInstaller.EXTRA_SESSION_ID, session)
            .putExtra(PackageInstaller.EXTRA_STATUS, status)
            .putExtra(Intent.EXTRA_INTENT, confirmation)
        receivers.single().onReceive(app, intent)
    }

    private companion object {
        const val FIRST = 1L
        const val SECOND = 2L
        const val FIRST_SESSION = 101
        const val SECOND_SESSION = 102
        const val GET_URI_SIZE = "eu.kanade.tachiyomi.util.system.ContextExtensionsKt"
    }
}
