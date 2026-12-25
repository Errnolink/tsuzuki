package dev.errnolink.tsuzuki.polish

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.work.WorkManager
import dev.errnolink.tsuzuki.data.library.MissReason
import dev.errnolink.tsuzuki.data.library.RecentFinds
import dev.errnolink.tsuzuki.data.library.UpdateFind
import dev.errnolink.tsuzuki.data.library.UpdateMiss
import dev.errnolink.tsuzuki.sync.SyncActivity
import dev.errnolink.tsuzuki.ui.shell.SeenResults
import eu.kanade.tachiyomi.data.LibraryUpdateStatus
import eu.kanade.tachiyomi.ui.home.HomeScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.nio.ByteBuffer

/** An update that a test leads by hand, through the app's own status. */
internal class LedUpdate(private val total: Int = 48) {
    private val status get() = Injekt.get<LibraryUpdateStatus>()
    private var done = 0

    private fun manga(id: Long): Manga = runBlocking { Injekt.get<GetManga>().await(id)!! }

    fun begin(userStarted: Boolean = true) {
        done = 0
        runBlocking { status.start(userStarted) }
        status.count(0, total)
    }

    fun count(to: Int) { done = to; status.count(to, total) }
    fun leaveOut(titles: Int) = status.leftOut(titles)
    fun find(id: Long, chapters: Int = 1) = status.found(UpdateFind(manga(id), chapters))
    fun miss(id: Long, source: String = "MangaDex", reason: MissReason = MissReason.NotAnswering) = status.missed(UpdateMiss(manga(id), source, reason))
    fun finish(missed: Int = 0) = status.finish(failed = false, missed = missed)
    fun fail() = status.finish(failed = true)

    companion object {
        /** Nothing runs, nothing waits and nothing is left to say. */
        fun forget(app: android.content.Context) {
            Injekt.get<PreferenceStore>().getString(RecentFinds.Key, "").delete()
            runBlocking { Injekt.get<LibraryUpdateStatus>().run { stop(); lookBack() } }
            SyncActivity.idle()
            WorkManager.getInstance(app).cancelAllWork().result.get()
            WorkManager.getInstance(app).pruneWork().result.get()
            SeenResults.update = null
            SeenResults.sync = null
        }
    }
}

/** A finger on the window and a camera on it: every step is one frame of 16 ms. */
internal class Film(private val window: Window, file: File?) {
    private val view = window.activity.window.decorView
    private val encoder = file?.let {
        it.parentFile!!.mkdirs()
        ProcessBuilder(
            "ffmpeg", "-y", "-loglevel", "error", "-f", "rawvideo", "-pix_fmt", "bgra", "-s", "${view.width}x${view.height}", "-r", "60", "-i", "-",
            "-c:v", "libx264", "-preset", "veryfast", "-crf", "20", "-pix_fmt", "yuv420p", "-movflags", "+faststart", it.path,
        ).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(File(it.parentFile, "ffmpeg.log"))).start()
    }
    private val buffer = ByteBuffer.allocate(view.width * view.height * 4)
    private var finger: Offset? = null
    var each: () -> Unit = {}

    /** When everything a frame changes is known, and it has not been measured or drawn yet. */
    var beforeDraw: () -> Unit = {}

    fun wait(frames: Int) = repeat(frames) { roll() }

    private fun roll() {
        each()
        window.frame(beforeDraw)
        val encoder = encoder ?: return
        val shot = window.shot()
        finger?.let {
            Canvas(shot).apply {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                paint.color = 0x66808080
                drawCircle(it.x, it.y, 22 * window.density, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1.5f * window.density
                paint.color = 0xB3FFFFFF.toInt()
                drawCircle(it.x, it.y, 22 * window.density, paint)
            }
        }
        buffer.rewind()
        shot.copyPixelsToBuffer(buffer)
        encoder.outputStream.write(buffer.array())
        shot.recycle()
    }

    fun down(x: Float, y: Float) {
        finger = Offset(x, y) * window.density
        window.touch(MotionEvent.ACTION_DOWN, listOf(finger!!), settles = false)
        roll()
    }

    /** By [dy] dp in [frames] frames, slow at both ends unless it is a [flick]. */
    fun move(dy: Float, frames: Int, dx: Float = 0f, flick: Boolean = false, before: (Int) -> Unit = {}) {
        val from = finger!!
        for (step in 1..frames) {
            before(step)
            val t = step / frames.toFloat()
            val eased = if (flick) t else t * t * (3 - 2 * t)
            finger = from + Offset(dx, dy) * (window.density * eased)
            window.touch(MotionEvent.ACTION_MOVE, listOf(finger!!), settles = false)
            roll()
        }
    }

    /** The finger rests, still on the glass. */
    fun rest(frames: Int) = repeat(frames) {
        window.touch(MotionEvent.ACTION_MOVE, listOf(finger!!), settles = false)
        roll()
    }

    fun up() {
        window.touch(MotionEvent.ACTION_UP, listOf(finger!!), settles = false)
        finger = null
        roll()
    }

    fun end() {
        val encoder = encoder ?: return
        encoder.outputStream.close()
        check(encoder.waitFor() == 0) { "ffmpeg failed" }
    }
}

