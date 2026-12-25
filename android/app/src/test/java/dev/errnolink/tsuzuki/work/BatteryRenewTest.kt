package dev.errnolink.tsuzuki.work

import android.app.Application
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.OneTimeWorkRequest
import androidx.work.PeriodicWorkRequest
import dev.errnolink.tsuzuki.mangadex.AutoTrackBackfillJob
import dev.errnolink.tsuzuki.mangadex.FollowsSyncJob
import dev.errnolink.tsuzuki.mangadex.TrackingSyncJob
import dev.errnolink.tsuzuki.preference.TsuzukiPreferences
import dev.errnolink.tsuzuki.update.AppUpdateCheckWorker
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.tachiyomi.data.backup.create.BackupCreateJob
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import exh.eh.EHentaiUpdateWorker
import exh.md.MangaDexPreferences
import exh.source.ExhPreferences
import kotlinx.coroutines.runBlocking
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
import tachiyomi.domain.backup.service.BackupPreferences
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class BatteryRenewTest {
    private lateinit var phone: WorkOnAPhone
    private val old = Constraints(requiresBatteryNotLow = true)

    @Before
    fun setUp() {
        phone = WorkOnAPhone()
    }

    @After
    fun tearDown() = phone.close()

    private fun periodic(name: String, worker: Class<out ListenableWorker>, hours: Long, flexMinutes: Long) {
        val request = PeriodicWorkRequest.Builder(worker, hours, TimeUnit.HOURS, flexMinutes, TimeUnit.MINUTES).setConstraints(old).build()
        phone.wm.enqueueUniquePeriodicWork(name, ExistingPeriodicWorkPolicy.KEEP, request).result.get()
    }

    @Test
    fun `work with the old rule keeps its place and its time and gets the new rule`() {
        val store = phone.store
        BackupPreferences(store).backupInterval().set(12)
        TsuzukiPreferences(store).smartUpdate().set(true)
        TrackPreferences(store).autoRefreshTrackingMetadata().set(true)
        MangaDexPreferences(store).followsSyncEnabled().set(true)
        ExhPreferences(store).exhAutoUpdateFrequency().set(24)
        periodic("BackupCreator", BackupCreateJob::class.java, 12, 10)
        periodic("LibraryUpdate-auto", LibraryUpdateJob::class.java, 6, 10)
        periodic("AppUpdateJob:daily", AppUpdateCheckWorker::class.java, 24, 60)
        periodic("EHBackgroundUpdater", EHentaiUpdateWorker::class.java, 24, 10)
        periodic("tsuzuki_follows_sync_periodic", FollowsSyncJob::class.java, 24, 24 * 60)
        periodic("tsuzuki_tracking_sync_periodic", TrackingSyncJob::class.java, 24, 24 * 60)
        fun once(name: String, worker: Class<out ListenableWorker>, delay: Long) = phone.wm.enqueueUniqueWork(
            name,
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequest.Builder(worker).setConstraints(old).setInitialDelay(delay, TimeUnit.HOURS).build(),
        ).result.get()
        once("tsuzuki_auto_track_backfill", AutoTrackBackfillJob::class.java, 0)
        once("LibraryUpdate-smart", LibraryUpdateJob::class.java, 3)
        val names = listOf(
            "BackupCreator", "LibraryUpdate-auto", "AppUpdateJob:daily", "EHBackgroundUpdater", "tsuzuki_follows_sync_periodic",
            "tsuzuki_tracking_sync_periodic", "tsuzuki_auto_track_backfill", "LibraryUpdate-smart",
        )
        val before = names.associateWith { phone.specs(it).single() }
        assertTrue(before.values.all { it.constraints.requiresBatteryNotLow() })

        phone.now += TimeUnit.HOURS.toMillis(1)
        runBlocking { BatteryRule.renewOldWork(phone.app) }

        for ((name, was) in before) {
            val spec = phone.specs(name).single()
            assertFalse(name, spec.constraints.requiresBatteryNotLow())
            assertTrue(name, BatteryRule.TAG in phone.wm.getWorkInfosForUniqueWork(name).get().single().tags)
            assertEquals(name, was.id, spec.id)
            assertEquals(name, was.calculateNextRunTime(), spec.calculateNextRunTime())
        }
        val generations = names.map { phone.specs(it).single().generation }
        runBlocking { BatteryRule.renewOldWork(phone.app) }
        assertEquals("a second start changes nothing", generations, names.map { phone.specs(it).single().generation })
        println("BatteryRenewTest: ${before.size} old jobs renewed, same ids, same times")
    }
}
