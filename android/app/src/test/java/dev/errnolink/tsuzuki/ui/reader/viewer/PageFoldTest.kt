package dev.errnolink.tsuzuki.ui.reader.viewer

import android.app.Application
import android.graphics.Rect
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowLayoutInfo
import dev.errnolink.tsuzuki.polish.SampleFold
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class PageFoldTest {
    private val upright = Rect(700, 0, 700, 1680)

    private fun fold(vararg folds: FoldingFeature) = WindowLayoutInfo(folds.toList()).separatingFold()

    @Test
    fun `the system is asked from Android 12L on`() {
        assertFalse(systemKnowsFolds(31))
        assertTrue(systemKnowsFolds(32))
        assertTrue(systemKnowsFolds(36))
    }

    @Test
    fun `only an upright fold that separates two halves counts`() {
        assertNull(fold())
        assertEquals(upright, fold(SampleFold(upright)))
        assertNull("flat glass", fold(SampleFold(upright, FoldingFeature.State.FLAT)))
        assertNotNull("two screens lying flat", fold(SampleFold(upright, FoldingFeature.State.FLAT, hinge = true)))
        assertNull("across", fold(SampleFold(Rect(0, 840, 1400, 840), orientation = FoldingFeature.Orientation.HORIZONTAL)))
    }

    @Test
    fun `a fold near an edge does not make two pages`() {
        assertEquals(PageFold(666, 734), pageFold(666, 734, 1400))
        assertNull(pageFold(200, 268, 1400))
        assertNull(pageFold(1200, 1268, 1400))
        assertNull("the window is on one screen", pageFold(-34, 0, 1400))
        assertNull(pageFold(666, 734, 0))
    }

    private val pages = DoublePageLayoutPolicy.calculateDimensions(900f, 1300f, 900f, 1300f, 0f)

    private fun beside(scale: ReaderScaleType, fold: PageFold = PageFold(666, 734), gap: Float = 0f, pages: DoublePageDimensions = this.pages, height: Float = 1680f) =
        DoublePageLayoutPolicy.calculateBesideFold(scale, pages, fold, gap, 1400f, height)

    @Test
    fun `each page is as large as its side allows`() {
        assertEquals(FoldedSpread(w1 = 666, w2 = 666, height = 962, gap = 68, gapLeft = 666), beside(ReaderScaleType.FitScreen))
        assertEquals(beside(ReaderScaleType.FitScreen), beside(ReaderScaleType.SmartFit))
        assertEquals(beside(ReaderScaleType.FitScreen), beside(ReaderScaleType.FitWidth))
        assertEquals("the height decides on a low screen", 600, beside(ReaderScaleType.FitScreen, height = 600f)!!.height)
        assertEquals("the narrower side decides", 500, beside(ReaderScaleType.FitScreen, PageFold(500, 568))!!.w1)
    }

    @Test
    fun `small pages grow only where they did before`() {
        val small = DoublePageLayoutPolicy.calculateDimensions(300f, 400f, 300f, 400f, 0f)
        assertEquals(300, beside(ReaderScaleType.FitScreen, pages = small)!!.w1)
        assertEquals(666, beside(ReaderScaleType.SmartFit, pages = small)!!.w1)
    }

    @Test
    fun `pages larger than their side are left as they were`() {
        assertNull(beside(ReaderScaleType.OriginalSize))
        assertNull(beside(ReaderScaleType.FitHeight))
        assertNotNull(beside(ReaderScaleType.FitHeight, height = 900f))
    }

    @Test
    fun `the gap a reader chose stays when it is wider than the fold`() {
        assertEquals(PageFold(652, 748), DoublePageLayoutPolicy.gapAtFold(PageFold(666, 734), 96f))
        assertEquals(PageFold(666, 734), DoublePageLayoutPolicy.gapAtFold(PageFold(666, 734), 48f))
    }

    @Test
    fun `the gap stays on the fold while the spread is drawn larger, and never leaves the screen`() {
        // Pages of different widths: the middle of the spread is not the middle of the gap.
        val uneven = FoldAlignment(share = 534f / 1168f, centre = 700f)
        val space = IntSize(1400, 1680)
        assertEquals(IntOffset(166, 359), uneven.align(IntSize(1168, 962), space, LayoutDirection.Ltr))
        assertEquals(uneven.align(IntSize(1168, 962), space, LayoutDirection.Ltr), uneven.align(IntSize(1168, 962), space, LayoutDirection.Rtl))
        val large = uneven.align(IntSize(1390, 1145), space, LayoutDirection.Ltr)
        assertTrue("$large", large.x in 0..10)
        val larger = uneven.align(IntSize(2336, 1924), space, LayoutDirection.Ltr)
        assertEquals(0, larger.y)
        assertTrue("$larger", larger.x in (1400 - 2336)..0)
    }
}
