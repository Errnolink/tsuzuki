package dev.errnolink.tsuzuki.mangadex

import android.app.Application
import android.content.Context
import androidx.work.Configuration
import androidx.work.WorkManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tachiyomi.core.common.preference.AndroidPreferenceStore
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.util.concurrent.Executors

/** Android's own job queue, which writes jobs down here and runs none. */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [34])
class AutoTrackSignInTest {
    private val previous = Injekt
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @After
    fun tearDown() {
        Injekt = previous
    }

    /** Until now the job that was there stayed as it was: it knew nothing of the tracker, or slept for hours. */
    @Test
    fun `a sign-in starts the run that is there anew`() = runBlocking {
        Injekt = InjektScope(DefaultRegistrar())
        Injekt.addSingleton<PreferenceStore>(AndroidPreferenceStore(app, app.getSharedPreferences("sign_in", Context.MODE_PRIVATE)))
        if (!WorkManager.isInitialized()) {
            val background = Executors.newFixedThreadPool(2) { Thread(it).apply { isDaemon = true } }
            WorkManager.initialize(app, Configuration.Builder().setExecutor { }.setTaskExecutor(background).build())
        }
        suspend fun job() = AutoTrackBackfillJob.observe(app).first { it != null && !it.state.isFinished }!!.id
        AutoTrackBackfillJob.onSignIn(app, setOf("al"))
        val first = job()
        AutoTrackBackfillJob.onSignIn(app, setOf("mal"))
        // The queue is one thread, so an answer to this comes after the second request
        WorkManager.getInstance(app).pruneWork().result.get()
        assertNotEquals(first, job())
        assertEquals(1, WorkManager.getInstance(app).getWorkInfosForUniqueWork("tsuzuki_auto_track_backfill").get().count { !it.state.isFinished })
    }
}
