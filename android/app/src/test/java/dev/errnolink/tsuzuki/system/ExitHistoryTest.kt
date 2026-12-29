package dev.errnolink.tsuzuki.system

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.app.Application
import android.app.ApplicationExitInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder
import tachiyomi.core.common.preference.AndroidPreferenceStore
import tachiyomi.core.common.preference.Preference

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class ExitHistoryTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val store = AndroidPreferenceStore(app)
    private val history = ExitHistory(app, store)

    private fun end(time: Long, reason: Int, onScreen: Boolean = true, description: String? = null, process: String = app.packageName) {
        shadowOf(app.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(
            ApplicationExitInfoBuilder.newBuilder()
                .setProcessName(process)
                .setTimestamp(time)
                .setReason(reason)
                .setDescription(description)
                .setImportance(if (onScreen) RunningAppProcessInfo.IMPORTANCE_FOREGROUND else RunningAppProcessInfo.IMPORTANCE_CACHED)
                .build(),
        )
    }

    @Test fun `crash, freeze and memory are kept, the newest first`() {
        end(1000, ApplicationExitInfo.REASON_CRASH)
        end(2000, ApplicationExitInfo.REASON_ANR)
        end(3000, ApplicationExitInfo.REASON_LOW_MEMORY, onScreen = false)
        end(4000, ApplicationExitInfo.REASON_CRASH_NATIVE)
        end(5000, ApplicationExitInfo.REASON_SIGNALED)
        history.record()
        assertEquals(
            listOf(
                AppExit(5000, ExitKind.System, true),
                AppExit(4000, ExitKind.Crash, true),
                AppExit(3000, ExitKind.Memory, false),
                AppExit(2000, ExitKind.Frozen, true),
                AppExit(1000, ExitKind.Crash, true),
            ),
            history.list(),
        )
    }

    @Test fun `an end that somebody asked for is not a fault`() {
        listOf(
            ApplicationExitInfo.REASON_EXIT_SELF,
            ApplicationExitInfo.REASON_USER_REQUESTED,
            ApplicationExitInfo.REASON_USER_STOPPED,
            ApplicationExitInfo.REASON_PACKAGE_UPDATED,
            ApplicationExitInfo.REASON_PERMISSION_CHANGE,
            ApplicationExitInfo.REASON_OTHER,
        ).forEachIndexed { index, reason -> end(index + 1L, reason) }
        end(100, ApplicationExitInfo.REASON_CRASH, process = "${app.packageName}:other")
        history.record()
        assertEquals(emptyList<AppExit>(), history.list())
        assertNull(history.report())
    }

    @Test fun `the memory limit of Android 17 counts as memory, by reason and by text`() {
        assertEquals(ExitKind.Memory, exitKind(17, null))
        assertEquals(ExitKind.Memory, exitKind(ApplicationExitInfo.REASON_OTHER, "MemoryLimiter:AnonSwap 512MB"))
        assertNull(exitKind(ApplicationExitInfo.REASON_OTHER, "something else"))
    }

    @Test fun `the system's text never gets into the list or the log`() {
        end(1000, ApplicationExitInfo.REASON_CRASH, description = "https://manga.example/secret-title reader@example.org")
        history.record()
        val kept = store.getString(Preference.appStateKey("exit_history"), "").get() + history.report()
        assertTrue("crash" in history.report()!!)
        listOf("http", "secret", "example").forEach { assertFalse(it, it in kept) }
        assertTrue("Backup and sync leave app state out", Preference.isAppState(Preference.appStateKey("exit_history")))
    }

    @Test fun `sharing a freeze includes only main stack frames and never saves the trace`() {
        val dump = """
            Cmd line: secret@example.org
            "main" prio=5 tid=1 Waiting
              | group="main" sCount=1
              native: #00 pc 0x00001234 /data/user/0/private/file
              at java.lang.Object.wait(Native method)
              - waiting on <0x123> (a java.lang.Object)
              at dev.example.Library.load(Library.kt:42)
              at dev.example.Library.bad(/storage/private/file:22)
              at dev.example.Library.run(SourceFile:5) https://private.invalid/
              "worker" prio=5 tid=7
              at dev.example.Secondary.read(Secondary.kt:3)
        """.trimIndent()
        val info = ApplicationExitInfoBuilder.newBuilder().setProcessName(app.packageName)
            .setReason(ApplicationExitInfo.REASON_ANR).setTimestamp(1234)
            .setTraceInputStream(dump.byteInputStream()).build()
        shadowOf(app.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(info)
        history.record()
        val shared = history.report()!!
        assertTrue(shared, "at java.lang.Object.wait(Native method)" in shared)
        assertTrue(shared, "at dev.example.Library.load(Library.kt:42)" in shared)
        listOf("secret", "private", "waiting on", "Secondary", "worker", "Library.bad").forEach { assertFalse(it, it in shared) }
        assertFalse("Library.load" in store.getString(Preference.appStateKey("exit_history"), "").get())
    }

    @Test fun `a multi-process dump keeps only this process even without a final newline`() {
        val dump = """
            ----- pid 1 at 12:00 -----
            "main" prio=5 tid=1
              at other.Process.run(SourceFile:1)
            ----- pid 2 at 12:00 -----
            "main" prio=5 tid=1
              at dev.example.Library.load(SourceFile:2)
        """.trimIndent()
        assertEquals("at dev.example.Library.load(SourceFile:2)", mainThreadStack(dump.byteInputStream(), 2))
    }

    @Test fun `a missing trace or another process cannot replace this apps main thread`() {
        end(5, ApplicationExitInfo.REASON_ANR)
        val manager = shadowOf(app.getSystemService(ActivityManager::class.java))
        listOf(app.packageName to ApplicationExitInfo.REASON_CRASH, "${app.packageName}:other" to ApplicationExitInfo.REASON_ANR)
            .forEachIndexed { index, (process, reason) ->
                manager.addApplicationExitInfo(
                    ApplicationExitInfoBuilder.newBuilder().setProcessName(process).setReason(reason)
                        .setTimestamp(6L + index)
                        .setTraceInputStream("\"main\" prio=5 tid=1\n  at other.Process.method(SourceFile:6)".byteInputStream())
                        .build(),
                )
            }
        history.record()
        val shared = history.report()!!
        assertTrue("frozen" in shared)
        assertFalse("other.Process" in shared)
    }

    @Test fun `every start records once, and what the system has forgotten stays`() {
        end(1000, ApplicationExitInfo.REASON_CRASH)
        repeat(3) { history.record() }
        assertEquals(1, history.list().size)
        val later = ExitHistory(app, store)
        end(2000, ApplicationExitInfo.REASON_ANR)
        later.record()
        assertEquals(listOf(2000L, 1000L), later.list().map { it.time })
    }

    @Test fun `ten at most, and everyday memory kills make room first`() {
        val crash = AppExit(1, ExitKind.Crash, true)
        val kills = (2L..40L).map { AppExit(it, ExitKind.Memory, false) }
        val kept = ExitHistory.shorten(kills + crash)
        assertEquals(ExitHistory.MAX, kept.size)
        assertEquals(crash, kept.last())
        assertEquals((40L downTo 32L).toList(), kept.dropLast(1).map { it.time })
        val crashes = (1L..40L).map { AppExit(it, ExitKind.Crash, true) }
        assertEquals((40L downTo 31L).toList(), ExitHistory.shorten(crashes).map { it.time })
        assertEquals("Adding the same again changes nothing", kept, ExitHistory.shorten(kept + kills))
    }

    @Test fun `a damaged list is an empty one`() {
        store.getString(Preference.appStateKey("exit_history"), "").set("[{\"time\":")
        assertEquals(emptyList<AppExit>(), history.list())
        end(1000, ApplicationExitInfo.REASON_CRASH)
        history.record()
        assertEquals(1, history.list().size)
    }

    @Config(sdk = [29])
    @Test fun `Android 10 has no record and asks for none`() {
        assertFalse(ExitHistory.isSupported)
        history.record()
        assertEquals(emptyList<AppExit>(), history.list())
    }
}