/** The gap above the page of Library and Feed in pictures and in films of 60 frames a second. */
class RenderPullPanelTest : RenderScenes() {
    private val looks = listOf(Look.Light, Look.Dark, Look.LargestText)

    private fun idle() = LedUpdate.forget(app)

    private fun page(tab: HomeScreen.Tab) = tab(tab).apply { settleImages() }

    private fun Window.running(finds: Int = 0): LedUpdate = LedUpdate().apply {
        begin()
        repeat(finds) { find(Finds[it], if (it == 1) 2 else 1) }
        count(if (finds == 0) 6 else 27)
        settle(30)
    }

    private fun library(name: String, of: Window.() -> Unit) = Scene(name, looks, undo = ::idle) { page(HomeScreen.Tab.Library()).apply(of) }

    @Test fun stills() {
        feedDays()
        fun pulled(tab: HomeScreen.Tab, dp: Float) = page(tab).apply {
            val x = activity.window.decorView.width / 2 / density
            Film(this, null).apply { down(x, 180f); move(dp, 24); rest(30) }
        }
        render(listOf(
            Scene("pull-down", looks, undo = ::idle, waitForImages = false) { pulled(HomeScreen.Tab.Library(), 100f) },
            Scene("pull-let-go", looks, undo = ::idle, waitForImages = false) { pulled(HomeScreen.Tab.Library(), 170f) },
            library("pull-checking") { running() },
            library("pull-few") { LedUpdate(4).apply { begin(); leaveOut(2); count(0) }; settle(30) },
            library("pull-few-finds") { LedUpdate(4).apply { begin(); leaveOut(2); find(Finds[0]); find(Finds[1], 2); count(3) }; settle(30) },
            library("pull-few-nothing") { LedUpdate(4).apply { begin(); leaveOut(2); count(4); finish() }; settle(6) },
            library("pull-finds") { running(4) },
            library("pull-done") { running(4).apply { count(48); finish() } },
            library("pull-many") { running(8).apply { count(48); finish() } },
            library("pull-nothing") { running().apply { count(48); finish() }; settle(6) },
            library("pull-failed") { running().apply { Finds.take(3).forEach { miss(it) }; count(48); finish(3) } },
            library("pull-mixed") { running(2).apply { Finds.drop(4).take(3).forEach { miss(it) }; count(48); finish(3) } },
            library("pull-broken") { running().apply { fail() } },
            library("pull-syncing") { SyncActivity.start(userStarted = true); settle(20) },
            library("pull-sync-failed") { SyncActivity.start(userStarted = true); settle(10); SyncActivity.failed(java.io.IOException("Failed to connect to /192.168.1.20:8080"), true) },
            Scene("pull-feed-finds", looks, undo = ::idle) { page(HomeScreen.Tab.Updates).apply { running(4) } },
            Scene("pull-feed-failed", looks, undo = ::idle) {
                page(HomeScreen.Tab.Updates).apply { running().apply { Finds.take(3).forEach { miss(it, listOf("MangaDex", "Weeb Central", "Bato")[it.toInt() % 3]) }; count(48); finish(3) } }
            },
        ))
    }

