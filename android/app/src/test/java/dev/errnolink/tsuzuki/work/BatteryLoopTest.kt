package dev.errnolink.tsuzuki.work

import android.app.Application
import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkerParameters
import androidx.work.impl.constraints.ConstraintListener
import dev.errnolink.tsuzuki.mangadex.AutoTrackBackfillJob
import dev.errnolink.tsuzuki.mangadex.FollowsSyncJob
import dev.errnolink.tsuzuki.mangadex.TrackingSyncJob
import dev.errnolink.tsuzuki.update.AppUpdateJob
import eu.kanade.tachiyomi.data.backup.create.BackupCreateJob
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import exh.eh.EHentaiUpdateWorker
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tachiyomi.domain.storage.service.StorageManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class BatteryLoopTest {
    private lateinit var phone: WorkOnAPhone
    private val backups = AtomicInteger()

    @Before
    fun setUp() {
        phone = WorkOnAPhone()
        Injekt.addSingleton<StorageManager>(
            mockk { every { getAutomaticBackupsDirectory() } returns mockk { every { uri } returns android.net.Uri.parse("file:///backups") } },
        )
        mockkConstructor(BackupCreator::class)
        coEvery { anyConstructed<BackupCreator>().backup(any(), any()) } answers {
            backups.incrementAndGet()
            "file:///backups/done"
        }
    }

    @After
    fun tearDown() = phone.close()

    private fun dueBackup(): String {
        BackupCreateJob.setupTask(phone.app, 24)
        // Asking for it also waits until it is in
        val id = phone.specs("BackupCreator").single().id
        phone.now += TimeUnit.HOURS.toMillis(24)
        return id
    }

    @Test
    fun `a backup on a phone that charges at 10 percent starts once and gets through`() {
        val id = dueBackup()
        phone.battery(10, plugged = true)

        phone.run(id, 4_000)

        println("BatteryLoopTest charging at 10 %: ${phone.starts} starts, ${backups.get()} backups in 4 s")
        assertEquals("starts", 1, phone.starts)
        assertEquals("backups", 1, backups.get())
        assertTrue("next one in a day", phone.spec(id).calculateNextRunTime() >= phone.now + TimeUnit.HOURS.toMillis(23))
    }

    @Test
    fun `a process that started at 10 percent runs the backup once at 40 percent`() {
        phone.battery(10, plugged = true)
        val id = dueBackup()
        // Another job waits under WorkManager's battery rule, so its tracker read "low" and asks no more until BATTERY_OKAY
        phone.wm.trackers.batteryNotLowTracker.addListener(object : ConstraintListener<Boolean> { override fun onConstraintChanged(newValue: Boolean) = Unit })
        phone.battery(40, plugged = true)

        phone.run(id, 4_000)

        println("BatteryLoopTest started at 10 %, now 40 %: ${phone.starts} starts, ${backups.get()} backups in 4 s")
        assertEquals("starts", 1, phone.starts)
        assertEquals("backups", 1, backups.get())
        assertEquals("a success clears the attempts", 0, phone.spec(id).runAttemptCount)
    }

    @Test
    fun `a backup held back by a low battery tries again by itself, later`() {
        val id = dueBackup()
        phone.battery(10, plugged = false)

        // Whoever starts it, and WorkManager's own scheduler does not ask Android
        val answer = answer(BackupCreateJob(phone.app, phone.params(id)))
        assertEquals(ListenableWorker.Result.retry(), answer)

        phone.run(id, 1_500)
        val wait = phone.spec(id).calculateNextRunTime() - phone.now
        println("BatteryLoopTest 10 %, not charging: ${phone.starts} starts, ${backups.get()} backups, next in ${wait / 60_000} min")
        assertEquals("starts", 1, phone.starts)
        assertEquals("backups", 0, backups.get())
        assertEquals(TimeUnit.MINUTES.toMillis(10), wait)

        phone.battery(10, plugged = true)
        phone.now += TimeUnit.MINUTES.toMillis(10)
        phone.run(id, 3_000)
        assertEquals("backups on the charger", 1, backups.get())
        assertEquals(WorkInfo.State.ENQUEUED, phone.spec(id).state)
        assertEquals(0, phone.spec(id).runAttemptCount)
    }

    private val jobs: Map<String, Pair<String, (Context, WorkerParameters) -> CoroutineWorker>> = mapOf(
        "BackupCreator" to ("backup" to ::BackupCreateJob),
        "LibraryUpdate-auto" to ("library" to ::LibraryUpdateJob),
        "smart" to ("smart library" to ::LibraryUpdateJob),
        "AppUpdateJob:daily" to ("app update" to { c, p -> dev.errnolink.tsuzuki.update.AppUpdateCheckWorker(c, p) }),
        "EHBackgroundUpdater" to ("galleries" to ::EHentaiUpdateWorker),
        "tsuzuki_follows_sync_periodic" to ("follows" to ::FollowsSyncJob),
        "tsuzuki_tracking_sync_periodic" to ("tracking" to ::TrackingSyncJob),
        "tsuzuki_auto_track_backfill" to ("auto track" to ::AutoTrackBackfillJob),
    )

    private fun scheduleAll() {
        val app = phone.app
        BackupCreateJob.setupTask(app, 24)
        LibraryUpdateJob.setupTask(app, 24)
        phone.wm.enqueueUniqueWork("smart", androidx.work.ExistingWorkPolicy.KEEP, LibraryUpdateJob.smartRequest(0))
        AppUpdateJob.setupDailyTask(app)
        EHentaiUpdateWorker.scheduleBackground(app, 24)
        FollowsSyncJob.schedulePeriodic(app, true)
        TrackingSyncJob.schedulePeriodic(app, true)
        AutoTrackBackfillJob.onSignIn(app, setOf("al"))
    }

    @Test
    fun `Android and WorkManager agree about every job`() {
        scheduleAll()
        val loops = mutableListOf<String>()
        for ((level, plugged) in listOf(10 to true, 15 to true, 10 to false, 80 to true, 80 to false)) {
            phone.battery(level, plugged)
            jobs.forEach { (name, job) ->
                val spec = phone.specs(name).single()
                if (phone.androidStarts(spec) && phone.workManagerStops(spec)) loops += "${job.first} at $level %, plugged $plugged"
            }
        }
        println("BatteryLoopTest every job: ${jobs.size} jobs, ${loops.size} loops")
        assertEquals(emptyList<String>(), loops)
    }

    @Test
    fun `every job is held back on a low battery that does not charge`() {
        scheduleAll()
        phone.battery(10, plugged = false)
        val ran = jobs.mapNotNull { (name, job) ->
            val worker = job.second(phone.app, phone.params(phone.specs(name).single().id))
            job.first.takeIf { answer(worker) != ListenableWorker.Result.retry() }
        }
        println("BatteryLoopTest low battery: ${jobs.size - ran.size} of ${jobs.size} jobs held back")
        assertEquals(emptyList<String>(), ran)
    }

    @Test
    fun `what the reader starts by hand is not held back`() {
        phone.battery(10, plugged = false)
        val app = phone.app
        BackupCreateJob.startNow(app, android.net.Uri.parse("file:///x"), eu.kanade.tachiyomi.data.backup.create.BackupOptions())
        FollowsSyncJob.startNow(app, FollowsSyncJob.DIRECTION_PULL)
        TrackingSyncJob.start(app)
        runBlocking { LibraryUpdateJob.startNow(app) }
        for (name in listOf("BackupCreator:manual", "tsuzuki_follows_sync", "tsuzuki_tracking_sync", "LibraryUpdate-manual")) {
            val info = phone.wm.getWorkInfosForUniqueWork(name).get().single()
            assertFalse(name, "hold_on_low_battery" in info.tags || info.constraints.requiresBatteryNotLow())
        }
    }

    /** Null when the job went to work. */
    private fun answer(worker: CoroutineWorker) = runBlocking {
        runCatching { withTimeoutOrNull(1_500) { worker.doWork() } }.getOrNull()
    }
}
