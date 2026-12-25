package dev.errnolink.tsuzuki.network

import android.app.Application
import android.graphics.Bitmap
import coil3.ImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.ImageResult
import coil3.request.SuccessResult
import eu.kanade.tachiyomi.network.interceptor.UserAgentInterceptor
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

/** Covers that are asked for by their bare address, as the gallery of covers does. No request leaves the machine. */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [34])
class MangaDexCoverAgentTest {
    @get:Rule val folder = TemporaryFolder()

    private val cover = "https://uploads.mangadex.org/covers/32d76d19/e90bdc47.jpg.256.jpg"
    private val other = "https://example.org/pictures/1.jpg"
    private val agents = mutableListOf<String?>()
    private val cache by lazy { DiskCache.Builder().directory(folder.root).maxSizeBytes(1L shl 20).build() }
    private val picture = ByteArrayOutputStream().also { Bitmap.createBitmap(4, 6, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

    /** The app's client with [pictures] deciding what it does for them, and the site behind it: a browser gets a page with status 200. [closed] sends the page to all. */
    private fun client(closed: Boolean = false, pictures: OkHttpClient.() -> OkHttpClient = { forPictures() }) =
        OkHttpClient.Builder().addInterceptor(UserAgentInterceptor { "Mozilla/5.0 (Linux; Android 16) Chrome/140 Mobile" }).build()
            .pictures().newBuilder()
            .addInterceptor { chain ->
                val agent = chain.request().header("User-Agent")
                agents += agent
                val page = closed || (agent.orEmpty().startsWith("Mozilla") && "/covers/" in chain.request().url.encodedPath)
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(if (page) "<!doctype html>".toResponseBody("text/html".toMediaType()) else picture.toResponseBody("image/png".toMediaType()))
                    .build()
            }
            .build()

    private fun load(client: OkHttpClient, url: String, repairs: Boolean = true): ImageResult = runBlocking {
        ImageLoader.Builder(RuntimeEnvironment.getApplication())
            .components {
                if (repairs) add(StoredCoverRepair { cache })
                add(OkHttpNetworkFetcherFactory(callFactory = { client }))
            }
            .diskCache { cache }
            .memoryCache(null)
            .build()
            .execute(ImageRequest.Builder(RuntimeEnvironment.getApplication()).data(url).build())
    }

    private fun stored(url: String) = cache.openSnapshot(url)?.use { true } ?: false

    @After
    fun close() = cache.shutdown()

    @Test
    fun `a bare cover address goes out under the app's name and brings the picture`() {
        val result = load(client(), cover)
        assertEquals(listOf<String?>(MangaDexCoverAgent.USER_AGENT), agents)
        assertTrue("$result", result is SuccessResult)
    }

    @Test
    fun `pictures from elsewhere keep the browser's name`() {
        assertTrue(load(client(), other) is SuccessResult)
        assertTrue("$agents", agents.single()!!.startsWith("Mozilla"))
    }

    @Test
    fun `a page an earlier version stored as the cover is replaced by the cover`() {
        assertTrue(load(client { this }, cover, repairs = false) is ErrorResult)
        assertTrue("the earlier version stored the page", stored(cover))
        assertTrue("the agent alone does not help", load(client(), cover, repairs = false) is ErrorResult)
        agents.clear()

        assertTrue(load(client(), cover) is SuccessResult)
        assertEquals("asked for once", 1, agents.size)
        assertTrue(load(client(), cover) is SuccessResult)
        assertEquals("and then kept", 1, agents.size)
    }

    @Test
    fun `a page is an error, is not stored, and is not asked for again`() {
        assertTrue(load(client(closed = true), cover) is ErrorResult)
        assertFalse(stored(cover))
        assertEquals(1, agents.size)
    }
}
