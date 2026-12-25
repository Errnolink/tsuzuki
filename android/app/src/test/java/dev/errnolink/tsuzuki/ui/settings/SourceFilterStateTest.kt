package dev.errnolink.tsuzuki.ui.settings

import androidx.compose.runtime.snapshots.Snapshot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SourceFilterStateTest {
    @Test
    fun `language edits are visible to Compose without changing a previous snapshot`() {
        val filter = EhLanguageDialogState(List(17) { "false*false*false" }.joinToString("\n"))
        val before = Snapshot.takeSnapshot()
        try {
            filter.rows[1].originalEnabled = true
            filter.rows[1].rewriteEnabled = true
            filter.rows[2].translatedEnabled = true
            assertEquals("false*false*false", before.enter { filter.toPreference().lines()[1] })
            assertEquals("true*false*true", filter.toPreference().lines()[1])
            assertEquals("false*true*false", filter.toPreference().lines()[2])
        } finally {
            before.dispose()
        }
    }

    @Test
    fun `category changes participate in snapshots and save disabled flags`() {
        val filter = EhCategoriesState("false,true,false")
        val before = Snapshot.takeSnapshot()
        try {
            filter.toggle(1)
            filter.toggle(2)
            assertEquals("false,true,false", before.enter { filter.toPreference() })
            assertEquals("false,false,true", filter.toPreference())
            assertEquals(listOf(true, true, false), EhCategoriesState(filter.toPreference()).enabled)
        } finally {
            before.dispose()
        }
    }
}
