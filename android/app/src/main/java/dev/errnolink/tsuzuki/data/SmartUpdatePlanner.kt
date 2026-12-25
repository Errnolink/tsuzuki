package dev.errnolink.tsuzuki.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkerParameters
import dev.errnolink.tsuzuki.preference.TsuzukiPreferences
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import mihon.core.migration.Migrator
import tachiyomi.domain.library.service.LibraryPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.TimeUnit

/** Separate unique work: a completing network worker never replaces itself. */
class SmartUpdatePlanner(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        Migrator.await()
        Injekt.get<SmartUpdateDates>().refresh()
        val settings = Injekt.get<TsuzukiPreferences>()
        val wm = applicationContext.workManager
        val name = LibraryUpdateJob.WORK_NAME_SMART
        val pending = wm.getWorkInfosForUniqueWork(name).await().firstOrNull { !it.state.isFinished }
        if (pending?.state == WorkInfo.State.RUNNING) return Result.retry()
        if (!settings.smartUpdate().get()) return Result.success()
        val now = System.currentTimeMillis()
        val delay = LibraryUpdateJob.smartDelay(applicationContext, now)
        if (delay == null || !settings.smartUpdate().get()) {
            wm.cancelUniqueWork(name).result.await()
            settings.nextSmartCheck().set(0L)
            return Result.success()
        }
        // A repair wake or a library notification must not keep pushing a near-due job back.
        val existing = settings.nextSmartCheck().get()
        if (pending != null && existing > 0 && existing <= now + delay + 15 * 60_000L) {
            return Result.success()
        }
        wm.enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, LibraryUpdateJob.smartRequest(delay)).result.await()
        settings.nextSmartCheck().set(now + delay)
        return Result.success()
    }

    class Receiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (Injekt.get<TsuzukiPreferences>().smartUpdate().get()) LibraryUpdateJob.setupTask(context)
        }
    }

    companion object {
        fun request(context: Context) {
            if (!Injekt.get<TsuzukiPreferences>().smartUpdate().get() && Injekt.get<SmartUpdateDates>().areCurrent()) return
            val work = OneTimeWorkRequestBuilder<SmartUpdatePlanner>()
                .setInitialDelay(5, TimeUnit.SECONDS)
                .build()
            context.workManager.enqueueUniqueWork("LibraryUpdate-plan", ExistingWorkPolicy.REPLACE, work)
        }

        @OptIn(FlowPreview::class)
        fun observe(context: Context, scope: CoroutineScope) {
            val prefs = Injekt.get<LibraryPreferences>()
            scope.launch(Dispatchers.IO) {
                // A worker also starts the application. Initial values must not enqueue another
                // planner on every cold start. Library changes wait for the periodic plan: watching
                // the whole library would read it again after every chapter for as long as the app runs.
                merge(
                    prefs.updateCategories().changes().drop(1),
                    prefs.updateCategoriesExclude().changes().drop(1),
                    prefs.autoUpdateMangaRestrictions().changes().drop(1),
                ).debounce(2_000).collect { request(context) }
            }
        }
    }
}
