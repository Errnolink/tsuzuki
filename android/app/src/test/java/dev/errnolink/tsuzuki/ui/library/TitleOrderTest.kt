package dev.errnolink.tsuzuki.ui.library

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.core.common.util.lang.compareToWithCollator
import kotlin.random.Random

class TitleOrderTest {
    private val words = listOf("Moon", "moon", "Élan", "elan", "Zoë", "zoo", "The", "a", "Ōkami", "okami", "龍", "竜", "猫", "Ünter", "9", "10", "!", "-", "of", "Star")

    private fun titles(count: Int): List<String> {
        val random = Random(7)
        return List(count) { List(random.nextInt(1, 6)) { words[random.nextInt(words.size)] }.joinToString(" ") + if (it % 3 == 0) " $it" else "" }
    }

    /** What the library sorted with before. */
    private val before = Comparator<String> { a, b -> a.lowercase().compareToWithCollator(b.lowercase()) }

    @Test
    fun `titles keep the order they had`() {
        val titles = titles(2_000)
        val order = TitleOrder()
        assertEquals(titles.sortedWith(before), titles.sortedWith(order::compare))
    }

    @Test
    fun `sorting 2,000 titles`() {
        val titles = titles(2_000)
        fun median(sort: () -> Unit): Double {
            repeat(40) { sort() }
            return List(41) { System.nanoTime().let { from -> sort(); System.nanoTime() - from } }.sorted()[20] / 1e6
        }
        val old = median { titles.sortedWith(before) }
        val new = median { titles.sortedWith(TitleOrder()::compare) }
        println("MEASURE sorting 2,000 titles: before %.2f ms, after %.2f ms".format(old, new))
    }
}
