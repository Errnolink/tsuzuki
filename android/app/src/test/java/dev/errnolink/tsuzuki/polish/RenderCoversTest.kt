package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.geometry.Offset
import dev.errnolink.tsuzuki.mangabaka.covers.BakaCovers
import dev.errnolink.tsuzuki.mangabaka.covers.BakaFind
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The lifted cover, on its way and at rest, and all covers under it. */
class RenderCoversTest : RenderScenes() {
    private val three = (1..3).map { dexCover(it) }
    private val forty = (1..40).map { dexCover(it) }
    private val several = (1..5).map { dexCover(it) } + (1..7).map { dexCover(it, language = "ja") } + dexCover(8, null, "ja") +
        (1..3).map { dexCover(it, language = "fr") } + (1..2).map { dexCover(it, language = "es-la") }

    private fun page(covers: List<exh.md.handlers.MangaDexArtwork>?, current: exh.md.handlers.MangaDexArtwork? = covers?.getOrNull(1)): Window {
        app.dexTitle(covers, current)
        return screen(MangaScreen(DexTitle)).apply {
            settleImages()
            check(tap(SampleTitles[DexTitle.toInt() - 1].title)) { "No cover to tap" }
            inDialog = true
            settleImages()
        }
    }

    private fun Window.up(part: Float, lift: Boolean) {
        val page = activity.window.decorView
        val from = Offset(page.width / 2f, page.height * 0.7f)
        drag(from, from - Offset(0f, page.height * part), lift)
        if (lift) settleImages()
    }

    private fun Window.gallery() = apply { up(0.2f, lift = true) }

    private fun Window.holding(label: String) = apply { touch(android.view.MotionEvent.ACTION_DOWN, listOf(bounds(label).center)); settle(80) }

    private fun scene(name: String, looks: List<Look> = LightDark, waits: Boolean = true, open: () -> Window) = Scene(name, looks, waitForImages = waits, undo = { app.forgetDexTitle(); app.forgetBakaTitle() }) {
        open()
    }

    @Test
    fun render() = render(
        listOf(
            scene("lifted", LightDark + Look.LargestText) { page(forty) },
            scene("lifted-3") { page(three) },
            scene("alone") { app.dexTitle(null, null); app.installSources(); screenOfPlainTitle() },
            scene("baka-asks", LightDark + Look.LargestText) { baka() },
            scene("baka-asks-all", LightDark + Look.LargestText) { baka().gallery() },
            scene("baka-covers", LightDark + Look.LargestText) { baka(answered = true).gallery() },
            scene("baka-lifted", LightDark + Look.LargestText) { baka(answered = true) },
            scene("baka-menu") { baka(answered = true).gallery().apply { check(tap("Covers from MangaBaka")); settle() } },
            scene("baka-declined", LightDark + Look.LargestText) { baka(answered = true, none = true).gallery() },
            scene("flying", waits = false) { page(three).apply { tap("Close cover", settles = false); settle(3) } },
            scene("sideways") { page(forty).apply { val page = activity.window.decorView; drag(Offset(page.width * 0.5f, page.height * 0.4f), Offset(page.width * 0.2f, page.height * 0.4f), lift = false) } },
            scene("pulled") { page(three).apply { up(-0.12f, lift = false) } },
            scene("holding-set", LightDark + Look.LargestText) { page(forty).apply { check(tap("Volume 1")); settleImages() }.holding("Set as cover") },
            scene("holding-own", LightDark + Look.LargestText) { page(forty).holding("Choose image") },
            scene("half-way") { page(forty).apply { up(0.12f, lift = false) } },
            scene("all-3") { page(three).gallery() },
            scene("all-40", LightDark + Look.LargestText) { page(forty).gallery() },
            scene("all-scrolled") { page(forty).gallery().apply { up(0.4f, lift = true) } },
            scene("all-languages") { page(several).gallery() },
            scene("all-filter") { page(several).gallery().apply { check(tap("Other languages")); settle() } },
            scene("following") { page(forty).apply { follow() }.gallery() },
            scene("lifted-2x", listOf(Look.Light)) { org.robolectric.RuntimeEnvironment.setFontScale(2f); page(forty) },
            scene("holding-2x", listOf(Look.Light)) { org.robolectric.RuntimeEnvironment.setFontScale(2f); page(forty).holding("Choose image") },
            scene("all-2x", listOf(Look.Light)) { org.robolectric.RuntimeEnvironment.setFontScale(2f); page(several).gallery() },
            scene("lifted-rtl", listOf(Look.Dark)) { org.robolectric.RuntimeEnvironment.setQualifiers("+ar-ldrtl"); page(forty) },
            scene("offline") { page(null, three[0]) },
            scene("zoomed") { page(three).apply { check(tap("Volume 2")); settleImages() } },
        ),
    )

    private fun Window.follow() {
        sql("UPDATE chapters SET name = 'Vol.4 Ch.' || CAST(chapter_number AS INTEGER) WHERE manga_id = $DexTitle", "chapters")
        check(tap("Match my chapter"))
        settleImages()
    }

    private fun baka(answered: Boolean = false, none: Boolean = false): Window {
        app.dexTitle(null, null)
        app.installSources()
        app.bakaTitle()
        if (answered) kotlinx.coroutines.runBlocking {
            val manga = Injekt.get<tachiyomi.domain.manga.interactor.GetManga>().await(DexTitle)!!
            BakaCovers().run { confirm(manga, (find(manga) as BakaFind.Ask).candidates.first().takeIf { !none }) }
        }
        return screenOfPlainTitle()
    }

    private fun screenOfPlainTitle() = screen(MangaScreen(DexTitle)).apply {
        settleImages(); tap(SampleTitles[DexTitle.toInt() - 1].title); inDialog = true; settleImages()
    }
}
