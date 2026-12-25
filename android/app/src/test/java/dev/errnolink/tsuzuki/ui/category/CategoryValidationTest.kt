package dev.errnolink.tsuzuki.ui.category

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CategoryValidationTest {

    @Test
    fun `rejects empty or blank names and trimmed case-insensitive duplicates`() {
        val existing = listOf("Reading", "Favorites")
        assertFalse(isValidNewCategoryName("", existing))
        assertFalse(isValidNewCategoryName("   ", existing))
        assertFalse(isValidNewCategoryName(" reading ", existing))
        assertFalse(isValidNewCategoryName("FAVORITES", existing))
    }

    @Test
    fun `accepts trimmed unique category names`() {
        val existing = listOf("Reading", "Favorites")
        assertTrue(isValidNewCategoryName("Completed", existing))
        assertTrue(isValidNewCategoryName(" Plan to Read ", existing))
    }
}
