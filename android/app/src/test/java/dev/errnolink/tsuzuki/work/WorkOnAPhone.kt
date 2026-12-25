package dev.errnolink.tsuzuki.work

import android.app.Application
import android.app.Service
import android.content.Intent
import android.os.BatteryManager
import android.os.Looper
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkerParameters
import androidx.work.impl.StartStopToken
import androidx.work.impl.WorkLauncherImpl
import androidx.work.impl.WorkManagerImpl
import androidx.work.impl.close
import androidx.work.impl.constraints.controllers.BatteryNotLowController
import androidx.work.impl.model.WorkSpec
import androidx.work.impl.model.WorkSpecDao
import androidx.work.impl.model.generationalId
import dev.errnolink.tsuzuki.extension.MutableTestPreferenceStore
import dev.errnolink.tsuzuki.preference.TsuzukiPreferences
import dev.errnolink.tsuzuki.update.UpdatePreferences
import eu.kanade.domain.track.service.TrackPreferences
import exh.source.ExhPreferences
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkClass
import io.mockk.unmockkAll
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.backup.service.BackupPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektRegistrar
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** The real WorkManager with its real foreground service. Only Android's own side is played here: the battery and who may start. */
internal class WorkOnAPhone {
    val app: Application = RuntimeEnvironment.getApplication()
    private val previous = Injekt
    private val mocks = ConcurrentHashMap<Class<*>, Any>()
    private var service: ServiceController<out Service>? = null

    @Volatile
    var now = System.currentTimeMillis()
    val store = MutableTestPreferenceStore()
    val wm: WorkManagerImpl
    private var plugged = false

    // By name: their supertypes (Room, LifecycleService) are not on the test compile classpath
    private val foregroundService = Class.forName("androidx.work.impl.foreground.SystemForegroundService").asSubclass(Service::class.java)
    private val dao by lazy {
        val database = WorkManagerImpl::class.java.getMethod("getWorkDatabase").invoke(wm)!!
        database.javaClass.getMethod("workSpecDao").invoke(database) as WorkSpecDao
    }
    private var level = 100
    var starts = 0

    init {
        val base = DefaultRegistrar()
        Injekt = InjektScope(
            object : InjektRegistrar by base {
                @Suppress("UNCHECKED_CAST")
                override fun <R : Any> getInstance(forType: Type): R = try {
                    base.getInstance(forType)
                } catch (_: Exception) {
                    val raw = ((forType as? ParameterizedType)?.rawType ?: forType) as Class<*>
                    mocks.getOrPut(raw) { mockkClass(raw.kotlin, relaxed = true) } as R
                }
            },
        )
        Injekt.addSingleton<Application>(app)
        Injekt.addSingleton<PreferenceStore>(store)
        Injekt.addSingleton(BackupPreferences(store))
        Injekt.addSingleton(LibraryPreferences(store))
        Injekt.addSingleton(TsuzukiPreferences(store))
        Injekt.addSingleton(UpdatePreferences(store))
        Injekt.addSingleton(TrackPreferences(store))
        Injekt.addSingleton(ExhPreferences(store))
        battery(100, plugged = false)
        wm = WorkManagerImpl(app, Configuration.Builder().setClock { now }.build())
        WorkManagerImpl.setDelegate(wm)
    }

    fun close() {
        service?.destroy()
        idle(200)
        WorkManagerImpl.setDelegate(null)
        wm.close()
        Injekt = previous
        unmockkAll()
    }

    @Suppress("DEPRECATION")
    fun battery(level: Int, plugged: Boolean) {
        this.level = level
        this.plugged = plugged
        app.sendStickyBroadcast(
            Intent(Intent.ACTION_BATTERY_CHANGED)
                .putExtra(BatteryManager.EXTRA_LEVEL, level)
                .putExtra(BatteryManager.EXTRA_SCALE, 100)
                .putExtra(BatteryManager.EXTRA_PLUGGED, if (plugged) BatteryManager.BATTERY_PLUGGED_AC else 0)
                .putExtra(
                    BatteryManager.EXTRA_STATUS,
                    if (plugged) BatteryManager.BATTERY_STATUS_CHARGING else BatteryManager.BATTERY_STATUS_DISCHARGING,
                ),
        )
    }

    /** BatteryService: a phone on the charger is never low, whatever its level. */
    fun androidStarts(spec: WorkSpec) = !spec.constraints.requiresBatteryNotLow() || plugged || level > 15

    fun workManagerStops(spec: WorkSpec) = BatteryNotLowController(wm.trackers.batteryNotLowTracker).isCurrentlyConstrained(spec)

    fun spec(id: String): WorkSpec = offMain { dao.getWorkSpec(id)!! }

    fun specs(name: String) = wm.getWorkInfosForUniqueWork(name).get().filter { !it.state.isFinished }.map { spec(it.id.toString()) }

    private fun <T> offMain(block: () -> T): T {
        var result: Result<T>? = null
        kotlin.concurrent.thread { result = runCatching { block() } }.join()
        return result!!.getOrThrow()
    }

    /** Lets JobScheduler start [id] as soon as it is due, for [millis], as often as WorkManager asks for it. */
    fun run(id: String, millis: Long) {
        val launcher = WorkLauncherImpl(wm.processor, wm.workTaskExecutor)
        val end = System.nanoTime() + millis * 1_000_000
        while (System.nanoTime() < end) {
            val spec = spec(id)
            if (spec.state == WorkInfo.State.ENQUEUED && spec.calculateNextRunTime() <= now && androidStarts(spec) &&
                !wm.processor.isEnqueued(id)
            ) {
                starts++
                launcher.startWork(StartStopToken(spec.generationalId()))
            }
            idle(20)
        }
    }

    private fun idle(millis: Long) {
        val end = System.nanoTime() + millis * 1_000_000
        do {
            shadowOf(Looper.getMainLooper()).idle()
            while (true) {
                val intent = shadowOf(app).nextStartedService ?: break
                if (intent.component?.className != foregroundService.name) continue
                val running = service ?: Robolectric.buildService(foregroundService).create().also { service = it }
                running.get().onStartCommand(intent, 0, 1)
            }
            Thread.sleep(5)
        } while (System.nanoTime() < end)
    }

    fun params(id: String): WorkerParameters {
        val info = wm.getWorkInfoById(UUID.fromString(id)).get()!!
        val spec = spec(id)
        return mockk(relaxed = true) {
            every { getId() } returns info.id
            every { tags } returns info.tags
            every { inputData } returns spec.input
        }
    }
}
