package dev.errnolink.tsuzuki.polish

import android.content.Intent
import androidx.compose.ui.geometry.Offset
import eu.kanade.tachiyomi.ui.base.delegate.SecureActivityDelegate
import exh.ui.intercept.InterceptActivity
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.util.Locale

/** The card of a link over a chat, and its way to the title page. */
class RenderLinkCardTest : RenderScenes() {
    private val locale = Locale.getDefault()

    @Before
    fun start() {
        SampleDex.forget()
        SampleDex.cover = File(sampleManga(9, app.art).thumbnail_url!!.removePrefix("file://"))
        app.dexTitle(null)
        SecureActivityDelegate.unlock()
    }

    @After
    fun reset() {
        Window.closeAll()
        SampleDex.forget()
        app.forgetDexTitle()
        Locale.setDefault(locale)
    }

    private fun card(intent: Intent, until: String? = "Library") = Window.open(InterceptActivity::class.java, intent).apply {
        asHeard = true
        val night = activity.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_YES != 0
        behind = chatBehind(this, night)
        if (until != null) await(until) { nodes().any { node -> node.label().any { until in it } } }
        settle(30)
    }

    private val all = Look.entries

    @Test
    fun render() = render(
        listOf(
            Scene("loading", LightDark, waitForImages = false, undo = SampleDex::forget) { SampleDex.waits = "/manga/"; card(link("title/$NewDexId"), null) },
            Scene("known", all) { card(link("title/$DexId"), "97 of 112 read") },
            Scene("unknown", all) { cover(); card(link("title/$NewDexId"), "24 chapters") },
            Scene("chapter", LightDark) { cover(); card(link("chapter/${newChapter(5)}"), "Chapter 5") },
            Scene("no-source", all, undo = { app.dexTitle(null) }) { app.installSources(); card(link("title/$NewDexId"), "Try again") },
            Scene("not-answering", LightDark, undo = SampleDex::forget) {
                SampleDex.fails = 500; card(link("title/0a1b2c3d-1111-4a4a-8b8b-000000000097"), "Try again")
            },
            Scene("no-chapters", Light, undo = { SampleDex.forget() }) {
                cover(); SampleDex.known += Bare; SampleDex.chapters = 0; card(link("title/$Bare"), "Try again")
            },
            Scene("long-title", listOf(Look.Light, Look.LargestText)) {
                cover(); SampleDex.known += Long; SampleDex.title = SampleTitles[5].title; card(link("title/$Long"), "24 chapters")
            },
            Scene("whole-story", LightDark) { cover(); card(link("title/$NewDexId"), "24 chapters").apply { check(tap("more")); settle(20) } },
            Scene("right-to-left", listOf(Look.Light, Look.LargestText), undo = { Locale.setDefault(locale) }) {
                cover(); RuntimeEnvironment.setQualifiers("+ar-ldrtl"); card(link("title/$DexId"), null).apply { settle(40) }
            },
            Scene("grown", LightDark) { cover(); card(link("title/$NewDexId"), "24 chapters").apply { settle(40); grow(); settle(40) } },
        ),
    )

    private fun cover() { SampleDex.forget(); SampleDex.cover = File(sampleManga(9, app.art).thumbnail_url!!.removePrefix("file://")) }

    private fun Window.grow() {
        val view = activity.window.decorView
        val x = view.width / 2f
        fling(Offset(x, view.height * 0.62f), Offset(x, view.height * 0.42f))
    }

    @Test
    fun `the card on its way to the page`() {
        assumeTrue(System.getProperty("polish.render").let { it != null && it != "ideas" })
        val out = File(System.getProperty("polish.out"))
        listOf(Room.Phone, Room.PhoneButtons, Room.Tablet).forEach { room ->
            listOf(Look.Light, Look.Dark).forEach { look ->
                Window.configure(look, room)
                cover()
                val name = "${room.folder}-${look.suffix}"
                card(link("title/$NewDexId"), "24 chapters").run {
                    settleImages()
                    settle(40)
                    check(tapStart(NewTitle, settles = false))
                    strip(File(out, "frames/grow-$name.png"), 9, every = 2, scale = if (room != Room.Tablet) 0.45f else 0.3f)
                    close()
                }
                if (look == Look.Light) card(link("title/$DexId"), "97 of 112 read").run {
                    settleImages()
                    settle(40)
                    val view = activity.window.decorView
                    val from = Offset(view.width / 2f, view.height * 0.6f)
                    touch(android.view.MotionEvent.ACTION_DOWN, listOf(from))
                    // The first four with the finger down, the others after the throw.
                    val pull = { n: Int ->
                        val at = from + Offset(0f, minOf(n + 1, 4) * 45 * density)
                        if (n < 4) touch(android.view.MotionEvent.ACTION_MOVE, listOf(at), settles = false)
                        if (n == 4) touch(android.view.MotionEvent.ACTION_UP, listOf(at), settles = false)
                    }
                    strip(File(out, "frames/close-$name.png"), 8, every = 2, scale = if (room != Room.Tablet) 0.45f else 0.3f, before = pull)
                    close()
                }
            }
        }
    }

    private companion object {
        const val Bare = "0a1b2c3d-1111-4a4a-8b8b-000000000020"
        const val Long = "0a1b2c3d-1111-4a4a-8b8b-000000000030"
    }
}
