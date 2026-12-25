package dev.errnolink.tsuzuki.security

import android.Manifest
import android.app.Application
import android.view.WindowManager
import eu.kanade.domain.DomainModule
import eu.kanade.tachiyomi.di.PreferenceModule
import eu.kanade.tachiyomi.ui.security.UnlockActivity
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.registry.default.DefaultRegistrar

/** Only the preferences: the page asks for nothing else. */
class LockApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Injekt = InjektScope(DefaultRegistrar())
        Injekt.importModule(PreferenceModule(this))
        Injekt.importModule(DomainModule())
    }
}

/** No other app draws over the unlock page. */
@RunWith(RobolectricTestRunner::class)
@Config(application = LockApplication::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class UnlockOverlaysTest {
    private val application = shadowOf(RuntimeEnvironment.getApplication())

    @After fun reset() { AuthenticatorUtil.isAuthenticating = false }

    /** The hidden flag that Window.setHideOverlayWindows sets for the window manager. */
    private fun hidesOverlays(): Boolean {
        val activity = Robolectric.buildActivity(UnlockActivity::class.java).create().get()
        assertTrue("The question for the lock was asked", AuthenticatorUtil.isAuthenticating || activity.isFinishing)
        val flags = WindowManager.LayoutParams::class.java.getField("privateFlags").getInt(activity.window.attributes)
        return flags and HIDE_NON_SYSTEM_OVERLAY_WINDOWS != 0
    }

    @Test fun `Android 12 and later hide other apps' windows`() {
        application.grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
        assertEquals(true, hidesOverlays())
    }

    @Test fun `without the permission the page still unlocks`() {
        application.denyPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
        assertEquals(false, hidesOverlays())
    }

    @Config(sdk = [29])
    @Test fun `Android 10 unlocks as before`() {
        application.grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS)
        assertEquals(false, hidesOverlays())
    }

    private companion object {
        const val HIDE_NON_SYSTEM_OVERLAY_WINDOWS = 0x00080000
    }
}
