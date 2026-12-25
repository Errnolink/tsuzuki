package dev.errnolink.tsuzuki.polish

import android.os.Looper
import android.view.MotionEvent
import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import dev.errnolink.tsuzuki.ui.browse.AddSourcesScreen
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.download.DownloadQueueScreenModel
import eu.kanade.tachiyomi.ui.manga.MangaScreenModel
import exh.source.MERGED_SOURCE_ID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import mihon.domain.extension.model.ExtensionStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import tachiyomi.data.Database
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.MergedMangaReference
import tachiyomi.domain.manga.repository.MangaMergeRepository
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** The app's lists at the size a long-time reader has: 2,000 titles, 1,000 extensions, a long queue. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = RenderApplication::class,
    shadows = [ShadowDisplayContext::class, ShadowPathIterator::class],
    instrumentedPackages = ["androidx.graphics.path"],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class BigListsTest {
    private val app get() = RuntimeEnvironment.getApplication() as RenderApplication

    @Test
    fun `Add sources draws the rows on screen and not the whole store`() {
        Window.configure(Look.Light)
        val window = Window.home()
        window.settleImages()
        window.coverScreen()
        window.navigator().push(AddSourcesScreen())
        window.settle(30)
        // The store has no address here, so it answers with nothing first.
        offerExtensions(1_000)
        val from = cpuMillis()
        window.settle(30)
        val rows = window.rows()
        println("MEASURE Add sources with 1,000 extensions: $rows rows made, ${cpuMillis() - from} ms of processor time to open")
        assertTrue("$rows rows", rows in 5..60)
        window.close()
    }

    @Test
    fun `a title page only follows its own downloads`() {
        val mangaId = firstAdded
        addTitles(count = 2, chapters = 1_000)
        val queue = queue()
        val model = openTitle(mangaId)
        fun chapters() = (model.state.value as MangaScreenModel.State.Success).chapters
        rest(150)
        assertEquals(1_000, chapters().size)

        val others = downloads(firstAdded + 1, 1_000)
        val shown = chapters()
        val from = cpuMillis()
        repeat(50) { queue.value = others.take(900 + it); rest(3) }
        rest()
        println("MEASURE 50 changes of a queue of 900 downloads while a title page with 1,000 chapters is open: ${cpuMillis() - from} ms of processor time")
        assertSame("the list was made again for downloads of another title", shown, chapters())

        val own = downloads(mangaId, 1)
        own[0].status = Download.State.QUEUE
        fun ownState() = chapters().first { it.id == own[0].chapter.id }.downloadState
        queue.value = others + own
        restUntil { ownState() == Download.State.QUEUE }
        assertNotSame(shown, chapters())
        assertEquals(Download.State.QUEUE, ownState())
        queue.value = others
        restUntil { ownState() == Download.State.NOT_DOWNLOADED }
        assertEquals(Download.State.NOT_DOWNLOADED, ownState())
        model.onDispose()
    }

    @Test
    fun `a merged title shows its downloads as they go`() {
        addTitles(count = 2, chapters = 5)
        val (merged, part) = firstAdded to firstAdded + 1
        Injekt.get<Database>().mangasQueries.transaction {
            Injekt.get<app.cash.sqldelight.db.SqlDriver>().execute(null, "UPDATE mangas SET source = $MERGED_SOURCE_ID WHERE _id = $merged", 0)
        }
        runBlocking {
            Injekt.get<MangaMergeRepository>().insertAll(
                listOf(merged to MERGED_SOURCE_ID, part to app.sources[1].id).map { (id, source) ->
                    MergedMangaReference(
                        id = -1, isInfoManga = id == part, getChapterUpdates = true, chapterSortMode = 0, chapterPriority = 0,
                        downloadChapters = true, mergeId = merged, mergeUrl = "/more/$merged", mangaId = id, mangaUrl = "/more/$id", mangaSourceId = source,
                    )
                },
            )
        }
        val own = downloads(part, 1).single()
        own.status = Download.State.QUEUE
        queue().value = listOf(own)
        val model = openTitle(merged)
        fun shown() = (model.state.value as MangaScreenModel.State.Success).chapters.first { it.id == own.chapter.id }.downloadState
        rest(150)
        assertEquals(Download.State.QUEUE, shown())
        own.status = Download.State.DOWNLOADING
        rest()
        assertEquals(Download.State.DOWNLOADING, shown())
        model.onDispose()
    }

    /** Held here, because a [LifecycleRegistry] lets go of its owner and then never tells anyone it is on screen. */
    private val owner = object : LifecycleOwner { override val lifecycle = LifecycleRegistry(this) }

    private fun openTitle(id: Long): MangaScreenModel {
        owner.lifecycle.currentState = Lifecycle.State.RESUMED
        return MangaScreenModel(app, owner.lifecycle, id, isFromSource = false, smartSearched = false)
    }

    /** Rests until [done], and gives up after ten seconds. */
    private fun restUntil(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!done() && System.currentTimeMillis() < end) rest(5)
    }

    private fun rest(rounds: Int = 40) = repeat(rounds) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }

    @Test
    fun `a long queue is grouped away from the main thread`() {
        addTitles(count = 4, chapters = 500)
        val asked = ConcurrentHashMap.newKeySet<Thread>()
        val source = object : HttpSource() {
            override val name: String get() { asked += Thread.currentThread(); return "Sample" }
            override val lang = "en"
            override val baseUrl = "https://sample.invalid"
            override val supportsLatest = false
            override val id = 77L
        }
        queue().value = (firstAdded until firstAdded + 4).flatMap { downloads(it, 500) }.map { Download(source, it.manga, it.chapter) }
        asked.clear()
        val model = DownloadQueueScreenModel()
        repeat(100) { shadowOf(Looper.getMainLooper()).idle(); if (!model.loaded.value) Thread.sleep(10) }
        assertEquals(listOf(2_000), model.state.value.map { it.downloads.size })
        assertTrue("grouped on ${asked.map { it.name }}", Looper.getMainLooper().thread !in asked)
        model.onDispose()
    }

    @Test
    fun `opening a library of 2,000 titles`() {
        Window.configure(Look.Light)
        addTitles(count = 1_975, chapters = 0)
        // The first launch mostly loads classes, so the second is the one to compare.
        val millis = List(3) {
            val from = cpuMillis()
            Window.home().apply { settleImages(); close() }
            cpuMillis() - from
        }
        println("MEASURE opening a library of 2,000 titles three times: $millis ms of processor time")
    }

    @Test
    fun `choosing titles and scrolling back to the top leaves the library itself alone`() {
        Window.configure(Look.Light)
        addTitles(count = 1_975, chapters = 0)
        val window = Window.home()
        window.settleImages()
        // The library may still be filling in when the first hold lands.
        val chose = (1..5).any {
            window.nodes().last { it.config.getOrNull(SemanticsActions.OnLongClick) != null }.config[SemanticsActions.OnLongClick].action?.invoke()
            window.settle(30)
            window.tap("Select")
        }
        assertTrue("No way to choose", chose)
        window.settle(30)
        val made = madeWhile {
            val x = window.activity.window.decorView.width / 2f
            window.touch(MotionEvent.ACTION_DOWN, listOf(Offset(x, 1_200f)))
            for (y in 1_180 downTo 800 step 20) { window.touch(MotionEvent.ACTION_MOVE, listOf(Offset(x, y.toFloat()))); repeat(3) { window.frame() } }
            for (y in 800..1_300 step 20) { window.touch(MotionEvent.ACTION_MOVE, listOf(Offset(x, y.toFloat()))); repeat(3) { window.frame() } }
            window.touch(MotionEvent.ACTION_UP, listOf(Offset(x, 1_300f)))
            repeat(20) { window.frame() }
        }
        window.close()
        val whole = made.entries.filter { it.key.startsWith("dev.errnolink.tsuzuki.ui.library.TsuzukiLibraryScreen ") }.sumOf { it.value }
        println("MEASURE choosing titles, off the top and back: the whole library was worked out again $whole times")
        assertTrue("$whole times", whole <= 4)
    }

    /** Which composables ran, and how often, while [action] did. */
    @OptIn(InternalComposeTracingApi::class)
    private fun madeWhile(action: () -> Unit): Map<String, Int> {
        val made = ConcurrentHashMap<String, Int>()
        var on = true
        Composer.setTracer(object : CompositionTracer {
            override fun isTraceInProgress() = on
            override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) { made.merge(info, 1, Int::plus) }
            override fun traceEventEnd() = Unit
        })
        try { action() } finally { on = false }
        return made
    }

    private val firstAdded = LibrarySize + 1L

    private fun Window.rows() = nodes().count { node -> node.label().any { it == "Add" } }

    /** Processor time of the whole process, all threads. The kernel counts it in hundredths of a second. */
    private fun cpuMillis(): Long =
        File("/proc/self/stat").readText().substringAfterLast(')').trim().split(' ').let { (it[11].toLong() + it[12].toLong()) * 10 }

    @Suppress("UNCHECKED_CAST")
    private fun queue(): MutableStateFlow<List<Download>> {
        val downloader = field(Injekt.get<DownloadManager>(), "downloader")
        return field(downloader, "_queueState") as MutableStateFlow<List<Download>>
    }

    private fun field(owner: Any, name: String): Any = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)!!

    private fun downloads(mangaId: Long, count: Int): List<Download> = runBlocking {
        val manga = Injekt.get<GetManga>().await(mangaId)!!
        Injekt.get<GetChaptersByMangaId>().await(mangaId).take(count).map { Download(app.sources[0], manga, it) }
    }

    /** Adds titles after the sample library, so their ids follow on from its last. */
    private fun addTitles(count: Int, chapters: Int) {
        val from = firstAdded.toInt()
        val database = Injekt.get<Database>()
        val memo = JsonObject(emptyMap())
        val now = System.currentTimeMillis()
        database.transaction {
            repeat(count) { nth ->
                val sample = sampleManga(nth % SampleTitles.size, app.art)
                database.mangasQueries.insert(
                    source = app.sources[nth % app.sources.size].id, url = "/more/${from + nth}", artist = null, author = sample.author,
                    description = null, genre = SampleTitles[nth % SampleTitles.size].genres, title = "${sample.title} ${from + nth}", status = 1L,
                    thumbnailUrl = sample.thumbnail_url, favorite = true, lastUpdate = now, nextUpdate = 0L, initialized = true,
                    viewerFlags = 0L, chapterFlags = 0L, coverLastModified = 0L, dateAdded = now - nth * 1_000L,
                    updateStrategy = UpdateStrategy.ALWAYS_UPDATE, calculateInterval = 0L, version = 1L, notes = "", memo = memo,
                )
                database.mangas_categoriesQueries.insert((from + nth).toLong(), nth % 3 + 1L)
                repeat(chapters) { c ->
                    database.chaptersQueries.insert(
                        mangaId = (from + nth).toLong(), url = "/more/${from + nth}/$c", name = "Chapter ${c + 1}", scanlator = "Sample Press",
                        read = false, bookmark = false, lastPageRead = 0L, chapterNumber = c + 1.0, sourceOrder = (chapters - c).toLong(),
                        dateFetch = now, dateUpload = now, version = 1L, memo = memo,
                    )
                }
            }
        }
    }
}

