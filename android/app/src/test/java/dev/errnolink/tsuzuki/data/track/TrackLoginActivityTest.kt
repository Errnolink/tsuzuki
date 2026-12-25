package dev.errnolink.tsuzuki.data.track

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Looper
import dev.errnolink.tsuzuki.polish.RenderApplication
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.setting.track.TrackLoginActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowToast

/** The page the browser opens: it says what went wrong, goes back to the app that is open, and closes itself. */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = RenderApplication::class, sdk = [35])
class TrackLoginActivityTest {
    @Test
    fun `a cancelled sign-in goes back to the open app`() {
        // The spinner never ends, so its frames would keep the main thread busy for good.
        ShadowChoreographer.setPaused(true)
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("tsuzuki://shikimori-auth?error=access_denied&state=x"))
        val activity = Robolectric.buildActivity(TrackLoginActivity::class.java, intent).setup().get()
        val end = System.currentTimeMillis() + 10_000
        while (!activity.isFinishing && System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue(activity.isFinishing)
        assertEquals("Sign-in was cancelled or authorization was denied.", ShadowToast.getTextOfLatestToast())
        val next = shadowOf(activity).nextStartedActivity
        assertEquals(MainActivity::class.java.name, next.component!!.className)
        val flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        assertEquals(flags, next.flags and flags)
    }

    /** Off in a test build, so it is asked for with the parts that are off. */
    @Test
    fun `MangaBaka's callback arrives here`() {
        val app = RuntimeEnvironment.getApplication()
        val callback = Intent(Intent.ACTION_VIEW, Uri.parse("tsuzuki://mangabaka-auth?code=x&state=y&iss=https%3A%2F%2Fmangabaka.org%2Fauth"))
            .addCategory(Intent.CATEGORY_BROWSABLE).setPackage(app.packageName)
        val takers = app.packageManager.queryIntentActivities(callback, PackageManager.MATCH_DISABLED_COMPONENTS)
        assertEquals(listOf(TrackLoginActivity::class.java.name), takers.map { it.activityInfo.name })
    }
}
