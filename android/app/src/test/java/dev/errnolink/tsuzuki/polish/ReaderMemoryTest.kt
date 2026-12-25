package dev.errnolink.tsuzuki.polish

import android.graphics.Bitmap
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import dev.errnolink.tsuzuki.reader.engine.decode.ReaderPageSplitFetcher
import dev.errnolink.tsuzuki.system.PictureMemory
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Giving memory back never touches the page that is being read, nor the place in it. */
class ReaderMemoryTest : RenderScenes() {
    private val preferences get() = Injekt.get<ReaderPreferences>()
    private val Window.host get() = (activity as ReaderActivity).composeReaderHost!!
    private val Window.page get() = (activity as ReaderActivity).viewModel.state.value.currentPage

    @After
    fun reset() {
        preferences.defaultReadingMode().delete()
        Window.configure(Look.Light)
    }

    /** One method, because Compose keeps the main dispatcher of the first app a test process starts. */
    @Test
    fun `the page and the place stay when memory is given back`() {
        val wrong = mutableListOf<String>()
        fun check(what: String, right: Boolean) {
            println("NOTE $what: $right")
            if (!right) wrong += what
        }
        // The cache of the test app is too small for a single page.
        SingletonImageLoader.setUnsafe(
            SingletonImageLoader.get(app).newBuilder().memoryCache { MemoryCache.Builder().maxSizeBytes(200L * 1024 * 1024).build() }.build(),
        )
        for (mode in listOf(ReadingMode.RIGHT_TO_LEFT, ReadingMode.WEBTOON)) {
            Window.configure(Look.Light)
            preferences.defaultReadingMode().set(mode.flagValue)
            var background = false
            val cache = SingletonImageLoader.get(app).memoryCache!!
            val memory = PictureMemory({ cache }, object : PictureMemory.Slices {
                override fun clear() = ReaderPageSplitFetcher.clearCache()
                override fun keepNewest() = ReaderPageSplitFetcher.keepNewest()
            }, { background })
            reader(2, 98, menus = false).apply {
                settleImages()
                if (mode == ReadingMode.WEBTOON) { host.jumpToWebtoonPosition(9, 0.4f); settleImages() }
                val seen = shot()
                val at = page to host.webtoonProgressFlow.value
                val full = cache.size
                fun same(what: String) {
                    settle(30)
                    check("$mode, $what: the same picture", seen.sameAs(shot()))
                    check("$mode, $what: the same place", at == page to host.webtoonProgressFlow.value)
                }
                repeat(6) { memory.onOverBudget() }
                same("warned while reading")
                memory.onStop(mockk())
                same("app left")
                background = true
                memory.onOverBudget()
                check("$mode: ${cache.size} of $full bytes are left", full > 0 && cache.size == 0L)
                same("warned in the background")
                cache.clear()
                same("Android counts the app as cached")
                val next = page + 1
                if (mode == ReadingMode.WEBTOON) host.jumpToWebtoonPosition(next, 0f) else host.jumpToPageIndex(next)
                settleImages()
                check("$mode: the next page is read again", !seen.sameAs(shot()) && blank(shot()) < 0.9f)
                close()
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    /** The share of the most common colour, in a coarse grid. */
    private fun blank(bitmap: Bitmap): Float {
        val dots = (0 until 40).flatMap { x -> (0 until 40).map { y -> bitmap.getPixel(x * bitmap.width / 40, y * bitmap.height / 40) } }
        return dots.groupingBy { it }.eachCount().values.max() / dots.size.toFloat()
    }
}
