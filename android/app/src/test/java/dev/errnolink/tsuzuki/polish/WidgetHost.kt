package dev.errnolink.tsuzuki.polish

import android.app.WallpaperColors
import android.app.WallpaperManager
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceRemoteViews
import androidx.glance.appwidget.compose
import dev.errnolink.tsuzuki.widget.NewChapterGlanceWidget
import dev.errnolink.tsuzuki.widget.NewChapterWidgetReceiver
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowWallpaperManager
import tachiyomi.presentation.widget.R

/** Stands in for the launcher: draws the real widget through the RemoteViews it would get. */
internal object WidgetHost {
    private val app: Context get() = RuntimeEnvironment.getApplication()

    fun bind(widgetId: Int) {
        val provider = AppWidgetProviderInfo().apply { provider = ComponentName(app, NewChapterWidgetReceiver::class.java) }
        shadowOf(AppWidgetManager.getInstance(app)).addBoundWidget(widgetId, provider)
    }

    fun draw(widgetId: Int, size: DpSize): View {
        bind(widgetId)
        val id = GlanceAppWidgetManager(app).getGlanceIdBy(widgetId)
        return lay(size) { NewChapterGlanceWidget().compose(app, id, size = size) }
    }

    /** One part of a widget by itself. */
    @OptIn(ExperimentalGlanceRemoteViewsApi::class)
    fun draw(size: DpSize, content: @Composable () -> Unit): View =
        lay(size) { GlanceRemoteViews().compose(app, size, content = content).remoteViews }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun lay(size: DpSize, compose: suspend () -> RemoteViews): View {
        // Glance composes on the main thread, as in the app, so this one must keep running.
        val views = CoroutineScope(Dispatchers.Main).async { compose() }
        val end = System.currentTimeMillis() + 20_000
        while (!views.isCompleted) {
            check(System.currentTimeMillis() < end) { "The widget was never drawn" }
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            Thread.sleep(5)
        }
        val density = app.resources.displayMetrics.density
        val width = (size.width.value * density).toInt()
        val height = (size.height.value * density).toInt()
        return views.getCompleted().apply(app, FrameLayout(app)).apply {
            layoutDirection = app.resources.configuration.layoutDirection
            measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            layout(0, 0, width, height)
        }
    }

    fun View.all(): List<View> = listOf(this) + ((this as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { group.getChildAt(it).all() } }.orEmpty())

    /** View.isShown is false for everything outside a window, as these views are. */
    fun View.isSeen() = generateSequence(this) { it.parent as? View }.all { it.visibility == View.VISIBLE }

    /** A copy of the words that only casts a wider shadow. */
    fun View.isShade() = id in setOf(R.id.shade_chapter, R.id.shade_more, R.id.shade_near_chapter, R.id.shade_near_more)

    /** The words a reader can see: shown, and with all of their height inside the widget. */
    fun View.words(): List<String> = all().filterIsInstance<TextView>().filterNot { it.isShade() }.filter { word ->
        val at = Rect(0, 0, word.width, word.height).also { (this as ViewGroup).offsetDescendantRectToMyCoords(word, it) }
        word.isSeen() && word.width > 0 && word.height > 0 && at.top >= 0 && at.bottom <= height
    }.map { it.text.toString() }.filter(String::isNotEmpty)
}

/** Robolectric has no wallpaper colours. Android says whether dark words suit the wallpaper; here the test does. */
@Implements(WallpaperManager::class)
class ShadowWallpaperColours : ShadowWallpaperManager() {
    @Implementation
    fun getWallpaperColors(@Suppress("UNUSED_PARAMETER") which: Int): WallpaperColors? = colours()

    @Implementation
    fun addOnColorsChangedListener(listener: WallpaperManager.OnColorsChangedListener, @Suppress("UNUSED_PARAMETER") handler: Handler) {
        listeners += listener
    }

    @Implementation
    fun removeOnColorsChangedListener(listener: WallpaperManager.OnColorsChangedListener) {
        listeners -= listener
    }

    companion object {
        @Volatile var light = false

        /** A phone that tells no colours. */
        @Volatile var silent = false
        val listeners = CopyOnWriteArraySet<WallpaperManager.OnColorsChangedListener>()

        fun change(light: Boolean) {
            this.light = light
            listeners.forEach { it.onColorsChanged(colours(), WallpaperManager.FLAG_SYSTEM) }
        }

        private fun colours(): WallpaperColors? = if (silent) null else Color.valueOf(if (light) Color.WHITE else Color.BLACK)
            .let { WallpaperColors(it, it, it, if (light) WallpaperColors.HINT_SUPPORTS_DARK_TEXT else 0) }
    }
}
