package dev.errnolink.tsuzuki.ui.reader

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReaderUiV3LogicTest {

    @Test
    fun `a capture of half the width is half the source width`() {
        assertEquals(500 to 1500, captureOutputSize(CaptureSelection(top = 0f, bottom = 1.5f, left = 0.25f, right = 0.75f), preferredWidthPx = 500))
    }

    @Test
    fun `lighting warmth color scales alpha monotonically and round-trips safely`() {
        assertEquals(0, lightingWarmthColor(0))
        val c30 = lightingWarmthColor(30)
        val c80 = lightingWarmthColor(80)
        assertTrue(((c80 ushr 24) and 0xFF) > ((c30 ushr 24) and 0xFF))
        assertEquals(255, (c80 ushr 16) and 0xFF)
        assertEquals(166, (c80 ushr 8) and 0xFF)
        assertEquals(72, c80 and 0xFF)
        assertEquals(80, warmthPercentFromColor(c80))
        assertEquals(0, warmthPercentFromColor(0x6600AAFF))

        assertEquals("System", formatBrightnessLabel(0, "System"))
        assertEquals("-45%", formatBrightnessLabel(-45, "System"))
        assertEquals("+60%", formatBrightnessLabel(60, "System"))
    }

    @Test
    fun `a selection across a seam splits into the two page slices it covers`() {
        val tops = captureDocumentTops(listOf(2f, 3f, 1.5f))
        assertEquals(listOf(0f, 2f, 5f, 6.5f), tops)

        val slices = captureSlices(CaptureSelection(top = 1.5f, bottom = 3.5f), tops)
        assertEquals(2, slices.size)
        assertEquals(0, slices[0].pageIndex)
        assertEquals(0.75f, slices[0].fromFraction, 0.0001f)
        assertEquals(1f, slices[0].toFraction, 0.0001f)
        assertEquals(1, slices[1].pageIndex)
        assertEquals(0f, slices[1].fromFraction, 0.0001f)
        assertEquals(0.5f, slices[1].toFraction, 0.0001f)
        assertEquals(2f, slices.sumOf { it.docHeight.toDouble() }.toFloat(), 0.0001f)
    }

    @Test
    fun `capture edges stay inside the document and never cross`() {
        val sel = CaptureSelection(top = 1f, bottom = 2f, left = 0.2f, right = 0.8f)
        assertEquals(0f, moveCaptureEdge(sel, CaptureEdge.Top, docY = -3f, fraction = 0f, documentHeight = 6f, minHeight = 0.1f).top, 0.0001f)
        assertEquals(1.9f, moveCaptureEdge(sel, CaptureEdge.Top, docY = 5f, fraction = 0f, documentHeight = 6f, minHeight = 0.1f).top, 0.0001f)
        assertEquals(6f, moveCaptureEdge(sel, CaptureEdge.Bottom, docY = 9f, fraction = 0f, documentHeight = 6f, minHeight = 0.1f).bottom, 0.0001f)
        assertEquals(1.1f, moveCaptureEdge(sel, CaptureEdge.Bottom, docY = 0f, fraction = 0f, documentHeight = 6f, minHeight = 0.1f).bottom, 0.0001f)
        assertEquals(0.65f, moveCaptureEdge(sel, CaptureEdge.Left, docY = 0f, fraction = 0.95f, documentHeight = 6f, minHeight = 0.1f).left, 0.0001f)
        assertEquals(1f, moveCaptureEdge(sel, CaptureEdge.Right, docY = 0f, fraction = 1.4f, documentHeight = 6f, minHeight = 0.1f).right, 0.0001f)
    }

    @Test
    fun `edge hit test finds the nearest edge and ignores the interior`() {
        val r = 40f
        assertEquals(CaptureEdge.Top, hitTestCaptureEdge(500f, 210f, 100f, 200f, 900f, 800f, r))
        assertEquals(CaptureEdge.Bottom, hitTestCaptureEdge(500f, 790f, 100f, 200f, 900f, 800f, r))
        assertEquals(CaptureEdge.Left, hitTestCaptureEdge(110f, 500f, 100f, 200f, 900f, 800f, r))
        assertEquals(CaptureEdge.Right, hitTestCaptureEdge(890f, 500f, 100f, 200f, 900f, 800f, r))
        assertEquals(CaptureEdge.Top, hitTestCaptureEdge(110f, 205f, 100f, 200f, 900f, 800f, r))
        assertNull(hitTestCaptureEdge(500f, 500f, 100f, 200f, 900f, 800f, r))
    }

    @Test
    fun `a long capture keeps the source width until it would pass the height cap`() {
        assertEquals(800 to 2400, captureOutputSize(CaptureSelection(top = 0f, bottom = 3f), preferredWidthPx = 800))
        val (w, h) = captureOutputSize(CaptureSelection(top = 0f, bottom = 40f), preferredWidthPx = 800, maxHeightPx = 16_384)
        assertEquals(16_384, h)
        assertEquals(410, w)
    }

    @Test
    fun `vertical webtoon minimap stays bounded`() {
        val fallbackPos = resolveWebtoonMinimapPosition(currentPage = 4, totalPages = 10, progress = 0f)
        assertEquals(3, fallbackPos.centerPageIndex)
        assertEquals(0f, fallbackPos.inPageFraction, 0.001f)

        val midPos = resolveWebtoonMinimapPosition(currentPage = 4, totalPages = 10, progress = 0.35f)
        assertEquals(3, midPos.centerPageIndex)
        assertEquals(0.5f, midPos.inPageFraction, 0.001f)
    }

    @Test
    fun `bitmap factory cannot silently round a tall strip down to an unsafe sample`() {
        val sample = computeThumbSampleSize(900, 23999, 480, 8000)
        assertEquals(4, sample)
        assertTrue(23999 / Integer.highestOneBit(sample) <= 8000)
    }

    @Test
    fun `tall webtoon strips slice top thumbnail region while normal pages sample proportionally`() {
        val tall = computeTallThumbRegion(outWidth = 720, outHeight = 9000)
        assertNotNull(tall)
        assertEquals(PixelCropBounds(0, 0, 720, 1296), tall)
        assertEquals(1, computeThumbSampleSize(tall!!.width, tall.height, targetWidthPx = 420))

        // Full-strip decode stays reasonably sharp horizontally without hitting bitmap limits
        assertEquals(4, computeThumbSampleSize(outWidth = 720, outHeight = 9000, targetWidthPx = 220, maxHeightPx = 2400))

        // Standard portrait manga page does not crop and samples by column width
        assertNull(computeTallThumbRegion(outWidth = 1200, outHeight = 1800))
        assertEquals(2, computeThumbSampleSize(outWidth = 1200, outHeight = 1800, targetWidthPx = 420))
    }
}
