package dev.errnolink.tsuzuki.ui.reader.viewer

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import dev.errnolink.tsuzuki.reader.TestPageFixtures
import dev.errnolink.tsuzuki.reader.engine.decode.EdgeShade
import dev.errnolink.tsuzuki.reader.engine.decode.edgeShade
import dev.errnolink.tsuzuki.reader.engine.decode.drawEdgePixels
import dev.errnolink.tsuzuki.reader.engine.decode.readEdgePixels
import dev.errnolink.tsuzuki.reader.engine.domain.CheckTallPageUseCase
import dev.errnolink.tsuzuki.reader.engine.model.ReaderChapter
import dev.errnolink.tsuzuki.reader.engine.model.ReaderPage
import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.ConscryptMode
import tachiyomi.domain.chapter.model.Chapter

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class ReaderJitterRobolectricTest {

    private fun makeChapter(id: Long): ReaderChapter =
        ReaderChapter(Chapter.create().copy(id = id, url = "/ch/$id", name = "Ch $id"))

    @Test
    fun probeAspectRatioPopulatesNormalAndWideSpreadWithoutFullDecode() {
        val ch = makeChapter(91L)
        val normalBytes = TestPageFixtures.generateNormalPages(count = 1).first()
        val spreadBytes = TestPageFixtures.generateWideSpread()
        val useCase = CheckTallPageUseCase()

        val normalPage =
            ReaderPage(0, "u0", "i0", stream = { ByteArrayInputStream(normalBytes) }).apply {
                chapter = ch
            }
        val spreadPage =
            ReaderPage(1, "u1", "i1", stream = { ByteArrayInputStream(spreadBytes) }).apply {
                chapter = ch
            }

        val normalRatio = useCase.probeAspectRatio(normalPage)
        val spreadRatio = useCase.probeAspectRatio(spreadPage)

        assertEquals(
            TestPageFixtures.NORMAL_WIDTH.toFloat() / TestPageFixtures.NORMAL_HEIGHT.toFloat(),
            normalRatio,
            0.001f,
        )
        assertEquals(normalRatio, normalPage.aspectRatio, 0.0001f)
        assertEquals(
            TestPageFixtures.WIDE_SPREAD_WIDTH.toFloat() / TestPageFixtures.WIDE_SPREAD_HEIGHT.toFloat(),
            spreadRatio,
            0.001f,
        )
        assertEquals(spreadRatio, spreadPage.aspectRatio, 0.0001f)
    }

    /** A page whose edge changes colour every few pixels, so reading the wrong ones shows. */
    private fun pageWithEdges(width: Int, height: Int, dark: Float): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
            val random = kotlin.random.Random(width * 31 + height)
            for (y in 0 until height) for (x in 0 until width) {
                if (x != 0 && y != 0 && x != width - 1 && y != height - 1) continue
                val v = if (random.nextFloat() < dark) random.nextInt(60) else 196 + random.nextInt(60)
                bitmap.setPixel(x, y, android.graphics.Color.rgb(v, v, v))
            }
        }

    @Test
    fun theSmallEdgeDrawingHoldsTheSamePixelsAsThePage() {
        for ((width, height) in listOf(1080 to 1600, 800 to 4_000, 2400 to 1600, 37 to 53)) {
            val soft = pageWithEdges(width, height, dark = 0.5f)
            val columns = 0 until width step maxOf(1, width / 16)
            val rows = 0 until height step maxOf(1, height / 16)
            val expected =
                columns.map { soft.getPixel(it, 0) } + columns.map { soft.getPixel(it, height - 1) } +
                    rows.map { soft.getPixel(0, it) } + rows.map { soft.getPixel(width - 1, it) }
            // Robolectric cannot draw a HARDWARE bitmap, so this draws the soft one on a soft canvas.
            val small = Bitmap.createBitmap(maxOf(columns.count(), rows.count()), 4, Bitmap.Config.ARGB_8888)
            drawEdgePixels(android.graphics.Canvas(small), soft, columns, rows)
            assertEquals("$width x $height", expected, readEdgePixels(small, columns.count(), rows.count()).toList())
        }
    }

    @Test
    fun hardwareAndSoftwarePagesGetTheSameShade() {
        for ((dark, shade) in listOf(0.95f to EdgeShade.Dark, 0.05f to EdgeShade.Light)) {
            val soft = pageWithEdges(1080, 1600, dark)
            assertEquals(shade, edgeShade(soft))
            assertEquals(shade, edgeShade(soft.copy(Bitmap.Config.HARDWARE, false)))
        }
    }

    @Test
    fun aKnownShadeFollowsTheReaderThemeAndTheTransformations() = kotlinx.coroutines.runBlocking {
        val page = ReaderPage(0).apply { chapter = makeChapter(92L) }
        val grey = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.GRAY) }
        val found = page.findBackground("", grey)!!
        assertEquals(Color.White, found.shade.color(Color.White))
        assertEquals("A new theme colour is used at once", Color.Black, page.knownBackground("")!!.shade.color(Color.Black))
        assertEquals("Cropped pages have other edges", null, page.knownBackground("crop"))
    }
}
