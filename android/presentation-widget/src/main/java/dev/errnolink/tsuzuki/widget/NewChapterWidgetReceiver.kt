package dev.errnolink.tsuzuki.widget

import android.content.Context
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class NewChapterWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget get() = NewChapterGlanceWidget()

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        NewChapterWidgetStore(Injekt.get()).remove(appWidgetIds.toList())
    }
}
