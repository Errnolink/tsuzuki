package dev.errnolink.tsuzuki.ui.reader

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import dev.errnolink.tsuzuki.reader.engine.GlLimits
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class ReaderCaptureTest {
    private fun page(height: Int, width: Int = 80): ReaderPage {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val stream = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        bitmap.recycle()
        val data = stream.toByteArray()
        return ReaderPage(0, stream = { data.inputStream() }).apply { status = Page.State.Ready }
    }

    @Test
    fun tallPreviewFitsTheCanvasAndKeepsSourceResolutionForSaving() = runBlocking {
        val doc = loadCapturePage(page(16000))!!
        assertTrue(doc.preview.height in 1..GlLimits.maxTextureSize)
        val bytes = renderCapture(listOf(doc), listOf(0f, doc.aspect), CaptureSelection(top = 0f, bottom = 1f))!!
        val output = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        assertEquals(80, output.width)
        assertEquals(80, output.height)
    }

    @Test
    fun aTallPagePreviewStaysWideEnoughToRead() = runBlocking {
        mockkObject(GlLimits)
        try {
            every { GlLimits.maxTextureSize } returns 16384
            val preview = loadCapturePage(page(12000, width = 800))!!.preview
            assertEquals(400 to 6000, preview.width to preview.height)
        } finally {
            unmockkObject(GlLimits)
        }
    }

    @Test
    fun evenANarrowSelectionOnAGiantStripCannotExceedTheOutputLimit() {
        val (_, height) = captureOutputSize(
            CaptureSelection(top = 0f, bottom = 2200f, left = 0f, right = 0.1f),
            preferredWidthPx = 100,
        )
        assertTrue(height in 1..16384)
    }

    @Test
    fun aPageLostAfterPreviewCannotBeSavedAsABlankBand() = runBlocking {
        val doc = loadCapturePage(page(120))!!
        doc.page.stream = null
        assertNull(renderCapture(listOf(doc), listOf(0f, doc.aspect), CaptureSelection(top = 0f, bottom = 1f)))
    }

    @Test
    fun splitStripStartsInsideThePageRatherThanAtItsItemFraction() {
        val progress = WebtoonProgressState(progress = 0.53f, pageIndex = 1, inPageFraction = 0.75f)
        assertEquals(0.75f, capturePageFraction(1, progress), 0.001f)
        assertEquals(0f, capturePageFraction(5, progress), 0.001f)
    }
}
