package dev.errnolink.tsuzuki.polish

import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.platform.ComposeView
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** What moves while Settings opens and while the way of reading changes under it, frame by frame. */
class ReaderMovesTest : RenderScenes() {
    private val preferences get() = Injekt.get<ReaderPreferences>()
    private val Window.reader get() = activity as ReaderActivity
    private val Window.stage get() = reader.composeReaderHost!!.stage!!

    @After
    fun reset() {
        preferences.defaultReadingMode().delete()
    }

    /** One method, because Compose keeps the main dispatcher of the first app a test process starts. */
    @Test
    fun `a sheet starts to move once it is built, and a change of mode leaves the stage as it is`() {
        Window.configure(Look.Dark)
        preferences.defaultReadingMode().set(ReadingMode.RIGHT_TO_LEFT.flagValue)
        val window = reader(2, 98)
        window.settleImages()
        val model = window.reader.viewModel
        val wrong = mutableListOf<String>()
        fun expect(what: String, wanted: Any?, got: Any?) { if (wanted != got) wrong += "$what: $got instead of $wanted" }

        model.openSettingsDialog()
        var waited = 0
        while (window.stage.cardHeight() == 0f && waited++ < 10) window.frame()
        val built = window.stage.cardProgress()
        window.frame()
        expect("The sheet in the frame that builds it and in the next", 0f to 0f, built to window.stage.cardProgress())
        repeat(3) { window.frame() }
        expect("The sheet is on its way after that", true, window.stage.cardProgress() > 0.05f)
        window.settleImages()

        val made = mutableListOf<View>()
        window.reader.binding.readerContainer.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View?, child: View) { made += child }
            override fun onChildViewRemoved(parent: View?, child: View?) = Unit
        })
        fun change(name: String, strip: Boolean, how: () -> Unit) {
            made.clear()
            val before = window.reader.composeReaderHost!!.view
            val page = model.state.value.currentPage
            how()
            var lowest = 1f
            repeat(40) {
                window.frame()
                lowest = minOf(lowest, window.stage.progress.value)
            }
            window.settleImages()
            expect("$name: strip", strip, window.reader.composeReaderHost!!.isWebtoon)
            expect("$name: viewers made", 1, made.size)
            expect("$name: the page stays stepped back", 1f, lowest)
            expect("$name: the viewer before is still composed", false, (before as ComposeView).hasComposition)
            expect("$name: page", page, model.state.value.currentPage)
        }
        change("This series to a strip", true) { model.setMangaReadingMode(ReadingMode.WEBTOON) }
        change("This series to pages", false) { model.setMangaReadingMode(ReadingMode.RIGHT_TO_LEFT) }
        made.clear()
        model.setMangaReadingMode(ReadingMode.DEFAULT)
        window.settleImages()
        expect("The same way of reading under another name: viewers made", 0, made.size)
        change("Every series to a strip", true) { preferences.defaultReadingMode().set(ReadingMode.WEBTOON.flagValue) }
        change("Every series to pages", false) { preferences.defaultReadingMode().set(ReadingMode.RIGHT_TO_LEFT.flagValue) }
        // A choice that waits for the main thread while holding it never ends. The run must not hang with it.
        val main = Thread.currentThread()
        val watch = thread(isDaemon = true) {
            try {
                Thread.sleep(20_000)
                main.interrupt()
            } catch (_: InterruptedException) {
            }
        }
        try {
            model.setMangaReadingMode(ReadingMode.WEBTOON)
            model.setMangaReadingMode(ReadingMode.LEFT_TO_RIGHT)
        } catch (_: InterruptedException) {
            wrong += "Two choices at once: the main thread stood still for 20 s"
        } finally {
            watch.interrupt()
        }
        window.settleImages()
        expect("Two choices at once: the last one stays", ReadingMode.LEFT_TO_RIGHT.flagValue, model.getMangaReadingMode())
        window.close()
        assertEquals("", wrong.joinToString("\n"))
    }
}
