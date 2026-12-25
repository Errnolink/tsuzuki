package dev.errnolink.tsuzuki.polish

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.setting.ReaderBottomButton
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import org.junit.Assume.assumeTrue
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File

/**
 * The controls of the real reader, to compare one version of the code with another pixel by pixel. Beside
 * each picture lies what a screen reader and a finger find on it: names, places, what can be pressed. Runs only with
 * -Ppolish.render=bars.
 */
class RenderReaderBarsStageTest : RenderScenes() {
    private val preferences get() = Injekt.get<ReaderPreferences>()
    private val kind = "stage"
    private val Window.model get() = (activity as ReaderActivity).viewModel
    private val failures = mutableListOf<String>()

    /** The clock of the status line is the computer's, so it is painted over. */
    private val clock = Regex("""\d{1,2}:\d{2}.*""")

    private fun Window.keep(name: String) {
        settleImages()
        val picture = withoutClock()
        val file = File(System.getProperty("polish.out"), "$kind/$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
        picture.recycle()
        file.resolveSibling("${file.nameWithoutExtension}.txt").writeText(
            nodes().mapNotNull { node ->
                val config = node.config
                val said = node.label().map { if (clock.matches(it)) "clock" else it }
                val press = config.getOrNull(SemanticsActions.OnClick)
                val slider = config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)
                if (said.isEmpty() && press == null && slider == null) return@mapNotNull null
                val at = node.boundsInWindow
                val off = if (config.getOrNull(SemanticsProperties.Disabled) != null) " off" else ""
                "$said ${config.getOrNull(SemanticsProperties.StateDescription).orEmpty()} press=${press != null}/${press?.label}$off $slider " +
                    if (said == listOf("clock")) "" else "${at.left},${at.top},${at.right},${at.bottom}"
            }.joinToString("\n", postfix = "\n"),
        )
    }

    private fun scene(name: String, look: Look, room: Room, mode: ReadingMode, chapter: Int = 98, prepare: () -> Unit = {}, act: Window.(String) -> Unit = { keep(it) }) {
        val id = "${room.folder}/${mode.name.lowercase()}-$name-${look.suffix}"
        val started = System.currentTimeMillis()
        try {
            Window.configure(look, room)
            preferences.defaultReadingMode().set(mode.flagValue)
            preferences.readerBottomButtons().set(ReaderBottomButton.entries.map { it.value }.toSet())
            sql("UPDATE chapters SET last_page_read = 5, read = 0 WHERE manga_id = 2 AND chapter_number = $chapter", "chapters")
            prepare()
            reader(2, chapter).apply { settleImages(); act(id); close() }
            println("NOTE $kind/$id ${System.currentTimeMillis() - started} ms")
        } catch (e: Throwable) {
            failures += "$kind/$id: $e"
            println("NOTE $kind/$id failed: ${e.stackTraceToString().lines().take(14).joinToString(" | ")}")
        } finally {
            Window.closeAll()
            with(preferences) { listOf(forceHorizontalSeekbar(), landscapeVerticalSeekbar(), leftVerticalSeekbar()).forEach { it.delete() } }
        }
    }

    private fun Window.show(controls: Boolean) { model.showMenus(controls); settle(30) }
    private fun Window.need(label: String) { check(tap(label)) { "no $label" }; settle(40) }

    private fun Window.withoutClock(): Bitmap = shot().also { picture ->
        val canvas = Canvas(picture)
        nodes().filter { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { clock.matches(it.text) } }.forEach {
            val at = it.boundsInWindow
            canvas.drawRect(at.left - 2, at.top - 2, at.right + 2, at.bottom + 2, Paint().apply { color = Color.MAGENTA })
        }
    }

