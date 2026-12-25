package dev.errnolink.tsuzuki.polish

import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File

/** The whole chapter at a glance: pages, a long strip, and the strip opened by a double tap. */
class RenderOverviewTest : RenderScenes() {
    private val looks = listOf(Look.Light, Look.Dark, Look.LargestText)

    private fun pictures(long: Boolean) {
        Injekt.get<ChapterCache>().clear()
        SampleSource.longStrip = long
        Injekt.get<ReaderPreferences>().defaultReadingMode().set((if (long) ReadingMode.WEBTOON else ReadingMode.RIGHT_TO_LEFT).flagValue)
    }

    private fun overview(long: Boolean): Window {
        pictures(long)
        return reader(2, 96).apply {
            settleImages()
            if (long) (activity as ReaderActivity).composeReaderHost!!.jumpToWebtoonPosition(5, 0.3f)
            settleImages()
            (activity as ReaderActivity).composeReaderHost!!.stage!!.onWholeChapter()
            settle(60)
            if (!long) await("the pictures", 40) { nodes().count { node -> node.label().any { it.startsWith("Page ") } } >= 12 }
            settleImages()
        }
    }

    private fun Window.touchTwice(at: Offset) {
        repeat(2) { touch(MotionEvent.ACTION_DOWN, listOf(at)); touch(MotionEvent.ACTION_UP, listOf(at)) }
        settle(60)
    }

    /** Fingers going apart, held at six points on the way. */
    private fun Window.pinchFilm() {
        val middle = activity.window.decorView.run { Offset(width * 0.5f, height * 0.5f) }
        fun fingers(half: Float) = listOf(middle - Offset(half, half), middle + Offset(half, half))
        val from = 50f * density
        touch(MotionEvent.ACTION_DOWN, fingers(from).take(1))
        touch(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), fingers(from))
        strip(File(System.getProperty("polish.out"), "overview-pinch-film.png"), 6) { step -> touch(MotionEvent.ACTION_MOVE, fingers(from * (1f + step * 0.38f))) }
    }

    @Test
    fun render() = render(
        listOf(
            Scene("overview-pages", looks, pageIsContent = true, undo = { pictures(false) }) { overview(false) },
            Scene("overview-strip", looks, pageIsContent = true, undo = { pictures(false) }) { overview(true) },
            Scene("overview-strip-open", looks, pageIsContent = true, undo = { pictures(false) }) {
                overview(true).apply { activity.window.decorView.run { touchTwice(Offset(width * 0.5f, height * 0.5f)) } }
            },
            Scene("overview-pinch", listOf(Look.Dark), pageIsContent = true, undo = { pictures(false) }) { overview(true).apply { pinchFilm() } },
        ),
    )
}
