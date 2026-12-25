package dev.errnolink.tsuzuki.ui.category

import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.CategoryIconPickerSize
import kotlin.math.roundToInt

/** The top row's soft edge, which would dim the row's outline. */
private val TopFade = 20.dp

internal const val PickerRoomKey = "category-picker-room"

/** Which category gets its icon chosen, and the room the page makes for the picker under that row. */
@Stable
internal class CategoryIconPicking(category: Long?, private val changed: (Long?) -> Unit) {
    var category by mutableStateOf(category)
        private set

    /** The picker follows once the row stands where it has room. */
    var shown by mutableStateOf(false)

    /** Height below the last row, in pixels. */
    var extra by mutableIntStateOf(0)

    fun open(id: Long) = set(id)

    fun close() = set(null)

    private fun set(id: Long?) {
        category = id
        changed(id)
    }
}

@Composable
internal fun rememberCategoryIconPicking(list: LazyListState, reduced: Boolean, key: (Long) -> String): CategoryIconPicking {
    var saved by rememberSaveable { mutableStateOf<Long?>(null) }
    val picking = remember { CategoryIconPicking(saved) { saved = it } }
    val density = LocalDensity.current
    val focus = LocalFocusManager.current
    // The keyboard, or the system's bar while there is none.
    val cover = WindowInsets.navigationBars.union(WindowInsets.ime)
    LaunchedEffect(picking.category, reduced) {
        val id = picking.category
        if (id == null) {
            picking.shown = false
            val seen = list.roomSeen()
            if (reduced) picking.extra = 0 else animate(seen.toFloat(), 0f) { left, _ -> picking.extra = left.roundToInt().coerceAtLeast(0) }
            return@LaunchedEffect
        }
        // The keyboard of a new category's name would take the room.
        focus.clearFocus()
        // Enough for any row, also with a keyboard. The picker is in front of it, so nobody can scroll there.
        picking.extra = list.layoutInfo.viewportSize.height
        withFrameNanos { }
        with(density) {
            val missing = list.missingRoom(key(id), cover.getBottom(this))
            if (missing > 0f) if (reduced) list.scrollBy(missing) else list.animateScrollBy(missing)
            picking.shown = true
            snapshotFlow { cover.getBottom(this) }.collect { bottom ->
                val more = list.missingRoom(key(id), bottom)
                if (more > 0f) list.scrollBy(more)
            }
        }
    }
    return picking
}

/** How much of the room below the last row is on screen. The rest can go at once without moving a row. */
private fun LazyListState.roomSeen(): Int = with(layoutInfo) {
    val room = visibleItemsInfo.firstOrNull { it.key == PickerRoomKey } ?: return 0
    (viewportEndOffset - afterContentPadding - room.offset).coerceIn(0, room.size)
}

/**
 * How far the page has to go up so that the picker fits between the row with this [key] and [bottom] pixels at the lower
 * edge. The row stays below the top row, unless the picker would then be lower than its search field and one row of icons.
 */
context(density: Density)
private fun LazyListState.missingRoom(key: String, bottom: Int): Float = with(density) {
    val info = layoutInfo
    val row = info.visibleItemsInfo.firstOrNull { it.key == key } ?: return 0f
    val top = (row.offset - info.viewportStartOffset).toFloat()
    val margin = CategoryIconPickerSize.margin.toPx()
    val end = info.viewportSize.height - bottom - margin
    fun missing(height: Float) = top + row.size + CategoryIconPickerSize.gap.toPx() + height - end
    minOf(missing(CategoryIconPickerSize.height.toPx()), top - info.beforeContentPadding - TopFade.toPx())
        .coerceAtLeast(missing(CategoryIconPickerSize.leastHeight.toPx()))
}
