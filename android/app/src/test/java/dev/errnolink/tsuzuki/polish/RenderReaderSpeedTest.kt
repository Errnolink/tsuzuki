package dev.errnolink.tsuzuki.polish

import android.os.Looper
import coil3.EventListener
import coil3.SingletonImageLoader
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.Options
import dev.errnolink.tsuzuki.ui.reader.ComposeReaderHost
import dev.errnolink.tsuzuki.reader.engine.bridge.ViewerChaptersBridge
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.database.models.ChapterImpl
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.loader.HttpPageLoader
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import eu.kanade.tachiyomi.ui.reader.viewer.pager.PagerConfig
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Numbers for docs/engine/READER-SPEED.md. It checks nothing and runs only with -Ppolish.render=bench. It uses nothing
 * that is newer than 24cf2fa0, so the same file runs on the reader from before the speed work.
 */
class RenderReaderSpeedTest : RenderScenes() {
    private val preferences get() = Injekt.get<ReaderPreferences>()
    private val Window.host
        get() = ReaderActivity::class.java.getDeclaredField("composeReaderHost").apply { isAccessible = true }.get(activity) as ComposeReaderHost
    private val Window.pages get() = (activity as ReaderActivity).viewModel.state.value.viewerChapters!!.currChapter.pages!!

    @Before
    fun asked() = assumeTrue(System.getProperty("polish.render") == "bench")

    private fun say(what: String) = println("NOTE BENCH $what")

    private fun answer(url: String, bytes: ByteArray) = Response.Builder().request(Request.Builder().url(url).build())
        .protocol(Protocol.HTTP_1_1).code(200).message("OK").body(bytes.toResponseBody("image/png".toMediaType())).build()

    private fun chapterOf(count: Int, id: Long): Pair<ReaderChapter, List<ReaderPage>> {
        val chapter = ReaderChapter(ChapterImpl().apply { this.id = id; url = "/bench/$id"; name = "Bench" })
        val pages = List(count) { ReaderPage(it, "/p/$it", "https://sample.invalid/$id/$it").apply { this.chapter = chapter } }
        chapter.state = ReaderChapter.State.Loaded(pages)
        return chapter to pages
    }

    /** Asks for the page on screen: with its rank where the loader knows ranks, as the reader does. */
    private suspend fun HttpPageLoader.show(page: ReaderPage) {
        val ranked = HttpPageLoader::class.java.methods.firstOrNull { it.name == "loadPage" && it.parameterCount == 3 } ?: return loadPage(page)
        kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn<Any?> { ranked.invoke(this, page, 3, it) }
    }

    /** 100 pages, 100 ms for each download. */
    @Test
    fun `a jump and a flick through a hundred pages`() = runBlocking {
        fun run(name: String, id: Long, visit: suspend kotlinx.coroutines.CoroutineScope.(HttpPageLoader, List<ReaderPage>) -> Job, goal: Int) = runBlocking {
            val asked = CopyOnWriteArrayList<Int>()
            val done = AtomicInteger()
            val source = mockk<HttpSource>(relaxed = true)
            coEvery { source.getImage(any()) } coAnswers {
                val page = firstArg<Page>()
                asked += page.index
                delay(100)
                done.incrementAndGet()
                answer(page.imageUrl!!, ByteArray(64))
            }
            val held = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
            val cache = mockk<ChapterCache>(relaxed = true)
            every { cache.isImageInCache(any()) } answers { firstArg<String>() in held }
            every { cache.putImageToCache(any(), any()) } answers { held += firstArg<String>() }
            every { cache.getImageFile(any()) } returns File.createTempFile("bench", ".png").apply { writeBytes(TestPng.page); deleteOnExit() }
            val (chapter, pages) = chapterOf(100, id)
            val loader = HttpPageLoader(chapter, source, cache)
            val last = visit(loader, pages)
            val stopped = System.nanoTime()
            val before = asked.size
            val ready = withTimeoutOrNull(30_000) { pages[goal].statusFlow.first { it == Page.State.Ready } }
            val wait = (System.nanoTime() - stopped) / 1_000_000
            delay(3_000)
            say("$name: page ${goal + 1} ${if (ready == null) "never" else "after $wait ms"}; downloads started before the stop $before, in all ${asked.size}, finished ${done.get()}")
            last.cancel()
            loader.recycle()
        }
        for (round in 1..3) {
            run("jump $round", round.toLong(), { loader, pages ->
                val first = launch(Dispatchers.IO) { loader.show(pages[0]) }
                delay(150)
                first.cancel()
                launch(Dispatchers.IO) { loader.show(pages[60]) }
            }, 60)
            run("flick $round", 10L + round, { loader, pages ->
                for (i in 0 until 50) { val job = launch(Dispatchers.IO) { loader.show(pages[i]) }; delay(30); job.cancel() }
                launch(Dispatchers.IO) { loader.show(pages[50]) }
            }, 50)
        }
    }

    @Test
    fun `a hundred pages written to the disk cache`() {
        val cache = Injekt.get<ChapterCache>()
        val bytes = TestPng.page.copyOf(400_000)
        repeat(6) { round ->
            val start = System.nanoTime()
            repeat(100) { cache.putImageToCache("https://sample.invalid/disk/$round/$it", answer("https://sample.invalid/$it", bytes)) }
            say("disk round $round: 100 pages of 400 KB written in ${(System.nanoTime() - start) / 1_000_000} ms")
        }
    }

    private class Decodes {
        val count = AtomicInteger()
        val pixels = AtomicLong()
    }

