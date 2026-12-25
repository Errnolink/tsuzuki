package dev.errnolink.tsuzuki.widget

import android.annotation.SuppressLint
import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.graphics.luminance
import androidx.glance.unit.ColorProvider
import dev.errnolink.tsuzuki.polish.Look
import dev.errnolink.tsuzuki.polish.RenderApplication
import dev.errnolink.tsuzuki.polish.SampleTitles
import dev.errnolink.tsuzuki.polish.ShadowDisplayContext
import dev.errnolink.tsuzuki.polish.ShadowPathIterator
import dev.errnolink.tsuzuki.polish.ShadowWallpaperColours
import dev.errnolink.tsuzuki.polish.WidgetHost
import dev.errnolink.tsuzuki.polish.WidgetHost.all
import dev.errnolink.tsuzuki.polish.WidgetHost.isSeen
import dev.errnolink.tsuzuki.polish.WidgetHost.isShade
import dev.errnolink.tsuzuki.polish.WidgetHost.words
import dev.errnolink.tsuzuki.polish.Window
import dev.errnolink.tsuzuki.polish.label
import dev.errnolink.tsuzuki.polish.sql
import dev.errnolink.tsuzuki.ui.widget.NewChapterWidgetSetupActivity
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import java.io.File
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import tachiyomi.core.common.preference.AndroidPreferenceStore
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.presentation.widget.R
import tachiyomi.presentation.widget.components.LockedWidget
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The real widget over the app's own database, drawn the way a launcher draws it. */
@SuppressLint("RestrictedApi")
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = RenderApplication::class,
    shadows = [ShadowDisplayContext::class, ShadowPathIterator::class, ShadowWallpaperColours::class],
    instrumentedPackages = ["androidx.graphics.path"],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class NewChapterWidgetTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val setUpAt = System.currentTimeMillis() + 3_600_000
    private lateinit var store: NewChapterWidgetStore

    @Before
    fun setUp() {
        store = NewChapterWidgetStore(Injekt.get())
        // Everything the sample library holds was there before the widget.
        sql("UPDATE chapters SET read = 0, date_fetch = 1", "chapters")
    }

    @After
    fun reset() {
        Injekt.get<SecurityPreferences>().useAuthenticator().delete()
        Injekt.get<LibraryPreferences>().showHiddenCategories().delete()
    }

    private fun place(id: Int, vararg titles: Long, background: WidgetBackground = WidgetBackground.Opaque) =
        store.save(id, background, titles.toList(), setUpAt)

    /** As SyncChaptersWithSource does it: the first of several gets the latest time. */
    private fun arrive(mangaId: Long, vararg numbers: Int, at: Long = setUpAt) = numbers.forEach {
        sql("UPDATE chapters SET read = 0, date_fetch = ${at + it} WHERE manga_id = $mangaId AND chapter_number = $it", "chapters")
    }

    private fun read(mangaId: Long, number: Int, read: Boolean = true) =
        sql("UPDATE chapters SET read = ${if (read) 1 else 0} WHERE manga_id = $mangaId AND chapter_number = $number", "chapters")

    private fun name(mangaId: Long) = SampleTitles[mangaId.toInt() - 1].title

    private fun chapterId(mangaId: Long, number: Int) = runBlocking {
        Injekt.get<GetChaptersByMangaId>().await(mangaId).first { it.chapterNumber == number.toDouble() }.id
    }

    private fun draw(id: Int, size: DpSize = Large) = WidgetHost.draw(id, size)

    /** Glance keeps the description one view below the one that is tapped; a screen reader joins the two. */
    private fun View.said() = all().firstNotNullOf { it.contentDescription }.toString()

    /** What a screen reader says for each cover. */
    private fun View.sayings() = all().filter { it.hasOnClickListeners() }.map { it.said() }

    private fun assertDrawsNothing(view: View) {
        assertEquals(emptyList<String>(), view.words())
        view.all().forEach {
            assertNull("nothing painted", it.background)
            assertFalse("nothing to tap", it.hasOnClickListeners())
            assertFalse("no picture", it is ImageView && it.drawable != null)
        }
    }

    /** Taps every row and tells which chapter each asked the reader for. */
    private fun opened(view: View): List<Pair<Long, Long>> = view.all().filter { it.hasOnClickListeners() }.map { row ->
        assertTrue(row.performClick())
        val intent = shadowOf(app).nextStartedActivity
        assertEquals(ReaderActivity::class.java.name, intent.component!!.className)
        assertTrue("an open reader keeps its old chapter unless its task is cleared", intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)
        intent.getLongExtra("manga", -1) to intent.getLongExtra("chapter", -1)
    }

    @Test fun `none new draws nothing, and neither does a widget that was never set up`() {
        place(1, 1, 2)
        assertDrawsNothing(draw(1))
        assertDrawsNothing(draw(99))
    }

    @Test fun `one new shows the title and opens that chapter`() {
        place(1, 1, 2)
        arrive(1, 48)
        val view = draw(1)
        assertEquals(setOf("Ch. 48", name(1)), view.words().toSet())
        assertEquals(listOf(1L to chapterId(1, 48)), opened(view))
    }

    @Test fun `several titles each open their own chapter, the latest first`() {
        place(1, 1, 2, 3)
        arrive(1, 48)
        arrive(2, 112, at = setUpAt + 1_000)
        arrive(3, 27, at = setUpAt + 2_000)
        val view = draw(1)
        assertEquals(listOf("Ch. 27", "Ch. 112", "Ch. 48"), view.words())
        assertEquals(listOf(name(3), name(2), name(1)), view.sayings().map { it.substringBefore(',') })
        assertEquals(listOf(3L to chapterId(3, 27), 2L to chapterId(2, 112), 1L to chapterId(1, 48)), opened(view))
    }

    @Test fun `several chapters name and open the first to read, with the count`() {
        place(1, 1)
        arrive(1, 46, 47, 48)
        val view = draw(1)
        assertEquals(listOf("Ch. 46", "+2"), view.words() - name(1))
        assertTrue(view.sayings().toString(), view.sayings().single().let { "Chapter 46" in it && it.endsWith("3 new chapters") })
        assertEquals(listOf(1L to chapterId(1, 46)), opened(view))
        assertTrue("one low cell", draw(1, Lowest).words().containsAll(listOf("Ch. 46", "+2")))
    }

    @Test fun `reading moves on to the next one and then clears it`() {
        place(1, 1)
        arrive(1, 47, 48)
        read(1, 47)
        assertEquals(listOf(1L to chapterId(1, 48)), opened(draw(1)))
        read(1, 48)
        assertDrawsNothing(draw(1))
        read(1, 48, read = false)
        assertEquals("marked unread again", listOf(1L to chapterId(1, 48)), opened(draw(1)))
    }

    @Test fun `a title that leaves the library is cleared, also when its row is deleted`() {
        place(1, 1, 2)
        arrive(1, 48)
        arrive(2, 112)
        sql("UPDATE mangas SET favorite = 0 WHERE _id = 1", "mangas")
        assertEquals(listOf(2L), opened(draw(1)).map { it.first })
        sql("DELETE FROM mangas WHERE _id = 1", "mangas", "chapters")
        assertEquals(listOf(2L), opened(draw(1)).map { it.first })
    }

    @Test fun `the app lock hides what is new`() {
        place(1, 1)
        Injekt.get<SecurityPreferences>().useAuthenticator().set(true)
        assertDrawsNothing(draw(1))
        arrive(1, 48)
        assertEquals(listOf("Widget not available when app lock is enabled"), draw(1).words())
    }

    @Test fun `the lock text of the updates widget can be drawn`() {
        val view = WidgetHost.draw(Large) { LockedWidget(ColorProvider(R.color.appwidget_on_secondary_container)) }
        assertEquals(listOf("Widget not available when app lock is enabled"), view.words())
    }

    @Test fun `a hidden category hides its titles unless the library shows it`() {
        place(1, 1)
        arrive(1, 48)
        sql("UPDATE categories SET hidden = 1 WHERE _id = 1", "categories")
        assertDrawsNothing(draw(1))
        Injekt.get<LibraryPreferences>().showHiddenCategories().set(true)
        assertTrue(name(1) in draw(1).words())
    }

    @Test fun `versions of one chapter count once and an old number does not hide a new season`() {
        place(1, 1)
        arrive(1, 47, 48)
        sql("UPDATE chapters SET chapter_number = 47 WHERE _id = ${chapterId(1, 48)}", "chapters")
        assertTrue(draw(1).sayings().single().endsWith("1 new chapter"))
        sql("UPDATE chapters SET read = 1 WHERE manga_id = 1 AND date_fetch = ${setUpAt + 47}", "chapters")
        assertDrawsNothing(draw(1))
        // The second season starts at 1 again, and chapter 1 of the first was read long ago.
        read(1, 1)
        sql("UPDATE chapters SET chapter_number = 1, read = 0, date_fetch = ${setUpAt + 99} WHERE manga_id = 1 AND chapter_number = 40", "chapters")
        assertTrue(name(1) in draw(1).words())
    }

    @Test fun `a process restart keeps the setup and the answer`() {
        place(1, 1, background = WidgetBackground.Half)
        arrive(1, 48)
        val folder = File(app.dataDir, "shared_prefs")
        val written = (0 until 100).any {
            ShadowSystemClock.advanceBy(Duration.ofMillis(100))
            Thread.sleep(50)
            folder.listFiles().orEmpty().any { "1|Half|1:$setUpAt" in it.readText() }
        }
        assertTrue("written to disk", written)
        // A new process has new objects and no memory of what was drawn.
        val again = NewChapterWidgetStore(AndroidPreferenceStore(app))
        assertEquals(NewChapterWidgetConfig(WidgetBackground.Half, listOf(PinnedTitle(1, setUpAt))), again[1])
        val updated = CopyOnWriteArrayList<Int>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        NewChapterWidgetManager(app, again, NewChapters(again)) { updated += it }.start(scope)
        await("the widget is drawn again on start") { updated.toList() == listOf(1) }
        scope.cancel()
        assertEquals(listOf(1L to chapterId(1, 48)), opened(draw(1)))
    }

    @Test fun `two widgets keep to their own titles, and removing one leaves the other`() {
        place(1, 1)
        place(2, 2, background = WidgetBackground.Transparent)
        arrive(1, 48)
        arrive(2, 112)
        assertEquals(listOf(1L), opened(draw(1)).map { it.first })
        assertEquals(listOf(2L), opened(draw(2)).map { it.first })
        NewChapterWidgetReceiver().onDeleted(app, intArrayOf(1))
        assertEquals(setOf(2), store.all().keys)
        assertDrawsNothing(draw(1))
        assertEquals(listOf(2L), opened(draw(2)).map { it.first })
    }

    @Test fun `a change keeps a waiting chapter and starts new titles from now`() {
        place(1, 1)
        store.save(1, WidgetBackground.Transparent, listOf(1, 2), setUpAt + 5_000)
        assertEquals(listOf(PinnedTitle(1, setUpAt), PinnedTitle(2, setUpAt + 5_000)), store[1]!!.titles)
    }

    @Test fun `titles without a place are counted at the end of the shelf`() {
        place(1, 1, 2, 3, 4)
        listOf(1L to 48, 2L to 112, 3L to 27, 4L to 64).forEach { (id, number) -> arrive(id, number) }
        for (size in listOf(Small, Lowest)) {
            val view = draw(1, size)
            val shown = opened(view).size
            assertTrue(shown in 1..3)
            assertTrue(view.words().toString(), "+${4 - shown}" in view.words())
        }
        assertEquals("all have a place", 4, opened(draw(1)).size)
    }

    @Test fun `every chapter is seen whole on every background, size and font size`() {
        val numbers = listOf(1L to 48, 2L to 112, 3L to 27, 4L to 64, 7L to 35, 11L to 140, 13L to 73, 14L to 120, 16L to 67)
        val faults = mutableListOf<String>()
        for (count in listOf(1, 2, 4, 9)) {
            sql("UPDATE chapters SET read = 0, date_fetch = 1", "chapters")
            numbers.take(count).forEach { (id, number) -> arrive(id, number - 1, number) }
            for (fontScale in listOf(1f, 1.5f, 2f)) {
                RuntimeEnvironment.setFontScale(fontScale)
                WidgetBackground.entries.forEach { background ->
                    place(1, *numbers.map { it.first }.toLongArray(), background = background)
                    for (size in listOf(Lowest, Small, DpSize(110.dp, 56.dp), DpSize(276.dp, 102.dp), DpSize(130.dp, 220.dp), Large, DpSize(276.dp, 338.dp), DpSize(600.dp, 600.dp))) {
                        val view = draw(1, size)
                        val which = "$count $background $size at $fontScale: ${view.words()}"
                        val shown = view.sayings().size
                        assertEquals(which, shown, view.words().count { it.startsWith("Ch. ") })
                        if (shown < count) assertTrue(which, "+${count - shown}" in view.words())
                        val seen = view.all().filterIsInstance<TextView>().filter { it.isSeen() && it.text.isNotEmpty() }
                        assertTrue(which, seen.size >= shown)
                        seen.forEach { word ->
                            val layout = word.layout
                            // Without the space at which a line breaks.
                            if ((0 until layout.lineCount).any { layout.getLineMax(it) > word.width + 1 }) faults += "$which: ${word.text} is cut at its side"
                            if (layout.lineCount > word.maxLines || layout.text.length != word.text.length) faults += "$which: ${word.text} is cut below"
                            val at = Rect(0, 0, word.width, word.height).also { (view as ViewGroup).offsetDescendantRectToMyCoords(word, it) }
                            if (at.left < 0 || at.right > view.width || at.top < -2 || at.bottom > view.height + 2) faults += "$which: ${word.text} leaves the widget at $at"
                        }
                    }
                }
            }
        }
        RuntimeEnvironment.setFontScale(1f)
        assertEquals("", faults.joinToString("\n"))
    }

    @Test fun `a chapter without a number says its name when it fits`() {
        place(1, 1, 2)
        arrive(1, 48)
        arrive(2, 112)
        val id = chapterId(1, 48)
        fun rename(name: String) = sql("UPDATE chapters SET name = '$name', chapter_number = -1 WHERE _id = $id", "chapters")
        rename("Oneshot")
        assertTrue(draw(1).words().toString(), "Oneshot" in draw(1).words())
        rename("The long night before the very last performance of the season")
        assertEquals(setOf("New", "Ch. 112"), draw(1).words().toSet())
        assertTrue("the name is still said", draw(1).sayings().any { "very last performance" in it })
    }

    @Test fun `covers stand whole on the board, whatever their shape`() {
        listOf(400 to 600, 600 to 600, 200 to 900, 900 to 300).forEach { (width, height) ->
            val (wide, high) = wholeCover(android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888), 60f, 90f)
            assertTrue(wide <= 60.01f && high <= 90.01f)
            assertEquals(width / height.toFloat(), wide / high, 0.01f)
        }
        // Corner to corner: the picture has every edge of the cover in it.
        val cover = android.graphics.Bitmap.createBitmap(400, 600, android.graphics.Bitmap.Config.ARGB_8888)
        cover.eraseColor(android.graphics.Color.RED)
        val picture = standing(cover, 120, 180, 8)
        assertEquals(136 to 188, picture.width to picture.height)
        listOf(68 to 9, 9 to 98, 126 to 98, 68 to 187).forEach { (x, y) -> assertEquals(android.graphics.Color.RED, picture.getPixel(x, y)) }
    }

    @Test fun `a tall widget takes another shelf before its covers get huge`() {
        fun plan(width: Float, height: Float, titles: Int, fontScale: Float = 1f) = planShelves(width - 8, height - 8, titles, fontScale, 58f * fontScale) { 30f * fontScale }
        assertEquals(listOf(4), plan(276f, 102f, 4).shelves)
        assertEquals(listOf(2, 2), plan(276f, 338f, 4).shelves)
        assertEquals(listOf(5, 4), plan(276f, 220f, 9).shelves)
        for (width in 110..600 step 35) for (height in 56..600 step 34) for (titles in 1..40) for (fontScale in listOf(1f, 1.5f, 2f)) {
            val plan = plan(width.toFloat(), height.toFloat(), titles, fontScale)
            val which = "$width x $height, $titles at $fontScale: $plan"
            assertEquals(which, titles, plan.shown + plan.more)
            assertTrue(which, plan.shelves.all { it in 1..8 } && plan.coverWidth in 1f..CoverMaxWidth)
            assertTrue(which, plan.shelves.max() * plan.slot + 4 <= width - 8 + 0.01f)
            assertTrue(which, plan.shelves.last() * plan.slot + 4 + plan.counterWidth <= width - 8 + 0.01f)
            assertTrue("$which: covers don't touch", plan.beside || plan.slot >= plan.coverWidth + BookGap - 0.01f)
            val under = ShadowRoom + BoardHeight + if (plan.beside) 0f else wordsHeight(fontScale)
            assertTrue(which, plan.shelves.size * (plan.coverHeight + under) + (plan.shelves.size - 1) * BetweenShelves <= height - 8 + 0.01f)
        }
    }

    @Test fun `right to left the latest title stands at the right`() {
        RuntimeEnvironment.setQualifiers("+ar-ldrtl")
        place(1, 1, 2)
        arrive(1, 48)
        arrive(2, 112, at = setUpAt + 1_000)
        val view = draw(1)
        fun left(name: String) = view.all().first { it.hasOnClickListeners() && name in it.said() }
            .let { book -> Rect(0, 0, book.width, book.height).also { (view as ViewGroup).offsetDescendantRectToMyCoords(book, it) }.left }
        assertTrue(left(name(2)) > left(name(1)))
        RuntimeEnvironment.setQualifiers("+en-rUS-ldltr")
    }

    @Test fun `words without a background are dark on a light wallpaper`() {
        place(1, 1, background = WidgetBackground.Transparent)
        arrive(1, 48)
        fun brightness() = draw(1).all().filterIsInstance<TextView>().first { it.text == "Ch. 48" }.currentTextColor.luminance
        ShadowWallpaperColours.light = true
        val onLight = brightness()
        assertTrue(onLight < 0.05f)
        ShadowWallpaperColours.silent = true
        assertEquals("white when the phone tells no colours", 1f, brightness(), 0.01f)
        ShadowWallpaperColours.silent = false
        ShadowWallpaperColours.light = false
        assertEquals(1f, brightness(), 0.01f)
    }

    @Test fun `words without a background have a wide shadow in the other colour, the counts too`() {
        arrive(1, 47, 48)
        listOf(2L to 112, 3L to 27, 4L to 64).forEach { (id, number) -> arrive(id, number) }
        for (light in listOf(true, false)) for (background in WidgetBackground.entries) {
            ShadowWallpaperColours.light = light
            place(1, 1, 2, 3, 4, background = background)
            val view = draw(1, Small)
            val shades = view.all().filterIsInstance<TextView>().filter { it.isShade() && it.isSeen() }
            if (background != WidgetBackground.Transparent) {
                assertEquals(emptyList<TextView>(), shades)
                continue
            }
            assertEquals("the same words, twice behind", (view.words() + view.words()).sorted(), shades.map { it.text.toString() }.sorted())
            shades.forEach {
                assertEquals(if (light) 1f else 0f, it.shadowColor.luminance, 0.01f)
                assertTrue("${it.shadowRadius}", it.shadowRadius >= 3 * app.resources.displayMetrics.density)
            }
        }
        ShadowWallpaperColours.light = false
    }

    @Test fun `a new wallpaper draws only the transparent widgets again`() {
        val updated = CopyOnWriteArrayList<Int>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        place(1, 1, background = WidgetBackground.Transparent)
        place(2, 1, background = WidgetBackground.Half)
        NewChapterWidgetManager(app, store) { updated += it }.start(scope)
        await("both are drawn at the start") { updated.sorted() == listOf(1, 2) && ShadowWallpaperColours.listeners.size == 1 }
        updated.clear()
        ShadowWallpaperColours.change(light = false)
        Thread.sleep(300)
        assertEquals("a wallpaper that is just as dark", emptyList<Int>(), updated.toList())
        ShadowWallpaperColours.change(light = true)
        await("a light one") { updated.toList() == listOf(1) }
        store.remove(listOf(1))
        await("nothing listens without a transparent widget") { ShadowWallpaperColours.listeners.isEmpty() }
        ShadowWallpaperColours.change(light = false)
        scope.cancel()
    }

    @Test fun `it is drawn again only when its answer changes`() {
        val updated = CopyOnWriteArrayList<Int>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        NewChapterWidgetManager(app, store) { updated += it }.start(scope)
        fun drawsAfter(what: String, vararg ids: Int, change: () -> Unit) {
            updated.clear()
            change()
            if (ids.isEmpty()) Thread.sleep(400) else await(what) { updated.size >= ids.size }
            Thread.sleep(150)
            assertEquals(what, ids.toList(), updated.sorted())
        }
        Thread.sleep(300)
        assertEquals("no widget, no work", emptyList<Int>(), updated.toList())
        drawsAfter("set up in a running app", 1) { place(1, 1) }
        drawsAfter("a second widget starts", 1, 2) { place(2, 2) }
        drawsAfter("the library update finds a chapter", 1) { arrive(1, 48) }
        drawsAfter("another title of the library") { arrive(5, 83) }
        drawsAfter("an old chapter is read") { read(1, 3) }
        drawsAfter("it is read", 1) { read(1, 48) }
        drawsAfter("it is marked unread", 1) { read(1, 48, read = false) }
        drawsAfter("the lock is turned on", 1, 2) { Injekt.get<SecurityPreferences>().useAuthenticator().set(true) }
        drawsAfter("the lock is turned off", 1, 2) { Injekt.get<SecurityPreferences>().useAuthenticator().set(false) }
        drawsAfter("it leaves the library", 1) { sql("UPDATE mangas SET favorite = 0 WHERE _id = 1", "mangas") }
        scope.cancel()
    }

    private fun setup(id: Int): Window {
        WidgetHost.bind(id)
        return Window.open(NewChapterWidgetSetupActivity::class.java, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)).apply { settleImages() }
    }

    @Test fun `setup picks titles, then the background, and can change both later`() {
        Window.configure(Look.Light)
        var window = setup(7)
        fun waits() = window.nodes().first { "Next" in it.label() }.let { next ->
            generateSequence(next) { it.parent }.any { SemanticsProperties.Disabled in it.config }
        }
        assertTrue("Next waits for a title", waits())
        assertTrue(window.tap(name(7)))
        assertFalse(waits())
        assertTrue(window.tap("Next"))
        assertTrue(window.tap("Transparent"))
        assertTrue(window.tap("Save"))
        assertEquals(Activity.RESULT_OK, shadowOf(window.activity).resultCode)
        assertEquals(7, shadowOf(window.activity).resultIntent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0))
        assertTrue(window.activity.isFinishing)
        window.close()
        val first = store[7]!!
        assertEquals(WidgetBackground.Transparent to listOf(7L), first.background to first.titles.map { it.mangaId })

        window = setup(7)
        assertNotNull("the pinned title stands first", window.nodes().firstOrNull { name(7) in it.label() })
        assertTrue(window.tap(name(17)))
        assertTrue(window.tap("Next"))
        assertTrue(window.tap("Half transparent"))
        assertTrue(window.tap("Save"))
        window.close()
        val second = store[7]!!
        assertEquals(WidgetBackground.Half to listOf(7L, 17L), second.background to second.titles.map { it.mangaId })
        assertEquals("the first title keeps its start", first.titles.first(), second.titles.first())
    }

    @Test fun `leaving setup saves nothing`() {
        Window.configure(Look.Light)
        val window = setup(8)
        assertTrue(window.tap(name(7)))
        assertTrue(window.tap("Back"))
        assertTrue(window.activity.isFinishing)
        assertEquals(Activity.RESULT_CANCELED, shadowOf(window.activity).resultCode)
        window.close()
        assertNull(store[8])
    }

    @Test fun `a new widget starts half transparent and a placed one keeps its background`() {
        Window.configure(Look.Light)
        store.save(9, WidgetBackground.Opaque, listOf(7), setUpAt)
        for ((id, expected) in listOf(8 to WidgetBackground.Half, 9 to WidgetBackground.Opaque)) {
            val window = setup(id)
            if (id == 8) assertTrue(window.tap(name(7)))
            assertTrue(window.tap("Next"))
            assertTrue(window.tap("Save"))
            window.close()
            assertEquals(expected, store[id]!!.background)
        }
    }

    private fun await(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!done()) {
            assertTrue(what, System.currentTimeMillis() < end)
            Thread.sleep(10)
        }
    }

    private companion object {
        val Lowest = DpSize(130.dp, 60.dp)
        val Small = DpSize(130.dp, 102.dp)
        val Large = DpSize(276.dp, 260.dp)
    }
}
