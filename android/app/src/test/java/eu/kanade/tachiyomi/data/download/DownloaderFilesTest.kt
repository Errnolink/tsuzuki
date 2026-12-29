package eu.kanade.tachiyomi.data.download

import android.content.res.Resources
import com.hippo.unifile.UniFile
import eu.kanade.domain.manga.model.getComicInfo
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.util.storage.DiskUtil
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import nl.adaptivity.xmlutil.serialization.XML
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.metadata.comicinfo.ComicInfo
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.track.interactor.GetTracks
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

/** What happens to the files of a chapter, up to its last rename. */
class DownloaderFilesTest : DownloaderFixture() {
    private val folder = MemoryDir()
    private val images = CopyOnWriteArrayList<String>()
    private val comicInfo = ComicInfo(
        title = null,
        series = null,
        number = null,
        summary = null,
        writer = null,
        penciller = null,
        inker = null,
        colorist = null,
        letterer = null,
        coverArtist = null,
        translator = null,
        genre = null,
        tags = null,
        web = null,
        publishingStatus = null,
        categories = null,
        source = null,
        padding = null,
    )

    @BeforeEach
    fun setUpFiles() {
        Injekt.addSingleton<XML>(XML())
        Injekt.addSingleton(mockk<GetCategories> { coEvery { await(any<Long>()) } returns emptyList() })
        Injekt.addSingleton(mockk<GetTracks> { coEvery { await(any<Long>()) } returns emptyList() })
        every { DiskUtil.createNoMediaFile(any(), any()) } just runs
        // ImageUtil reads the screen size when it is loaded
        mockkStatic(Resources::class)
        every { Resources.getSystem() } returns mockk(relaxed = true)
        mockkObject(ImageUtil)
        // The real one asks the Android key store
        mockkStatic("eu.kanade.domain.manga.model.MangaKt")
        every { getComicInfo(any(), any(), any(), any(), any()) } returns comicInfo
        every { ImageUtil.findImageType(any<() -> java.io.InputStream>()) } returns ImageUtil.ImageType.JPEG
        mangaDir = { Result.success(mockk<UniFile>(relaxed = true) { every { createDirectory(any()) } returns folder.file }) }
        coEvery { sources[0].getImage(any()) } answers {
            images += firstArg<Page>().imageUrl!!
            response(firstArg())
        }
    }

    private fun response(page: Page) = Response.Builder().request(Request.Builder().url(page.imageUrl!!).build())
        .protocol(Protocol.HTTP_1_1).code(200).message("OK").body("image".toResponseBody()).build()

    @Test
    fun `a chapter that can't get its name isn't downloaded, and another try keeps its pages`() {
        pages = { listOf(Page(0, "a", "https://site/1.jpg"), Page(1, "b", "https://site/2.jpg")) }
        folder.canRename = false
        val downloader = downloader()
        downloader.queue(10)
        downloader.start()
        wait("it fails") { downloader.queueState.value.firstOrNull()?.status == Download.State.ERROR }
        coVerify(exactly = 0) { cache.addChapter(any(), any(), any()) }
        assertTrue(folder.files.keys.containsAll(listOf("001.jpg", "002.jpg")), "${folder.files.keys} $errors")

        // The state changes just before the reason is told, on another thread.
        wait("the reason is told") { errors.isNotEmpty() }
        assertEquals(listOf("Failed to rename the downloaded chapter"), errors.toList())

        wait("it stands still") { !downloader.isRunning }
        folder.canRename = true
        downloader.start()
        wait("it is downloaded") { downloader.queueState.value.isEmpty() }
        coVerify(exactly = 1) { cache.addChapter(any(), any(), any()) }
        coVerify(exactly = 2) { sources[0].getImage(any()) }
        assertEquals("Ch.10", folder.name)
    }

    /** A chapter of [size] pages, the last of which has an address that gives nothing until the list is asked again. */
    private fun failOnce(size: Int, sizeLater: Int) {
        pages = {
            if (events.count { it == "+10" } == 1) {
                List(size) { i -> Page(i, "old", "https://site/${i + 1}.jpg".takeIf { i < size - 1 }) }
            } else {
                List(sizeLater) { i -> Page(i, "new", "https://site/new/${i + 1}.jpg") }
            }
        }
        coEvery { sources[0].getImageUrl(any()) } throws IOException("expired")
        val downloader = downloader()
        downloader.queue(10)
        downloader.start()
        wait("it fails and stands still") {
            downloader.queueState.value.firstOrNull()?.status == Download.State.ERROR && !downloader.isRunning
        }
        downloader.retry(downloader.queueState.value.first())
        downloader.start()
        wait("it is downloaded") { downloader.queueState.value.isEmpty() }
    }

    @Test
    fun `another try asks for new addresses and keeps the pages it has`() {
        failOnce(size = 3, sizeLater = 3)
        assertEquals(2, events.count { it == "+10" })
        assertEquals(3, images.size)
        assertEquals(listOf("https://site/new/3.jpg"), images.filter { "/new/" in it })
    }

    @Test
    fun `another try starts over when the chapter got another length`() {
        failOnce(size = 4, sizeLater = 2)
        assertEquals(2, images.count { "/new/" in it })
        assertEquals(listOf("001.jpg", "002.jpg"), folder.files.keys.filter { it.endsWith(".jpg") }.sorted())
    }

