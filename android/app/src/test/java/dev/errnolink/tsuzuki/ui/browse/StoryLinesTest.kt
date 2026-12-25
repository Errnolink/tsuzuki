package dev.errnolink.tsuzuki.ui.browse

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class StoryLinesTest {
    @Test
    fun `beside the cover a story takes what the name leaves, two lines at least and eight at most`() {
        assertEquals(5, wideStoryLines(room = 110f, line = 21f))
        assertEquals(2, wideStoryLines(room = -40f, line = 21f))
        assertEquals(8, wideStoryLines(room = 900f, line = 21f))
    }

    @Test
    fun `a story gives way by whole words, and by characters where there are no spaces`() {
        assertEquals("the demon", "the demon lord".let { it.substring(0, shorter(it, it.length)) })
        assertEquals("二十年前勇", "二十年前勇者".let { it.substring(0, shorter(it, it.length)) })
        assertEquals("a", "a\uD83C\uDF5C".let { it.substring(0, shorter(it, it.length)) })
        assertEquals(0, shorter("a", 1))
    }
}
