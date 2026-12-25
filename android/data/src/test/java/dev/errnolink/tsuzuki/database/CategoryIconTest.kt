package dev.errnolink.tsuzuki.database

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import tachiyomi.data.AndroidDatabaseHandler
import tachiyomi.data.Chapters
import tachiyomi.data.Database
import tachiyomi.data.DateColumnAdapter
import tachiyomi.data.History
import tachiyomi.data.Mangas
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.StringListColumnAdapter
import tachiyomi.data.UpdateStrategyColumnAdapter
import tachiyomi.data.category.CategoryRepositoryImpl
import tachiyomi.domain.category.interactor.RenameCategory
import tachiyomi.domain.category.interactor.SetCategoryIcon
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.CategoryUpdate

/** The chosen icon in a new database: what writes it, what leaves it alone, and what counts as a change for sync. */
class CategoryIconTest {
    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { Database.Schema.create(it) }
    private val db = Database(
        driver,
        Chapters.Adapter(MemoColumnAdapter),
        History.Adapter(DateColumnAdapter),
        Mangas.Adapter(StringListColumnAdapter, UpdateStrategyColumnAdapter, MemoColumnAdapter),
    )
    private val categories = CategoryRepositoryImpl(AndroidDatabaseHandler(db, driver))
    private val setIcon = SetCategoryIcon(categories)

    @AfterEach
    fun tearDown() = driver.close()

    private suspend fun add(name: String, icon: String? = null): Category =
        categories.get(categories.insert(Category(0, name, 1, 0, hidden = false, icon = icon)))!!

    @Test
    fun `a chosen icon is a change, the same one again is not, and the tag is stored as nothing`() = runBlocking {
        val new = add("Reading")
        assertNull(new.icon)

        setIcon.await(new, "crown")
        val crowned = categories.get(new.id)!!
        assertEquals("crown" to new.version + 1, crowned.icon to crowned.version)

        setIcon.await(crowned, "crown")
        assertEquals(crowned, categories.get(new.id))

        setIcon.await(crowned, Category.TAG_ICON)
        val tagged = categories.get(new.id)!!
        assertEquals(null to crowned.version + 1, tagged.icon to tagged.version)
    }

    @Test
    fun `renaming, hiding, moving and the sort of all categories leave the icon, also one this version does not know`() = runBlocking {
        val id = add("Reading", icon = "from_a_newer_app").id
        RenameCategory(categories).await(id, "Read now")
        categories.updatePartial(CategoryUpdate(id, order = 7, hidden = true))
        categories.updatePartial(CategoryUpdate(id, name = "Now", isSyncing = true))
        categories.updateAllFlags(64)
        val after = categories.getAll().single { it.id == id }
        assertEquals(listOf("Now", 7L, true, 64L, "from_a_newer_app"), listOf(after.name, after.order, after.hidden, after.flags, after.icon))
    }

    @Test
    fun `only titles of the library are counted, each once`() = runBlocking {
        val reading = add("Reading").id
        val empty = add("Empty").id
        fun title(id: Int, favorite: Int) = driver.execute(
            null,
            "INSERT INTO mangas(_id, source, url, title, status, favorite, initialized, viewer, chapter_flags, cover_last_modified, date_added) " +
                "VALUES ($id, 1, '/$id', 'Title $id', 0, $favorite, 1, 0, 0, 0, 0)",
            0,
        )
        title(1, 1)
        title(2, 1)
        title(3, 0)
        listOf(1L, 1L, 2L, 3L).forEach { db.mangas_categoriesQueries.insert(it, reading) }
        assertEquals(mapOf(reading to 2), categories.getTitleCountsAsFlow().first())
        assertNull(categories.getTitleCountsAsFlow().first()[empty])
    }
}
