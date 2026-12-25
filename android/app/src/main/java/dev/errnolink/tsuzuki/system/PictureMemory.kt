package dev.errnolink.tsuzuki.system

import android.app.Application
import android.app.MemoryBudgetManager
import android.os.Build
import android.os.HandlerThread
import android.os.Process
import androidx.annotation.RequiresApi
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import dev.errnolink.tsuzuki.perf.PerfTimelineTracer
import dev.errnolink.tsuzuki.reader.engine.decode.ReaderPageSplitFetcher
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

/**
 * Gives back pictures that can be read again from the disk. What is on the screen is held by the screen itself and
 * never goes, nor does the reader's place, which is no picture.
 *
 * Everyone: when the app leaves the screen. Android 17 QPR2 and later: also whenever the system says that the app holds
 * more than its budget. Coil itself lets go of everything once Android counts the app as cached.
 */
class PictureMemory internal constructor(
    private val pictures: () -> MemoryCache?,
    private val slices: Slices,
    private val inBackground: () -> Boolean,
) : DefaultLifecycleObserver {

    /** The reader's own caches of long strips. */
    internal interface Slices {
        fun clear()
        fun keepNewest()
    }

    override fun onStop(owner: LifecycleOwner) {
        slices.clear()
        // A quarter keeps the page and its neighbours for a quick look at another app.
        pictures()?.let { it.trimToSize((it.initialMaxSize * BACKGROUND_SHARE).toLong()) }
    }

    /** Comes up to once a second for as long as the app is over its budget, so every call lets go of a little more. */
    internal fun onOverBudget() {
        val cache = pictures()
        if (inBackground()) {
            slices.clear()
            cache?.trimToSize(0)
        } else {
            slices.keepNewest()
            cache?.let { it.trimToSize(maxOf(it.size / 2, (it.initialMaxSize * BACKGROUND_SHARE).toLong())) }
        }
    }

    companion object {
        /** How much of its room the picture cache may fill while the app is not on the screen. */
        const val BACKGROUND_SHARE = 0.25

        /** Android 17 QPR2. The full version exists only from Android 16 on, so it is not read before. */
        internal fun hasMemoryWarning(sdk: Int = Build.VERSION.SDK_INT, full: () -> Int = { Build.VERSION.SDK_INT_FULL }): Boolean =
            sdk >= Build.VERSION_CODES.BAKLAVA && full() >= Build.VERSION_CODES_FULL.CINNAMON_BUN_2

        fun start(app: Application) {
            val process = ProcessLifecycleOwner.get().lifecycle
            val memory = PictureMemory(
                pictures = { SingletonImageLoader.get(app).memoryCache },
                slices = object : Slices {
                    override fun clear() = ReaderPageSplitFetcher.clearCache()
                    override fun keepNewest() = ReaderPageSplitFetcher.keepNewest()
                },
                inBackground = { !process.currentState.isAtLeast(Lifecycle.State.STARTED) },
            )
            process.addObserver(memory)
            if (hasMemoryWarning()) listen(app, memory)
        }

        @RequiresApi(Build.VERSION_CODES_FULL.CINNAMON_BUN_2)
        private fun listen(app: Application, memory: PictureMemory) {
            val manager = app.getSystemService(MemoryBudgetManager::class.java) ?: return
            try {
                val thread = HandlerThread("MemoryWarning", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
                // A budget is set for the app or for one of its processes, and each has its own warning.
                manager.registerPackageOverBudgetListener(thread.looper) { memory.onOverBudget() }
                manager.registerProcessOverBudgetListener(thread.looper) { memory.onOverBudget() }
                val limited = listOf(manager.packageBudgetBytes, manager.processBudgetBytes).any { it != MemoryBudgetManager.LIMIT_IS_DISABLED }
                PerfTimelineTracer.markStage("Memory warning", if (limited) "on" else "on, no budget is set")
            } catch (e: RuntimeException) {
                logcat(LogPriority.WARN, e) { "No memory warning from the system" }
            }
        }
    }
}
