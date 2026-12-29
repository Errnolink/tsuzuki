package dev.errnolink.tsuzuki.ui.reader.stage

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.loader.PageLoader
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter

@OptIn(ExperimentalCoroutinesApi::class)
class ScrubPicturesTest {
    private object Picture : ImageBitmap {
        override val width = 10
        override val height = 10
        override val colorSpace = ColorSpaces.Srgb
        override val hasAlpha = false
        override val config = ImageBitmapConfig.Argb8888
        override fun readPixels(buffer: IntArray, startX: Int, startY: Int, width: Int, height: Int, bufferOffset: Int, stride: Int) = Unit
        override fun prepareToDraw() = Unit
    }

    /** Never returns from a load, as the loader for sources does. */
    private class Loader : PageLoader() {
        override var isLocal = false
        val asked = mutableListOf<Int>()
        val dropped = mutableListOf<Int>()
        override suspend fun getPages(): List<ReaderPage> = emptyList()
        override suspend fun loadPage(page: ReaderPage) {
            asked += page.index
            try { awaitCancellation() } finally { if (page.status !is Page.State.Ready) dropped += page.index }
        }
    }

    private val loader = Loader()
    private val chapter = ReaderChapter(Chapter.create()).apply { pageLoader = loader }
    private val pages = List(24) { ReaderPage(it).apply { chapter = this@ScrubPicturesTest.chapter } }
    private val decoded = mutableListOf<Int>()
    private fun TestScope.pictures() = ScrubPictures(backgroundScope, pages::getOrNull) { page -> decoded += page.index; Picture }

    @Test
    fun `the closest previews survive the budget without decoding evicted neighbours in a loop`() = runTest {
        pages.forEach { it.status = Page.State.Ready }
        val pictures = ScrubPictures(backgroundScope, pages::getOrNull) { page ->
            decoded += page.index
            check(decoded.size <= 10)
            object : ImageBitmap by Picture {
                override val width = 800
                override val height = 4000
            }
        }
        pictures.show(nearestFirst(8, 2, 24))
        runCurrent()
        assertEquals(listOf(7, 8, 9), pages.indices.filter { pictures[it] != null })
        pictures.show(nearestFirst(10, 2, 24))
        runCurrent()
        assertEquals(listOf(9, 10, 11), pages.indices.filter { pictures[it] != null })
    }

    @Test
    fun `a page that is here shows at once, the one under the finger first`() = runTest {
        pages.forEach { it.status = Page.State.Ready }
        val pictures = pictures()
        pictures.show(nearestFirst(8, 2, 24))
        runCurrent()
        assertEquals(listOf(8, 9, 7, 10, 6), decoded)
        assertNotNull(pictures[8])
        assertEquals(emptyList<Int>(), loader.asked)
    }

    @Test
    fun `a page nobody opened is asked for, and shows once it came`() = runTest {
        val pictures = pictures()
        pictures.show(nearestFirst(14, 1, 24))
        advanceTimeBy(100)
        assertEquals(listOf(14), loader.asked, "its neighbours wait")
        assertNull(pictures[14])
        pages[14].status = Page.State.Ready
        runCurrent()
        assertNotNull(pictures[14])
        advanceTimeBy(400)
        assertEquals(setOf(14, 15, 13), loader.asked.toSet())
    }

    @Test
    fun `a page the finger still wants is not asked for again when it moves`() = runTest {
        val pictures = pictures()
        pictures.show(nearestFirst(14, 2, 24))
        advanceTimeBy(300)
        pictures.show(nearestFirst(15, 2, 24))
        advanceTimeBy(300)
        assertEquals(1, loader.asked.count { it == 14 })
        assertEquals(listOf(12), loader.dropped, "only the page that left the row is given up")
    }

    @Test
    fun `sliding past asks for nothing, and letting go gives up what did not come`() = runTest {
        val pictures = pictures()
        (3..20).forEach { pictures.show(nearestFirst(it, 2, 24)); advanceTimeBy(20) }
        assertEquals(emptyList<Int>(), loader.asked)
        advanceTimeBy(500)
        pictures.rest()
        runCurrent()
        assertEquals(setOf(18, 19, 20, 21, 22), loader.dropped.toSet())
    }

    @Test
    fun `closed controls keep no picture, also not one that was still being made`() = runTest {
        pages.forEach { it.status = Page.State.Ready }
        val slow = CompletableDeferred<Unit>()
        val pictures = ScrubPictures(backgroundScope, pages::getOrNull) { page -> if (page.index == 9) slow.await(); Picture }
        pictures.show(nearestFirst(8, 2, 24))
        runCurrent()
        assertNotNull(pictures[8])
        pictures.forget()
        slow.complete(Unit)
        runCurrent()
        assertEquals(emptyList<Int>(), pages.indices.filter { pictures[it] != null })
        pictures.show(nearestFirst(8, 2, 24))
        runCurrent()
        assertNotNull(pictures[8], "and they come back with the controls")
    }
}
