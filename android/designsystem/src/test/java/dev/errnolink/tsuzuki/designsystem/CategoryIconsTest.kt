package dev.errnolink.tsuzuki.designsystem

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CategoryIconsTest {
    @Test
    fun `every icon draws, has its own name and label, and is found by its label`() {
        val all = CategoryIcons.all
        println("NOTE ${all.size} icons")
        assertTrue(all.size in 140..180)
        assertEquals(all.size, all.map { it.name }.toSet().size)
        assertEquals(emptyList<String>(), all.groupBy { it.label }.filterValues { it.size > 1 }.keys.toList())
        all.forEach { icon ->
            assertTrue(icon.image.root.iterator().hasNext(), icon.name)
            assertTrue(icon in CategoryIcons.search(icon.label), icon.name)
        }
    }

    @Test
    fun `the tag comes first and stands for no name and for an unknown one`() {
        assertEquals("sell", CategoryIcons.all.first().name)
        assertSame(CategoryIcons.Tag.image, categoryIcon(null))
        assertSame(CategoryIcons.Tag.image, categoryIcon("an_icon_of_a_newer_version"))
        assertSame(CategoryIcons.of("crown").image, categoryIcon("crown"))
    }

    @Test
    fun `heart finds the broken heart and the heartbeat, in any case and from its first letters`() {
        val hearts = listOf("favorite", "heart_broken", "heart_plus", "volunteer_activism", "monitor_heart", "ecg_heart", "cardiology")
        for (query in listOf("heart", "Heart", " HEART ")) assertEquals(hearts, CategoryIcons.search(query).map { it.name })
        assertTrue(CategoryIcons.search("hea").map { it.name }.containsAll(hearts))
        assertEquals(CategoryIcons.all, CategoryIcons.search("  "))
        assertEquals(emptyList<CategoryIcon>(), CategoryIcons.search("vampire"))
        assertEquals(listOf("heart_broken"), CategoryIcons.search("broken heart").map { it.name })
    }
}
