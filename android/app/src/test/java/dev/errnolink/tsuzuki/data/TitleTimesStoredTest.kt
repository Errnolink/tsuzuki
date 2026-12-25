package dev.errnolink.tsuzuki.data

import android.app.Application
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** The files and keys on the phone: what an earlier version wrote still counts, or every title would be asked again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class TitleTimesStoredTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val hour = 3_600_000L
    private val now = 500_000 * hour

    private fun file(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    @Test
    fun `times of an earlier version still hold`() {
        file("details_checked").edit().putLong("7", now - hour).commit()
        file("smart_update_checked").edit().putLong("8", now - hour).putLong("9", -(now - hour)).commit()

        val details = DetailsFreshness.of(context)
        assertFalse(details.chaptersDue(7, hasChapters = true, lastUpdate = 0, now = now))
        assertTrue("the other rule's time is not this one's", details.chaptersDue(8, hasChapters = true, lastUpdate = 0, now = now))

        val smart = SmartUpdate.of(context)
        assertFalse(smart.isDue(SmartUpdate.Title(8, 0), now))
        assertTrue(smart.isDue(SmartUpdate.Title(8, 0), now + 19 * hour))
        assertFalse("a failed attempt waits for the next run", smart.isDue(SmartUpdate.Title(9, 0), now + 4 * hour))
        assertTrue(smart.isDue(SmartUpdate.Title(9, 0), now + 5 * hour))
        assertTrue("the other rule's time is not this one's", smart.isDue(SmartUpdate.Title(7, 0), now))
    }

    @Test
    fun `each rule writes its own file, one number under the title's id`() {
        DetailsFreshness.of(context).markChecked(7, now)
        assertEquals(mapOf("7" to now), file("details_checked").all)
        assertEquals(emptyMap<String, Any>(), file("smart_update_checked").all)

        val smart = SmartUpdate.of(context)
        smart.markChecked(7, now + 1)
        smart.markFailed(8, now + 2)
        assertEquals(mapOf("7" to now + 1, "8" to -(now + 2)), file("smart_update_checked").all)
        assertEquals(mapOf("7" to now), file("details_checked").all)
    }
}
