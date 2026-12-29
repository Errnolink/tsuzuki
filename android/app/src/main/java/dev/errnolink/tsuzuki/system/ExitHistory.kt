package dev.errnolink.tsuzuki.system

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.text.format.DateUtils
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import dev.icerock.moko.resources.StringResource
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import logcat.LogPriority
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import java.io.IOException
import java.time.Instant

/** Why the app ended when nobody closed it. Only these words are kept, never the system's own text about it. */
@Serializable
enum class ExitKind(val label: StringResource) {
    Crash(MR.strings.tsuzuki_exit_crash),
    Frozen(MR.strings.tsuzuki_exit_frozen),
    Memory(MR.strings.tsuzuki_exit_memory),
    System(MR.strings.tsuzuki_exit_system),
}

@Serializable
data class AppExit(val time: Long, val kind: ExitKind, val onScreen: Boolean) {
    /** Android does this every day to make room. It is worth knowing, but must not push a crash off the list. */
    val everyday get() = kind == ExitKind.Memory && !onScreen
}

/**
 * The last times the app ended by itself, from the record that Android 11 and later keep. The system forgets its record
 * after a few entries and counts every ordinary close, so the ones that matter are copied into a short list of our own.
 * It is app state: backup and sync leave it out.
 */
class ExitHistory(private val context: Context, store: PreferenceStore) {
    private val stored = store.getString(Preference.appStateKey("exit_history"), "")

    /** The newest first. */
    fun list(): List<AppExit> = stored.get().ifEmpty { null }
        ?.let { runCatching { Json.decodeFromString<List<AppExit>>(it) }.getOrNull() }
        .orEmpty()

    /** Copies what ended since the last start. */
    fun record() {
        if (!isSupported) return
        try {
            val known = list()
            val now = shorten(known + systemExits())
            if (now != known) stored.set(Json.encodeToString(now))
        } catch (e: RuntimeException) {
            logcat(LogPriority.WARN, e) { "The system's record of ended processes cannot be read" }
        }
    }

    /** For the shared crash log, null when there is nothing to tell. */
    fun report(): String? {
        val exits = list().ifEmpty { return null }
        val traces = if (isSupported && exits.any { it.kind == ExitKind.Frozen }) mainStacks(exits) else emptyMap()
        return exits.joinToString("\n", "The app ended by itself:\n") {
            val summary = "- ${Instant.ofEpochMilli(it.time)} ${it.kind.name.lowercase()}, ${if (it.onScreen) "on screen" else "in the background"}"
            traces[it.time]?.let { stack -> "$summary\nMain thread:\n$stack" } ?: summary
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun mainStacks(exits: List<AppExit>): Map<Long, String> {
        val records = try {
            processExits()
        } catch (_: RuntimeException) {
            return emptyMap()
        }
        return buildMap {
            for (record in records) {
                if (record.reason != ApplicationExitInfo.REASON_ANR ||
                    exits.none { it.kind == ExitKind.Frozen && it.time == record.timestamp }
                ) continue
                val stack = try {
                    record.traceInputStream?.use { mainThreadStack(it, record.pid) }
                } catch (_: IOException) {
                    null
                } catch (_: RuntimeException) {
                    null
                }
                if (stack != null) put(record.timestamp, stack)
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun processExits(): List<ApplicationExitInfo> =
        context.getSystemService(ActivityManager::class.java)
            .getHistoricalProcessExitReasons(context.packageName, 0, 0)
            .filter { it.processName == context.packageName }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun systemExits(): List<AppExit> = processExits().mapNotNull { exit ->
        val kind = exitKind(exit.reason, exit.description) ?: return@mapNotNull null
        AppExit(exit.timestamp, kind, onScreen = exit.importance == RunningAppProcessInfo.IMPORTANCE_FOREGROUND)
    }

    companion object {
        const val MAX = 10

        /** Below Android 11 there is no such record, and nothing about it is shown. */
        @get:ChecksSdkIntAtLeast(api = Build.VERSION_CODES.R)
        val isSupported get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

        /** At most [MAX], each once, the newest first. Room is made by the oldest everyday entry, then by the oldest. */
        internal fun shorten(exits: List<AppExit>): List<AppExit> {
            val kept = exits.distinctBy { it.time }.sortedByDescending { it.time }.toMutableList()
            while (kept.size > MAX) kept.removeAt(kept.indexOfLast { it.everyday }.takeIf { it >= 0 } ?: kept.lastIndex)
            return kept
        }
    }
}

/** Null for an end that somebody asked for: a swipe, a stop in the system settings, an update. */
@RequiresApi(Build.VERSION_CODES.R)
internal fun exitKind(reason: Int, description: String?): ExitKind? = when (reason) {
    ApplicationExitInfo.REASON_CRASH,
    ApplicationExitInfo.REASON_CRASH_NATIVE,
    ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
    -> ExitKind.Crash
    ApplicationExitInfo.REASON_ANR -> ExitKind.Frozen
    ApplicationExitInfo.REASON_LOW_MEMORY, REASON_MEMORY_LIMITER -> ExitKind.Memory
    // Android 17 before QPR2 has no reason of its own for its memory limit and names it only in the text.
    ApplicationExitInfo.REASON_OTHER -> ExitKind.Memory.takeIf { description?.contains("MemoryLimiter") == true }
    // A device that does not report memory kills reports them as a signal too, so the cause stays open.
    ApplicationExitInfo.REASON_SIGNALED, ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> ExitKind.System
    else -> null
}

/** ApplicationExitInfo.REASON_MEMORY_LIMITER, new in Android 17 QPR2. */
private const val REASON_MEMORY_LIMITER = 17

fun AppExit.timeText(context: Context): String =
    DateUtils.formatDateTime(context, time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)
