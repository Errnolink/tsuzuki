package eu.kanade.tachiyomi.ui.reader.loader

import android.app.Application
import dev.errnolink.tsuzuki.reader.TestPageFixtures
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tachiyomi.core.common.preference.InMemoryPreferenceStore

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class ReaderLoadingRobolectricTest {

    @Test
    fun chapterCacheWritesAndReads100GeneratedPagesWithoutPrematureFlush() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = ReaderPreferences(InMemoryPreferenceStore())
        val cache = ChapterCache(context, Json { ignoreUnknownKeys = true }, prefs)
        cache.clear()
        val pages = TestPageFixtures.generateNormalPages(count = 100)

        val startNanos = System.nanoTime()
        pages.forEachIndexed { index, bytes ->
            val url = "https://example.invalid/bench/page_$index.png"
            val response = Response.Builder()
                .request(Request.Builder().url(url).build())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(bytes.toResponseBody("image/png".toMediaType()))
                .build()
            cache.putImageToCache(url, response)
        }
        val writeMs = (System.nanoTime() - startNanos) / 1_000_000.0

        val readStart = System.nanoTime()
        for (index in pages.indices) {
            val url = "https://example.invalid/bench/page_$index.png"
            assertTrue(cache.isImageInCache(url))
            assertEquals(pages[index].size.toLong(), cache.getImageFile(url).length())
        }
        val readMs = (System.nanoTime() - readStart) / 1_000_000.0
        println("BENCH B1 ChapterCache 100 PNGs: write=${"%.2f".format(writeMs)} ms, verify=${"%.2f".format(readMs)} ms")
        cache.clear()
    }
}
