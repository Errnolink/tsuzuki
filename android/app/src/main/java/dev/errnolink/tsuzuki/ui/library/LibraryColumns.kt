package dev.errnolink.tsuzuki.ui.library

import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import dev.errnolink.tsuzuki.designsystem.WindowWidthClass
import dev.errnolink.tsuzuki.ui.next.NextLibraryAutoCellWidth
import tachiyomi.domain.library.model.LibraryDisplayMode
import kotlin.math.floor

private const val MinFixedCellWidthDp = 180f

/** Rows of a list stand in two columns once each keeps a phone's width. */
internal fun listColumns(pageWidthDp: Float, fontScale: Float): Int = if (pageWidthDp >= 680f * fontScale.coerceAtLeast(1f)) 2 else 1

fun libraryColumns(
    setting: Int,
    contentWidthDp: Float,
    widthClass: WindowWidthClass,
    displayMode: LibraryDisplayMode,
    listColumns: Int = 1,
): StaggeredGridCells =
    when {
        displayMode == LibraryDisplayMode.List -> StaggeredGridCells.Fixed(listColumns)
        setting <= 0 -> StaggeredGridCells.Adaptive(NextLibraryAutoCellWidth(displayMode))
        widthClass == WindowWidthClass.Compact -> StaggeredGridCells.Fixed(setting)
        else -> StaggeredGridCells.Fixed(maxOf(setting, floor(contentWidthDp / MinFixedCellWidthDp).toInt()))
    }

/**
 * Pixels that do not divide evenly go to the first columns. Their covers are then a pixel higher, and the next cover
 * passes them by and leaves a hole at the start of its row. A narrow strip at the end of the page is not seen.
 */
internal fun IntArray.levelled(): IntArray = minOrNull()?.let { least -> IntArray(size) { least } } ?: this
