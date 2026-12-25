package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.geometry.Offset
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** A chapter whose page list fails closes the reader with a toast, so the reader's only error state is a page that will not load. */
class RenderReaderTest : RenderScenes() {
    private val ready = { mode(SourceMode.Ready) }
    private val paged = { Injekt.get<ReaderPreferences>().defaultReadingMode().set(ReadingMode.RIGHT_TO_LEFT.flagValue) }

    private fun strip(menus: Boolean = true): Window {
        Injekt.get<ReaderPreferences>().defaultReadingMode().set(ReadingMode.WEBTOON.flagValue)
        return reader(2, 98, menus)
    }

    /** Holds the page slider two thirds of the way along. */
    private fun Window.scrub(upright: Boolean) {
        settleImages()
        val slider = bounds("Page")
        val from = if (upright) Offset(slider.center.x, slider.top + 40f) else Offset(slider.right - 40f, slider.center.y)
        val to = if (upright) Offset(slider.center.x, slider.top + slider.height * 0.6f) else Offset(slider.left + slider.width * 0.4f, slider.center.y)
        drag(from, to, lift = false)
        settle(20)
    }

    private fun Window.jump(upright: Boolean) {
        scrub(upright)
        val slider = bounds("Page")
        val at = if (upright) Offset(slider.center.x, slider.top + slider.height * 0.6f) else Offset(slider.left + slider.width * 0.4f, slider.center.y)
        touch(android.view.MotionEvent.ACTION_UP, listOf(at))
        settle(40)
    }

    /** Puts the sample chapter back on a page, so a jump starts where the picture before it did not end. */
    private fun bookmarkAt(page: Int) = sql("UPDATE chapters SET last_page_read = $page WHERE manga_id = 2 AND chapter_number = 98", "chapters")

    private fun line(edge: ReaderPreferences.ProgressLine) = Injekt.get<ReaderPreferences>().progressLine().set(edge)
    private fun noLine() = Injekt.get<ReaderPreferences>().progressLine().delete()

    /** Only the short sheet has these rows. */
    private fun Window.tapIfThere(label: String) { tap(label); settle(30) }

    @Test
    fun render() = render(
        listOf(
            Scene("reader", main = true, pageIsContent = true) { reader(2, 98) },
            Scene("reader-reading", LightDark, pageIsContent = true) { reader(2, 98, menus = false) },
            Scene("reader-scrub", LightDark, pageIsContent = true) { reader(2, 98).apply { scrub(upright = false) } },
            Scene("reader-strip", LightDark, pageIsContent = true, undo = paged) { strip() },
            Scene("reader-strip-reading", Light, pageIsContent = true, undo = paged) { strip(menus = false) },
            Scene("reader-strip-scrub", LightDark, pageIsContent = true, undo = paged) { strip().apply { scrub(upright = true) } },
            Scene("reader-settings", pageIsContent = true) { reader(2, 98).apply { settleImages(); check(tap("Settings")) } },
            Scene("reader-settings-strip", pageIsContent = true, undo = paged) { strip().apply { settleImages(); check(tap("Settings")) } },
            Scene("reader-settings-light", Light, pageIsContent = true) { reader(2, 98).apply { settleImages(); check(tap("Settings")); settle(40); tapIfThere("Light and colour") } },
            Scene("reader-settings-more", Light, pageIsContent = true) { reader(2, 98).apply { settleImages(); check(tap("Settings")); settle(40); tapIfThere("More options") } },
            Scene("reader-chapters", pageIsContent = true) { reader(2, 98).apply { settleImages(); check(tap("Chapters")); settle(40) } },
            Scene("reader-chapters-strip", LightDark, pageIsContent = true, undo = paged) { strip().apply { settleImages(); check(tap("Chapters")); settle(40) } },
            Scene("reader-return", pageIsContent = true) { bookmarkAt(9); reader(2, 98).apply { jump(upright = false) } },
            Scene("reader-return-strip", LightDark, pageIsContent = true, undo = paged) { bookmarkAt(9); strip().apply { jump(upright = true) } },
            Scene("reader-lighting", LightDark, pageIsContent = true) { reader(2, 98).apply { settleImages(); check(tap("More")); check(tap("Lighting")); settle(40) } },
            Scene("reader-first", LightDark, pageIsContent = true) { reader(2, 1).apply { settleImages() } },
            Scene("reader-ltr", LightDark, pageIsContent = true, undo = paged) {
                Injekt.get<ReaderPreferences>().defaultReadingMode().set(ReadingMode.LEFT_TO_RIGHT.flagValue)
                reader(2, 98)
            },
            Scene("reader-line-bottom", LightDark, pageIsContent = true, undo = ::noLine) { line(ReaderPreferences.ProgressLine.BOTTOM); reader(2, 98, menus = false) },
            Scene("reader-line-top", LightDark, pageIsContent = true, undo = { paged(); noLine() }) { line(ReaderPreferences.ProgressLine.TOP); strip(menus = false) },
            Scene("reader-more", LightDark, pageIsContent = true) { reader(2, 98).apply { settleImages(); check(tap("More")) } },
            Scene("reader-chapter", LightDark, pageIsContent = true) { reader(2, 98).apply { settleImages(); check(tap("More")); check(tap("Overview")) } },
            Scene("reader-loading", LightDark, pageIsContent = true, waitForImages = false, undo = ready) { mode(SourceMode.Loading); reader(5, 71) },
            Scene("reader-error", LightDark, pageIsContent = true, waitForImages = false, undo = ready) { Injekt.get<ChapterCache>().clear(); mode(SourceMode.BadPages); reader(6, 40).apply { settle(120) } },
        ),
    )
}
