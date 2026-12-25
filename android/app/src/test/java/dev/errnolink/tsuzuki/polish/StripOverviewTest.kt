package dev.errnolink.tsuzuki.polish

import android.graphics.Bitmap
import android.graphics.Color
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import coil3.SingletonImageLoader
import dev.errnolink.tsuzuki.ui.reader.overview.StripOverviewStateKey
import dev.errnolink.tsuzuki.ui.reader.overview.shareForReader
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.text.NumberFormat
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.abs

/** The overview of a long strip: where a tap lands, what closing and zooming leave alone, and what is loaded for it. */
class StripOverviewTest : RenderScenes() {
    private val Window.host get() = (activity as ReaderActivity).composeReaderHost!!
    private val Window.pages get() = (activity as ReaderActivity).viewModel.state.value.viewerChapters!!.currChapter.pages!!
    private val Window.stripState get() = nodes().first { it.config.contains(StripOverviewStateKey) }.config[StripOverviewStateKey]
    private val Window.place get() = host.webtoonProgressFlow.value.let { it.pageIndex + it.inPageFraction }

    /** The picture cache knows a page by chapter and number, and other tests read this chapter with other pictures. */
    private fun forgetPages() {
        Injekt.get<ChapterCache>().clear()
        SingletonImageLoader.get(app).memoryCache?.clear()
    }

    @After
    fun reset() {
        SampleSource.longStrip = false
        forgetPages()
        Injekt.get<ReaderPreferences>().defaultReadingMode().delete()
        Window.configure(Look.Light)
    }

    private fun SemanticsNode.isTile() = config.getOrNull(SemanticsProperties.Role) == Role.Button && label().any { it.endsWith("%") }
    private fun Window.tiles() = nodes().filter { it.isTile() && it.config.getOrNull(SemanticsProperties.Selected) != null }
    private fun Window.whole(node: SemanticsNode) = node.boundsInWindow.let { it.height > 1.9f * it.width && it.top > 90 * density && it.bottom < activity.window.decorView.height - 80 * density }
    // The reader's sheets wait out of sight while the controls are open, and Settings has a cross too.
    private val Window.cross get() = nodes().firstOrNull { node -> node.layoutInfo.isPlaced && node.label().any { it == "Close" } }
    private val Window.overview get() = cross != null
    private fun Window.tapCross(): Boolean {
        val button = generateSequence(cross) { it.parent }.firstNotNullOfOrNull { it.config.getOrNull(SemanticsActions.OnClick) } ?: return false
        button.action?.invoke()
        settle(60)
        return true
    }
    private fun Window.percent() = nodes().filter { !it.isTile() }.flatMap { it.label() }.first { it.matches(Regex("\\d+%")) }

    private fun Window.openOverview() {
        host.stage!!.onWholeChapter()
        await("the overview", 10) { tiles().isNotEmpty() }
        settle(40)
    }

    private fun Window.touchOnce(at: Offset) {
        touch(MotionEvent.ACTION_DOWN, listOf(at))
        touch(MotionEvent.ACTION_UP, listOf(at))
    }
    private fun Window.touchTwice(at: Offset) { touchOnce(at); touchOnce(at); settle(60) }