    /** A row of more covers than fit, at its beginning and scrolled to its end. */
    @Test fun row() {
        feedDays()
        fun full(scrolls: Boolean) = page(HomeScreen.Tab.Library()).apply {
            LedUpdate().apply { begin(); (1L..18L).forEach { find(it) }; count(48); finish() }
            settle(60)
            if (scrolls) repeat(6) {
                val line = nodes().first { node -> node.label().any { it.endsWith(", 1 new chapter") } && node.boundsInWindow.width > 0 }.boundsInWindow.center.y
                val width = activity.window.decorView.width
                drag(Offset(width * 0.85f, line), Offset(width * 0.15f, line))
                settle(60)
            }
        }
        render(listOf(
            Scene("pull-row", looks, undo = ::idle) { full(false) },
            Scene("pull-row-end", looks, undo = ::idle) { full(true) },
        ))
    }

    /** An update right after another: with the covers of that one alone, and with its own before them. */
    @Test fun earlier() {
        feedDays()
        fun after(tab: HomeScreen.Tab, finds: Int, before: IntRange = 0..6, end: Boolean = false, rtl: Boolean = false): Window {
            LedUpdate().apply { begin(); before.forEach { find(Finds[it], if (it == 1) 2 else 1) }; count(48); finish() }
            SeenResults.update = Injekt.get<LibraryUpdateStatus>().run.value
            if (rtl) RuntimeEnvironment.setQualifiers("+ar-ldrtl")
            return page(tab).apply {
                val led = LedUpdate().apply { begin(); count(9) }
                settle(20)
                listOf(17L, 18L).take(finds).forEach { led.find(it); settle(50) }
                led.count(27)
                if (end) { led.count(48); led.finish() }
                settle(40)
            }
        }
        val pages = listOf("library" to HomeScreen.Tab.Library(), "feed" to HomeScreen.Tab.Updates)
        render(pages.flatMap { (name, tab) ->
            listOf(
                Scene("pull-earlier-$name", looks, undo = ::idle) { after(tab, 0) },
                Scene("pull-earlier-new-$name", looks, undo = ::idle) { after(tab, 2) },
                Scene("pull-earlier-$name-rtl", listOf(Look.Light), undo = ::idle) { after(tab, 0, rtl = true) },
                Scene("pull-earlier-new-$name-rtl", listOf(Look.Light), undo = ::idle) { after(tab, 2, rtl = true) },
            )
        } + listOf(
            Scene("pull-earlier-one", looks, undo = ::idle) { after(HomeScreen.Tab.Library(), 0, 0..0) },
            // The longest reason, in the smallest room.
            library("pull-reason") { running(2).apply { Finds.drop(4).take(3).forEach { miss(it, "Source $it", MissReason.Unreadable) }; count(48); finish(3) } },
            Scene("pull-earlier-end", looks, undo = ::idle) { after(HomeScreen.Tab.Library(), 1, end = true) },
        ))
    }

    /** The first cover of a run as it falls in, a picture every 32 ms. */
    @Test fun first() {
        assumeTrue(System.getProperty("polish.render").let { it != null && it != "ideas" })
        feedDays()
        for (look in LightDark) {
            Window.configure(look, Room.Phone)
            page(HomeScreen.Tab.Library()).apply {
                val led = running()
                led.find(Finds[0])
                strip(File(System.getProperty("polish.out"), "motion-first-cover-${look.suffix}.png"), 20)
                close()
            }
            idle()
        }
    }

