package dev.errnolink.tsuzuki.polish

import android.graphics.Bitmap
import android.graphics.Rect
import androidx.compose.ui.geometry.Offset
import androidx.window.layout.FoldingFeature
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import eu.kanade.tachiyomi.ui.reader.viewer.pager.PagerConfig
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.abs
import androidx.compose.ui.geometry.Rect as Place

/** Two pages of the real reader with the fold of a foldable between them. */
class HingePagesTest : RenderScenes() {
    private val preferences get() = Injekt.get<ReaderPreferences>()
    private val Window.model get() = (activity as ReaderActivity).viewModel
    private val Window.host get() = (activity as ReaderActivity).composeReaderHost!!
    private val Window.page get() = model.state.value.currentPage
    private val wrong = mutableListOf<String>()

    private fun check(what: String, right: Boolean) {
        println("NOTE $what: $right")
        if (!right) wrong += what
    }

    @After
    fun reset() {
        SampleFolds.remove()
        preferences.defaultReadingMode().delete()
        preferences.pageLayout().delete()
        preferences.imageScaleType().delete()
        Window.configure(Look.Light)
    }

    private fun open(mode: ReadingMode, room: Room, layout: Int = PagerConfig.PageLayout.DOUBLE_PAGES): Window {
        Window.configure(Look.Light, room)
        preferences.pageLayout().set(layout)
        preferences.defaultReadingMode().set(mode.flagValue)
        return reader(2, 98, menus = false).apply { host.jumpToPageIndex(12); settleImages() }
    }

    private fun Window.fold(fold: SampleFold?) { SampleFolds.set(fold); settle(20) }

    /** The pages of the spread, the left one first. */
    private fun Window.spread(): List<Place> = pictures().filter { it.width > 100 }.sortedBy { it.left }

    private fun near(a: Float, b: Float) = abs(a - b) <= 1.01f

    /** Both pages whole, each against its side of the fold. */
    private fun Window.besideFold(what: String, left: Int, right: Int, from: Int = 0) {
        val pages = spread()
        val sheet = activity.window.decorView
        check(
            "$what: $pages beside $left to $right",
            pages.size == 2 && pages[0].left >= from - 0.5f && near(pages[0].right, left.toFloat()) && pages[0].right <= left + 0.5f &&
                near(pages[1].left, right.toFloat()) && pages[1].left >= right - 0.5f && pages[1].right <= sheet.width + 0.5f &&
                pages.all { it.top >= 0 && it.bottom <= sheet.height && abs(it.height / it.width - 1300f / 900f) < 0.01f },
        )
    }

    /** How different a page looks from another picture of a page, whatever their sizes. */
    private fun difference(a: Bitmap, at: Place, b: Bitmap, bt: Place): Int {
        var sum = 0
        for (y in 1..30) for (x in 1..20) {
            fun gray(bitmap: Bitmap, place: Place) =
                bitmap.getPixel((place.left + place.width * x / 21).toInt(), (place.top + place.height * y / 31).toInt()) shr 8 and 0xFF
            sum += abs(gray(a, at) - gray(b, bt))
        }
        return sum / 600
    }