    private fun Window.pinch(at: Offset, from: Float, to: Float) {
        fun fingers(half: Float) = listOf(at - Offset(half, half), at + Offset(half, half))
        touch(MotionEvent.ACTION_DOWN, fingers(from).take(1))
        touch(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), fingers(from))
        for (i in 1..10) touch(MotionEvent.ACTION_MOVE, fingers(from + (to - from) * i / 10f))
        touch(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), fingers(to))
        touch(MotionEvent.ACTION_UP, fingers(to).take(1))
        settle(60)
    }

    /** Brightness of [part] of the picture in [Rows] rows, read in the middle of it. */
    private fun Bitmap.rows(part: Rect): FloatArray = FloatArray(Rows * Across) { i ->
        val x = part.left + part.width * (0.2f + 0.6f * (i % Across) / Across)
        val y = part.top + part.height * (i / Across + 0.5f) / Rows
        getPixel(x.toInt().coerceIn(0, width - 1), y.toInt().coerceIn(0, height - 1)).let { (Color.red(it) + Color.green(it) + Color.blue(it)) / 3f }
    }

    /** By how many of [Rows] rows [b] lies lower or higher than [a], and how much they differ then. */
    private fun shift(a: FloatArray, b: FloatArray): Pair<Int, Float> = (-20..20).map { by ->
        var sum = 0f
        var count = 0
        for (row in 24 until Rows - 24) for (x in 0 until Across) { sum += abs(a[row * Across + x] - b[(row + by) * Across + x]); count++ }
        by to sum / count
    }.minBy { it.second }

    private fun Window.reading(): Bitmap {
        (activity as ReaderActivity).viewModel.showMenus(false)
        settleImages()
        await("the open pages", 20) { pages[host.webtoonProgressFlow.value.pageIndex].status is Page.State.Ready }
        settleImages()
        return shot()
    }

    /** One method, because Compose keeps the main dispatcher of the first app a test process starts. */
    @Test
    fun `a tap lands on what it shows, and nothing else moves the reader`() {
        val wrong = mutableListOf<String>()
        fun check(what: String, right: Boolean) {
            println("NOTE $what: $right")
            if (!right) wrong += what
        }

        forgetPages()
        SampleSource.longStrip = true
        Window.configure(Look.Light)
        Injekt.get<ReaderPreferences>().defaultReadingMode().set(ReadingMode.WEBTOON.flagValue)
        with(reader(2, 98)) {
            settleImages()
            val screen = activity.window.decorView.run { Rect(0f, 0f, width.toFloat(), height.toFloat()) }
            host.jumpToWebtoonPosition(9, 0.37f)
            settleImages()
            val stood = place
            fun unmoved(what: String) = check("$what: stood at $stood, stands at $place", abs(place - stood) < 0.002f)

            openOverview()
            unmoved("the overview is open")
            check("far pages stay unloaded: ${pages.filter { it.status is Page.State.Ready }.map { it.index }}", pages.filter { it.index > 20 }.none { it.status is Page.State.Ready })
            check("one tile has the place: ${tiles().filter { it.config[SemanticsProperties.Selected] }.map { it.label() }}", tiles().count { it.config[SemanticsProperties.Selected] } == 1)

            check("the cross closes it", tapCross())
            check("it is closed", !overview)
            unmoved("closed by the cross")

            openOverview()
            activity.onBackPressed()
            settle(40)
            check("back closes it", !overview && !activity.isFinishing)
            unmoved("closed by going back")

            openOverview()
            touchOnce(tiles().first { it.config[SemanticsProperties.Selected] }.boundsInWindow.center)
            settle(60)
            check("a tap on the place being read closes it", !overview)
            unmoved("closed by a tap on the place being read")

            // Twice on a tile opens the strip there, twice in the strip goes back, and the reader stays.
            openOverview()
            val aimed = tiles().first { whole(it) && !it.config[SemanticsProperties.Selected] }.boundsInWindow
            val spot = aimed.center
            val small = shot()
            touchTwice(spot)
            check("twice on a tile opens the strip", overview && tiles().isEmpty())
            unmoved("the strip is open")
            settleImages()
            val large = shot()
            val grown = (screen.width - 32 * density) / aimed.width
            val around = Rect(spot.x - aimed.width * 0.3f, spot.y - 60 * density, spot.x + aimed.width * 0.3f, spot.y + 60 * density)
            val stripLeft = 16 * density + (around.left - aimed.left) * grown
            val inStrip = Rect(stripLeft, spot.y - 60 * density * grown, stripLeft + around.width * grown, spot.y + 60 * density * grown)
            if (inStrip.top > 0 && inStrip.bottom < screen.bottom) shift(small.rows(around), large.rows(inStrip)).let { check("what was tapped stays under the finger: $it", abs(it.first) <= 2 && it.second < 24f) }
            val before = percent()
            drag(screen.center + Offset(0f, 500f), screen.center - Offset(0f, 700f))
            settle(40)
            check("the share follows the strip: $before, then ${percent()}", percent() != before)
            unmoved("the strip was scrolled")
            touchTwice(screen.center)
            check("twice in the strip goes back to the tiles", overview && tiles().isNotEmpty())
            unmoved("back at the tiles")

            pinch(screen.center, 60f * density, 190f * density)
            check("fingers apart open the strip", overview && tiles().isEmpty())
            unmoved("the strip is open by a pinch")
            pinch(screen.center, 190f * density, 60f * density)
            check("fingers together close the strip", overview && tiles().isNotEmpty())
            unmoved("the tiles are back by a pinch")
            tapCross()

            // Tiles before and after the place, of pages the reader has not opened.
            for (way in listOf(900f, 900f, -1400f, 300f)) {
                openOverview()
                drag(screen.center + Offset(0f, way / 2f), screen.center - Offset(0f, way / 2f))
                settleImages()
                settle(60)
                val tile = tiles().filter { whole(it) && !it.config[SemanticsProperties.Selected] }.let { if (way > 0) it.last() else it.first() }
                val name = tile.label().first()
                val rect = tile.boundsInWindow
                val shown = shot()
                touchOnce(rect.center)
                settle(60)
                check("a tap on $name closes the overview", !overview)
                val reader = reading()
                shift(shown.rows(rect), reader.rows(screen)).let { check("a tap on $name lands there, $place: off by ${it.first} of $Rows rows, difference ${it.second}", abs(it.first) <= 1 && it.second < 24f) }
                (activity as ReaderActivity).viewModel.showMenus(true)
                settle(30)
            }

            // In the open strip a tap goes to the line it touches.
            openOverview()
            touchTwice(tiles().first { whole(it) }.boundsInWindow.center)
            drag(screen.center + Offset(0f, 300f), screen.center - Offset(0f, 300f))
            settleImages()
            settle(40)
            val touched = screen.center + Offset(0f, 200f)
            val shown = shot()
            touchOnce(touched)
            settle(60)
            check("a tap in the strip closes the overview", !overview)
            val reader = reading()
            val scale = (screen.width - 32 * density) / screen.width
            val half = 260 * density
            shift(
                shown.rows(Rect(16 * density, touched.y - half * scale, screen.right - 16 * density, touched.y + half * scale)),
                reader.rows(Rect(0f, touched.y - half, screen.right, touched.y + half)),
            ).let { check("a tap in the strip lands on its line, $place: off by ${it.first} of $Rows rows, difference ${it.second}", abs(it.first) <= 1 && it.second < 24f) }
            // While a finger is down the pictures that arrive number the tiles again. The tap still goes to what it touched.
            val percent = NumberFormat.getPercentInstance()
            for (ringed in listOf(true, false)) {
                openOverview()
                val stoodHere = place
                val view = stripState
                val cut = view.cut
                val columns = tiles().map { it.boundsInWindow.left.toInt() }.distinct().size
                val ringedTile = tiles().first { it.config.getOrNull(SemanticsProperties.Selected) == true }
                val ring = ringedTile.boundsInWindow.center
                // Beside the one being read, so it stays on screen when the tiles take new numbers.
                val node = tiles().filter { it.config.getOrNull(SemanticsProperties.Selected) == ringed }.minBy { (it.boundsInWindow.center - ring).getDistance() }
                val index = (0 until cut.tiles.size).first { percent.format(cut.progress(cut.tiles[it]).toDouble()) == node.label().first() }
                val top = cut.spotAt(cut.tiles[index])
                val at = node.boundsInWindow.center
                touch(MotionEvent.ACTION_DOWN, listOf(at))
                // One row more above the tile that is kept: every tile takes the number of the one a row before it.
                view.learn { page -> cut.heights[page] + if (page == 0) view.cut.screen * columns + 1f else 0f }
                settle(2)
                check("the tile under the finger is numbered again: ${view.cut.tileAt(cut.yOf(top))} instead of $index", view.cut.tileAt(cut.yOf(top)) != index)
                touch(MotionEvent.ACTION_UP, listOf(at))
                settle(60)
                val name = if (ringed) "the tile being read" else "the tile at ${node.label()}"
                check("a tap held across it on $name closes the overview", !overview)
                if (ringed) check("a held tap on the tile being read leaves the reader: stood at $stoodHere, stands at $place", abs(place - stoodHere) < 0.002f) else {
                    val parts = host.stripReader.parts(top.page)
                    val height = parts.sum().let { if (it > 0f) it * host.stripReader.measure!!.inner else cut.heights[top.page] }
                    val wanted = top.page + shareForReader(cut.inside(top, height), height, host.stripReader.measure!!.gap, parts)
                    check("a held tap on $name lands on the picture touched: stood to land at $wanted, stands at $place", abs(place - wanted) < 0.002f)
                }
            }
            close()
        }
        assertEquals(emptyList<String>(), wrong)
    }

    private companion object {
        const val Rows = 160
        const val Across = 24
    }
}
