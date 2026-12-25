package dev.errnolink.tsuzuki.ui.details.covers

import android.content.ActivityNotFoundException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CoverPickerTest {
    private val opened = mutableListOf<String>()

    private fun open(hasPhotoPicker: Boolean, missing: Set<String> = emptySet()): List<String> {
        fun way(name: String) = { opened += name; if (name in missing) throw ActivityNotFoundException() }
        openCoverPicker({ hasPhotoPicker }, way("photos"), way("files"), { opened += "none" })
        return opened
    }

    @Test
    fun `a phone with a photo picker opens that`() = assertEquals(listOf("photos"), open(hasPhotoPicker = true))

    @Test
    fun `a phone without one opens its files as before`() = assertEquals(listOf("files"), open(hasPhotoPicker = false))

    @Test
    fun `a photo picker that isn't there after all leaves the files`() =
        assertEquals(listOf("photos", "files"), open(hasPhotoPicker = true, missing = setOf("photos")))

    @Test
    fun `a phone with neither is told so`() =
        assertEquals(listOf("photos", "files", "none"), open(hasPhotoPicker = true, missing = setOf("photos", "files")))
}
