package dev.errnolink.tsuzuki.designsystem

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MiddleDotsTest {
    @Test
    fun `pieces stand apart by room and nothing else changes`() {
        assertEquals("Yesterday\u2003Sample Press", withoutMiddleDots("Yesterday · Sample Press"))
        assertEquals("143K follows", withoutMiddleDots("· 143K follows"))
        assertEquals("", withoutMiddleDots("·"))
        assertEquals("Col·lega", withoutMiddleDots("Col·lega"))
        assertEquals("  indented", withoutMiddleDots("  indented"))
    }
}
