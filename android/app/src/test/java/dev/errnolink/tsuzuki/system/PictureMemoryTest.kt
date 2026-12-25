package dev.errnolink.tsuzuki.system

import android.app.Application
import android.graphics.Bitmap
import android.os.Build
import coil3.asImage
import coil3.memory.MemoryCache
import coil3.request.Options
import dev.errnolink.tsuzuki.reader.TestPageFixtures
import dev.errnolink.tsuzuki.reader.engine.decode.ReaderPageSplitFetcher
import dev.errnolink.tsuzuki.reader.engine.model.ReaderChapter
import dev.errnolink.tsuzuki.reader.engine.model.ReaderPage
import dev.errnolink.tsuzuki.reader.engine.model.ReaderPageSplit
import eu.kanade.tachiyomi.source.model.Page
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tachiyomi.domain.chapter.model.Chapter
import java.io.ByteArrayInputStream

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class PictureMemoryTest {
    private val calls = mutableListOf<String>()
    private val slices = object : PictureMemory.Slices {
        override fun clear() { calls += "clear" }
        override fun keepNewest() { calls += "keep newest" }
    }
    private val picture = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
    private val one = picture.allocationByteCount.toLong()

    /** Room for a hundred pictures, filled with [count]. */
    private fun cache(count: Int) = MemoryCache.Builder().maxSizeBytes(one * 100).weakReferencesEnabled(true).build().apply {
        repeat(count) { this[key(it)] = MemoryCache.Value(picture.copy(picture.config!!, false).asImage()) }
    }

    private fun key(index: Int) = MemoryCache.Key("page $index")

    private fun memory(cache: MemoryCache?, background: Boolean = false) = PictureMemory({ cache }, slices, { background })

    @Test fun `the warning is only asked for where Android has it`() {
        assertFalse("16 has no full version to compare with yet", PictureMemory.hasMemoryWarning(35) { error("read below Android 16") })
        assertFalse(PictureMemory.hasMemoryWarning(36) { Build.VERSION_CODES_FULL.BAKLAVA })
        assertFalse(PictureMemory.hasMemoryWarning(37) { Build.VERSION_CODES_FULL.CINNAMON_BUN_2 - 1 })
        assertTrue(PictureMemory.hasMemoryWarning(37) { Build.VERSION_CODES_FULL.CINNAMON_BUN_2 })
        assertFalse("This phone", PictureMemory.hasMemoryWarning())
    }

    @Test fun `leaving the screen keeps a quarter, the pictures used last`() {
        val cache = cache(80)
        memory(cache).onStop(mockk())
        assertEquals(listOf("clear"), calls)
        assertTrue("${cache.size}", cache.size <= one * 25)
        assertEquals((55..79).map(::key).toSet(), cache.keys.filter { cache[it] != null && it in strong(cache) }.toSet())
        assertEquals("and the room is as it was", one * 100, cache.maxSize)
    }

    @Test fun `a cache that is small already is left alone`() {
        val cache = cache(20)
        memory(cache).onStop(mockk())
        repeat(5) { memory(cache).onOverBudget() }
        assertEquals(one * 20, cache.size)
    }

    @Test fun `a warning while reading lets go step by step, down to a quarter`() {
        val cache = cache(80)
        val memory = memory(cache)
        memory.onOverBudget()
        assertEquals(one * 40, cache.size)
        repeat(4) { memory.onOverBudget() }
        assertEquals(one * 25, cache.size)
        assertEquals(List(5) { "keep newest" }, calls)
    }

    @Test fun `a warning in the background lets go of all but what a page still holds`() {
        val cache = cache(80)
        val onScreen = cache[key(3)]!!.image
        memory(cache, background = true).onOverBudget()
        assertEquals(listOf("clear"), calls)
        assertEquals(0L, cache.size)
        assertNotNull("The page on the screen is found again without reading it twice", cache[key(3)])
        assertEquals(onScreen, cache[key(3)]!!.image)
    }

    @Test fun `before the first picture there is nothing to do`() {
        memory(null).onStop(mockk())
        memory(null).onOverBudget()
        memory(null, background = true).onOverBudget()
    }

    @Test fun `of the long strips only the page used last stays`() = runBlocking {
        ReaderPageSplitFetcher.clearCache()
        val png = TestPageFixtures.generatePng(width = 400, height = 1600)
        val chapter = ReaderChapter(Chapter.create().copy(id = 78L, url = "/ch/78", name = "Ch 78"))
        repeat(3) { index ->
            val page = ReaderPage(index = index, url = "u$index", imageUrl = "i$index").apply {
                this.chapter = chapter
                status = Page.State.Ready
                stream = { ByteArrayInputStream(png) }
            }
            runCatching { ReaderPageSplitFetcher(ReaderPageSplit(page = page, topOffset = 0, splitHeight = 800), Options(RuntimeEnvironment.getApplication())).fetch() }
        }
        assertEquals(png.size * 3, ReaderPageSplitFetcher.rawBytesCacheSize())
        ReaderPageSplitFetcher.keepNewest()
        assertEquals(png.size, ReaderPageSplitFetcher.rawBytesCacheSize())
        ReaderPageSplitFetcher.keepNewest()
        assertEquals("Asked again it stays", png.size, ReaderPageSplitFetcher.rawBytesCacheSize())
        ReaderPageSplitFetcher.clearCache()
        ReaderPageSplitFetcher.keepNewest()
    }

    /** The pictures the cache itself holds, without those it only remembers. */
    private fun strong(cache: MemoryCache): Set<MemoryCache.Key> {
        val held = cache.javaClass.getDeclaredField("strongMemoryCache").apply { isAccessible = true }.get(cache)!!
        @Suppress("UNCHECKED_CAST")
        return held.javaClass.getMethod("getKeys").apply { isAccessible = true }.invoke(held) as Set<MemoryCache.Key>
    }
}
