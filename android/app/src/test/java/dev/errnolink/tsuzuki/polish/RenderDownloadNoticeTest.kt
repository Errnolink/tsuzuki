package dev.errnolink.tsuzuki.polish

import android.app.Notification
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import dev.errnolink.tsuzuki.data.download.DownloadProgress
import eu.kanade.tachiyomi.data.download.DownloadNotifier
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import io.mockk.mockk
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga

/** The download notification as Android itself lays it out, folded and open, before and since Android 16. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35, 36], application = RenderApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class RenderDownloadNoticeTest {
    private fun download(chapter: Int, state: Download.State, ready: Int = 0, pages: Int = 0) = Download(
        mockk<HttpSource>(relaxed = true),
        Manga.create().copy(id = 1, ogTitle = "Dungeon Meshi"),
        Chapter.create().copy(id = chapter.toLong(), name = "Chapter $chapter"),
    ).apply {
        if (pages > 0) this.pages = List(pages) { i -> Page(i).apply { if (i < ready) status = Page.State.Ready } }
        status = state
    }

    private fun queue(size: Int, finished: Int) = DownloadProgress.of(
        List(size - finished) { if (it == 0) download(14, Download.State.DOWNLOADING, 9, 24) else download(14 + it, Download.State.QUEUE) },
        finished,
    )

    @Test
    fun stills() {
        assumeTrue(System.getProperty("polish.render").let { it != null && it != "ideas" })
        val sizes = mapOf("phone" to "w412dp-h915dp-port", "landscape" to "w915dp-h412dp-land", "tablet" to "w840dp-h1200dp-port")
        for ((size, window) in sizes) for (night in listOf(false, true)) for (scale in listOf(1f, 1.5f)) {
            RuntimeEnvironment.setQualifiers("$window-${if (night) "night" else "notnight"}-xhdpi")
            RuntimeEnvironment.setFontScale(scale)
            val context = RuntimeEnvironment.getApplication()
            // The panel Android puts notifications in is as wide as a phone and no wider than this on larger screens.
            val width = ((if (size == "phone") 380 else 480) * 2)
            val stills = listOf(queue(1, 0), queue(6, 2), queue(60, 21)).flatMap { state ->
                val built = Notification.Builder.recoverBuilder(context, DownloadNotifier(context).progressNotification(state))
                listOf(built.createContentView(), built.createBigContentView() ?: built.createContentView())
            }.plus(
                Notification.Builder.recoverBuilder(context, DownloadNotifier(context).onWaiting("No network connection available"))
                    .let { listOf(it.createContentView(), it.createBigContentView()) },
            ).map { draw(it, width, night) }
            val all = Bitmap.createBitmap(width + 32, stills.sumOf { it.height + 16 } + 16, Bitmap.Config.ARGB_8888)
            Canvas(all).apply {
                drawColor(if (night) Color.BLACK else 0xFFDDDDE3.toInt())
                var top = 16f
                stills.forEach { drawBitmap(it, 16f, top, null); top += it.height + 16 }
            }
            val sdk = android.os.Build.VERSION.SDK_INT
            val name = "download-$sdk-$size-${if (night) "dark" else "light"}${if (scale > 1) "-1.5x" else ""}.png"
            File(System.getProperty("polish.out"), name).apply { parentFile!!.mkdirs() }.outputStream().use { all.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun draw(views: RemoteViews, width: Int, night: Boolean): Bitmap {
        val context = RuntimeEnvironment.getApplication()
        val holder = FrameLayout(context).apply { setBackgroundColor(if (night) 0xFF22232A.toInt() else Color.WHITE) }
        holder.addView(views.apply(context, holder))
        holder.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.AT_MOST))
        holder.layout(0, 0, holder.measuredWidth, holder.measuredHeight)
        return Bitmap.createBitmap(holder.width, holder.height, Bitmap.Config.ARGB_8888).also { holder.draw(Canvas(it)) }
    }
}
