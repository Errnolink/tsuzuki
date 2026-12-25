package dev.errnolink.tsuzuki.widget

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import androidx.glance.appwidget.GlanceRemoteViews
import androidx.glance.unit.ColorProvider
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tachiyomi.presentation.widget.components.UpdatesWidget
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class UpdatesWidgetEmptyTest {
    @OptIn(ExperimentalGlanceRemoteViewsApi::class, ExperimentalCoroutinesApi::class)
    @Test
    fun `an updates widget without updates says so`() {
        val app = RuntimeEnvironment.getApplication()
        val views = CoroutineScope(Dispatchers.Main).async {
            GlanceRemoteViews().compose(app, DpSize(220.dp, 220.dp)) {
                UpdatesWidget(persistentListOf(), ColorProvider(Color.White), 0.dp, 0.dp)
            }.remoteViews
        }
        val end = System.currentTimeMillis() + 20_000
        while (!views.isCompleted) {
            check(System.currentTimeMillis() < end) { "The widget was never drawn" }
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
            Thread.sleep(5)
        }
        assertEquals(listOf("No recent updates"), views.getCompleted().apply(app, FrameLayout(app)).words())
    }

    private fun View.words(): List<String> =
        listOfNotNull((this as? TextView)?.text?.toString()) + ((this as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { group.getChildAt(it).words() } }.orEmpty())
}