    @Test fun films() {
        assumeTrue(System.getProperty("polish.render").let { it != null && it != "ideas" })
        feedDays()
        val only = System.getProperty("polish.only")?.split(',')
        fun film(name: String, tab: HomeScreen.Tab = HomeScreen.Tab.Library(), shoot: Film.(Window) -> Unit) {
            if (only != null && name !in only) return
            for (look in LightDark) {
                if (System.getProperty("polish.looks")?.split(',')?.contains(look.suffix) == false) continue
                Window.configure(look, Room.Phone)
                val window = page(tab)
                val film = Film(window, File(System.getProperty("polish.out"), "$name-${look.suffix}.mp4"))
                film.wait(12)
                film.shoot(window)
                film.end()
                window.close()
                idle()
            }
        }

        fun Film.pull(dy: Float = 175f, hold: Int = 14) {
            down(206f, 330f)
            move(dy, 34)
            rest(hold)
            up()
        }

        /** Counts on by itself while the camera runs. [at] is called with every new count. */
        fun Film.check(led: LedUpdate, until: Int = 48, every: Int = 5, from: Int = 0, at: (Int) -> Unit = {}) {
            for (n in from + 1..until) {
                led.count(n)
                at(n)
                wait(every)
            }
        }
        fun finds(led: LedUpdate): (Int) -> Unit = { n -> listOf(9, 17, 26, 38, 44).indexOf(n).takeIf { it >= 0 }?.let { led.find(Finds[it]) } }

        film("1-pull-and-spring-back") {
            pull(105f, 18)
            wait(45)
            // Again, and caught on its way back.
            down(206f, 330f); move(130f, 26); rest(6); up()
            wait(6)
            down(206f, 420f); rest(16); move(60f, 20); rest(8); up()
            wait(45)
        }
        film("2-let-go") {
            pull(); wait(3)
            LedUpdate().also { it.begin(); check(it, until = 24) }
        }
        film("3-covers-arrive") {
            pull(); wait(3)
            LedUpdate().also { led -> led.begin(); check(led, at = finds(led)); led.finish() }
            wait(60)
        }
        film("4-done-and-swiped-away") {
            val led = LedUpdate()
            pull(); wait(3)
            led.begin(); check(led, every = 2, at = finds(led)); led.finish()
            wait(50)
            // A small swipe springs back.
            down(206f, 560f); move(-26f, 14); move(14f, 8); rest(8); up()
            wait(40)
            // An ordinary one closes the page and scrolls on.
            down(206f, 620f); move(-330f, 20, flick = true); up()
            wait(90)
        }
        film("5-nothing-new") {
            pull(); wait(3)
            LedUpdate().also { it.begin(); check(it, every = 2); it.finish() }
            wait(150)
        }
        film("6-cancel") { window ->
            val led = LedUpdate()
            pull(); wait(3)
            led.begin(); check(led, until = 14, at = finds(led))
            val cross = window.bounds("Cancel").center / window.density
            down(cross.x, cross.y); rest(4); up()
            wait(6)
            runBlocking { Injekt.get<LibraryUpdateStatus>().stop() }
            wait(50)
        }
        film("7-failure-and-retry") { window ->
            val led = LedUpdate()
            pull(); wait(3)
            led.begin()
            check(led, every = 2) { n -> listOf(12, 24, 36).indexOf(n).takeIf { it >= 0 }?.let { led.miss(Finds[it]) } }
            led.finish(3)
            wait(70)
            val again = window.bounds("Retry").center / window.density
            down(again.x, again.y); rest(4); up()
            wait(6)
            LedUpdate(3).also { next ->
                next.begin()
                for (n in 1..3) { wait(16); next.find(Finds[n - 1]); next.count(n) }
                wait(14)
                next.finish()
            }
            wait(60)
        }
        film("8-swiped-through-and-pulled-again") {
            val led = LedUpdate()
            pull(); wait(3)
            led.begin(); check(led, until = 20, at = finds(led))
            var n = 20
            var tick = 0
            each = { if (++tick % 10 == 0 && n < 48) { n++; led.count(n); finds(led)(n); if (n == 48) led.finish() } }
            // The page closes and the list scrolls on in the same movement.
            down(206f, 640f); move(-420f, 26, flick = true); up()
            wait(50)
            down(206f, 300f); move(500f, 22, flick = true); up()
            wait(50)
            pull(150f)
            wait(170)
        }
        film("9-feed", HomeScreen.Tab.Updates) {
            val led = LedUpdate()
            pull(); wait(3)
            led.begin(); check(led, every = 3, at = finds(led)); led.finish()
            wait(45)
            down(206f, 640f); move(-400f, 24, flick = true); up()
            wait(80)
        }
    }

    private companion object {
        val Finds = listOf(3L, 5L, 8L, 2L, 11L, 7L, 9L, 4L)
    }
}
