package dev.errnolink.tsuzuki.ui.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class FindSettingsTest {
    @Test
    fun `every place of the words is marked, whatever their case`() {
        assertEquals(listOf(0..1, 3..4), placesOf("ba", "Ba BA"))
        assertEquals(listOf(10..15), placesOf("backup", "Automatic backups interval"))
        assertEquals(emptyList<IntRange>(), placesOf("zip", "Backup"))
    }
}