    /** One method, because Compose keeps the main dispatcher of the first app a test process starts. */
    @Test
    fun `files opened, pictures decoded and memory for each kind of page`() {
        val counted = Decodes()
        SingletonImageLoader.setUnsafe(
            SingletonImageLoader.get(app).newBuilder()
                .memoryCache { MemoryCache.Builder().maxSizeBytes(200L * 1024 * 1024).build() }
                .eventListenerFactory(object : EventListener.Factory {
                    override fun create(request: ImageRequest) = object : EventListener() {
                        override fun decodeEnd(request: ImageRequest, decoder: Decoder, options: Options, result: DecodeResult?) {
                            counted.count.incrementAndGet()
                            result?.image?.let { counted.pixels.addAndGet(it.width.toLong() * it.height) }
                        }
                    }
                }).build(),
        )
        preferences.preloadSize().set(24)
        preferences.pageLayout().set(PagerConfig.PageLayout.AUTOMATIC)
        val kinds = listOf(
            Triple("normal pages, one at a time", null, Room.Tablet to ReadingMode.RIGHT_TO_LEFT),
            Triple("normal pages, in pairs", null, Room.TabletLandscape to ReadingMode.RIGHT_TO_LEFT),
            Triple("wide spreads 2400 x 1600", TestPng.wide, Room.TabletLandscape to ReadingMode.RIGHT_TO_LEFT),
            Triple("normal pages in a strip", null, Room.Phone to ReadingMode.WEBTOON),
            Triple("tall strips 1200 x 30000", TestPng.tall, Room.Phone to ReadingMode.WEBTOON),
        )
        for ((name, art, how) in kinds) {
            Window.configure(Look.Light, how.first)
            preferences.defaultReadingMode().set(how.second.flagValue)
            // The sample source serves these six files, one after the other.
            Injekt.get<ChapterCache>().clear()
            val served = List(6) { app.art.page(it) }
            val drawn = served.map { it.readBytes() }
            if (art != null) served.forEach { it.writeBytes(art) }
            runCatching {
                reader(2, 98, menus = false).apply {
                    settleImages()
                    // Every page is here before counting starts, with the picture of this kind behind it.
                    val until = System.currentTimeMillis() + 20_000
                    while (pages.any { it.status != Page.State.Ready } && System.currentTimeMillis() < until) {
                        host.jumpToPageIndex(pages.indexOfFirst { it.status != Page.State.Ready })
                        settle(10)
                    }
                    val opened = AtomicInteger()
                    val onMain = AtomicInteger()
                    // The reader draws from pages of its own, which carry the stream of these.
                    val bridge = ComposeReaderHost::class.java.getDeclaredField("bridge").apply { isAccessible = true }.get(host) as ViewerChaptersBridge
                    pages.forEach { page ->
                        val shown = bridge.enginePageOf(page) ?: return@forEach
                        shown.stream?.let { open ->
                            shown.stream = {
                                opened.incrementAndGet()
                                if (Looper.getMainLooper().isCurrentThread) onMain.incrementAndGet()
                                open()
                            }
                        }
                    }
                    if (how.second == ReadingMode.WEBTOON) {
                        // The list of the strip is made anew, as it is when a chapter opens or joins at an end.
                        for (split in listOf(false, true)) { preferences.splitTallPages().set(split); settle(10) }
                        say("$name, list made twice with ${pages.size} pages here: files opened $opened, on the main thread $onMain")
                    }
                    val cache = SingletonImageLoader.get(app).memoryCache!!
                    cache.clear()
                    dev.errnolink.tsuzuki.reader.engine.decode.ReaderPageSplitFetcher.clearCache()
                    turnTo(how.second, 2)
                    counted.count.set(0); counted.pixels.set(0); opened.set(0); onMain.set(0)
                    cache.clear()
                    for (page in 12..16) turnTo(how.second, page)
                    save(File(System.getProperty("polish.out"), name.replace(Regex("[^a-z0-9]+"), "-") + ".png"))
                    say(
                        "$name, pages 13 to 17 of ${pages.size}: files opened $opened (on the main thread $onMain), " +
                            "decoded ${counted.count} pictures of ${counted.pixels.get() * 4 / 1024} KB, image cache ${cache.size / 1024} KB in ${cache.keys.size}",
                    )
                    close()
                }
            }.also { served.zip(drawn).forEach { (file, bytes) -> file.writeBytes(bytes) } }.onFailure { say("$name failed: ${it.stackTraceToString().take(900)}") }
        }
        listOf(preferences.preloadSize(), preferences.defaultReadingMode(), preferences.pageLayout()).forEach { it.delete() }
    }

    private fun Window.turnTo(mode: ReadingMode, page: Int) {
        if (mode == ReadingMode.WEBTOON) host.jumpToWebtoonPosition(page, 0f) else host.jumpToPageIndex(page)
        settleImages()
    }
}

/** Pages made of plain rows, so even a tall one takes no memory to make. */
private object TestPng {
    val page by lazy { make(1080, 1600) }
    val wide by lazy { make(2400, 1600) }
    val tall by lazy { make(1200, 30_000) }

    private fun make(width: Int, height: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val data = java.io.DataOutputStream(out)
        data.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        fun chunk(type: String, bytes: ByteArray) {
            val body = type.toByteArray() + bytes
            data.writeInt(bytes.size); data.write(body)
            data.writeInt(java.util.zip.CRC32().apply { update(body) }.value.toInt())
        }
        chunk("IHDR", java.nio.ByteBuffer.allocate(13).putInt(width).putInt(height).put(8).put(0).put(0).put(0).put(0).array())
        val rows = java.io.ByteArrayOutputStream()
        java.util.zip.DeflaterOutputStream(rows).use { z ->
            for (y in 0 until height) z.write(ByteArray(width + 1) { x -> if (x == 0) 0 else ((y / 40 * 37 + 90) % 200).toByte() })
        }
        chunk("IDAT", rows.toByteArray())
        chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }
}
