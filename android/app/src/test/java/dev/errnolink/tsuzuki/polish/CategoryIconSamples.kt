package dev.errnolink.tsuzuki.polish

import eu.kanade.tachiyomi.ui.category.CategoryScreen
import org.robolectric.RuntimeEnvironment

/** [count] categories in all, the first and the third with an icon and the fifth with the icon of a newer version. */
internal fun addCategories(count: Int) {
    sql("UPDATE categories SET icon = 'menu_book' WHERE _id = 1", "categories")
    sql("UPDATE categories SET icon = 'crown' WHERE _id = 3", "categories")
    val more = listOf("PTR", "Webtoons") + List(20) { "Shelf ${it + 1}" }
    more.take(count - 3).forEachIndexed { index, name ->
        val icon = if (index == 1) "'an_icon_of_a_newer_version'" else "NULL"
        sql("INSERT INTO categories(name, sort, flags, hidden, manga_order, icon) VALUES ('$name', ${index + 3}, 0, 0, '', $icon)", "categories")
    }
}

internal fun RenderScenes.categoriesPage(count: Int = 5, rtl: Boolean = false): Window {
    addCategories(count)
    if (rtl) RuntimeEnvironment.setQualifiers("+ar-ldrtl")
    return screen(CategoryScreen())
}

internal fun removeCategoriesPage() {
    sql("DELETE FROM categories WHERE sort > 2", "categories")
    sql("UPDATE categories SET icon = NULL", "categories")
    RuntimeEnvironment.setQualifiers("+en-ldltr")
}

/** A little above most keyboards of its room. */
internal const val KEYBOARD = 300

internal fun Window.openIcons(category: String) {
    check(tap("Icon of $category")) { "No icon of $category" }
    settle(25)
}

internal fun Window.searchIcons(text: String) {
    keyboard = KEYBOARD
    typeInto("Search icons", text)
    settle(12)
}
