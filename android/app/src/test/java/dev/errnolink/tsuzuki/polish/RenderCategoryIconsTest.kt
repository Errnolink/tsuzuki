package dev.errnolink.tsuzuki.polish

import eu.kanade.tachiyomi.ui.manga.MangaScreen
import org.junit.Test

private val looks = listOf(Look.Light, Look.Dark, Look.LargestText, Look.HugeText)

/** The Categories page and the picker of a category's icon, as in the drawings of round 1224, section 14b. */
class RenderCategoryIconsTest : RenderScenes() {
    private fun scene(name: String, count: Int = 5, rtl: Boolean = false, then: Window.() -> Unit = {}) =
        Scene("category-icons-$name", looks, undo = ::removeCategoriesPage) { categoriesPage(count, rtl).apply(then) }

    @Test
    fun render() = render(
        listOf(
            scene("page"),
            scene("picker") { openIcons("PTR") },
            scene("search") { openIcons("PTR"); searchIcons("heart") },
            scene("nothing") { openIcons("PTR"); searchIcons("vampire") },
            scene("keyboard") { openIcons("PTR"); keyboard = KEYBOARD; settle(20) },
            scene("last", count = 14) { scrollToEnd(); openIcons("Shelf 9") },
            scene("last-keyboard", count = 14) { scrollToEnd(); openIcons("Shelf 9"); keyboard = KEYBOARD; settle(20) },
            scene("rtl", rtl = true) { openIcons("PTR") },
            Scene("category-icons-title", looks, undo = ::removeCategoriesPage) {
                addCategories(5)
                screen(MangaScreen(2)).apply { settleImages(); menu("Library"); settle(20) }
            },
        ),
    )
}
