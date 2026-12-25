package tachiyomi.domain.category.repository

import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.CategoryUpdate

interface CategoryRepository {

    suspend fun get(id: Long): Category?

    suspend fun getAll(): List<Category>

    fun getAllAsFlow(): Flow<List<Category>>

    suspend fun getCategoriesByMangaId(mangaId: Long): List<Category>

    fun getCategoriesByMangaIdAsFlow(mangaId: Long): Flow<List<Category>>

    // SY -->
    suspend fun insert(category: Category): Long
    // SY <--

    suspend fun updatePartial(update: CategoryUpdate)

    suspend fun updatePartial(updates: List<CategoryUpdate>)

    /** Null is the tag. */
    suspend fun setIcon(categoryId: Long, icon: String?)

    /** Titles of the library in each category; a category without any is left out. */
    fun getTitleCountsAsFlow(): Flow<Map<Long, Int>>

    suspend fun updateAllFlags(flags: Long?)

    suspend fun delete(categoryId: Long)
}
