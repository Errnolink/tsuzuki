package dev.errnolink.tsuzuki.update

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class AndroidRequirementTest {
    @Test
    fun `the line in the notes is read however it is dressed`() {
        listOf(
            "Requires Android 10", "**Requires Android 10 or newer.**", "- requires android 10+", "> Needs Android 10 and up",
            "Faster.\r\n\r\n_Requires Android 10 or later_\r\n\r\nMore", "### Requires Android 10.0 or higher",
        ).forEach { assertEquals(29, AndroidRequirement.fromNotes(it), it) }
    }

    @Test
    fun `other mentions of Android are not a requirement`() {
        listOf(
            null, "", "Fixed a crash on Android 14", "Smart glass requires Android 13", "- Requires Android 13 for the glass",
            "The last version for Android 8 and 9", "Requires Android", "Requires Android 5",
        ).forEach { assertNull(AndroidRequirement.fromNotes(it), it) }
    }

    @Test
    fun `versions and API levels belong together`() {
        for (sdk in 26..40) assertEquals(sdk, AndroidRequirement.sdkOf(AndroidRequirement.versionOf(sdk)))
        assertEquals(32, AndroidRequirement.sdkOf("12L"))
        assertEquals(36, AndroidRequirement.sdkOf("16"))
    }
}
