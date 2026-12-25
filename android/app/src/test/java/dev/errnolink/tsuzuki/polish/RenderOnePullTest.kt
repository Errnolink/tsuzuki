package dev.errnolink.tsuzuki.polish

import eu.kanade.tachiyomi.ui.browse.extension.ExtensionsScreen
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.home.HomeScreen
import dev.errnolink.tsuzuki.ui.browse.AddSourcesScreen
import eu.kanade.tachiyomi.data.LibraryUpdateStatus
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import mihon.feature.upcoming.UpcomingScreen
import org.junit.Assume.assumeTrue
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The pull on every page besides Library and Feed, in pictures and as rows of frames beside the Library's. */
class RenderOnePullTest : RenderScenes() {
    private val looks = listOf(Look.Light, Look.Dark, Look.LargestText)

    private fun undo() {
        SampleSource.held?.complete(Unit)
        SampleSource.held = null
        mode(SourceMode.Ready)
        forgetStores()
        LedUpdate.forget(app)
    }

    private fun Window.film() = Film(this, null)
    private val Window.middle get() = activity.window.decorView.width / 2 / density

    private fun Window.pulled(by: Float) = apply { film().apply { down(middle, 200f); move(by, 24); rest(30) } }

    private fun Window.loading() = apply {
        SampleSource.held = CompletableDeferred()
        film().apply { down(middle, 200f); move(180f, 24); up(); wait(60) }
    }

    private fun Window.failed() = apply {
        mode(SourceMode.Failing)
        deafStore()
        film().apply { down(middle, 200f); move(180f, 24); up(); wait(30) }
        await("the failure") { nodes().any { node -> node.label().any { it.startsWith("Could not load") } } }
        settle(25)
    }

    private fun browse() = tab(HomeScreen.Tab.Browse()).apply { settleImages() }
    private fun source() = screen(BrowseSourceScreen(app.sources[1].id, "eu.kanade.domain.source.interactor.POPULAR")).apply { settleImages() }
    private fun store() = screen(AddSourcesScreen()).apply { offerExtensions(60); settle(20) }
    private fun extensions() = screen(ExtensionsScreen()).apply { offerExtensions(60); settle(20) }
    private fun calendar(): Window {
        expectReleases()
        return screen(UpcomingScreen()).apply { settleImages() }
    }

    private fun scene(name: String, open: () -> Window) = Scene(name, looks, waitForImages = false, undo = ::undo, open = open)

    @Test fun stills() = render(listOf(
        scene("library-pull") { tab(HomeScreen.Tab.Library()).apply { settleImages() }.pulled(100f) },
        scene("browse-pull") { browse().pulled(100f) },
        scene("browse-let-go") { browse().pulled(170f) },
        scene("browse-loading") { browse().loading() },
        scene("browse-failed") { browse().failed() },
        scene("source-pull") { source().pulled(100f) },
        scene("source-loading") { source().loading() },
        scene("source-failed") { source().failed() },
        scene("add-sources-pull") { store().pulled(170f) },
        scene("add-sources-failed") { store().failed() },
        scene("extensions-pull") { extensions().pulled(100f) },
        scene("extensions-failed") { extensions().failed() },
        scene("calendar-pull") { calendar().pulled(100f) },
        scene("calendar-finds") {
            calendar().apply {
                LedUpdate().apply { begin(); listOf(3L, 5L, 8L).forEach { find(it) }; count(27) }
                settle(30)
            }
        },
    ))

    /** One gesture, every 60 ms: down, over the turning point, let go, the ring, the end. */
    @Test fun rows() {
        assumeTrue(System.getProperty("polish.render").let { it != null && it != "ideas" })
        fun row(name: String, look: Look, open: () -> Window, begin: () -> Unit, end: (Window) -> Unit) {
            Window.configure(look, Room.Phone)
            try {
                val window = open()
                val finger = window.film()
                val out = File(System.getProperty("polish.out"), "rows/$name-${look.suffix}")
                window.strip(File("$out-1.png"), 14, every = 1, bottom = 420, scale = 0.35f) { nth ->
                    when (nth) {
                        0 -> { finger.down(206f, 300f); begin() }
                        in 1..6 -> finger.move(30f, 3)
                        7 -> finger.up()
                        else -> finger.wait(3)
                    }
                }
                finger.wait(40)
                window.strip(File("$out-2.png"), 14, every = 1, bottom = 420, scale = 0.35f) { nth -> if (nth == 1) end(window) else finger.wait(2) }
                window.close()
            } finally {
                Window.closeAll()
                undo()
            }
        }
        for (look in LightDark) {
            row("library", look, { tab(HomeScreen.Tab.Library()).apply { settleImages() } }, { LedUpdate().apply { begin(userStarted = false) } }) {
                runBlocking { Injekt.get<LibraryUpdateStatus>().stop() }
            }
            row("browse", look, ::browse, { SampleSource.held = CompletableDeferred() }) {
                SampleSource.held!!.complete(Unit)
            }
        }
    }
}