    /** Twelve pictures of one move, every second frame, and the words on screen with their opacity in each. */
    private fun Window.move(name: String, pictures: Boolean = true, start: () -> Unit) {
        val file = File(System.getProperty("polish.out"), "$kind/$name.png").apply { parentFile!!.mkdirs() }
        val said = StringBuilder()
        start()
        repeat(12) { step ->
            // A frame that is not drawn leaves out layers of the next one.
            frame()
            shot().recycle()
            frame()
            val picture = withoutClock()
            if (pictures) file.resolveSibling("${file.nameWithoutExtension}-%02d.png".format(step)).outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
            picture.recycle()
            words { true }.filterNot { clock.matches(it.text) }.forEach { said.append("$step ${it.text} ${it.left} ${it.right} ${it.bottom} ${it.alpha}\n") }
        }
        file.resolveSibling("${file.nameWithoutExtension}.txt").writeText(said.toString())
    }

    private fun Window.slider(to: Float) = nodes().first { node -> node.config.getOrNull(SemanticsActions.SetProgress) != null && node.label().any { it == "Page" } }
        .config[SemanticsActions.SetProgress].action?.invoke(to).also { settle(4) }

    private fun Window.holdSlider() {
        val at = bounds("Page")
        val upright = at.height > at.width
        fun place(share: Float) = if (upright) Offset(at.center.x, at.top + at.height * share) else Offset(at.left + at.width * share, at.center.y)
        drag(place(0.3f), place(0.7f), lift = false)
        settle(20)
    }

    @Test
    fun everyBar() {
        assumeTrue("Runs only with -Ppolish.render=bars", System.getProperty("polish.render") == "bars")
        val both = listOf(ReadingMode.RIGHT_TO_LEFT, ReadingMode.WEBTOON)
        val rooms = System.getProperty("polish.sizes")?.split(',')?.map { name -> Room.entries.first { it.folder == name } }
            ?: listOf(Room.Phone, Room.Landscape, Room.Tablet, Room.TabletLandscape)
        for (room in rooms) for (mode in both) for (look in listOf(Look.Light, Look.Dark, Look.LargestText)) {
            scene("open", look, room, mode) { id -> keep(id); show(false); keep(id.replace("-open-", "-reading-")) }
        }
        if (Room.Landscape in rooms) {
            scene("side", Look.Light, Room.Landscape, ReadingMode.WEBTOON, prepare = { preferences.landscapeVerticalSeekbar().set(true) })
            scene("left", Look.Light, Room.Landscape, ReadingMode.WEBTOON, prepare = { preferences.landscapeVerticalSeekbar().set(true); preferences.leftVerticalSeekbar().set(true) })
        }
        if (Room.Phone !in rooms) return check(failures.isEmpty()) { failures.joinToString("\n") }
        for (mode in listOf(ReadingMode.LEFT_TO_RIGHT, ReadingMode.VERTICAL, ReadingMode.CONTINUOUS_VERTICAL)) scene("open", Look.Dark, Room.Phone, mode)
        scene("left", Look.Light, Room.Phone, ReadingMode.WEBTOON, prepare = { preferences.leftVerticalSeekbar().set(true) })
        scene("bottom", Look.Light, Room.Phone, ReadingMode.WEBTOON, prepare = { preferences.forceHorizontalSeekbar().set(true) })
        scene("first", Look.Light, Room.Phone, ReadingMode.LEFT_TO_RIGHT, chapter = 1)
        for (mode in both) {
            fun phone(name: String, act: Window.(String) -> Unit) = scene(name, Look.Dark, Room.Phone, mode, act = act)
            phone("more") { need("More"); keep(it) }
            phone("overview") { tool("Overview"); keep(it) }
            phone("lighting") { tool("Lighting"); keep(it) }
            phone("capture") { tool("Capture"); keep(it) }
            phone("tools") { model.showEhUtils(true); settle(40); keep(it) }
            phone("held") { holdSlider(); keep(it) }
            phone("return") { slider(18f); keep(it) }
            phone("arriving") { show(false); move(it) { model.showMenus(true) } }
            phone("leaving") { move(it) { model.showMenus(false) } }
            // The pages it jumps to are decoded in the computer's time, so only the words are compared.
            phone("landing") { move(it, pictures = false) { nodes().first { node -> node.config.getOrNull(SemanticsActions.SetProgress) != null }.config[SemanticsActions.SetProgress].action?.invoke(18f) } }
        }
        check(failures.isEmpty()) { failures.joinToString("\n") }
    }

    private fun Window.tool(label: String) { need("More"); need(label) }
}
