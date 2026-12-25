package dev.errnolink.tsuzuki.polish

import android.view.View
import android.view.ViewGroup
import coil3.EventListener
import coil3.SingletonImageLoader
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.request.ImageRequest
import coil3.request.Options
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * What the main thread has to do in the first frames of three moves in the reader: opening Settings, opening the
 * chapter list of a long series, and changing between pages and a strip. Runs only with -Ppolish.render=bench and
 * checks nothing. With -Ppolish.looks=parts it also looks at what the main thread is busy with, which makes every frame
 * longer: take the times from a run without. The times are a computer's: compare them with each other, a phone's frames are not in them.
 */
class RenderReaderMovesTest : RenderScenes() {
    private val preferences get() = Injekt.get<ReaderPreferences>()
    private val Window.reader get() = activity as ReaderActivity

    @Before
    fun asked() = assumeTrue(System.getProperty("polish.render") == "bench")

    private fun say(what: String) = println("NOTE MOVES $what")

    private val decodes = AtomicInteger()
    private val viewers = AtomicInteger()

    /** Looks at the main thread every millisecond of a move and counts what it finds there, callers included. */
    private inner class Watch(private val main: Thread) {
        val seen = ConcurrentHashMap<String, AtomicInteger>()
        val looks = AtomicInteger()

        /** For the longest frames only: which phase the main thread was in and what it was busy with. */
        val parts = ConcurrentHashMap<Triple<Boolean, Int, String>, AtomicInteger>()
        val owners = ConcurrentHashMap<Pair<Boolean, String>, AtomicInteger>()
        @Volatile var round = 0
        @Volatile var frame = 0
        @Volatile private var on = false

        /** That frame was one of waiting; the one that counts is still to come. */
        fun forget(at: Int) {
            parts.keys.filter { it.first == (round == 0) && it.second == at }.forEach(parts::remove)
            waits.clear()
        }

        /** What stands in no phase of Compose, for the frame that counts. */
        val waits = ConcurrentHashMap<String, AtomicInteger>()
        val outside = ConcurrentHashMap<Pair<Boolean, String>, AtomicInteger>()
        fun keep() { waits.forEach { (name, count) -> outside.getOrPut((round == 0) to name) { AtomicInteger() }.addAndGet(count.get()) }; waits.clear() }

        private fun sort(stack: Array<StackTraceElement>) {
            val at = frame
            if (at > EarlyFrames) return
            val first = round == 0
            val phase = stack.firstNotNullOfOrNull { e -> Phases.firstOrNull { (_, marks) -> marks.any { it in "${e.className}.${e.methodName}" } }?.first } ?: "other"
            val busy = if (stack.any { e -> Loading.any(e.className::startsWith) }) {
                "loading classes"
            } else {
                stack.firstNotNullOfOrNull { e -> Busy.firstOrNull { (_, marks) -> marks.any(e.className::contains) }?.first } ?: "the rest"
            }
            if (phase == "other" && at in 1..2) stack.map { it.className.substringAfterLast('.') + "." + it.methodName }.distinct().forEach { waits.getOrPut(it) { AtomicInteger() }.incrementAndGet() }
            parts.getOrPut(Triple(first, at, "$phase / $busy")) { AtomicInteger() }.incrementAndGet()
            if (busy != "loading classes") stack.asSequence().filter { "errnolink" in it.className && "polish" !in it.className }
                .map { it.className.substringAfterLast('.') + "." + it.methodName }.distinct()
                .forEach { owners.getOrPut(first to it) { AtomicInteger() }.incrementAndGet() }
        }

        init {
            thread(isDaemon = true) {
                while (true) {
                    if (on) {
                        // Without what started the test, whose class loader is below every stack.
                        val stack = main.stackTrace.let { all -> all.copyOf(all.indexOfFirst { "RenderReaderMovesTest" in it.className }.coerceAtLeast(0)).requireNoNulls() }
                        if (on && stack.isNotEmpty()) {
                            looks.incrementAndGet()
                            sort(stack)
                            stack.asSequence().filter { Ours.any(it.className::startsWith) && "polish" !in it.className }
                                .map { it.className.substringAfterLast('.') + "." + it.methodName }.distinct()
                                .forEach { seen.getOrPut(it) { AtomicInteger() }.incrementAndGet() }
                        }
                    }
                    Thread.sleep(1)
                }
            }
        }

        fun <T> during(what: () -> T): T { on = Looks; try { return what() } finally { on = false } }
    }

