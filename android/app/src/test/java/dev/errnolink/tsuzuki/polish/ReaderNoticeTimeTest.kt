package dev.errnolink.tsuzuki.polish

import android.view.accessibility.AccessibilityManager
import dev.icerock.moko.resources.StringResource
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** How long a notice of the reader stays, on the real screen and by the setting of the system. */
class ReaderNoticeTimeTest : RenderScenes() {
    private val preferences get() = Injekt.get<ReaderPreferences>()

    /** Settings, Accessibility, "Time to take action". 0 is the system's "Default". */
    private fun timeToTakeAction(millis: Int) {
        ReflectionHelpers.setField(app.getSystemService(AccessibilityManager::class.java), "mNonInteractiveUiTimeout", millis)
    }

    private fun Window.say(text: StringResource) {
        ReflectionHelpers.callInstanceMethod<Unit>(
            activity as ReaderActivity,
            "showReaderNotice",
            ClassParameter.from(StringResource::class.java, text),
        )
    }

    private fun Window.sees(text: String) = words { it == text }.any { it.alpha > 0.02f }

    /** For how long the notice is on screen, in milliseconds. A wait goes by the wall clock and not by the clock of the test. */
    private fun Window.timeOf(text: String): Long {
        await("notice $text") { sees(text) }
        val since = System.nanoTime()
        await("end of the notice $text", seconds = 20) { !sees(text) }
        return (System.nanoTime() - since) / 1_000_000
    }

    private fun Window.watch(millis: Long) {
        val end = System.nanoTime() + millis * 1_000_000
        while (System.nanoTime() < end) settle(1)
    }

    @After
    fun reset() {
        timeToTakeAction(0)
        preferences.defaultReadingMode().delete()
        Window.configure(Look.Light)
    }

    private fun open(): Window {
        Window.configure(Look.Light)
        preferences.defaultReadingMode().set(ReadingMode.RIGHT_TO_LEFT.flagValue)
        return reader(2, 98).apply { settleImages() }
    }

    /** One method, because Compose keeps the main dispatcher of the first app a test process starts. */
    @Test
    fun `a notice stays as long as the system asks, and a new one takes its place`() {
        val on = app.getString(MR.strings.on.resourceId)
        val off = app.getString(MR.strings.off.resourceId)
        open().apply {
            say(MR.strings.on)
            val usual = timeOf(on)
            println("NOTE without a setting $usual ms")
            assertTrue("$usual", usual in 1_550..2_600)

            timeToTakeAction(6_000)
            say(MR.strings.on)
            val long = timeOf(on)
            println("NOTE with six seconds $long ms")
            assertTrue("$long", long in 5_950..7_000)

            say(MR.strings.on)
            await("notice") { sees(on) }
            watch(3_000)
            assertTrue(sees(on))
            say(MR.strings.off)
            settle(2)
            assertEquals("only the new notice", false to true, sees(on) to sees(off))
            val second = timeOf(off)
            println("NOTE the one after it $second ms")
            assertTrue("$second", second in 5_800..7_000)
            assertTrue("the first one does not come back", !sees(on))
            close()
        }
    }
}
