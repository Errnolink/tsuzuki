package dev.errnolink.tsuzuki.sync

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.work.ForegroundUpdater
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.cash.sqldelight.db.SqlDriver
import com.google.common.util.concurrent.ListenableFuture
import dev.errnolink.tsuzuki.polish.RenderApplication
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.sync.SyncDataJob
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetCategoryIcon
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.history.model.HistoryUpdate
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.net.ProxySelector
import java.util.Date

private const val STUDY_PC = "Study PC"
private const val TITLES = 1_000
private const val CHAPTERS = 60

/** The phone app itself: its job, database and restore, on the Wi-Fi of this machine. */
internal class RealPhone(val app: RenderApplication, discovers: Boolean = true) {
    val wifi = HomeWifi(app, discovers)
    val prefs: SyncPreferences = Injekt.get()
    private val handler: DatabaseHandler = Injekt.get()

    init {
        WorkManager.getInstance(app)
    }

    fun pair(link: String) {
        val request = checkNotNull(parsePairLink(link))
        prefs.syncService().set(SyncManager.SyncService.SYNCYOMI.value)
        prefs.configureServer(request.host, request.key, request.name.orEmpty())
    }

    fun sync(manual: Boolean = false, limitMs: Long = 60_000) = runBlocking {
        val tag = if (manual) SyncDataJob.TAG_MANUAL else "SyncDataJob:auto"
        val shown = mockk<ListenableFuture<Void>> {
            every { isDone } returns true
            every { get() } returns null
        }
        val params = mockk<WorkerParameters>(relaxed = true) {
            every { tags } returns setOf(tag)
            every { foregroundUpdater } returns ForegroundUpdater { _, _, _ -> shown }
        }
        withTimeout(limitMs) { assertEquals(ListenableWorker.Result.success(), SyncDataJob(wifi, params).doWork()) }
    }

    /** The app is open until [done], or for [seconds]: its own watch for the PC, and the jobs that watch queues. */
    fun open(seconds: Int = 25, limitMs: Long = 60_000, done: () -> Boolean) {
        val jobs = WorkManager.getInstance(app)
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.STARTED }
        }
        val watch = HubLiveSync(wifi)
        val end = System.nanoTime() + seconds * 1_000_000_000L
        watch.onStart(owner)
        try {
            while (!done() && System.nanoTime() < end) {
                val due = jobs.getWorkInfosByTag("SyncDataJob").get().any { it.state == WorkInfo.State.ENQUEUED && it.initialDelayMillis == 0L }
                if (due) {
                    jobs.cancelAllWork().result.get()
                    jobs.pruneWork().result.get()
                    sync(limitMs = limitMs)
                }
                Thread.sleep(50)
            }
        } finally {
            watch.onStop(owner)
        }
    }

    fun empty() = Injekt.get<SqlDriver>().run {
        listOf("mangas", "chapters", "history", "mangas_categories").forEach { execute(null, "DELETE FROM $it", 0) }
    }

    fun add(url: String, chapters: Int, source: Long = app.sources[0].id) = runBlocking {
        handler.await(inTransaction = true) {
            mangasQueries.insert(
                source = source, url = url, artist = null, author = "Author", description = "A description of $url", genre = listOf("Drama"),
                title = "Title $url", status = 1, thumbnailUrl = null, favorite = true, lastUpdate = 0, nextUpdate = 0, initialized = true,
                viewerFlags = 0, chapterFlags = 0, coverLastModified = 0, dateAdded = 1_700_000_000_000, updateStrategy = UpdateStrategy.ALWAYS_UPDATE,
                calculateInterval = 0, version = 1, notes = "", memo = JsonObject(emptyMap()),
            )
            val manga = mangasQueries.selectLastInsertedRowId().executeAsOne()
            repeat(chapters) {
                chaptersQueries.insert(
                    mangaId = manga, url = "$url/${it + 1}", name = "Chapter ${it + 1}", scanlator = null, read = false, bookmark = false,
                    lastPageRead = 0, chapterNumber = it + 1.0, sourceOrder = chapters - it.toLong(), dateFetch = 1_700_000_000_000,
                    dateUpload = 1_700_000_000_000, version = 1, memo = JsonObject(emptyMap()),
                )
            }
        }
    }

    /** One page turn, stored the way the reader stores it. */
    fun read(chapter: String, page: Long, done: Boolean = false) = runBlocking {
        val id = chapter(chapter)._id
        Injekt.get<UpdateChapter>().await(ChapterUpdate(id = id, read = done, lastPageRead = page))
        Injekt.get<UpsertHistory>().await(HistoryUpdate(id, Date(), 60_000))
    }

    fun mark(chapter: String, read: Boolean) = runBlocking {
        Injekt.get<UpdateChapter>().await(ChapterUpdate(id = chapter(chapter)._id, read = read, lastPageRead = 0))
    }

    fun chapter(url: String) = runBlocking { handler.awaitList { chaptersQueries.getChapterByUrl(url) }.single() }

    fun place(url: String) = chapter(url).let { it.last_page_read to it.read }

    fun titles() = runBlocking { handler.awaitList { mangasQueries.getFavorites() }.size }

    fun categories(manga: String) = runBlocking {
        val id = handler.awaitList { mangasQueries.getFavorites() }.single { it.url == manga }._id
        handler.awaitList { categoriesQueries.getCategoriesByMangaId(id) }.map { it.name }.sorted()
    }

    fun lastRead(chapter: String): Long = runBlocking {
        val manga = chapter(chapter).manga_id
        handler.awaitOneOrNull { historyQueries.getHistoryByChapterUrl(manga, chapter) }?.last_read?.time ?: 0L
    }
}