    /** One method, because Compose keeps the main dispatcher of the first app a test process starts. */
    @Test
    fun `the fold stands between the pages, and everyone else reads as before`() {
        SampleFolds.install()
        val room = Room.Foldable
        val hinge = SampleFolds.middle(room, 68)
        val glass = SampleFolds.middle(room, 0)

        for (mode in listOf(ReadingMode.RIGHT_TO_LEFT, ReadingMode.LEFT_TO_RIGHT)) open(mode, room).apply {
            val plain = shot()
            val before = spread()
            val page = page
            fold(glass.copy(state = FoldingFeature.State.FLAT))
            check("$mode, flat glass", shot().sameAs(plain))
            fold(glass.copy(orientation = FoldingFeature.Orientation.HORIZONTAL, bounds = Rect(0, 840, 1400, 840)))
            check("$mode, a fold across the pages", shot().sameAs(plain))
            fold(SampleFold(Rect(200, 0, 268, 1680), hinge = true))
            check("$mode, a fold near the edge of the window", shot().sameAs(plain))
            fold(glass)
            besideFold("$mode, half closed", 700, 700)
            check("$mode, page ${page + 1} is still there", this.page == page)
            fold(hinge)
            besideFold("$mode, hinge", 666, 734)
            val now = shot()
            val after = spread()
            check(
                "$mode, the pages keep their sides",
                before.size == 2 && after.size == 2 &&
                    difference(plain, before[0], now, after[0]) * 2 < difference(plain, before[0], now, after[1]) &&
                    difference(plain, before[1], now, after[1]) * 2 < difference(plain, before[1], now, after[0]),
            )
            check("$mode, page ${page + 1} is still there with a hinge", this.page == page)
            // Two taps to zoom, two to go back.
            val spot = Offset(400f, 800f)
            repeat(2) { press(spot) }
            settle(60)
            val large = spread().maxOf { it.height }
            repeat(2) { press(spot) }
            settle(60)
            repeat(2) { if (spread().maxOf { it.height } > after.maxOf { it.height } + 2) { repeat(2) { press(spot) }; settle(60) } }
            check("$mode, zoomed from ${after[0].height} to $large", large > after[0].height * 1.2f)
            besideFold("$mode, zoomed and back", 666, 734)
            fold(null)
            check("$mode, without a fold again", shot().sameAs(plain))
            close()
        }

        // The sizes a reader can choose: where the pages do not fit beside the fold, they are drawn as before.
        for (scale in 1..6) {
            preferences.imageScaleType().set(scale)
            open(ReadingMode.RIGHT_TO_LEFT, room).apply {
                val plain = shot()
                fold(hinge)
                if (scale == 4 || scale == 5) check("size $scale as before", shot().sameAs(plain)) else besideFold("size $scale", 666, 734)
                close()
            }
            SampleFolds.set(null)
        }
        preferences.imageScaleType().delete()

        // The notch of a phone on its side is at the left, so the pages do not start where the window does.
        open(ReadingMode.RIGHT_TO_LEFT, Room.Landscape).apply {
            fold(SampleFolds.middle(Room.Landscape, 0))
            besideFold("on its side with a notch", 892, 892, from = 72)
            close()
        }
        SampleFolds.set(null)

        val asked = SampleFolds.asked
        for ((mode, layout) in listOf(
            ReadingMode.RIGHT_TO_LEFT to PagerConfig.PageLayout.SINGLE_PAGE,
            ReadingMode.WEBTOON to PagerConfig.PageLayout.DOUBLE_PAGES,
        )) open(mode, room, layout).apply {
            val plain = shot()
            fold(hinge)
            check("$mode, one page or a strip", shot().sameAs(plain))
            close()
            SampleFolds.set(null)
        }
        check("one page and strips do not ask for the fold", SampleFolds.asked == asked)

        // The outer screen of a foldable is a phone. Each change makes the reader again.
        preferences.pageLayout().set(PagerConfig.PageLayout.DOUBLE_PAGES)
        open(ReadingMode.RIGHT_TO_LEFT, Room.Phone).apply {
            val page = page
            val shown = mutableSetOf(page)
            fun at(what: String) { shown += this.page; check("$what: page ${this.page + 1}", this.page == page) }
            SampleFolds.set(hinge)
            turn(Look.Light, Room.Foldable)
            at("unfolded")
            besideFold("unfolded", 666, 734)
            SampleFolds.set(SampleFold(Rect(0, 806, 1680, 874), orientation = FoldingFeature.Orientation.HORIZONTAL, hinge = true))
            turn(Look.Light, Room.TabletLandscape)
            at("turned")
            SampleFolds.set(hinge)
            turn(Look.Light, Room.Foldable)
            at("turned back")
            besideFold("turned back", 666, 734)
            SampleFolds.set(null)
            turn(Look.Light, Room.Phone)
            at("folded")
            close()
        }
        assertEquals(emptyList<String>(), wrong)
    }
}
