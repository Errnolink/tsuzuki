package dev.errnolink.tsuzuki.ui.browse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tachiyomi.domain.source.model.Source

class BlendSourceDirectoryTest {
    private fun item(id: Long, name: String = "Source $id", pinned: Boolean = false, lang: String = "en") =
        BrowseSourceItem(Source(id, lang, name, supportsLatest = true, isStub = false), pinned)

    private fun directory(count: Int, pinned: Int) = BlendSourceDirectory((1L..count).map { item(it, pinned = it > count - pinned) })

    private fun shown(count: Int, pinned: Int, columns: Int = 4) =
        directory(count, pinned).preview(columns).let { it.favourites.size to it.others.size }

    @Test
    fun `Browse shows two rows and never more`() {
        assertEquals(0 to 1, shown(1, 0))
        assertEquals(0 to 4, shown(4, 0))
        assertEquals(0 to 8, shown(11, 0))
        assertEquals(0 to 8, shown(60, 0))
        assertEquals("a row each", 2 to 4, shown(11, 2))
        assertEquals("favourites come first", 6 to 0, shown(60, 6))
        assertEquals(8 to 0, shown(60, 20))
        assertEquals(6 to 0, shown(11, 11, columns = 3))
    }

    @Test
    fun `favourites lead and each group keeps its order`() {
        val directory = directory(5, 2)
        assertEquals(listOf(4L, 5L), directory.favourites.map { it.source.id })
        assertEquals(listOf(1L, 2L, 3L), directory.others.map { it.source.id })
    }

    @Test
    fun `groups are named only when there are two`() {
        assertTrue(directory(4, 1).headed)
        assertFalse(directory(4, 0).headed)
        assertFalse(directory(4, 4).headed)
    }

    @Test
    fun `a language shows only for sources that share a name`() {
        val directory = BlendSourceDirectory(listOf(item(1, "Twin", pinned = true), item(2, "twin", lang = "fr"), item(3, "Other")))
        assertTrue(directory.favourites.single().showLanguage)
        assertEquals(listOf(true, false), directory.others.map { it.showLanguage })
    }

    @Test
    fun `the source on the phone is not an installed one`() {
        assertFalse(BlendSourceDirectory(listOf(item(0, "Local source"))).hasOnlineSources)
        assertTrue(BlendSourceDirectory(listOf(item(0, "Local source"), item(1))).hasOnlineSources)
    }

    @Test
    fun `large text gets fewer icons in a row and a wide screen more`() {
        assertEquals(4, sourceColumns(412, 1f))
        assertEquals(4, sourceColumns(320, 1f))
        assertEquals(3, sourceColumns(412, 1.3f))
        assertEquals(3, sourceColumns(412, 1.5f))
        assertEquals(7, sourceColumns(800, 1f))
    }
}