/** Both halves for real: this app's sync against the hub of the Windows app. Skipped where [RealHub] has no hub to start. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = RenderApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class RealHubTest {
    private val closed = ProxySelector.getDefault()
    private val open = mutableListOf<RealHub>()
    private lateinit var phone: RealPhone

    @Before
    fun setUp() {
        ProxySelector.setDefault(null)
        phone = RealPhone(RuntimeEnvironment.getApplication() as RenderApplication)
        runBlocking { HubLiveSync.gate.succeeded() }
    }

    @After
    fun tearDown() {
        open.forEach(RealHub::close)
        ProxySelector.setDefault(closed)
        SyncActivity.idle()
    }

    private fun hub(build: String = "new", id: String? = null) = RealHub(build, id = id).also(open::add)

    /** A phone and a PC that both have the title /a with ten chapters and have nothing left to tell each other. */
    private fun paired(build: String = "new"): RealHub {
        val pc = hub(build)
        phone.empty()
        phone.add("/a", 10)
        phone.pair(pc.link)
        phone.sync(manual = true)
        settle()
        return pc
    }

    /** Stamps count whole seconds, so what was just synced is only old news a second later. */
    private fun settle() {
        Thread.sleep(1_100)
        phone.sync()
        Thread.sleep(1_100)
        phone.wifi.forget()
    }

    private fun RealHub.place(chapter: String) = chapter("/a", chapter).let { it.long("page") to it.flag("read") }

    /** The app is open and the PC has news. */
    private fun arrives(chapter: String, page: Long, read: Boolean, within: Int = 25) = phone.open(within) { phone.place(chapter) == page to read }

    private fun assertEverywhere(pc: RealHub, chapter: String, page: Long, read: Boolean) {
        assertEquals("the PC", page to read, pc.place(chapter))
        assertEquals("the phone", page to read, phone.place(chapter))
    }

    @Test
    fun `first pairing brings the phone's library to the PC and remembers which PC it was`() {
        val pc = hub()
        assertTrue(pc.link, STUDY_PC.replace(" ", "%20") in pc.link)
        val titles = phone.titles()
        phone.pair(pc.link)
        phone.sync(manual = true)
        assertEquals(titles.toLong(), pc.refresh().long("titles"))
        assertEquals(pc.id, phone.prefs.hubId.get())
        assertEquals(STUDY_PC, phone.prefs.pairedPcName.get())
        assertEquals(pc.info.long("seq"), phone.prefs.syncCursor().get())
        assertEquals("", phone.prefs.syncTrouble.get())
    }

    @Test
    fun `a page read on the phone is where the PC goes on, and back`() {
        val pc = paired()
        phone.read("/a/3", 11)
        phone.sync()
        assertEverywhere(pc, "/a/3", 11, false)
        assertTrue("the PC lists it as read lately", pc.chapter("/a", "/a/3").long("lastReadAt") > 0)

        pc.read("/a", "/a/3", 17)
        arrives("/a/3", 17, false)
        assertEverywhere(pc, "/a/3", 17, false)
        assertTrue(phone.lastRead("/a/3") > 0)

        pc.read("/a", "/a/3", 23, done = true)
        arrives("/a/3", 23, true)
        assertEverywhere(pc, "/a/3", 23, true)
    }

    @Test
    fun `going back a page or marking as unread travels like any other change`() {
        val pc = paired()
        phone.read("/a/3", 20, done = true)
        phone.sync()
        pc.ask("mark", "/a", "/a/3", false)
        arrives("/a/3", 20, false)
        assertFalse(phone.place("/a/3").second)
        pc.read("/a", "/a/3", 4)
        arrives("/a/3", 4, false)
        assertEverywhere(pc, "/a/3", 4, false)
        Thread.sleep(1_100)
        phone.read("/a/3", 2)
        phone.sync()
        assertEverywhere(pc, "/a/3", 2, false)
    }

    @Test
    fun `different chapters read while apart both arrive, with when they were read`() {
        val pc = paired()
        phone.wifi.connected = false
        (1L..6L).forEach { phone.read("/a/1", it) }
        pc.read("/a", "/a/2", 9)
        phone.sync()
        assertEquals("apart means apart", 0L to false, pc.place("/a/1"))
        phone.wifi.connected = true
        phone.sync()
        assertEverywhere(pc, "/a/1", 6, false)
        assertEverywhere(pc, "/a/2", 9, false)
        assertTrue("the phone's history has the PC's chapter", phone.lastRead("/a/2") > 0)
        assertTrue("the PC's history has the phone's chapter", pc.chapter("/a", "/a/1").long("lastReadAt") > 0)
    }

    @Test
    fun `the PC's history has the phone's chapter when more was read on the PC`() {
        val pc = paired()
        phone.read("/a/1", 6)
        (1..5).forEach { pc.read("/a", "/a/2", it) }
        phone.sync()
        assertEverywhere(pc, "/a/1", 6, false)
        assertEverywhere(pc, "/a/2", 5, false)
        assertTrue(pc.chapter("/a", "/a/1").long("lastReadAt") > 0)
        assertTrue(phone.lastRead("/a/2") > 0)
    }

    @Test
    fun `the same chapter read further on the PC while apart keeps the PC's page`() {
        val pc = paired()
        (1L..8L).forEach { phone.read("/a/3", it) }
        pc.read("/a", "/a/3", 21)
        phone.sync()
        assertEverywhere(pc, "/a/3", 21, false)
        settle()
        assertEverywhere(pc, "/a/3", 21, false)
    }

    @Test
    fun `the same chapter read further on the phone while apart keeps the phone's page`() {
        val pc = paired()
        phone.read("/a/3", 21)
        (1..8).forEach { pc.read("/a", "/a/3", it) }
        phone.sync()
        assertEverywhere(pc, "/a/3", 21, false)
        settle()
        assertEverywhere(pc, "/a/3", 21, false)
    }

    @Test
    fun `after the phone's clock was set back the further page still stays`() {
        val pc = paired()
        val ahead = System.currentTimeMillis() + 3_600_000
        phone.prefs.lastPushedAt().set(ahead / 1000)
        phone.prefs.lastFullSync().set(ahead)
        phone.read("/a/3", 21)
        (1..8).forEach { pc.read("/a", "/a/3", it) }
        phone.sync()
        assertEverywhere(pc, "/a/3", 21, false)
    }

    @Test
    fun `a chapter finished on one side stays finished when the other was still in it`() {
        val pc = paired()
        (1L..9L).forEach { phone.read("/a/3", it) }
        pc.read("/a", "/a/3", 23, done = true)
        phone.read("/a/4", 23, done = true)
        (1..9).forEach { pc.read("/a", "/a/4", it) }
        phone.sync()
        assertEverywhere(pc, "/a/3", 23, true)
        assertEverywhere(pc, "/a/4", 23, true)
    }

    @Test
    fun `the further page also wins in the daily full sync, and marking as unread on the PC survives it`() {
        val pc = paired()
        phone.read("/a/5", 23, done = true)
        settle()
        pc.ask("mark", "/a", "/a/5", false)
        (1L..8L).forEach { phone.read("/a/3", it) }
        pc.read("/a", "/a/3", 21)
        phone.prefs.lastFullSync().set(1)
        phone.sync()
        assertTrue("control: it was a full one", phone.prefs.lastFullSync().get() > 1)
        assertEverywhere(pc, "/a/3", 21, false)
        assertFalse("only the PC touched this one", pc.place("/a/5").second)
        assertFalse(phone.place("/a/5").second)
    }

    @Test
    fun `a title sorted into another category on the PC is sorted there on the phone too`() {
        val pc = paired()
        val uid = pc.ask("category", "Weekend").long("uid")
        settle()
        pc.ask("categories", "/a", uid)
        phone.open { phone.categories("/a") == listOf("Weekend") }
        assertEquals(listOf("Weekend"), phone.categories("/a"))
        phone.read("/a/1", 3)
        phone.sync()
        assertEquals("the next page turn must not undo it", listOf("Weekend"), pc.categories("/a"))
    }

    /** The PC keeps what it does not know: the icon has to come back after it was gone here. */
    @Test
    fun `the icon of a category survives the PC`() {
        val pc = paired()
        val weekend = pc.ask("category", "Weekend").long("uid")
        phone.open { runBlocking { Injekt.get<GetCategories>().await().any { it.uid == weekend } } }
        fun icon() = runBlocking { Injekt.get<GetCategories>().await().single { it.uid == weekend }.icon }
        runBlocking { Injekt.get<SetCategoryIcon>().await(Injekt.get<GetCategories>().await().single { it.uid == weekend }, "crown") }
        phone.sync()
        pc.ask("categories", "/a", weekend)
        settle()
        // As on a phone that never had it: no change of this phone's own, so the PC's word counts.
        Injekt.get<SqlDriver>().execute(null, "UPDATE categories SET icon = NULL, version = 0, is_syncing = 1 WHERE uid = $weekend", 0)
        phone.prefs.lastFullSync().set(1)
        phone.sync(manual = true)
        assertEquals("crown", icon())
    }

    @Test
    fun `a PC that is off costs one try, loses nothing and is found when it is back`() {
        val pc = paired()
        val port = pc.port
        pc.stop()
        phone.read("/a/3", 11)
        repeat(3) { phone.sync() }
        phone.open(8) { false }
        assertTrue("tried ${phone.wifi.attempts} times", phone.wifi.attempts <= 3)
        assertEquals("", phone.prefs.syncTrouble.get())
        assertEquals(11L to false, phone.place("/a/3"))
        pc.start(port)
        phone.open { pc.place("/a/3") == 11L to false }
        assertEverywhere(pc, "/a/3", 11, false)
    }

    @Test
    fun `a PC with a new address is followed without starting over`() {
        val pc = paired()
        val before = pc.address
        val full = phone.prefs.lastFullSync().get()
        pc.stop()
        pc.start(0)
        assertNotEquals("control", before, pc.address)
        phone.read("/a/3", 11)
        phone.open { pc.place("/a/3") == 11L to false }
        assertEverywhere(pc, "/a/3", 11, false)
        assertEquals(pc.address, phone.prefs.clientHost().get())
        assertEquals("no second full sync", full, phone.prefs.lastFullSync().get())
    }

    @Test
    fun `a PC that dies before it has the whole message gets it again`() {
        var pc = paired()
        pc.read("/a", "/a/2", 9)
        phone.read("/a/3", 11)
        val lost = pc
        phone.wifi.afterSending = 300 to { lost.kill() }
        val cursor = phone.prefs.syncCursor().get()
        phone.sync()
        assertEquals("nothing is ticked off", cursor, phone.prefs.syncCursor().get())
        pc = lost.reborn().also(open::add)
        arrives("/a/2", 9, false)
        assertEverywhere(pc, "/a/2", 9, false)
        assertEverywhere(pc, "/a/3", 11, false)
    }

    @Test
    fun `a PC that dies before its answer arrives tells it again`() {
        var pc = paired()
        pc.read("/a", "/a/2", 9)
        phone.read("/a/3", 11)
        (1L..8L).forEach { phone.read("/a/4", it) }
        pc.read("/a", "/a/4", 21)
        val lost = pc
        phone.wifi.beforeMergeAnswer = { lost.kill(); throw java.io.IOException("connection reset") }
        val cursor = phone.prefs.syncCursor().get()
        phone.sync()
        assertEquals("nothing is ticked off", cursor, phone.prefs.syncCursor().get())
        pc = lost.reborn().also(open::add)
        assertEquals("control: the PC had it all", 11L to false, pc.place("/a/3"))
        arrives("/a/2", 9, false)
        assertEverywhere(pc, "/a/2", 9, false)
        assertEverywhere(pc, "/a/3", 11, false)
        assertEverywhere(pc, "/a/4", 21, false)
    }

    @Test
    fun `a PC that was restarted while the phone waited is spoken to at once`() {
        val pc = paired()
        val port = pc.port
        phone.open(5) { false }
        pc.stop()
        pc.start(port)
        pc.read("/a", "/a/2", 9)
        // Well under the half minute a PC that failed is left alone.
        arrives("/a/2", 9, false, within = 12)
        assertEquals(9L to false, phone.place("/a/2"))
    }

    @Test
    fun `a stranger's PC with the same name gets neither the key nor a page`() {
        val pc = paired()
        val port = pc.port
        pc.stop()
        // One that is merely another PC, and one that claims to be this one.
        val neighbour = hub()
        val liar = hub(id = pc.id)
        phone.read("/a/3", 11)
        phone.open(10) { false }
        assertEquals(0L, neighbour.refresh().long("titles"))
        assertEquals(0L, liar.refresh().long("titles"))
        assertEquals(0L, neighbour.info.long("rejected"))
        assertEquals(0L, liar.info.long("rejected"))
        assertTrue("control: the liar was asked", phone.wifi.exchanges.any { "/.well-known/tsuzuki" in it.request })
        assertFalse("the key never left the phone", pc.key in String(phone.wifi.sent, Charsets.ISO_8859_1).substringAfterLast("/.well-known"))
        assertEquals(pc.id, phone.prefs.hubId.get())

        liar.stop()
        pc.start(port)
        phone.open { pc.place("/a/3") == 11L to false }
        assertEverywhere(pc, "/a/3", 11, false)
    }

    @Test
    fun `this phone and a PC with the released 0_2_1 sync both ways`() {
        val pc = paired("old")
        assertEquals("control: that hub proves nothing", "", phone.prefs.hubId.get())
        phone.read("/a/3", 11)
        phone.sync()
        assertEverywhere(pc, "/a/3", 11, false)
        pc.read("/a", "/a/3", 17)
        arrives("/a/3", 17, false, within = 50)
        assertEverywhere(pc, "/a/3", 17, false)
    }

    @Test
    fun `a title from an extension the PC doesn't have keeps its place on both sides`() {
        val pc = paired()
        phone.add("/foreign", 4, source = 404)
        phone.sync()
        phone.read("/foreign/2", 7)
        phone.sync()
        assertEquals(404L, pc.title("/foreign").long("source"))
        assertEquals(7L, pc.chapter("/foreign", "/foreign/2").long("page"))
        // Another device goes on with it, the PC only passes it on.
        pc.read("/foreign", "/foreign/2", 12)
        arrives("/foreign/2", 12, false)
        assertEquals(12L to false, phone.place("/foreign/2"))
        assertEquals("", phone.prefs.syncTrouble.get())
        assertFalse(phone.prefs.titlesMissing.get())
    }

    /** What [action] costs on the wire and in time, printed for the report. */
    private fun cost(what: String, action: () -> Unit): Pair<Long, Long> {
        phone.wifi.forget()
        val began = System.nanoTime()
        action()
        val took = (System.nanoTime() - began) / 1_000_000
        val asked = phone.wifi.exchanges
        val (up, down) = asked.sumOf { it.up } to asked.sumOf { it.down }
        println("HUB $what: $up B up, $down B down, $took ms, ${asked.size} requests ${asked.map { it.request }}")
        return up to down
    }

    @Test
    fun `a page turn costs a few kilobytes, and the phone doesn't send back what it was given`() {
        val pc = hub()
        phone.empty()
        pc.ask("seed", TITLES, CHAPTERS, phone.app.sources[0].id)
        phone.pair(pc.link)
        val first = cost("first sync, $TITLES titles with $CHAPTERS chapters from the PC") { phone.sync(manual = true, limitMs = 900_000) }
        assertEquals(TITLES, phone.titles())
        val echo = cost("the sync after it") { phone.sync(limitMs = 900_000) }
        assertTrue("sent ${echo.first} of ${first.second} back", echo.first < 20_000)
        settle()

        val quiet = cost("nothing changed, app opened for 5 s") { phone.open(5) { false } }
        assertTrue(quiet.toString(), quiet.first + quiet.second < 1_000)
        val url = "/seed/7"
        // The names are random and nearly half of the chapters are read; the PC keeps a read chapter read.
        val chapters = pc.title(url).getValue("chapters").jsonObject.filterValues { !it.jsonObject.flag("read") }.keys.toList()
        phone.read(chapters[3], 11)
        val turn = cost("one page turned on the phone") { phone.sync() }
        assertTrue(turn.toString(), turn.first + turn.second < 10_000)
        settle()
        phone.read(chapters[3], 23, done = true)
        cost("a chapter finished on the phone") { phone.sync() }
        settle()
        pc.read(url, chapters[4], 11)
        val pull = cost("one page turned on the PC") { phone.open { phone.place(chapters[4]) == 11L to false } }
        assertTrue(pull.toString(), pull.first + pull.second < 10_000)
        assertEquals(11L to false, phone.place(chapters[4]))
        settle()
        pc.read(url, chapters[4], 23, done = true)
        cost("a chapter finished on the PC") { phone.open { phone.place(chapters[4]) == 23L to true } }
        phone.prefs.lastFullSync().set(1)
        cost("the daily full sync") { phone.sync(limitMs = 900_000) }

        val empty = hub()
        phone.pair(empty.link)
        cost("first sync, the same library from the phone") { phone.sync(manual = true, limitMs = 900_000) }
        assertEquals(TITLES.toLong(), empty.refresh().long("titles"))
        println("HUB the PC's process: ${pc.refresh()}")
    }

    @Test
    fun `opening the app when nothing changed asks one small question and sends nothing`() {
        paired()
        repeat(3) { phone.open(5) { false } }
        val asked = phone.wifi.exchanges
        assertTrue(asked.toString(), asked.size in 1..3 && asked.none { "/merge" in it.request })
    }
}
