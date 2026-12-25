package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.setting.SettingsScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer

/**
 * Films of 60 frames a second of what moves on the calm scale (M3Motion.Calm): there, back, and turned half way.
 * -Ppolish.only picks some of them by name, -Ppolish.sizes and -Ppolish.looks the windows.
 */
class RenderCalmMotionTest : RenderScenes() {
    private var encoder: Process? = null

    @After
    fun reset() {
        encoder?.destroy()
        Window.closeAll()
    }

    private class Take(val name: String, val open: () -> Window, val act: Window.(film: (Int) -> Unit) -> Unit)

    private fun go(tab: HomeScreen.Tab) { CoroutineScope(Dispatchers.Main).launch { HomeScreen.openTab(tab) } }
    private fun Window.back() = (activity as androidx.activity.ComponentActivity).onBackPressedDispatcher.onBackPressed()

    private val takes = listOf(
        Take("tabs", { feedDays(); tab(HomeScreen.Tab.Updates) }) { film ->
            go(HomeScreen.Tab.Browse()); film(40)
            go(HomeScreen.Tab.Updates); film(9)
            go(HomeScreen.Tab.Browse()); film(40)
        },
        Take("header", { tab(HomeScreen.Tab.Library()).apply { settleImages(); holdFirstCover() } }) { film ->
            check(tap("Select", settles = false)); film(40)
        },
        // About this title: a sheet on a phone, the panel in the middle of a tablet.
        Take("sheet", { screen(MangaScreen(2)) }) { film ->
            val synopsis = nodes().first { node -> node.label().any { it.startsWith("Maps in the Archive") } }
            generateSequence(synopsis) { it.parent }.first { it.config.getOrNull(SemanticsActions.OnClick) != null }
                .config[SemanticsActions.OnClick].action!!.invoke()
            film(56)
            check(tapStart("Close", settles = false)); film(44)
        },
        Take("search", { Window.home() }) { film ->
            check(tapStart("Search", settles = false)); film(44)
            back(); film(44)
        },
        Take("page", { Window.home() }) { film ->
            navigator().push(SettingsScreen()); film(50)
            navigator().pop(); film(44)
            navigator().push(SettingsScreen()); film(11)
            navigator().pop(); film(40)
        },
        Take("day", { feedDays(); tab(HomeScreen.Tab.Updates) }) { film ->
            check(tap(SampleTitles[0].title, settles = false)); film(44)
            check(tap(SampleTitles[1].title, settles = false)); film(34)
            tapCover(SampleTitles[1].title, settles = false); film(40)
        },
    )

    private fun Window.holdFirstCover() {
        val at = pictures().filter { it.top > 100 * density }.minBy { it.top + it.left }.center
        touch(android.view.MotionEvent.ACTION_DOWN, listOf(at))
        // The wait for a long press runs on the real clock.
        Thread.sleep(600)
        settle(6)
        touch(android.view.MotionEvent.ACTION_UP, listOf(at))
        settle(30)
    }

    @Test
    fun films() {
        assumeTrue(System.getProperty("polish.render").let { it != null && it != "ideas" })
        val only = System.getProperty("polish.only")?.split(',')
        val looks = System.getProperty("polish.looks")?.split(',')
        val rooms = System.getProperty("polish.sizes")?.split(',')?.map { name -> Room.entries.first { it.folder == name } } ?: listOf(Room.Phone)
        val out = File(System.getProperty("polish.out")).apply { mkdirs() }
        val failed = mutableListOf<String>()
        for (room in rooms) for (take in takes) if (only == null || take.name in only) {
            for (look in listOf(Look.Light, Look.Dark, Look.LargestText)) if (looks == null || look.suffix in looks) {
                val id = "${take.name}-${room.folder}-${look.suffix}"
                runCatching { shoot(take, room, look, File(out, "$id.mp4")) }.onFailure { failed += "$id: $it" }
                encoder = null
                Window.closeAll()
            }
        }
        check(failed.isEmpty()) { failed.joinToString("\n") }
    }

    private fun shoot(take: Take, room: Room, look: Look, file: File) {
        Window.configure(look, room)
        val window = take.open()
        window.settleImages()
        val view = window.activity.window.decorView
        val film = ProcessBuilder(
            "ffmpeg", "-y", "-loglevel", "error", "-f", "rawvideo", "-pix_fmt", "rgba", "-s", "${view.width}x${view.height}", "-r", "60", "-i", "-",
            "-vf", "scale=iw/2:ih/2", "-c:v", "libx264", "-preset", "veryfast", "-crf", "18", "-pix_fmt", "yuv420p", "-movflags", "+faststart", file.path,
        ).redirectErrorStream(true).redirectOutput(File(file.path + ".log")).start().also { encoder = it }
        val buffer = ByteBuffer.allocate(view.width * view.height * 4)
        fun frames(count: Int) = repeat(count) {
            val shot = window.shot()
            buffer.rewind()
            shot.copyPixelsToBuffer(buffer)
            shot.recycle()
            film.outputStream.write(buffer.array())
            window.frame()
        }
        frames(6)
        window.(take.act)(::frames)
        frames(1)
        film.outputStream.close()
        check(film.waitFor() == 0) { File(file.path + ".log").readText() }
        File(file.path + ".log").delete()
    }
}
