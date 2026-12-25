package dev.errnolink.tsuzuki.ui.details

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ContinueStartDecisionTest {
    @Test fun `unavailable first chapter offers first readable later chapter`() {
        assertEquals(
            UnavailableStartPrompt(1.0, 2.0),
            unavailableStartPrompt(listOf(
                ContinueChapterFact(1.0, read = false, readable = false),
                ContinueChapterFact(2.0, read = false, readable = true),
            )),
        )
    }

    @Test fun `no readable later chapter leaves today's no-prompt path`() {
        assertNull(unavailableStartPrompt(listOf(ContinueChapterFact(1.0, false, false))))
    }

    @Test fun `readable first chapter starts directly`() {
        assertNull(unavailableStartPrompt(listOf(
            ContinueChapterFact(1.0, read = false, readable = true),
            ContinueChapterFact(2.0, read = false, readable = true),
        )))
    }
}
