package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel.Dialog
import eu.kanade.tachiyomi.ui.reader.setting.ReaderBottomButton
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Every button of the reader does what its name says, on the real reader. */
class ReaderBarsWiringTest : RenderScenes() {
    private val preferences get() = Injekt.get<ReaderPreferences>()
    private val Window.model get() = (activity as ReaderActivity).viewModel
    private val Window.state get() = model.state.value
    private val Window.chapter get() = state.currentChapter!!.chapter.chapter_number

    @After
    fun reset() {
        with(preferences) {
            listOf(defaultReadingMode(), readerBottomButtons(), cropBorders(), cropBordersWebtoon(), pageLayout(), autoscrollInterval()).forEach { it.delete() }
        }
        Window.configure(Look.Light)
    }

    private fun open(mode: ReadingMode): Window {
        Window.configure(Look.Dark)
        preferences.defaultReadingMode().set(mode.flagValue)
        preferences.readerBottomButtons().set(ReaderBottomButton.entries.map { it.value }.toSet())
        sql("UPDATE chapters SET last_page_read = 5, read = 0 WHERE manga_id = 2 AND chapter_number IN (97, 98, 99)", "chapters")
        return reader(2, 98).apply { settleImages() }
    }

    private fun Window.need(label: String) { assertTrue("no $label", tap(label)); settle(20) }

    /** What [label] asks the reader for; it is closed again, and the controls stand as before. */
    private fun Window.opens(dialog: Dialog, vararg path: String) {
        path.forEach { need(it) }
        assertEquals(path.joinToString(" > "), dialog, state.dialog)
        model.closeDialog()
        model.showMenus(true)
        settle(50)
    }

    private fun Window.jump(page: Float) {
        nodes().first { it.config.getOrNull(SemanticsActions.SetProgress) != null && "Page" in it.label() }.config[SemanticsActions.SetProgress].action?.invoke(page)
        settleImages()
    }

    /** The reader drops a change of chapter that meets its own loading ahead of the same one; a reader presses again, and so does this. */
    private fun Window.turnsTo(label: String, number: Float) {
        for (press in 1..4) {
            model.showMenus(true)
            settle(40)
            if (chapter == number) break
            need(label)
            settleImages()
        }
        assertEquals(label, number, chapter, 0f)
    }

    private fun Window.offers(label: String) = nodes().any { label in it.label() }

    /** One method, because Compose keeps the main dispatcher of the first app a test process starts. */
    @Test
    fun `every button does what it says`() {
        for (mode in listOf(ReadingMode.RIGHT_TO_LEFT, ReadingMode.WEBTOON)) {
            println("NOTE WIRING $mode")
            open(mode).run {
                opens(Dialog.ChapterList, "Chapters")
                opens(Dialog.Settings, "Settings")
                opens(Dialog.ReadingModeSelect, "More", "Reading mode")
                opens(Dialog.OrientationModeSelect, "More", "Rotation")

                // The source of the sample is a web site, so its three ways out are there.
                listOf("Open in WebView", "Open in browser", "Share").forEach { way ->
                    while (shadowOf(activity).nextStartedActivity != null) Unit
                    need("More")
                    need(way)
                    assertTrue("$way leads out of the reader", shadowOf(activity).nextStartedActivity != null)
                }

                val crop = if (mode == ReadingMode.WEBTOON) preferences.cropBordersWebtoon() else preferences.cropBorders()
                val cropped = crop.get()
                need("More")
                need(if (cropped) "Keep page borders" else "Crop page borders")
                assertNotEquals("crop", cropped, crop.get())
                settleImages()
                need("More")
                assertTrue("the menu follows the crop", offers(if (cropped) "Crop page borders" else "Keep page borders"))
                assertEquals("page layout only for pages", mode != ReadingMode.WEBTOON, offers("Page layout"))
                if (mode != ReadingMode.WEBTOON) {
                    val layout = preferences.pageLayout().get()
                    val double = state.doublePages
                    need("Page layout")
                    assertTrue("layout", preferences.pageLayout().get() != layout || state.doublePages != double)
                    settleImages()
                }
                close()
            }
            open(mode).run {
                val start = state.currentPage
                jump(20f)
                assertNotEquals("the slider jumps", start, state.currentPage)
                turnsTo("Next chapter", 99f)
                turnsTo("Previous chapter", 98f)

                model.showMenus(true)
                model.showEhUtils(true)
                settle(60)
                need("Retry all")
                val every = state.ehAutoscrollFreq
                nodes().first { it.config.getOrNull(SemanticsActions.OnClick)?.label == "Increase interval" }.config[SemanticsActions.OnClick].action?.invoke()
                settle(20)
                assertNotEquals("interval", every, state.ehAutoscrollFreq)
                model.showEhUtils(false)
                settle(60)

                model.showMenus(true)
                settle(40)
                need("Back")
                repeat(20) { if (!activity.isFinishing) settle(10) }
                assertTrue("back leaves", activity.isFinishing)
                close()
            }
        }
    }
}
