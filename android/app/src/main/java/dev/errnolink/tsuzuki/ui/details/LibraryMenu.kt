package dev.errnolink.tsuzuki.ui.details

import android.app.Application
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.MenuLine
import dev.errnolink.tsuzuki.designsystem.MenuSymbols
import dev.errnolink.tsuzuki.designsystem.PullDownMenuItem
import dev.errnolink.tsuzuki.designsystem.SelectionMark
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.categoryIcon
import dev.errnolink.tsuzuki.ui.settings.TextEntrySheet
import eu.kanade.presentation.category.visualName
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.CreateCategoryWithName
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get


/** The categories of the reader and those one title is in. A tick shows at once and is written behind it. */
@Stable
internal class TitleCategories(
    private val mangaId: Long,
    private val getCategories: GetCategories = Injekt.get(),
    private val setMangaCategories: SetMangaCategories = Injekt.get(),
    private val createCategoryWithName: CreateCategoryWithName = Injekt.get(),
    /** Lives on when the page is left, so that the last tick is still written. */
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {
    var all by mutableStateOf(emptyList<Category>())
        private set
    private var stored by mutableStateOf(emptySet<Long>())
    private var chosen by mutableStateOf<Set<Long>?>(null)
    private val writing = Mutex()

    val selected: Set<Long> get() = chosen ?: stored

    suspend fun follow() {
        combine(getCategories.subscribe(), getCategories.subscribe(mangaId)) { all, own -> all to own }
            .catch { logcat(LogPriority.ERROR, it) }
            .collect { (every, own) -> show(every, own) }
    }

    fun toggle(category: Category) {
        choose(if (category.id in selected) selected - category.id else selected + category.id)
    }

    private fun choose(ids: Set<Long>) {
        chosen = ids
        scope.launch {
            writing.withLock {
                // A later tick carries this one.
                if (chosen !== ids) return@withLock
                setMangaCategories.await(mangaId, ids.toList())
                show(getCategories.await(), getCategories.await(mangaId))
                if (chosen === ids) chosen = null
            }
        }
    }

    private fun show(every: List<Category>, own: List<Category>) {
        all = every.filterNot(Category::isSystemCategory)
        stored = own.filterNot(Category::isSystemCategory).mapTo(mutableSetOf()) { it.id }
    }

    /** Makes a category and puts the title into it. False when it could not be made. */
    suspend fun create(name: String): Boolean {
        val known = getCategories.await().mapTo(mutableSetOf()) { it.id }
        if (createCategoryWithName.await(name) !is CreateCategoryWithName.Result.Success) return false
        val every = getCategories.await()
        all = every.filterNot(Category::isSystemCategory)
        every.firstOrNull { it.id !in known && it.name == name }?.let { choose(selected + it.id) }
        return true
    }
}

@Composable
internal fun rememberTitleCategories(mangaId: Long): TitleCategories {
    val state = remember(mangaId) { TitleCategories(mangaId) }
    LaunchedEffect(state) { state.follow() }
    return state
}

/** One row for each category, with its icon. A tap ticks it and the menu stays. */
@Composable
internal fun LibraryMenuRows(
    state: TitleCategories,
    onNewCategory: () -> Unit,
    onRemoveFromLibrary: () -> Unit,
) {
    state.all.forEach { category ->
        val selected = category.id in state.selected
        PullDownMenuItem(
            text = category.visualName,
            onClick = { state.toggle(category) },
            iconContent = { AccentIcon(categoryIcon(category.icon)) },
            selected = selected,
            toggle = true,
            trailing = { SelectionMark(selected, Modifier.padding(start = 12.dp), size = 24.dp) },
        )
    }
    if (state.all.isNotEmpty()) MenuLine()
    PullDownMenuItem(
        text = stringResource(MR.strings.tsuzuki_new_category),
        onClick = onNewCategory,
        iconContent = { AccentIcon(MenuSymbols.Add) },
    )
    PullDownMenuItem(
        text = stringResource(MR.strings.remove_from_library),
        onClick = onRemoveFromLibrary,
        icon = MenuSymbols.RemoveBookmark,
        destructive = true,
    )
}

@Composable
private fun AccentIcon(icon: ImageVector) {
    Image(icon, contentDescription = null, colorFilter = ColorFilter.tint(TsuzukiTheme.colors.accent), modifier = Modifier.size(20.dp))
}

@Composable
internal fun NewCategorySheet(visible: Boolean, state: TitleCategories, onDismissRequest: () -> Unit) {
    TextEntrySheet(
        visible = visible,
        title = stringResource(MR.strings.tsuzuki_new_category),
        initialValue = "",
        confirmLabel = stringResource(MR.strings.action_add),
        errorText = stringResource(MR.strings.error_category_exists),
        supportsConfirm = { name -> name.isNotBlank() && state.all.none { it.name == name } },
        onConfirm = { name ->
            state.create(name).also { if (!it) Injekt.get<Application>().toast(MR.strings.internal_error) }
        },
        onDismissRequest = onDismissRequest,
        placeholder = stringResource(MR.strings.name),
    )
}
