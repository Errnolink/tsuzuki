package dev.errnolink.tsuzuki.ui.category

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.CategoryIconPicker
import dev.errnolink.tsuzuki.designsystem.TsuzukiSpacing
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.animateItemRespectingMotion
import dev.errnolink.tsuzuki.designsystem.groupRowShape
import dev.errnolink.tsuzuki.ui.shell.ShellEmpty
import dev.errnolink.tsuzuki.ui.shell.ShellList
import eu.kanade.tachiyomi.ui.category.CategoryScreenState
import kotlinx.collections.immutable.ImmutableList
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import tachiyomi.domain.category.model.Category
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun CategoryScreen(
    state: CategoryScreenState.Success,
    onCreate: (String) -> Unit,
    onClickRename: (Category) -> Unit,
    onClickDelete: (Category) -> Unit,
    onChangeOrder: (Category, Int) -> Unit,
    // KMK -->
    onClickHide: (Category) -> Unit,
    // KMK <--
    navigateUp: () -> Unit,
    onIcon: (Category, String) -> Unit,
    /** Titles in each category, by id. Null until they are counted. */
    titles: Map<Long, Int>?,
) {
    val lazyListState = rememberLazyListState()
    val categoriesState = remember { state.categories.toMutableStateList() }
    var draggingMove by remember { mutableStateOf<Pair<Category, Int>?>(null) }
    var wasDragging by remember { mutableStateOf(false) }
    val reorderableState = rememberReorderableLazyListState(lazyListState) { from, to ->
        val fromIndex = categoriesState.indexOfFirst { it.key == from.key }
        val toIndex = categoriesState.indexOfFirst { it.key == to.key }
        if (fromIndex >= 0 && toIndex >= 0) {
            val item = categoriesState.removeAt(fromIndex)
            categoriesState.add(toIndex, item)
            draggingMove = item to toIndex
        }
    }

    LaunchedEffect(reorderableState.isAnyItemDragging) {
        if (reorderableState.isAnyItemDragging) {
            wasDragging = true
        } else if (wasDragging) {
            wasDragging = false
            draggingMove?.let { (cat, idx) ->
                val liveIndex = categoriesState.indexOfFirst { it.key == cat.key }.takeIf { it >= 0 } ?: idx
                onChangeOrder(cat, liveIndex)
            }
            draggingMove = null
        }
    }

    LaunchedEffect(state.categories) {
        if (!reorderableState.isAnyItemDragging) {
            categoriesState.clear()
            categoriesState.addAll(state.categories)
        }
    }

    val reduced = TsuzukiTheme.motion.reduced
    val picking = rememberCategoryIconPicking(lazyListState, reduced) { "category-$it" }

    ShellList(
        title = stringResource(MR.strings.categories),
        state = lazyListState,
        navigateUp = navigateUp,
        itemSpacing = 0.dp,
    ) {
        if (state.isEmpty) {
            item("categories-empty") {
                ShellEmpty("Organize your library", stringResource(MR.strings.information_empty_category))
            }
        } else {
            // The rows carry their own cuts, so the list has no spacing that would keep them off the title.
            item("category-top") { Spacer(Modifier.height(TsuzukiSpacing.section)) }
            itemsIndexed(
                items = categoriesState,
                key = { _, category -> category.key },
            ) { index, category ->
                ReorderableItem(reorderableState, category.key) {
                    CategoryListItem(
                        modifier = animateItemRespectingMotion(reduced).padding(horizontal = TsuzukiSpacing.gutter),
                        category = category,
                        shape = groupRowShape(first = index == 0, last = false),
                        divider = true,
                        titles = titles?.let { it[category.id] ?: 0 },
                        pickingIcon = picking.category == category.id,
                        onIconClick = { picking.open(category.id) },
                        picker = { row ->
                            CategoryIconPicker(
                                expanded = picking.shown && picking.category == category.id,
                                chosen = category.icon,
                                row = row,
                                title = stringResource(MR.strings.tsuzuki_category_icon_of, category.name),
                                searchLabel = stringResource(MR.strings.tsuzuki_search_icons),
                                noMatch = { stringResource(MR.strings.tsuzuki_no_icon_for, it) },
                                onPick = { onIcon(category, it) },
                                onDismissRequest = picking::close,
                            )
                        },
                        onRename = { onClickRename(category) },
                        onDelete = { onClickDelete(category) },
                        // KMK -->
                        onHide = { onClickHide(category) },
                        // KMK <--
                        onMoveUp = if (index > 0) {
                            { onChangeOrder(category, index - 1) }
                        } else {
                            null
                        },
                        onMoveDown = if (index < categoriesState.lastIndex) {
                            { onChangeOrder(category, index + 1) }
                        } else {
                            null
                        },
                    )
                }
            }
        }
        item(key = "category-add") {
            CategoryInlineAddRow(
                existingNames = state.categories.map { it.name },
                onCreate = onCreate,
                modifier = Modifier.padding(horizontal = TsuzukiSpacing.gutter),
                shape = groupRowShape(first = state.isEmpty, last = true),
                plus = true,
            )
        }
        // What lets the last rows go up far enough for the picker to stand below them.
        item(key = PickerRoomKey) { Spacer(Modifier.layout { measurable, room -> measurable.measure(room.copy(minHeight = picking.extra, maxHeight = picking.extra)).run { layout(width, height) { place(0, 0) } } }) }
    }
}

private val Category.key inline get() = "category-$id"