    private class Move(val name: String, val watch: Watch) {
        val rounds = mutableListOf<List<Pair<Double, Double>>>()
        val counts = mutableListOf<Pair<Int, Int>>()
    }

    /** With [newViewer] the frames count from the one that brings it: the choice before it is saved in the background. */
    private fun Window.measure(move: Move, newViewer: Boolean = false, start: () -> Unit) {
        decodes.set(0); viewers.set(0)
        val frames = mutableListOf<Pair<Double, Double>>()
        move.watch.round = move.rounds.size
        move.watch.frame = 0
        move.watch.during {
            val before = System.nanoTime()
            start()
            frames += (System.nanoTime() - before) / 1e6 to 0.0
            var waited = 0
            while (frames.size <= Frames) {
                move.watch.frame = frames.size
                val from = System.nanoTime()
                var mid = from
                frame { mid = System.nanoTime() }
                if (newViewer && viewers.get() == 0) {
                    check(waited++ < 1000) { "No new viewer" }
                    move.watch.forget(frames.size)
                    Thread.sleep(2)
                    continue
                }
                frames += (mid - from) / 1e6 to (System.nanoTime() - mid) / 1e6
            }
        }
        move.watch.keep()
        settleImages()
        move.rounds += frames
        move.counts += viewers.get() to decodes.get()
    }

    /** The frames after the controls came to rest, in which the sheets may be put together. */
    private fun Window.rest(name: String) {
        val frames = List(60) { val from = System.nanoTime(); frame(); (System.nanoTime() - from) / 1e6 }
        say("  $name, 60 frames at rest: longest ${frames.sortedDescending().take(6).joinToString("  ") { "%.1f".format(it) }}, all of them %.0f ms".format(frames.sum()))
    }

    private fun report(move: Move) {
        fun line(rounds: List<List<Pair<Double, Double>>>) = rounds.first().indices.joinToString("  ") { frame ->
            val at = rounds.map { it[frame] }.sortedBy { it.first + it.second }[rounds.size / 2]
            "%.1f+%.1f".format(at.first, at.second)
        }
        say("${move.name}: viewers made and pictures decoded per round ${move.counts}")
        say("  first round, ms per frame (composing + laying out and drawing), the call itself first: ${line(move.rounds.take(1))}")
        say("  middle of the last ${Rounds - Warm} rounds: ${line(move.rounds.drop(Warm))}")
        if (!Looks) return
        for (first in listOf(true, false)) {
            val rounds = if (first) 1 else move.rounds.size - 1
            for (frame in 0..EarlyFrames) {
                val here = move.watch.parts.filterKeys { it.first == first && it.second == frame }.entries.sortedByDescending { it.value.get() }
                val all = here.sumOf { it.value.get() }
                if (all < 4 * rounds) continue
                val ms = (if (first) move.rounds.take(1) else move.rounds.drop(1)).map { it[frame].first + it[frame].second }.average()
                say("  ${if (first) "first round" else "later rounds"}, frame $frame, %.0f ms: ".format(ms) + here.take(14).joinToString("  ") { "${it.key.third} %.1f".format(it.value.get() * ms / all) })
            }
            say("  ${if (first) "first round" else "later rounds"}, looks with this in the stack, loading of classes left out, per round:")
            move.watch.owners.filterKeys { it.first == first }.entries.sortedByDescending { it.value.get() }.take(30).forEach { say("    %5.1f  %s".format(it.value.get() / rounds.toDouble(), it.key.second)) }
        }
        for (first in listOf(true, false)) {
            val rounds = if (first) 1 else move.rounds.size - 1
            say("  ${if (first) "first round" else "later rounds"}, outside Compose, looks per round in frames 1 and 2:")
            move.watch.outside.filterKeys { it.first == first }.entries.sortedByDescending { it.value.get() }.take(60).forEach { say("    %5.1f  %s".format(it.value.get() / rounds.toDouble(), it.key.second)) }
        }
        move.watch.seen.entries.sortedByDescending { it.value.get() }.take(45).forEach { (name, count) ->
            say("    %5.1f %%  %s".format(count.get() * 100.0 / move.watch.looks.get(), name))
        }
    }

