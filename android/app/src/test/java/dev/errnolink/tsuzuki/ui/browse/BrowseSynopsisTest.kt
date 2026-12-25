package dev.errnolink.tsuzuki.ui.browse

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The short story under a cover in Browse: plain words, and empty when the source has none. */
class BrowseSynopsisTest {

    @Test
    fun `no description, no story`() {
        assertEquals("", browseSynopsis(null))
        assertEquals("", browseSynopsis(""))
        assertEquals("", browseSynopsis("   \n "))
    }

    @Test
    fun `a plain story stays as it is`() {
        assertEquals("The line is glass, the wind is borrowed.", browseSynopsis("The line is glass, the wind is borrowed."))
    }

    @Test
    fun `markup never reaches the page`() {
        assertEquals(
            "Maps in the Archive redraw themselves at night. Io is hired to find out who keeps moving the mountains.",
            browseSynopsis("**Maps** in the Archive redraw themselves at night. <i>Io</i> is hired to [find out](https://example.com) ![cover](https://example.com/c.jpg) who keeps moving the mountains."),
        )
        assertEquals("After a fall.", browseSynopsis("**Year:** 2018 **Views:** 8.8M --- After a fall."))
    }
}
