package dev.errnolink.tsuzuki.ui.details

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import dev.errnolink.tsuzuki.designsystem.LocalSubmenuHolder
import dev.errnolink.tsuzuki.designsystem.MenuLine
import dev.errnolink.tsuzuki.designsystem.MenuSymbols
import dev.errnolink.tsuzuki.designsystem.PullDownAction
import dev.errnolink.tsuzuki.designsystem.PullDownMenuItem
import dev.errnolink.tsuzuki.designsystem.PullDownSubmenuItem
import dev.errnolink.tsuzuki.designsystem.SubmenuData
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import kotlinx.coroutines.launch

/** One row of the menu behind the dots. [opensPage] rows lead to a page of their own and say so with a chevron. */
internal class TitleMenuRow(val action: PullDownAction, val opensPage: Boolean = false)

/** The menus of a title are as wide as every menu, and wider with large text, so that their words keep one line. */
@Composable
internal fun titleMenuWidth(): Dp {
    val widest = min(TitleMenuWidest, LocalConfiguration.current.screenWidthDp.dp - 32.dp)
    return (TitleMenuWidth * LocalDensity.current.fontScale).coerceIn(TitleMenuWidth, maxOf(TitleMenuWidth, widest))
}

private val TitleMenuWidth = 260.dp
private val TitleMenuWidest = 360.dp

@Composable
internal fun TitleMenuRows(rows: List<TitleMenuRow>, dismiss: () -> Unit) {
    val submenus = LocalSubmenuHolder.current
    // An open submenu shows the rows as they are now, not as they were when it was opened.
    val now by rememberUpdatedState(rows)
    rows.forEachIndexed { index, row ->
        val action = row.action
        if (index > 0 && rows[index - 1].action.group != action.group) MenuLine()
        if (action.submenu != null) {
            PullDownSubmenuItem(
                title = action.label,
                icon = action.icon,
                onClick = {
                    submenus?.activeSubmenu = SubmenuData(action.label) {
                        val children = now.firstOrNull { it.action.label == action.label }?.action?.submenu.orEmpty()
                        TitleMenuRows(children.map { TitleMenuRow(it) }, dismiss)
                    }
                },
            )
        } else {
            TitleMenuItem(row, dismiss)
        }
    }
}

@Composable
private fun TitleMenuItem(row: TitleMenuRow, dismiss: () -> Unit) {
    val reduced = TsuzukiTheme.motion.reduced
    val scope = rememberCoroutineScope()
    val action = row.action
    PullDownMenuItem(
        text = action.label,
        subtitle = action.subtitle,
        icon = action.icon,
        destructive = action.destructive,
        enabled = action.enabled,
        trailing = if (row.opensPage) {
            { MenuChevron() }
        } else {
            null
        },
        onClick = {
            dismiss()
            if (reduced) {
                action.onClick()
            } else {
                // The menu starts to close before the page behind it changes.
                scope.launch {
                    withFrameNanos { }
                    action.onClick()
                }
            }
        },
    )
}

@Composable
internal fun MenuChevron() {
    Image(
        MenuSymbols.ChevronRight,
        contentDescription = null,
        colorFilter = ColorFilter.tint(TsuzukiTheme.colors.secondary),
        modifier = Modifier.padding(start = 8.dp).size(14.dp),
    )
}
