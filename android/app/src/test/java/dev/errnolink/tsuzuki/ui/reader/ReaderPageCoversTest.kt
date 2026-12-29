package dev.errnolink.tsuzuki.ui.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntRect
import dev.errnolink.tsuzuki.ui.reader.stage.ReaderStageState
import dev.errnolink.tsuzuki.ui.reader.stage.StageColor
import dev.errnolink.tsuzuki.ui.reader.stage.StagePose
import dev.errnolink.tsuzuki.ui.reader.stage.topShadeAlpha
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.roundToInt

class ReaderPageCoversTest {

    private val control = 0xFFFF0000.toInt()

    /** Green and blue only, and different in every column, so nothing of [control] is on the page. */
    private fun pageAt(x: Int, y: Int) = (0xFF shl 24) or (60 + x shl 8) or if (y < 80) 200 else 40

    private fun picture(width: Int = 100, height: Int = 160, vararg controls: IntRect) = CopiedPage().apply {
        resize(width, height)
        for (y in 0 until height) for (x in 0 until width) {
            pixels[y * width + x] = if (controls.any { x in it.left until it.right && y in it.top until it.bottom }) control else pageAt(x, y)
        }
    }

    private fun CopiedPage.at(x: Int, y: Int) = pixels[y * width + x]
    private fun red(color: Int) = color shr 16 and 0xFF
    private fun CopiedPage.showsControls() = pixels.any { red(it) > 0 }

    private fun covers(beside: List<IntRect> = emptyList(), row: IntRect = IntRect.Zero, top: IntRect = IntRect.Zero) = PageCovers(beside, row, top)

    @Test
    fun `the page beside the bars takes their place and the rest stays as it was`() {
        val row = IntRect(5, 130, 95, 150)
        val top = IntRect(5, 10, 95, 30)
        val page = picture(controls = arrayOf(row, top))
        assertTrue(covers(row = row, top = top).takeOut(page))
        assertFalse(page.showsControls())
        for (y in 0 until 160) for (x in 0 until 100) assertEquals(pageAt(x, y), page.at(x, y), "$x, $y")
    }

    @Test
    fun `bars that reach the edge take the only side there is`() {
        val row = IntRect(0, 130, 100, 160)
        val top = IntRect(0, 0, 100, 30)
        val page = picture(controls = arrayOf(row, top))
        assertTrue(covers(row = row, top = top).takeOut(page))
        assertFalse(page.showsControls())
        assertEquals(pageAt(50, 129), page.at(50, 159))
        assertEquals(pageAt(50, 30), page.at(50, 0))
    }

    @Test
    fun `a bar past the edge of the copy is cut there`() {
        val row = IntRect(-20, 130, 120, 190)
        val page = picture(controls = arrayOf(row))
        assertTrue(covers(row = row).takeOut(page))
        assertFalse(page.showsControls())
    }

    @Test
    fun `a bar over the end of the page goes over from page to ground`() {
        val row = IntRect(0, 60, 100, 100)
        val page = picture(controls = arrayOf(row))
        assertTrue(covers(row = row).takeOut(page))
        val blues = (60 until 100).map { page.at(50, it) and 0xFF }
        assertEquals(blues.sortedDescending(), blues)
        assertTrue(blues.first() > 190 && blues.last() < 50, "$blues")
    }

    @Test
    fun `a slider that touches the row leaves nothing in it`() {
        val slider = IntRect(90, 40, 100, 130)
        val row = IntRect(5, 130, 100, 150)
        val page = picture(controls = arrayOf(slider, row))
        assertTrue(covers(listOf(slider), row).takeOut(page))
        assertFalse(page.showsControls())
        assertEquals(60 + 87, page.at(95, 100) shr 8 and 0xFF, "the mean of the four columns beside it")
    }

    @Test
    fun `a copy with no page between or beside the bars is of no use`() {
        val row = IntRect(0, 60, 100, 100)
        assertFalse(covers(row = row, top = IntRect(0, 0, 100, 59)).takeOut(picture(controls = arrayOf(row))))
        assertFalse(covers(row = IntRect(0, 0, 100, 160)).takeOut(picture()))
    }

    /** A window of 400 by 640 with the page 40 pixels from its left side, copied at a quarter of its size. */
    private val area = Rect(40f, 0f, 440f, 640f)
    private val stage = ReaderStageState().apply {
        viewport = Size(400f, 640f)
        origin = Offset(40f, 0f)
        topLineAt = Rect(60f, 24f, 420f, 64f)
        topEdge = 64f
        rowAt = Rect(60f, 540f, 420f, 600f)
        noticeAt = Rect(180f, 80f, 300f, 110f)
        runBlocking { progress.snapTo(1f) }
    }

    private fun inCopy(part: Rect) = IntRect(
        ((part.left - 40f) / 4).roundToInt(), (part.top / 4).roundToInt(), ((part.right - 40f) / 4).roundToInt(), (part.bottom / 4).roundToInt(),
    )

    @Test
    fun `controls are found where they stand in the window`() {
        stage.pose = { StagePose(0.5f, 0f, 0f) }
        val page = picture(controls = arrayOf(inCopy(stage.topLineAt), inCopy(stage.rowAt), inCopy(stage.noticeAt)))
        assertTrue(stage.covers(area, 100, 160, Density(1f)).takeOut(page))
        assertFalse(page.showsControls())
        assertEquals(pageAt(50, 140), page.at(50, 140))
    }

    @Test
    fun `the shade over a page that goes on behind the top line is taken off`() {
        stage.pose = { StagePose(1f, 0f, 0f) }
        stage.noticeAt = Rect.Zero
        val page = picture(controls = arrayOf(inCopy(stage.topLineAt), inCopy(stage.rowAt)))
        fun dark(color: Int, over: Float, shift: Int) =
            ((color shr shift and 0xFF) * (1 - over) + (listOf(StageColor.blue, StageColor.green, StageColor.red)[shift / 8] * 255) * over).roundToInt() shl shift
        for (y in 0 until 32) for (x in 0 until 100) {
            val over = topShadeAlpha((y + 0.5f) / 32)
            val color = page.at(x, y)
            page.pixels[y * 100 + x] = (0xFF shl 24) or dark(color, over, 16) or dark(color, over, 8) or dark(color, over, 0)
        }
        assertTrue(stage.covers(area, 100, 160, Density(1f)).takeOut(page))
        for (y in 0 until 40) for (x in 0 until 100) for (shift in 0..16 step 8) {
            val off = abs((page.at(x, y) shr shift and 0xFF) - (pageAt(x, y) shr shift and 0xFF))
            assertTrue(off <= 4, "$off at $x, $y")
        }
    }
}
