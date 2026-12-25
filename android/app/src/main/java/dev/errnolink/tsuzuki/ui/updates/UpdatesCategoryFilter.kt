package dev.errnolink.tsuzuki.ui.updates

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import tachiyomi.core.common.preference.TriState
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.updates.service.UpdatesPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Categories the Update screen shows only, and categories it hides. Idea after mihonapp/mihon pull 3589. */
data class UpdatesCategoryChoice(val include: Set<Long>, val exclude: Set<Long>) {
    val active get() = include.isNotEmpty() || exclude.isNotEmpty()

    fun state(category: Long): TriState = when (category) {
        in include -> TriState.ENABLED_IS
        in exclude -> TriState.ENABLED_NOT
        else -> TriState.DISABLED
    }

    /** Any chosen category is enough; one hidden category hides the title. */
    fun shows(categories: Collection<Long>): Boolean =
        categories.none { it in exclude } && (include.isEmpty() || categories.any { it in include })

    fun cycled(category: Long): UpdatesCategoryChoice = when (state(category)) {
        TriState.DISABLED -> copy(include = include + category)
        TriState.ENABLED_IS -> UpdatesCategoryChoice(include - category, exclude + category)
        TriState.ENABLED_NOT -> copy(exclude = exclude - category)
    }
}

class UpdatesCategoryFilter(
    private val preferences: UpdatesPreferences = Injekt.get(),
    private val getCategories: GetCategories = Injekt.get(),
    private val getLibraryManga: GetLibraryManga = Injekt.get(),
) {
    val categories: Flow<List<Category>> = getCategories.subscribe()

    /** A deleted category no longer counts, or "only this one" would hide every update for good. */
    val choice: Flow<UpdatesCategoryChoice> = combine(
        preferences.filterCategoriesInclude().changes(),
        preferences.filterCategoriesExclude().changes(),
        categories,
    ) { include, exclude, existing ->
        val ids = existing.mapTo(mutableSetOf()) { it.id }
        UpdatesCategoryChoice(include.ids().intersect(ids), exclude.ids().intersect(ids))
    }.distinctUntilChanged()

    /** Which titles to show, or null when no category is chosen; the library is read only when one is. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val shownTitles: Flow<((Long) -> Boolean)?> = choice.flatMapLatest { choice ->
        if (!choice.active) {
            flowOf(null)
        } else {
            getLibraryManga.subscribe()
                .map { library -> library.associate { it.id to it.categories } }
                .distinctUntilChanged()
                .map { byTitle -> { id: Long -> choice.shows(byTitle[id] ?: Uncategorized) } }
        }
    }

    fun save(choice: UpdatesCategoryChoice) {
        preferences.filterCategoriesInclude().set(choice.include.mapTo(mutableSetOf()) { it.toString() })
        preferences.filterCategoriesExclude().set(choice.exclude.mapTo(mutableSetOf()) { it.toString() })
    }

    private fun Set<String>.ids() = mapNotNull { it.toLongOrNull() }

    private companion object {
        val Uncategorized = listOf(Category.UNCATEGORIZED_ID)
    }
}