    /** One method, because Compose keeps the main dispatcher of the first app a test process starts. */
    @Test
    fun moves() {
        SingletonImageLoader.setUnsafe(
            SingletonImageLoader.get(app).newBuilder().eventListenerFactory(object : EventListener.Factory {
                override fun create(request: ImageRequest) = object : EventListener() {
                    override fun decodeEnd(request: ImageRequest, decoder: Decoder, options: Options, result: DecodeResult?) { decodes.incrementAndGet() }
                }
            }).build(),
        )
        sql(
            """WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 900)
            INSERT INTO chapters(manga_id, url, name, scanlator, read, bookmark, last_page_read, chapter_number, source_order, date_fetch, date_upload)
            SELECT 2, 'many' || i, 'Chapter ' || (500 + i), NULL, 0, 0, 0, 500 + i, 500 + i, 3, 3 FROM n""",
            "chapters",
        )
        Window.configure(Look.Dark)
        preferences.defaultReadingMode().set(ReadingMode.RIGHT_TO_LEFT.flagValue)
        val window = reader(2, 98, menus = false)
        window.settleImages()
        window.reader.viewModel.showMenus(true)
        window.rest("The controls come, first time")
        window.settleImages()
        val container = window.reader.binding.readerContainer
        container.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View?, child: View?) { viewers.incrementAndGet() }
            override fun onChildViewRemoved(parent: View?, child: View?) = Unit
        })
        val model = window.reader.viewModel
        val main = Thread.currentThread()
        say("${model.getChapters().size} chapters in the list")
        val settings = Move("Settings opens", Watch(main))
        val strip = Move("pages to strip, this series, Settings open", Watch(main))
        val chapters = Move("chapter list opens", Watch(main))
        repeat(Rounds) {
            window.measure(settings) { model.openSettingsDialog() }
            window.measure(strip, newViewer = true) { model.setMangaReadingMode(ReadingMode.WEBTOON) }
            model.setMangaReadingMode(ReadingMode.DEFAULT)
            window.settleImages()
            model.closeDialog()
            window.settle(20)
            window.measure(chapters) { model.openChapterListDialog() }
            model.closeDialog()
            window.settle(20)
        }
        repeat(3) {
            model.showMenus(false)
            window.settle(30)
            model.showMenus(true)
            window.rest("The controls come, warm")
        }
        listOf(settings, chapters, strip).forEach(::report)
        window.close()
        preferences.defaultReadingMode().delete()
    }

    private companion object {
        const val Rounds = 8
        const val Warm = 3
        const val Frames = 14
        const val EarlyFrames = 3
        val Looks = System.getProperty("polish.looks") == "parts"

        /** Found from the innermost call outwards. */
        val Phases = listOf(
            "drawing" to listOf("ViewLayer.draw", "GraphicsLayer.record", "GraphicsLayerOwnerLayer.drawLayer", "NodeCoordinator.draw", "LayoutNodeDrawScope"),
            "effects" to listOf("RememberEventDispatcher.dispatch", "SideEffect", "LaunchedEffectImpl"),
            "applying" to listOf("CompositionImpl.applyChanges", "CompositionImpl.applyLateChanges"),
            "composing" to listOf("ComposerImpl.doCompose", "GapComposer.doCompose", "LinkComposer.doCompose", ".recompose", "composeContent", "composeInitial"),
            "layout" to listOf("MeasureAndLayoutDelegate", "NodeCoordinator.measure", "LayoutNode.remeasure"),
        )
        val Loading = listOf("java.lang.ClassLoader", "jdk.internal.loader", "org.robolectric.internal.bytecode", "org.robolectric.internal.AndroidSandbox", "java.lang.invoke.MethodHandleNatives", "org.objectweb.asm")
        val Busy = listOf(
            "text" to listOf("androidx.compose.ui.text", "android.text.", "android.graphics.Typeface", "android.graphics.fonts", "androidx.core.graphics.Typeface", "android.graphics.text"),
            "words" to listOf("android.content.res", "dev.icerock.moko"),
            "icons" to listOf("graphics.vector", "MaterialSymbols", "TsuzukiIcons"),
            "glass" to listOf("RuntimeShader", "RenderEffect", "com.kyant", "designsystem.Glass", "designsystem.Liquid"),
            "settings" to listOf("SharedPreferences", "AndroidPreference"),
            "dates" to listOf("java.time", "java.text"),
            "pictures" to listOf("coil3.", "android.graphics.Bitmap"),
        )
        val Ours = listOf("dev.errnolink", "eu.kanade", "tachiyomi.", "exh.", "coil3.", "com.kyant", "dev.chrisbanes", "java.time.format", "androidx.compose.runtime.Recomposer", "androidx.compose.ui.node.MeasureAndLayoutDelegate", "androidx.compose.foundation.lazy", "androidx.compose.foundation.text", "androidx.compose.ui.text", "kotlinx.coroutines.BlockingCoroutine")
    }
}
