package dev.errnolink.tsuzuki.ui.shell

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class StatusNoteTest {
    private fun kind(facts: StatusFacts) = statusNote(facts)?.kind

    @Test
    fun `work comes before what is merely switched on`() {
        val all = StatusFacts(downloads = 3, downloading = true, incognito = true, downloadedOnly = true)
        assertEquals(StatusKind.Downloading, kind(all))
        assertEquals(StatusKind.Restoring, kind(all.copy(restoring = true)))
        assertEquals(StatusKind.Downloading, statusNote(all.copy(restoring = true), running = false)?.kind)
        assertEquals(StatusKind.Paused, kind(all.copy(downloading = false)))
        assertEquals(StatusKind.Incognito, kind(all.copy(downloads = 0)))
        assertEquals(StatusKind.DownloadedOnly, kind(all.copy(downloads = 0, incognito = false)))
        assertNull(kind(StatusFacts()))
    }

    @Test
    fun `the chip gives up its words before it touches the title`() {
        val widths = listOf(140, 90)
        assertEquals(0, statusChipFit(room = 300, title = 152, gap = 8, widths))
        assertEquals(1, statusChipFit(room = 300, title = 153, gap = 8, widths), "the count alone")
        assertEquals(-1, statusChipFit(room = 300, title = 203, gap = 8, widths), "the icon alone")
    }
}
