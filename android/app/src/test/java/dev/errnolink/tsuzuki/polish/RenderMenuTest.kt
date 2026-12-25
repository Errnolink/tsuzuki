package dev.errnolink.tsuzuki.polish

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.PopUpButton
import dev.errnolink.tsuzuki.designsystem.PopUpItem
import dev.errnolink.tsuzuki.designsystem.PopUpRow
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.concurrent.thread

/**
 * Android's shadow code may never come back from a concave outline, and the app stands still behind it
 * (a value menu in Settings, 24 December 2026). So nothing with an elevation may have a free path as its outline.
 */
class RenderMenuTest : RenderScenes() {
    private val short = listOf("Off", "On", "Ask")
    private val long = listOf(
        "Always ask before anything is deleted", "Only on an unmetered network while charging",
        "Never", "After the fifth chapter that was read to its last page",
    )

    private val bad = sortedSetOf<String>()
    private var frames = 0
    private var shadows = 0

    private fun Window.look(where: String) {
        frame()
        frames++
        lifted().forEach { layer ->
            shadows++
            if (layer.outline is Outline.Generic) bad += where
        }
    }

    private fun Window.controls() = nodes().filter { it.config.getOrNull(SemanticsActions.OnClick) != null }

    private fun SemanticsNode.press() = config[SemanticsActions.OnClick].action!!.invoke()

    /** Opens, turns around at every stage, takes a value, frame by frame. */
    private fun Window.walk(name: String, open: () -> Unit) {
        val before = controls().map { it.id }.toSet()
        fun rows() = controls().filter { it.id !in before }
        val start = shadows
        open()
        repeat(60) { look("$name, opening") }
        assertTrue("$name opened", rows().isNotEmpty())
        assertTrue("$name keeps its shadow", shadows - start > 30)
        back()
        repeat(60) { look("$name, closing") }
        assertEquals("$name closed", emptyList<String>(), rows().flatMap { it.label() })
        for (at in listOf(4, 8, 14, 22)) {
            open()
            repeat(at) { look("$name, opening up to frame $at") }
            back()
            repeat(at / 2) { look("$name, turned to close at frame $at") }
            open()
            repeat(at) { look("$name, turned to open again") }
            back()
            repeat(60) { look("$name, closing after a turn") }
        }
        open()
        repeat(60) { look("$name, opening") }
        rows().last().press()
        repeat(60) { look("$name, closing on a new value") }
        assertEquals("$name closed on its value", emptyList<String>(), rows().flatMap { it.label() })
    }

    private fun Window.back() = (activity as ComponentActivity).onBackPressedDispatcher.onBackPressed()

    /** Value menus at the right edge, a short and a long value, at the text size of [scale]. */
    private fun values(scale: () -> Float): Window = Window.open(MainActivity::class.java, Intent(Intent.ACTION_MAIN)).apply {
        (activity as ComponentActivity).setContent {
            TsuzukiTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, scale())) {
                    Column(
                        Modifier.fillMaxSize().background(TsuzukiTheme.colors.background).padding(top = 80.dp),
                        horizontalAlignment = Alignment.End,
                    ) {
                        for ((name, values) in listOf("short" to short, "long" to long)) {
                            var picked by remember { mutableStateOf(values.first()) }
                            val items = values.map { PopUpItem(it, it) }
                            PopUpRow("Title", picked, items, { picked = it }, Modifier.testTag("$name row"))
                            var lone by remember { mutableStateOf(values.first()) }
                            PopUpButton(lone, items, { lone = it }, Modifier.padding(end = 16.dp).testTag("$name button"))
                        }
                    }
                }
            }
        }
        settle()
    }

    private fun check() {
        println("NOTE $frames frames, $shadows shadows, ${bad.size} movements with a free outline")
        assertTrue("shadows were seen", shadows > 0)
        assertEquals("Movements that cast a shadow from a free path", "", bad.joinToString("\n"))
    }

    @Test
    fun `a value menu never casts its shadow from a free path`() {
        Window.configure(Look.Light)
        val scale = mutableIntStateOf(100)
        val window = values { scale.intValue / 100f }
        for (percent in listOf(75, 100, 150)) {
            scale.intValue = percent
            window.settle(12)
            for (tag in listOf("short row", "short button", "long row", "long button")) {
                window.walk("$tag at $percent %") {
                    window.controls().first { node -> generateSequence(node) { it.parent }.any { it.config.getOrNull(SemanticsProperties.TestTag) == tag } }.press()
                }
            }
        }
        window.close()
        check()
    }

    @Test
    fun `no page and no page change casts a shadow from a free path`() {
        Window.configure(Look.Light)
        val window = settings()
        for (row in listOf("Library", "Backup & sync")) {
            assertTrue(window.tap(row, settles = false))
            repeat(50) { window.look("$row slides in") }
            if (row == "Library") {
                val option = "Default category"
                assertTrue(window.reveal(option))
                window.walk(option) { window.tap(option, settles = false) }
            }
            window.back()
            repeat(50) { window.look("$row slides out") }
        }
        window.close()
        val title = Window.home().apply { settleImages() }
        title.navigator().push(MangaScreen(2))
        repeat(60) { title.look("title page opens") }
        title.back()
        repeat(60) { title.look("title page closes") }
        title.close()
        check()
    }
}

/** Moments of opening and of closing, for the eye. In a process of its own, because drawing them can hang it. */
class RenderMenuPicturesTest : RenderScenes() {
    private fun Window.back() = (activity as ComponentActivity).onBackPressedDispatcher.onBackPressed()

    @Test
    fun pictures() {
        assumeTrue(System.getProperty("polish.render").let { it != null && it != "ideas" })
        thread(isDaemon = true) {
            Thread.sleep(240_000)
            println("NOTE the menu's drawing hangs")
            Thread.getAllStackTraces().filterKeys { "RenderThread" in it.name || "main" in it.name.lowercase() }
                .forEach { (thread, stack) -> println("NOTE ${thread.name}: ${stack.take(12).joinToString(" | ")}") }
            System.out.flush()
            Runtime.getRuntime().halt(3)
        }
        for (look in LightDark) {
            Window.configure(look)
            val window = settings("Library")
            check(window.reveal("Default category"))
            val top = ((window.bounds("Default category").top / window.density).toInt() - 200).coerceIn(0, 420)
            fun file(name: String) = File(System.getProperty("polish.out"), "menu-$name-${look.suffix}.png")
            check(window.tap("Default category", settles = false))
            window.strip(file("opens"), 10, every = 2, top = top, bottom = top + 440, scale = 1f)
            window.settle(20)
            window.back()
            window.strip(file("closes"), 10, every = 2, top = top, bottom = top + 440, scale = 1f)
            window.close()
        }
    }
}
