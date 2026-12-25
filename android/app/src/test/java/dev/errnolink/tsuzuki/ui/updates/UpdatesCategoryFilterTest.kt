package dev.errnolink.tsuzuki.ui.updates

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.TriState
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.updates.service.UpdatesPreferences

class UpdatesCategoryFilterTest {
    private val include = MutableStateFlow(emptySet<String>())
    private val exclude = MutableStateFlow(emptySet<String>())
    private val library = mockk<GetLibraryManga> {
        every { subscribe() } returns flowOf(listOf(title(10, 1), title(11, 1, 2), title(12, 2), title(13, 0)))
    }

    @Test
    fun `no choice shows everything and never reads the library`() = runBlocking {
        assertNull(filter().shownTitles.first())
        verify(exactly = 0) { library.subscribe() }
    }

    @Test
    fun `chosen categories show their titles and hidden ones win`() = runBlocking {
        include.value = setOf("1")
        assertEquals(listOf(10L, 11L), shown())
        exclude.value = setOf("2")
        assertEquals(listOf(10L), shown())
        include.value = emptySet()
        assertEquals(listOf(10L, 13L), shown())
        include.value = setOf("1", "2")
        exclude.value = emptySet()
        assertEquals(listOf(10L, 11L, 12L), shown())
    }

    @Test
    fun `titles without a category follow the default one`() = runBlocking {
        include.value = setOf("0")
        assertEquals(listOf(13L), shown())
        assertTrue(filter().shownTitles.first()!!(99))
    }

    @Test
    fun `a deleted category stops filtering`() = runBlocking {
        include.value = setOf("7")
        assertFalse(filter().choice.first().active)
        assertNull(filter().shownTitles.first())
    }

    @Test
    fun `a tap goes from any to only these to hidden and back`() {
        var choice = UpdatesCategoryChoice(emptySet(), emptySet())
        val states = List(3) { choice = choice.cycled(1); choice.state(1) }
        assertEquals(listOf(TriState.ENABLED_IS, TriState.ENABLED_NOT, TriState.DISABLED), states)
        assertFalse(choice.active)
    }

    @Test
    fun `the choice stays out of backups`() {
        val keys = mutableListOf<String>()
        val store = mockk<tachiyomi.core.common.preference.PreferenceStore> {
            every { getStringSet(capture(keys), any()) } returns mockk()
        }
        UpdatesPreferences(store).apply { filterCategoriesInclude(); filterCategoriesExclude() }
        assertEquals(2, keys.toSet().size)
        assertTrue(keys.all { Preference.isAppState(it) })
    }

    private suspend fun shown(): List<Long> {
        val shows = filter().shownTitles.first()!!
        return listOf(10L, 11L, 12L, 13L).filter(shows)
    }

    private fun filter() = UpdatesCategoryFilter(
        preferences = mockk {
            every { filterCategoriesInclude() } returns mockk { every { changes() } returns include }
            every { filterCategoriesExclude() } returns mockk { every { changes() } returns exclude }
        },
        getCategories = mockk<GetCategories> { every { subscribe() } returns flowOf(listOf(0L, 1L, 2L).map(::category)) },
        getLibraryManga = library,
    )

    private fun title(titleId: Long, vararg inCategories: Long) = mockk<LibraryManga> {
        every { id } returns titleId
        every { categories } returns inCategories.toList()
    }

    private fun category(id: Long) = Category(id = id, name = "$id", order = id, flags = 0, hidden = false)
}
