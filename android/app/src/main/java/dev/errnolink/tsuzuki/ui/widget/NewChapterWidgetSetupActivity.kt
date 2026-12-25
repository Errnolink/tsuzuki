package dev.errnolink.tsuzuki.ui.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.widget.NewChapterWidgetStore
import eu.kanade.tachiyomi.ui.base.activity.BaseActivity
import eu.kanade.tachiyomi.util.view.setComposeContent
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The launcher opens this for a new widget and again for "change widget". Leaving it without saving adds no widget. */
class NewChapterWidgetSetupActivity : BaseActivity() {

    init {
        registerSecureActivity(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
        setResult(Activity.RESULT_CANCELED, result)
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }
        val store = NewChapterWidgetStore(Injekt.get())
        val before = store[widgetId]
        setComposeContent {
            val dark = TsuzukiTheme.colors.isDark
            LaunchedEffect(dark) {
                val style = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                window.isNavigationBarContrastEnforced = false
            }
            NewChapterWidgetSetupScreen(
                before = before,
                onCancel = ::finish,
                onSave = { titles, background ->
                    store.save(widgetId, background, titles)
                    setResult(Activity.RESULT_OK, result)
                    finish()
                },
            )
        }
    }
}
