package tachiyomi.domain.category.interactor

import logcat.LogPriority
import tachiyomi.core.common.util.lang.withNonCancellableContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.repository.CategoryRepository

class SetCategoryIcon(
    private val categoryRepository: CategoryRepository,
) {

    /** False when it could not be saved. */
    suspend fun await(category: Category, icon: String): Boolean = withNonCancellableContext {
        try {
            categoryRepository.setIcon(category.id, icon.takeUnless { it == Category.TAG_ICON })
            true
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            false
        }
    }
}
