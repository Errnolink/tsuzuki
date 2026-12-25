package dev.errnolink.tsuzuki.ui.feed

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.time.LocalDate
import java.time.ZoneId

internal data class ReadingDay(val zone: ZoneId = ZoneId.systemDefault(), val today: LocalDate = LocalDate.now(zone))

@Composable
internal fun localReadingDay(): ReadingDay {
    val context = LocalContext.current
    var day by remember { mutableStateOf(ReadingDay()) }
    LifecycleResumeEffect(context) {
        day = ReadingDay()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { day = ReadingDay() }
        }
        val filter = IntentFilter(Intent.ACTION_DATE_CHANGED).apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onPauseOrDispose { context.unregisterReceiver(receiver) }
    }
    return day
}