    /** Chapter 10 finishes only after [restart] replaced the downloader's job. */
    private fun finishLate(vararg queued: Long, pausedSource: Long? = null, restart: Downloader.() -> Unit): Downloader {
        val finishing = CountDownLatch(1)
        val release = CountDownLatch(1)
        folder.onRename = {
            finishing.countDown()
            release.await()
        }
        pages = { chapter ->
            if (chapter != "10") awaitCancellation()
            listOf(Page(0, "a", "https://site/1.jpg"))
        }
        val downloader = downloader()
        downloader.queue(*queued)
        pausedSource?.let(downloader::pauseSource)
        downloader.start()
        finishing.await()
        downloader.restart()
        assertTrue(downloader.isRunning)
        release.countDown()
        wait("chapter 10 is downloaded") { downloader.queueState.value.none { it.chapter.id == 10L } }
        return downloader
    }

    @Test
    fun `the downloader stops when the last chapter finishes after another was canceled`() {
        val downloader = finishLate(10, 11) { removeFromQueueAndRestart(listOf(chapter(11))) }
        wait("it stops") { !downloader.isRunning }
        verify { DownloadJob.stop(any()) }
        assertEquals(1, events.count { it == "+10" })
    }

    @Test
    fun `the downloader stops when a late chapter leaves only those of a paused source`() {
        val downloader = finishLate(10, 20, pausedSource = 2) { updateQueue { it.reversed() } }
        wait("it stops") { !downloader.isRunning }
        verify { DownloadJob.stop(any()) }
        assertEquals(Download.State.QUEUE, downloader.status(20))
    }

    @Test
    fun `a pause keeps the addresses`() {
        val hang = CompletableDeferred<Unit>()
        pages = { listOf(Page(0, "a", "https://site/1.jpg")) }
        coEvery { sources[0].getImage(any()) } coAnswers {
            images += firstArg<Page>().imageUrl!!
            hang.await()
            response(firstArg())
        }
        val downloader = downloader()
        downloader.queue(10)
        downloader.start()
        wait("the page loads") { images.isNotEmpty() }
        downloader.pause()
        hang.complete(Unit)
        wait("it stands still") { !downloader.isRunning }
        downloader.start()
        wait("it is downloaded") { downloader.queueState.value.isEmpty() }
        assertEquals(1, events.count { it == "+10" })
    }

    /** Every chapter gets its own folder and two pages. */
    private fun twoPagesEach() {
        mangaDir = { Result.success(mockk<UniFile>(relaxed = true) { every { createDirectory(any()) } answers { MemoryDir().file } }) }
        pages = { chapter -> List(2) { Page(it, "a", "https://site/$chapter/${it + 1}.jpg") } }
        sources.forEach { source -> coEvery { source.getImage(any()) } answers { response(firstArg()) } }
    }

    @Test
    fun `the bar counts the whole queue and only moves forward`() {
        twoPagesEach()
        val downloader = downloader()
        downloader.queue(10, 11, 12, 20, 21)
        downloader.start()
        wait("all are downloaded") { downloader.queueState.value.isEmpty() && !downloader.isRunning }

        assertEquals(setOf(500), shown.mapTo(HashSet()) { it.max })
        assertEquals(shown.map { it.value }.sorted(), shown.map { it.value })
        assertTrue(shown.last().value >= 400, "$shown")
    }

    @Test
    fun `chapters queued after the last one ended are counted anew`() {
        twoPagesEach()
        val downloader = downloader()
        downloader.queue(10, 11)
        downloader.start()
        wait("both are downloaded") { downloader.queueState.value.isEmpty() && !downloader.isRunning }
        shown.clear()
        downloader.queue(12)
        downloader.start()
        wait("it is downloaded") { downloader.queueState.value.isEmpty() && !downloader.isRunning }
        assertEquals(setOf(1), shown.mapTo(HashSet()) { it.total })
    }

    @Test
    fun `a pause keeps the count, and a page that ends after it shows nothing`() {
        twoPagesEach()
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        coEvery { sources[0].getImage(any()) } answers {
            if ("/11/" in firstArg<Page>().imageUrl!!) {
                arrived.countDown()
                release.await()
            }
            response(firstArg())
        }
        val downloader = downloader()
        downloader.queue(10, 11)
        downloader.start()
        arrived.await()
        wait("the first is downloaded") { downloader.queueState.value.size == 1 }
        downloader.pause()
        downloader.stop()
        val before = shown.size
        release.countDown()
        wait("it stands still") { !downloader.isRunning }
        downloader.start()
        wait("the other is downloaded") { downloader.queueState.value.isEmpty() }
        assertTrue(shown.size > before)
        assertEquals(setOf(2), shown.mapTo(HashSet()) { it.total })
        assertTrue(shown.drop(before).all { it.finished == 1 }, "$shown")
    }

    @Test
    fun `a chapter whose folder cannot be created fails cleanly without stopping other downloads`() {
        val goodFolder = MemoryDir()
        mangaDir = {
            Result.success(
                mockk<UniFile>(relaxed = true) {
                    every { createDirectory(any()) } answers {
                        if (firstArg<String>().startsWith("Ch.10")) null else goodFolder.file
                    }
                },
            )
        }
        pages = { chapter -> listOf(Page(0, "a", "https://site/$chapter/1.jpg")) }
        sources.forEach { source -> coEvery { source.getImage(any()) } answers { response(firstArg()) } }
        val downloader = downloader()
        downloader.queue(10, 20)
        downloader.start()
        wait("both settle") {
            !downloader.isRunning &&
                downloader.queueState.value.none { it.chapter.id == 20L }
        }
        assertEquals(Download.State.ERROR, downloader.status(10))
        wait("error is reported") { errors.isNotEmpty() }
        assertTrue(errors.all { it.isNotBlank() }, "Expected readable error message, got $errors")
    }
}
