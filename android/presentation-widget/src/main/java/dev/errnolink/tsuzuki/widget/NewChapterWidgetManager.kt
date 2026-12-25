package dev.errnolink.tsuzuki.widget

import android.content.Context
import androidx.glance.appwidget.GlanceAppWidgetManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flatMapConcat
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Draws a new chapter widget again when its answer changes. A library update, a read, a mark and a sync all write to the
 * database in this process, so following the database is enough: nothing polls and nothing wakes the phone.
 * A change of the wallpaper draws the transparent ones again, for the colour of their words.
 * Without a widget it only listens to one preference and runs no query.
 */
class NewChapterWidgetManager(
    private val context: Context,
    private val store: NewChapterWidgetStore = NewChapterWidgetStore(Injekt.get()),
    private val newChapters: NewChapters = NewChapters(store),
    private val update: suspend (Int) -> Unit = { id ->
        NewChapterGlanceWidget().update(context, GlanceAppWidgetManager(context).getGlanceIdBy(id))
    },
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    fun start(scope: CoroutineScope): Job = store.changes()
        .map { widgets -> widgets.mapValues { it.value.background == WidgetBackground.Transparent } }
        .distinctUntilChanged()
        .flatMapLatest { widgets ->
            val transparent = widgets.filterValues { it }.keys
            val chapters = widgets.keys.map { id -> newChapters.subscribe(id).map { id } }
            // The first answer is no change, and the chapters draw every widget once anyway.
            val wallpaper = wallpaperIsLight(context).drop(1).flatMapConcat { transparent.asFlow() }
            (if (transparent.isEmpty()) chapters else chapters + wallpaper).merge()
        }
        .onEach { id ->
            try {
                update(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to update new chapter widget $id" }
            }
        }
        .flowOn(Dispatchers.Default)
        .launchIn(scope)
}
