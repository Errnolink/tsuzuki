package dev.errnolink.tsuzuki.ui.reader.viewer

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.transform.Transformation
import dev.errnolink.tsuzuki.reader.TestPageFixtures
import dev.errnolink.tsuzuki.reader.engine.GlLimits
import dev.errnolink.tsuzuki.reader.engine.decode.ReaderPageFetcher
import dev.errnolink.tsuzuki.reader.engine.decode.readerPageSizeLimits
import dev.errnolink.tsuzuki.reader.engine.loader.MemoryCacheWarmManager
import dev.errnolink.tsuzuki.reader.engine.model.ReaderChapter
import dev.errnolink.tsuzuki.reader.engine.model.ReaderPage
import dev.errnolink.tsuzuki.reader.engine.model.ReaderPageKeyer
import dev.errnolink.tsuzuki.reader.engine.model.ReaderUiItem
import eu.kanade.tachiyomi.source.model.Page
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tachiyomi.domain.chapter.model.Chapter

/** A page fetched ahead has to be the very bitmap the viewer draws, whatever the reader settings do to it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class ReaderWarmParityTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val decodes = AtomicInteger()

    private fun loader(cacheBytes: Long = 200L * 1024 * 1024) =
        ImageLoader.Builder(context)
            .components {
                add(ReaderPageFetcher.Factory())
                add(ReaderPageKeyer())
                add(
                    Decoder.Factory { _, _, _ ->
                        Decoder {
                            decodes.incrementAndGet()
                            DecodeResult(Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888).asImage(), isSampled = false)
                        }
                    },
                )
            }
            .memoryCache { MemoryCache.Builder().maxSizeBytes(cacheBytes).build() }
            .mainCoroutineContext(Dispatchers.Default)
            .build()

    private fun page(index: Int = 0) =
        ReaderPage(index, stream = { ByteArrayInputStream(png) }).apply {
            chapter = ReaderChapter(Chapter.create().copy(id = 5L, url = "/5"))
            status = Page.State.Ready
        }

    /** The request a viewer builds for one page, see PagerPageItem and WebtoonPageItem. */
    private fun viewerRequest(page: ReaderPage, transformations: List<Transformation>) =
        ImageRequest.Builder(context)
            .data(page)
            .readerPageSizeLimits(GlLimits.maxTextureSize)
            .precision(Precision.EXACT)
            .allowHardware(false)
            .pageTransformations(transformations)
            .build()

    private fun warm(manager: MemoryCacheWarmManager, page: ReaderPage, transformations: List<Transformation>) = runBlocking {
        val done = CompletableDeferred<Unit>()
        manager.warmMemoryCache(
            key = "k${page.index}",
            data = page,
            onSuccess = { done.complete(Unit) },
            onError = { done.completeExceptionally(it) },
            transformations = transformations,
        )
        withTimeout(10_000) { done.await() }
    }

    private fun pagerCases(): Map<String, Pair<ReaderUiItem, PagerViewerConfigUiModel>> {
        val base = PagerViewerConfigUiModel(backgroundColor = Color.Black)
        val single = ReaderUiItem.Page(page())
        return mapOf(
            "plain" to (single to base),
            "crop borders" to (single to base.copy(cropBorders = true)),
            "e-ink" to (single to base.copy(eInkMode = true)),
            "rotate wide" to (single to base.copy(doublePageRotate = true)),
            "centre margin" to (single to base.copy(centerMarginType = 2)),
            "page pair" to (ReaderUiItem.Page(page(), page(1)) to base.copy(cropBorders = true)),
            "page half" to (ReaderUiItem.Page(page().apply { firstHalf = true }) to base.copy(cropBorders = true, eInkMode = true)),
        )
    }

    @Test
    fun aWarmedPageIsDrawnWithoutASecondDecode() {
        for ((name, case) in pagerCases()) {
            val (item, config) = case
            val loader = loader()
            val manager = MemoryCacheWarmManager(context, { loader }, { GlLimits.maxTextureSize })
            val page = (item as ReaderUiItem.Page).page
            decodes.set(0)
            val transformations = pagerItemTransformations(item, config, 1080f, 1920f)
            warm(manager, page, transformations)
            val drawn = runBlocking { loader.execute(viewerRequest(page, transformations)) } as SuccessResult
            assertEquals("$name: decodes", 1, decodes.get())
            assertEquals(name, DataSource.MEMORY_CACHE, drawn.dataSource)
        }
    }

    @Test
    fun aBitmapDecodedSmallerThanItsSourceIsNotShownStraightFromTheCache() {
        val loader = loader()
        val page = page()
        val request = viewerRequest(page, emptyList())
        runBlocking { loader.execute(request) }
        assertNotNull("The key is the one Coil stores the page under", peekMemoryCache(loader, request))

        val cache = loader.memoryCache!!
        val key = cache.keys.single()
        val value = cache[key]!!
        cache[key] = MemoryCache.Value(value.image, value.extras + ("coil#is_sampled" to true))
        assertNull("Coil has to check its size first", peekMemoryCache(loader, request))
    }

    @Test
    fun warmingStopsAtHalfTheMemoryCache() {
        // Every picture is 300 x 200 x 4 = 240,000 bytes and the cache holds eight of them.
        val loader = loader(cacheBytes = 8 * 240_000L)
        val manager = MemoryCacheWarmManager(context, { loader }, { GlLimits.maxTextureSize })
        var warmed = 0
        while (!manager.isFull() && warmed < 20) warm(manager, page(warmed++), emptyList())
        assertEquals(4, warmed)

        manager.cancelAllExcept(setOf("k3"))
        assertTrue("Room again once the reader moved on", !manager.isFull())
    }

    private companion object {
        val png = TestPageFixtures.generatePng(30, 20)
    }
}
