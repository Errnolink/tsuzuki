package dev.errnolink.tsuzuki.polish

import eu.kanade.domain.manga.model.readingMode
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import tachiyomi.domain.manga.interactor.GetManga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Two ways of reading chosen before the reader could follow the first, on the real reader screen. */
class ReaderModeSwitchTest : RenderScenes() {
    private val preferences get() = Injekt.get<ReaderPreferences>()
    private val Window.reader get() = activity as ReaderActivity
    private val Window.host get() = reader.composeReaderHost!!
    private val Window.page get() = reader.viewModel.state.value.currentPage
    private val wrong = mutableListOf<String>()

    @After
    fun reset() {
        preferences.defaultReadingMode().delete()
    }

    private fun expect(what: String, wanted: Any?, got: Any?) {
        println("NOTE $what: $got")
        if (wanted != got) wrong += "$what: $got instead of $wanted"
    }

    /** A main thread that waits for itself never comes back; the run must report that and not hang with it. */
    private fun atOnce(what: String, choices: () -> Unit) {
        val main = Thread.currentThread()
        val watch = thread(isDaemon = true) {
            try {
                Thread.sleep(LimitMillis)
                main.interrupt()
            } catch (_: InterruptedException) {
            }
        }
        val stood = try {
            choices()
            false
        } catch (_: InterruptedException) {
            true
        } finally {
            watch.interrupt()
            watch.join()
        }
        expect("$what: the main thread stood still for ${LimitMillis / 1000} s", false, stood)
    }

    private fun Window.saved() = ReadingMode.fromPreference(runBlocking { Injekt.get<GetManga>().await(2)!!.readingMode.toInt() })

    /** One method, because Compose keeps the main dispatcher of the first app a test process starts. */
    @Test
    fun `two quick choices never stop the reader, and the last one stays`() {
        Window.configure(Look.Dark)
        preferences.defaultReadingMode().set(ReadingMode.RIGHT_TO_LEFT.flagValue)
        val window = reader(2, 98)
        window.settleImages()
        val model = window.reader.viewModel

        listOf(ReadingMode.RIGHT_TO_LEFT to ReadingMode.WEBTOON, ReadingMode.WEBTOON to ReadingMode.RIGHT_TO_LEFT).forEach { (from, over) ->
            val name = "$from to $over to $from"
            model.setMangaReadingMode(from)
            window.settleImages()
            window.host.stage!!.onJump(5, 0f)
            window.settleImages()
            expect("$name: the page before", 6, window.page)
            atOnce(name) {
                model.setMangaReadingMode(over)
                model.setMangaReadingMode(from)
            }
            window.settleImages()
            expect("$name: chosen", from.flagValue, model.getMangaReadingMode())
            expect("$name: saved", from, window.saved())
            expect("$name: strip on screen", from == ReadingMode.WEBTOON, window.host.isWebtoon)
            expect("$name: the page after", 6, window.page)
        }

        // The control of the sheet itself, pressed twice in one go.
        model.openSettingsDialog()
        window.settleImages()
        for ((label, strip) in listOf("Long strip" to true, "Pages" to false)) {
            model.setMangaReadingMode(if (strip) ReadingMode.RIGHT_TO_LEFT else ReadingMode.WEBTOON)
            window.settleImages()
            atOnce("$label pressed twice") { repeat(2) { check(window.tap(label, settles = false)) { "No $label in the sheet" } } }
            window.settleImages()
            expect("$label pressed twice: strip on screen", strip, window.host.isWebtoon)
            expect("$label pressed twice: strip saved", strip, window.saved().type == ReadingMode.ViewerType.Webtoon)
            expect("$label pressed twice: the page after", 6, window.page)
        }

        // A choice made on the way out is saved as well.
        atOnce("Closing") {
            model.setMangaReadingMode(ReadingMode.WEBTOON)
            model.setMangaReadingMode(ReadingMode.LEFT_TO_RIGHT)
            window.close()
        }
        val end = System.nanoTime() + 5_000_000_000
        while (window.saved() != ReadingMode.LEFT_TO_RIGHT && System.nanoTime() < end) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        expect("Closing right after two choices: saved", ReadingMode.LEFT_TO_RIGHT, window.saved())
        assertEquals("", wrong.joinToString("\n"))
    }

    private companion object {
        const val LimitMillis = 10_000L
    }
}
