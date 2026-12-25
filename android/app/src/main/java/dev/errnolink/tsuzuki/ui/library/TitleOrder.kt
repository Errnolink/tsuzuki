package dev.errnolink.tsuzuki.ui.library

import java.text.CollationKey
import java.text.Collator
import java.util.Locale

/**
 * The alphabetical order of titles, as the reader's language has it.
 *
 * Sorting 2,000 titles compares some 20,000 pairs, and each comparison used to work both titles out again. Here every
 * title is worked out once. One of these belongs to one sort and one thread.
 */
internal class TitleOrder {
    private val collator = Collator.getInstance(Locale.getDefault()).apply { strength = Collator.PRIMARY }
    private val keys = HashMap<String, CollationKey>()

    fun compare(title: String, other: String): Int = keyOf(title).compareTo(keyOf(other))

    private fun keyOf(title: String) = keys.getOrPut(title) { collator.getCollationKey(title.lowercase()) }
}
