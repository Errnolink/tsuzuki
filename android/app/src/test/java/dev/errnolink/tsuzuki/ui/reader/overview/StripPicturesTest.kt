package dev.errnolink.tsuzuki.ui.reader.overview

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import coil3.size.Size
import coil3.transform.Transformation
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import io.mockk.every
import io.mockk.mockk
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class StripPicturesTest {
    private suspend fun firstBand(turned: Bitmap): Bitmap {
        val stream = ByteArrayOutputStream()
        val raw = Bitmap.createBitmap(turned.height, turned.width, Bitmap.Config.ARGB_8888)
        raw.compress(Bitmap.CompressFormat.PNG, 100, stream)
        raw.recycle()
        val data = stream.toByteArray()
        val page = ReaderPage(0, stream = { data.inputStream() }).apply { status = Page.State.Ready }
        val turn = object : Transformation() {
            override val cacheKey = "turn"
            override suspend fun transform(input: Bitmap, size: Size) = turned
        }
        val reader = mockk<StripReader>()
        every { reader.turns } returns listOf(turn)
        val shape = StripShape(turned.height.toFloat() / turned.width, turned = true)
        val file = StripFile(turned.height, turned.width, shape)
        return decodeStripBand(page, file, reader, band = 0, target = turned.width)!!.asAndroidBitmap()
    }

    @Test
    fun croppingReleasesTheLargeTurnedPageButNotItsBand() = runBlocking {
        val whole = Bitmap.createBitmap(40, 160, Bitmap.Config.ARGB_8888)
        val band = firstBand(whole)
        assertEquals(60, band.height)
        assertFalse(band.isRecycled)
        assertTrue(whole.isRecycled)
    }

    @Test
    fun fullHeightBandStillOwnsTheOriginalPixels() = runBlocking {
        val whole = Bitmap.createBitmap(40, 50, Bitmap.Config.ARGB_8888).copy(Bitmap.Config.ARGB_8888, false)
        assertFalse(firstBand(whole).isRecycled)
    }
}
