package dev.errnolink.tsuzuki.polish

import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import coil3.SingletonImageLoader
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.abs

/** Where a reader stands when the pages it needs are not known yet, and after a drag nobody finished. */
class ReaderPlaceTest : RenderScenes() {
    private val preferences get() = Injekt.get<ReaderPreferences>()
    private val Window.host get() = (activity as ReaderActivity).composeReaderHost!!
    private val Window.page get() = (activity as ReaderActivity).viewModel.state.value.currentPage

    @After
    fun reset() {
        preferences.defaultReadingMode().delete()
        Window.configure(Look.Light)
    }

    private fun open(mode: ReadingMode, menus: Boolean = false): Window {
        Window.configure(Look.Light)
        preferences.defaultReadingMode().set(mode.flagValue)
        return reader(2, 98, menus = menus).apply { settleImages() }
    }

    /** One method, because Compose keeps the main dispatcher of the first app a test process starts. */
    @Test
    fun `the place holds without known pages, and a drag that was cancelled goes nowhere`() {
        val wrong = mutableListOf<String>()
        fun check(what: String, right: Boolean) {
            println("NOTE $what: $right")
            if (!right) wrong += what
        }

        fun Window.checkPlace(what: String, page: Int, inPage: Float) = host.webtoonProgressFlow.value.let {
            check("$what: ${it.pageIndex}/${it.inPageFraction}, wanted $page/$inPage", it.pageIndex == page && abs(it.inPageFraction - inPage) < 0.02f)
        }

        open(ReadingMode.WEBTOON).apply {
            host.jumpToWebtoonPosition(17, 0.6f)
            settleImages()
            checkPlace("a jump into a page nobody opened", 17, 0.6f)
            host.jumpToWebtoonPosition(17, 0.6f)
            settleImages()
            SingletonImageLoader.get(app).memoryCache!!.clear()
            val again = restoredAfterDeath()
            again.settleImages()
            again.checkPlace("the strip after Android ended the app", 17, 0.6f)
            again.close()
        }

        // What Android sends when it takes the finger away, as for the way back from an edge.
        for (mode in listOf(ReadingMode.RIGHT_TO_LEFT, ReadingMode.WEBTOON)) open(mode, menus = true).apply {
            val before = page
            val slider = bounds("Page")
            val upright = slider.height > slider.width
            val from = if (upright) Offset(slider.center.x, slider.top + 60f) else Offset(slider.right - 60f, slider.center.y)
            val to = if (upright) Offset(slider.center.x, slider.bottom - 60f) else Offset(slider.left + 60f, slider.center.y)
            drag(from, to, lift = false)
            touch(MotionEvent.ACTION_CANCEL, listOf(to))
            settle(60)
            check("$mode: a cancelled drag left page $before for $page", page == before)
            drag(from, to)
            settle(60)
            check("$mode: a drag that ends goes from page $before to $page", page != before)
            close()
        }
        assertEquals(emptyList<String>(), wrong)
    }
}