/** Fills the store with extensions that can be added, ten languages of them. */
internal fun offerExtensions(count: Int) {
    val store = ExtensionStore(
        indexUrl = "https://sample.invalid/index.json", name = "Sample store", badgeLabel = "S", signingKey = "sample",
        contact = ExtensionStore.Contact(website = "https://sample.invalid", discord = null), isLegacy = false, extensionListUrl = null,
    )
    val languages = listOf("en", "fr", "es", "de", "it", "pt-BR", "ja", "ko", "id", "tr")
    val offered = List(count) { nth ->
        Extension.Available(
            name = "${SampleTitles[nth % SampleTitles.size].title} $nth", pkgName = "sample.offered.x$nth", versionName = "1.4.$nth", versionCode = 1L,
            libVersion = 1.5, lang = languages[nth * languages.size / count], isNsfw = false, signatureHash = "sample", storeName = "Sample store",
            sources = listOf(Extension.Available.Source(id = 90_000L + nth, lang = languages[nth * languages.size / count], name = "${SampleTitles[nth % SampleTitles.size].title} $nth", baseUrl = "https://sample.invalid")), apkUrl = "x$nth.apk", iconUrl = "https://sample.invalid/x$nth.png", store = store,
        )
    }
    @Suppress("UNCHECKED_CAST")
    val flow = ExtensionManager::class.java.getDeclaredField("availableExtensionMapFlow").apply { isAccessible = true }
        .get(Injekt.get<ExtensionManager>()) as MutableStateFlow<Map<String, Extension.Available>>
    flow.value = offered.associateBy { it.pkgName }
}
