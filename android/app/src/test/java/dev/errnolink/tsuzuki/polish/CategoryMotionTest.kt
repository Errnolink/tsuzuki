package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import kotlin.math.abs

/** The names of the library's title, looked at every 16 ms while they move. */
class CategoryMotionTest : RenderScenes() {

    private val categories = setOf("Reading", "Plan to read", "Finished", "Weekend", "Someday", "Webtoons")

    /** [covers] is where the pages of covers are, in pages. */
    private class Frame(val names: List<Word>, val covers: Float) {
        fun name(text: String) = names.firstOrNull { it.text == text && it.alpha > Readable }
    }

    private fun Window.look(): Frame {
        val width = activity.window.decorView.width
        val pages = nodes().first { node ->
            node.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange) != null && node.boundsInWindow.height > 400 * density
        }.config[SemanticsProperties.HorizontalScrollAxisRange]
        return Frame(words { it in categories }.filter { it.bottom < 130 * density && it.right > 0 && it.left < width }, pages.value() / width)
    }

    private fun Window.watch(frames: Int): List<Frame> = List(frames) { frame(); look() }

    private fun Window.click(name: String) {
        val node = nodes().first { node -> node.label().any { it.startsWith(name) } && node.boundsInWindow.bottom < 130 * density }
        generateSequence(node) { it.parent }.first { it.config.getOrNull(SemanticsActions.OnClick) != null }
            .config[SemanticsActions.OnClick].action!!.invoke()
    }

    private val problems = mutableListOf<String>()

    /** [ends] is the time the whole movement may take; null where it was cut short. */
    private fun Window.check(what: String, frames: List<Frame>, ends: IntRange? = 300..420) {
        frames.forEachIndexed { at, frame ->
            val readable = frame.names.filter { it.alpha > Readable }
            readable.forEachIndexed { i, a ->
                readable.drop(i + 1).forEach { b ->
                    val shared = minOf(a.right, b.right) - maxOf(a.left, b.left)
                    if (shared > 1f) problems += "$what, ${(at + 1) * 16} ms: ${a.text} (%.2f) and ${b.text} (%.2f) share ${(shared / density).toInt()} dp".format(a.alpha, b.alpha)
                }
            }
        }
        frames.zipWithNext().forEachIndexed { at, (one, two) ->
            for (text in categories) {
                val a = one.name(text) ?: continue
                val b = two.name(text) ?: continue
                val far = maxOf(abs(a.left - b.left), abs(a.right - b.right)) / density
                // The fastest frame of 400 dp in 350 ms on the curve is 60 dp.
                if (far > 72f) problems += "$what, ${(at + 2) * 16} ms: $text jumps ${far.toInt()} dp"
            }
        }
        if (ends != null) {
            fun Frame.same(other: Frame) = names.filter { it.alpha > 0.01f } == other.names.filter { it.alpha > 0.01f } && covers == other.covers
            val last = (frames.zipWithNext().indexOfLast { (a, b) -> !a.same(b) } + 2) * 16
            println("NOTE $what: over after $last ms")
            if (last !in ends) problems += "$what is over after $last ms"
        }
    }

    /** The covers and the picked name are equally far on their way. */
    private fun together(what: String, frames: List<Frame>, name: String) {
        val path = frames.mapNotNull { it.name(name)?.let { word -> word to it.covers } }
        val (start, end) = path.first().first.left to path.last().first.left
        val (from, to) = path[2].second to path.last().second
        path.drop(2).forEachIndexed { at, (word, covers) ->
            val apart = abs((word.left - start) / (end - start) - (covers - from) / (to - from))
            if (apart > 0.16f) problems += "$what, ${(at + 3) * 16} ms: name and covers are $apart apart"
        }
    }

    private fun run(look: Look, rtl: Boolean = false) {
        val at = look.suffix + if (rtl) " rtl" else ""
        Window.configure(look)
        if (rtl) RuntimeEnvironment.setQualifiers("+ldrtl")
        val window = Window.home()
        try {
            window.settleImages()
            window.moves(at, rtl)
        } finally {
            window.close()
        }
    }

    private fun Window.moves(at: String, rtl: Boolean) {
        val window = this
        window.click("Reading")
        val opening = window.watch(30)
        window.check("$at open", opening)
        window.click("Reading")
        // The names are gone before the bracket is back, and nothing else moves.
        window.check("$at close", window.watch(30), ends = 100..420)
        assertEquals("$at: closing leaves only the name", listOf("Reading"), window.look().names.map { it.text })

        window.click("Reading"); window.settle(12)
        window.click("Plan to read")
        window.watch(34).let { window.check("$at neighbour", it); together("$at neighbour", it, "Plan to read") }
        assertEquals(listOf("Plan to read"), window.look().names.map { it.text })

        window.click("Plan to read"); window.settle(12)
        val row = window.look().names.first { it.text == "Finished" }
        val finger = Offset(row.left + 8f, row.bottom - 8f)
        val way = 230 * window.density * if (rtl) -1 else 1
        window.drag(finger, finger.copy(x = finger.x - way), steps = 6); window.settle(12)
        val target = window.look().names.filter { it.text != "Plan to read" && it.text != "Finished" }.last().text
        window.click(target)
        window.watch(34).let { window.check("$at far", it); together("$at far", it, target) }
        assertEquals(listOf(target), window.look().names.map { it.text })

        // The title is tapped again while the name is on its way, early and late.
        for (after in listOf(3, 8, 13)) {
            val here = window.look().names.single().text
            window.click(here); window.settle(12)
            val next = window.look().names.sortedBy { if (rtl) -it.left else it.left }[1].text
            window.click(next)
            val picked = window.watch(after)
            window.click(next)
            window.check("$at reopened after ${after * 16}", picked + window.watch(40), ends = null)
            if (window.look().names.count { it.alpha > 0.9f } < 2) problems += "$at: a tap after ${after * 16} ms does not open the names again"
            else { window.click(next); window.settle(12) }
            if (window.look().names.map { it.text } != listOf(next)) problems += "$at: $next is not alone in the end"
        }

        // A finger on the covers stops the pick.
        window.click(window.look().names.single().text); window.settle(12)
        window.click(window.look().names.sortedBy { if (rtl) -it.left else it.left }[1].text)
        val picked = window.watch(9)
        val page = window.activity.window.decorView
        val covers = Offset(page.width / 2f, page.height * 0.6f)
        window.touch(android.view.MotionEvent.ACTION_DOWN, listOf(covers))
        val held = (1..4).flatMap { window.touch(android.view.MotionEvent.ACTION_MOVE, listOf(covers.copy(x = covers.x + it * 14f * window.density))); window.watch(1) }
        window.touch(android.view.MotionEvent.ACTION_UP, listOf(covers.copy(x = covers.x + 56f * window.density)))
        window.check("$at swiped", picked, ends = null)
        window.check("$at swiped after", held + window.watch(40), ends = null)
        window.settle(12)
        assertEquals(1, window.look().names.size)
    }

    /** One method, because Compose keeps the main dispatcher of the first app a test process starts. */
    @Test
    fun `no two names share a place, none jumps, and it is over in time`() {
        listOf("Weekend", "Someday", "Webtoons").forEachIndexed { index, name ->
            sql("INSERT INTO categories(name, sort, flags, hidden, manga_order) VALUES ('$name', ${index + 3}, 0, 0, '')", "categories")
            sql("INSERT INTO mangas_categories(manga_id, category_id) SELECT ${index * 3 + 1}, _id FROM categories WHERE name = '$name'", "mangas_categories")
        }
        try {
            run(Look.Light)
            run(Look.Light, rtl = true)
            run(Look.LargestText)
        } finally {
            sql("DELETE FROM mangas_categories WHERE category_id IN (SELECT _id FROM categories WHERE sort > 2)", "mangas_categories")
            sql("DELETE FROM categories WHERE sort > 2", "categories")
        }
        assertTrue(problems.joinToString("\n", prefix = "${problems.size} problems\n"), problems.isEmpty())
    }

    private companion object {
        const val Readable = 0.15f
    }
}
