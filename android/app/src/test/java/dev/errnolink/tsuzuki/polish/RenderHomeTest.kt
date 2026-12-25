package dev.errnolink.tsuzuki.polish

import dev.errnolink.tsuzuki.ui.updates.UpdatesCategoryChoice
import dev.errnolink.tsuzuki.ui.updates.UpdatesCategoryFilter
import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import java.io.File
import dev.errnolink.tsuzuki.preference.BarHiding
import dev.errnolink.tsuzuki.preference.TsuzukiPreferences
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.updates.UpdatesTab
import org.junit.Test
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.library.service.LibraryPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Feed and title details read the local database in under a frame here, so their loading states never reach the screen. */
class RenderHomeTest : RenderScenes() {
    private val feed = HomeScreen.Tab.Updates

    @Test
    fun render() = render(
        listOf(
            Scene("library", main = true) { Window.home() },
            Scene("feed", main = true) { tab(feed) },
            Scene("library-covers", LightDark, undo = { libraryMode(LibraryDisplayMode.default) }) { libraryMode(LibraryDisplayMode.CoverOnlyGrid); Window.home() },
            Scene("library-list", LightDark, undo = { libraryMode(LibraryDisplayMode.default) }) { libraryMode(LibraryDisplayMode.List); Window.home() },
            Scene("library-search", LightDark) { Window.home().apply { settleImages(); check(tapStart("Search")) } },
            Scene("library-solid", LightDark, undo = { solidChrome(false) }) { solidChrome(true); Window.home() },
            Scene("feed-solid", LightDark, undo = { solidChrome(false) }) { solidChrome(true); tab(feed) },
            Scene("library-bar-halfway", LightDark, waitForImages = false) { Window.home().apply { settleImages(); up(65f) } },
            Scene("library-bar-folded", LightDark) { Window.home().apply { settleImages(); up(300f) } },
            Scene("library-bar-away", Light, undo = { bar(BarHiding.FOLD) }) { bar(BarHiding.SLIDE); Window.home().apply { settleImages(); up(300f) } },
            Scene("library-names", undo = ::fewCategories) { manyCategories(); overCovers().apply { openNames() } },
            Scene("library-names-scrolled", LightDark, undo = ::fewCategories) {
                manyCategories()
                overCovers().apply {
                    openNames()
                    val name = nodes().first { "Finished" in it.label() }.boundsInWindow.center
                    drag(name, name.copy(x = name.x - 220f * density), steps = 6)
                    settle(20)
                }
            },
            Scene("library-names-rest", LightDark, undo = ::fewCategories) { manyCategories(); Window.home().apply { settleImages(); openNames() } },
            Scene("library-over-covers") { overCovers() },
            Scene("library-over-white", LightDark, undo = { covers(null) }) { covers(android.graphics.Color.WHITE); overCovers() },
            Scene("library-names-over-white", LightDark, undo = { covers(null); fewCategories() }) { covers(android.graphics.Color.WHITE); manyCategories(); overCovers().apply { openNames() } },
            Scene("library-over-black", LightDark, undo = { covers(null) }) { covers(android.graphics.Color.BLACK); overCovers() },
            Scene("library-hold", undo = ::fewCategories) { manyCategories(); overCovers().apply { holdLibrary(rows = 2.4f) } },
            Scene("library-loading", Light, waitForImages = false) { Window.home().apply { settle(1) } },
            Scene("library-empty", Light) { 
                sql("DELETE FROM history", "history")
                sql("UPDATE mangas SET favorite = 0", "mangas", "mangas_categories", "chapters")
                Window.home()
             },
            Scene("updates-filter") { updatesFilter() },
            Scene("updates-filter-categories") { updatesFilter().apply { check(tap("Categories")); settle(20); check(tap("Reading")); settle(20) } },
            Scene("feed-empty", Light) { tab(feed) },
        ),
    )

    private fun manyCategories() = listOf("Weekend", "Someday", "Webtoons").forEachIndexed { index, name ->
        sql("INSERT INTO categories(name, sort, flags, hidden, manga_order) VALUES ('$name', ${index + 3}, 0, 0, '')", "categories")
        sql("INSERT INTO mangas_categories(manga_id, category_id) SELECT ${index * 3 + 1}, _id FROM categories WHERE name = '$name'", "mangas_categories")
    }

    private fun fewCategories() {
        sql("DELETE FROM mangas_categories WHERE category_id IN (SELECT _id FROM categories WHERE sort > 2)", "mangas_categories")
        sql("DELETE FROM categories WHERE sort > 2", "categories")
    }

    /** Every cover in one plain [color], the hardest ground for a title; null brings the pictures back. */
    private fun covers(color: Int?) = repeat(LibrarySize) { index ->
        val url = if (color == null) sampleManga(index, app.art).thumbnail_url else "file://" + File(app.cacheDir, "plain$color.png").apply {
            val plain = Bitmap.createBitmap(300, 450, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
            outputStream().use { plain.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }.absolutePath
        sql("UPDATE mangas SET thumbnail_url = '$url' WHERE _id = ${index + 1}", "mangas")
    }

    /** The first row of covers half under the title. */
    private fun overCovers() = Window.home().apply { settleImages(); up(90f); settle(20); lift() }

    private fun Window.openNames() { check(tapStart("Reading")); settle(20) }

    private fun updatesFilter() = Window.home().apply {
        UpdatesCategoryFilter().save(UpdatesCategoryChoice(emptySet(), emptySet()))
        settle(10)
        push(UpdatesTab)
        settle(20)
        check(tap("Filter"))
        settle(20)
    }
}

/** The page goes up by [dp] under a finger that then holds still. */
private fun Window.up(dp: Float) {
    val from = Offset(activity.window.decorView.width / 2f, activity.window.decorView.height * 0.7f)
    drag(from, from.copy(y = from.y - (dp + 8f) * density), lift = false, steps = 6)
}

private fun Window.lift() {
    val at = Offset(activity.window.decorView.width / 2f, activity.window.decorView.height * 0.5f)
    touch(android.view.MotionEvent.ACTION_CANCEL, listOf(at))
    settle(20)
}

/** A thumb rests on the Library tab and then goes up by [rows] rows. It stays down unless [lift]. */
internal fun Window.holdLibrary(rows: Float, lift: Boolean = false) {
    val tab = nodes().filter { node -> node.label().any { it.startsWith("Library") } }
        .mapNotNull { node -> generateSequence(node) { it.parent }.firstOrNull { it.config.getOrNull(SemanticsActions.OnClick) != null } }.last().boundsInWindow
    touch(android.view.MotionEvent.ACTION_DOWN, listOf(tab.center))
    // The wait for a long press runs on the real clock, not on the harness's.
    Thread.sleep(600)
    settle(6)
    val foot = tab.top - 14f * density
    for (step in 1..6) touch(android.view.MotionEvent.ACTION_MOVE, listOf(tab.center.copy(y = tab.center.y + (foot - rows * 56f * density - tab.center.y) * step / 6f)))
    settle(12)
    if (lift) { touch(android.view.MotionEvent.ACTION_UP, listOf(tab.center.copy(y = foot - rows * 56f * density))); settle(30) }
}

private fun bar(hiding: BarHiding) = Injekt.get<TsuzukiPreferences>().barHiding().set(hiding)

private fun libraryMode(mode: LibraryDisplayMode) = Injekt.get<LibraryPreferences>().displayMode().set(mode)
