package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.errnolink.tsuzuki.ui.reader.ReadingSheetTag
import dev.errnolink.tsuzuki.ui.reader.stage.ChapterCardTag
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The sheets of the reader are put together while the controls rest, and are gone with them. */
class ReaderSheetsAheadTest : RenderScenes() {
    private val preferences get() = Injekt.get<ReaderPreferences>()
    private val Window.reader get() = activity as ReaderActivity
    private fun Window.sheet(tag: String): SemanticsNode? = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
    private fun Window.seen(tag: String) = sheet(tag)?.takeIf { it.layoutInfo.isPlaced } != null

    @After
    fun reset() {
        preferences.defaultReadingMode().delete()
    }

    /** One method, because Compose keeps the main dispatcher of the first app a test process starts. */
    @Test
    fun `a sheet waits for its button, opens whole at any moment, and goes with the controls`() {
        Window.configure(Look.Dark)
        preferences.defaultReadingMode().set(ReadingMode.RIGHT_TO_LEFT.flagValue)
        val window = reader(2, 98, menus = false)
        window.settleImages()
        val model = window.reader.viewModel
        val wrong = mutableListOf<String>()
        fun expect(what: String, wanted: Any?, got: Any?) { if (wanted != got) wrong += "$what: $got instead of $wanted" }
        val tags = listOf(ReadingSheetTag, ChapterCardTag)
        fun held() = tags.filter { window.sheet(it) != null }
        fun place() = Triple(model.state.value.currentPage, model.getMangaReadingMode(), window.reader.composeReaderHost!!.view)
        val before = place()

        expect("Held while reading", emptyList<String>(), held())
        model.showMenus(true)
        window.settle(40)
        expect("Held while the controls rest", tags, held())
        expect("On screen before a button is pressed", emptyList<String>(), tags.filter { window.seen(it) })
        model.showMenus(false)
        window.settle(40)
        expect("Held once the controls are gone", emptyList<String>(), held())

        model.showMenus(true)
        window.settle(40)
        fun open(name: String, tag: String, how: () -> Unit) {
            val waiting = window.sheet(tag)?.id
            how()
            window.settle(20)
            expect("$name is the one that waited", waiting, window.sheet(tag)?.id)
            expect("$name is on screen", true, window.seen(tag))
            expect("$name stands", 1f, window.reader.composeReaderHost!!.stage!!.let { if (tag == ReadingSheetTag) it.cardProgress() else 1f })
            model.closeDialog()
            window.settle(40)
            expect("$name is closed", false, window.seen(tag))
            expect("Held after $name closed", tags, held())
        }
        open("Settings", ReadingSheetTag, model::openSettingsDialog)
        open("Chapters", ChapterCardTag, model::openChapterListDialog)
        open("Settings again", ReadingSheetTag, model::openSettingsDialog)

        // What changed since the list was put together is right when it opens.
        val chapter = model.getChapters().first { it.isCurrent }.chapter
        model.toggleBookmark(chapter.id, !chapter.bookmark)
        window.settle(5)
        model.openChapterListDialog()
        window.settle(20)
        val row = window.nodes().filter { it.layoutInfo.isPlaced }.flatMap { it.label() }
        expect("The open chapter is in sight", true, row.any { "98" in it })
        expect("The list of the reader has the bookmark", !chapter.bookmark, model.getChapters().first { it.isCurrent }.chapter.bookmark)
        model.closeDialog()
        window.settle(20)
        model.toggleBookmark(chapter.id, chapter.bookmark)

        // Pressed while the sheets are still being put together, one frame later each time.
        for (frames in 0..45 step 3) {
            for ((tag, how) in listOf(ReadingSheetTag to model::openSettingsDialog, ChapterCardTag to model::openChapterListDialog)) {
                model.showMenus(false)
                window.settle(20)
                model.showMenus(true)
                repeat(frames) { window.frame() }
                how()
                window.settle(20)
                expect("$tag after $frames frames", listOf(tag), tags.filter { window.seen(it) })
                expect("$tag after $frames frames has its height", true, (window.sheet(tag)?.size?.height ?: 0) > 200 * window.density)
                model.closeDialog()
                window.settle(12)
            }
        }
        // The controls leave in the middle of it.
        for (frames in 0..45 step 3) {
            model.showMenus(false)
            window.settle(20)
            model.showMenus(true)
            repeat(frames) { window.frame() }
            model.showMenus(false)
            window.settle(20)
            expect("Held after the controls left at frame $frames", emptyList<String>(), held())
        }
        model.showMenus(true)
        window.settle(20)
        // From one into the other.
        model.openSettingsDialog()
        repeat(6) { window.frame() }
        model.closeDialog()
        repeat(3) { window.frame() }
        model.openChapterListDialog()
        window.settle(20)
        expect("Only the last one", listOf(ChapterCardTag), tags.filter { window.seen(it) })
        model.closeDialog()
        window.settle(20)
        expect("Page, way of reading and viewer", before, place())

        // A new chapter needs a list that opens there.
        val other = model.getChapters().first { it.chapter.chapterNumber == 60.0 }.chapter
        model.loadNewChapterFromDialog(other)
        window.settleImages()
        model.showMenus(true)
        window.settle(40)
        model.openChapterListDialog()
        window.settle(20)
        expect("The new chapter", 60.0, model.getChapters().first { it.isCurrent }.chapter.chapterNumber)
        expect("The list stands at the new chapter", true, window.nodes().any { node -> node.layoutInfo.isPlaced && node.label().any { Regex("\\b60\\b") in it } })
        window.close()
        assertEquals("", wrong.joinToString("\n"))
    }
}
