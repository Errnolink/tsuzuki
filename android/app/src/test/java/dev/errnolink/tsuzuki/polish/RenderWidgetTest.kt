package dev.errnolink.tsuzuki.polish

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.ui.widget.NewChapterWidgetSetupActivity
import dev.errnolink.tsuzuki.widget.NewChapterWidgetStore
import dev.errnolink.tsuzuki.widget.WidgetBackground
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The new chapter widget over wallpapers, and its setup screen: -Ppolish.render=widget -Ppolish.out=docs/polish/shelf-1224 */
@Config(shadows = [ShadowDisplayContext::class, ShadowPathIterator::class, ShadowWallpaperColours::class])
class RenderWidgetTest : RenderScenes() {
    private val since = System.currentTimeMillis() + 3_600_000
    private val store get() = NewChapterWidgetStore(Injekt.get())
    private val out get() = File(System.getProperty("polish.out"))

    // Cells of a five by four Pixel home screen in portrait: 73n-16 by 118m-16 dp.
    private val sizes = listOf(
        listOf(DpSize(130.dp, 102.dp), DpSize(276.dp, 102.dp)),
        listOf(DpSize(130.dp, 220.dp), DpSize(276.dp, 220.dp)),
        listOf(DpSize(276.dp, 338.dp), DpSize(130.dp, 60.dp)),
    )
    // The same home screen on its side: 142n-15 by 66m-15 dp, here 2x2, 4x2 and 4x1. And a tablet's 2x2 and 4x2, then its largest.
    private val onItsSide = listOf(listOf(DpSize(269.dp, 117.dp)), listOf(DpSize(553.dp, 117.dp)), listOf(DpSize(553.dp, 56.dp)))
    private val onTablet = listOf(listOf(DpSize(300.dp, 260.dp), DpSize(600.dp, 260.dp)), listOf(DpSize(600.dp, 600.dp), DpSize(300.dp, 125.dp)))
    private val nine = longArrayOf(1, 2, 3, 4, 7, 11, 13, 14, 16)

    private fun news(vararg chapters: Pair<Int, Int>) {
        sql("UPDATE chapters SET read = 0, date_fetch = 1", "chapters")
        // Title and how many of its chapters are new, the latest title first.
        chapters.forEachIndexed { order, (manga, count) ->
            sql("""UPDATE chapters SET date_fetch = ${since + 1_000_000 - order * 1_000} + chapter_number WHERE manga_id = $manga
                AND chapter_number > (SELECT MAX(c.chapter_number) FROM chapters c WHERE c.manga_id = $manga) - $count""", "chapters")
        }
    }

