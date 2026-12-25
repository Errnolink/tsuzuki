package dev.errnolink.tsuzuki.ui.browse

import tachiyomi.source.local.isLocal

internal fun isLargeText(fontScale: Float): Boolean = fontScale > 1.25f

/** Four icons in a row on a phone, three once the words need the room, more on a wide screen. */
internal fun sourceColumns(widthDp: Int, fontScale: Float): Int =
    if (isLargeText(fontScale)) maxOf(3, widthDp / 150) else maxOf(4, widthDp / 110)

internal data class DirectoryEntry(val item: BrowseSourceItem, val showLanguage: Boolean) {
    val source get() = item.source
}

/** Favourites first, each group in the order it came in. A language shows only where two sources share a name. */
internal class BlendSourceDirectory(items: List<BrowseSourceItem>) {
    val favourites: List<DirectoryEntry>
    val others: List<DirectoryEntry>

    init {
        val names = items.groupingBy { it.source.name.lowercase() }.eachCount()
        val (pinned, rest) = items
            .map { DirectoryEntry(it, names.getValue(it.source.name.lowercase()) > 1) }
            .partition { it.item.isPinned }
        favourites = pinned
        others = rest
    }

    val size get() = favourites.size + others.size
    val hasOnlineSources get() = (favourites + others).any { !it.source.isLocal() }

    /** Two groups need their names; one group is simply the sources. */
    val headed get() = favourites.isNotEmpty() && others.isNotEmpty()

    /** What Browse shows of it: two rows. A single row of favourites leaves the second to the others. */
    fun preview(columns: Int): SourcePreview {
        val pinned = favourites.take(columns * 2)
        val rowsLeft = 2 - (pinned.size + columns - 1) / columns
        return SourcePreview(pinned, others.take(columns * rowsLeft))
    }
}

internal data class SourcePreview(val favourites: List<DirectoryEntry>, val others: List<DirectoryEntry>) {
    val size get() = favourites.size + others.size
}