    /** Wallpapers are drawn here: a pale morning, a night, and plain white and black for the hardest contrast. */
    private fun wallpaper(name: String, width: Int, height: Int): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
        val canvas = Canvas(bitmap)
        val w = width.toFloat()
        val h = height.toFloat()
        fun wash(vararg colors: Long) = canvas.drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, w * 0.4f, h, colors.map(Long::toInt).toIntArray(), null, Shader.TileMode.CLAMP) })
        fun glow(x: Float, y: Float, r: Float, color: Long) = canvas.drawCircle(x, y, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = RadialGradient(x, y, r, color.toInt(), color.toInt() and 0xFFFFFF, Shader.TileMode.CLAMP) })
        when (name) {
            "light" -> { wash(0xFFFDF6E9, 0xFFF6E3D3, 0xFFDCE8EE); glow(w * 0.75f, h * 0.3f, w * 0.5f, 0xFFFFFFFF); glow(w * 0.2f, h * 0.8f, w * 0.4f, 0xFFF3C9B4) }
            "dark" -> { wash(0xFF0B1026, 0xFF1B2447, 0xFF33254F); glow(w * 0.7f, h * 0.35f, w * 0.4f, 0xFF3E5C94); glow(w * 0.25f, h * 0.85f, w * 0.35f, 0xFF5B2E5E) }
            // Many small things of every brightness.
            "busy" -> {
                wash(0xFF1F6F78, 0xFFE8B04A, 0xFFB23A48)
                val random = java.util.Random(7)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                repeat((w * h / 1400).toInt()) {
                    paint.color = android.graphics.Color.HSVToColor(230, floatArrayOf(random.nextFloat() * 360, 0.3f + random.nextFloat() * 0.6f, 0.15f + random.nextFloat() * 0.85f))
                    canvas.drawCircle(random.nextFloat() * w, random.nextFloat() * h, 6 + random.nextFloat() * 40, paint)
                }
            }
            "white" -> canvas.drawColor(-1)
            else -> canvas.drawColor(0xFF000000.toInt())
        }
    }

    private fun save(name: String, bitmap: Bitmap) {
        out.mkdirs()
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** 2x1 and 4x1, 2x2 and 4x2, then 4x3 and the lowest there is, on one home screen. */
    private fun sheet(name: String, wallpaper: String, background: WidgetBackground = WidgetBackground.Transparent, titles: LongArray = nine, cells: List<List<DpSize>> = sizes) {
        val d = app.resources.displayMetrics.density
        fun px(dp: Float) = (dp * d).toInt()
        val gap = 16f
        val width = px(cells.maxOf { row -> row.sumOf { it.width.value.toDouble() }.toFloat() + gap * (row.size + 1) })
        val bitmap = wallpaper(wallpaper, width, px(cells.sumOf { row -> row.maxOf { it.height.value }.toDouble() + gap }.toFloat() + gap))
        val canvas = Canvas(bitmap)
        ShadowWallpaperColours.light = wallpaper == "light" || wallpaper == "white"
        var y = gap
        cells.forEachIndexed { row, across ->
            var x = gap
            across.forEachIndexed { column, size ->
                val id = 100 + row * 10 + column
                store.save(id, background, titles.toList(), since)
                canvas.save()
                canvas.translate(px(x).toFloat(), px(y).toFloat())
                WidgetHost.draw(id, size).draw(canvas)
                canvas.restore()
                x += size.width.value + gap
            }
            y += across.maxOf { it.height.value } + gap
        }
        save(name, bitmap)
    }

    /** How many titles have something new, and how much. */
    private val shelves = listOf(
        "1" to arrayOf(1 to 3),
        "2" to arrayOf(1 to 3, 2 to 2),
        "4" to arrayOf(1 to 3, 2 to 2, 3 to 1, 4 to 2),
        "9" to arrayOf(1 to 3, 2 to 2, 3 to 1, 4 to 2, 7 to 1, 11 to 12, 13 to 1, 14 to 1, 16 to 4),
    )

    @Test fun widget() {
        assumeTrue(System.getProperty("polish.render") == "widget")
        shelves.forEach { (count, chapters) ->
            Window.configure(Look.Light)
            news(*chapters)
            listOf("light", "dark", "busy").forEach { sheet("$count-$it", it) }
            Window.configure(Look.LargestText)
            sheet("$count-light-large-text", "light")
            sheet("$count-busy-large-text", "busy")
            Window.configure(Look.Light)
            for ((place, cells) in listOf("on-its-side" to onItsSide, "tablet" to onTablet)) {
                listOf("light", "dark").forEach { sheet("$count-$place-$it", it, cells = cells) }
            }
        }
        Window.configure(Look.Light)
        listOf("white", "black").forEach { sheet("9-$it", it) }
        sheet("9-opaque", "light", WidgetBackground.Opaque)
        sheet("9-half", "light", WidgetBackground.Half)
        RuntimeEnvironment.setQualifiers("+ar-ldrtl")
        sheet("9-right-to-left", "light")
        RuntimeEnvironment.setQualifiers("+en-rUS-ldltr")
        Window.configure(Look.Dark)
        sheet("9-opaque-dark-theme", "dark", WidgetBackground.Opaque)
        Window.configure(Look.Light)
        news(6 to 1)
        sheet("1-long-name", "dark", titles = longArrayOf(6))
        news(1 to 3)
        Injekt.get<eu.kanade.tachiyomi.core.security.SecurityPreferences>().useAuthenticator().run {
            set(true)
            sheet("locked", "light", WidgetBackground.Opaque)
            delete()
        }
        news()
        sheet("nothing-new", "light", WidgetBackground.Opaque)
        preview()
    }

    /** What the launcher's widget list shows, for a light and a dark list. */
    private fun preview() {
        news(1 to 3, 2 to 2, 4 to 1)
        store.save(300, WidgetBackground.Transparent, listOf(1, 2, 4), since)
        for (light in listOf(true, false)) {
            ShadowWallpaperColours.light = light
            val view: View = WidgetHost.draw(300, DpSize(203.dp, 140.dp))
            save(if (light) "picker-preview" else "picker-preview-dark", Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) })
        }
    }

    @Test fun setup() {
        if (System.getProperty("polish.render") != "widget") return
        fun open(): Window {
            store.save(200, WidgetBackground.Half, listOf(6, 1), since)
            WidgetHost.bind(200)
            return Window.open(NewChapterWidgetSetupActivity::class.java, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 200))
        }
        val looks = listOf(Look.Light, Look.Dark, Look.LargestText)
        render(listOf(
            Scene("setup-titles", looks) { open() },
            Scene("setup-background", looks) { open().apply { settleImages(); check(tap("Next")) } },
        ))
    }
}
