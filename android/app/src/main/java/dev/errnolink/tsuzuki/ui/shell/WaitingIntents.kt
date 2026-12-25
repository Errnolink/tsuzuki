package dev.errnolink.tsuzuki.ui.shell

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.core.os.BundleCompat
import androidx.core.os.bundleOf
import androidx.core.util.Consumer
import dev.errnolink.tsuzuki.ui.linkcard.TitleArrival
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/**
 * What asked for the app and is not opened yet: a link, a notification, the widget, a shortcut, a file.
 *
 * Android hands an intent over before the pages exist: one that brings back an app whose process was ended comes
 * between onCreate and onResume. So the intents wait here from onCreate on, also through a turn of the screen, until
 * [handleEach] takes them in the order they came. Each is handled once.
 */
class WaitingIntents(private val activity: ComponentActivity) {
    private val waiting = MutableStateFlow(emptyList<Intent>())
    private val arrives = Consumer<Intent> { intent ->
        TitleArrival.hold(activity, intent)
        waiting.update { it + intent }
    }

    /** Called from onCreate. [saved] is null when the app is started and not made again. */
    fun open(saved: Bundle?) {
        val registry = activity.savedStateRegistry
        waiting.value = if (saved == null) {
            // From the recent apps comes the intent of long ago, whose page was closed since.
            listOf(activity.intent).filter { it.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0 }.onEach { TitleArrival.hold(activity, it) }
        } else {
            registry.consumeRestoredStateForKey(KEY)?.let { BundleCompat.getParcelableArrayList(it, KEY, Intent::class.java) }.orEmpty()
        }
        registry.registerSavedStateProvider(KEY) { bundleOf(KEY to ArrayList(waiting.value)) }
        activity.addOnNewIntentListener(arrives)
    }

    /** Runs until it is cancelled. An intent whose [handle] was cut short is handled again by whoever comes next. */
    suspend fun handleEach(handle: suspend (Intent) -> Unit): Nothing {
        while (true) {
            val next = waiting.first { it.isNotEmpty() }.first()
            handle(next)
            waiting.update { it.drop(1) }
        }
    }

    private companion object {
        const val KEY = "tsuzuki_waiting_intents"
    }
}

/**
 * Where this activity stands when something else is the root of its task, and what to do about it.
 *
 * The launcher of some phones starts a second app on top of the first, and that one has to go. Every other intent
 * opens something, so it must not end with it: it stays when the reader, the unlock page or a link's own activity is
 * under it, and it moves to the app's own task when another app has started it inside its own.
 */
enum class TaskPlace {
    Stay,
    End,
    Move,
    ;

    companion object {
        fun of(isTaskRoot: Boolean, intent: Intent): TaskPlace = when {
            isTaskRoot -> Stay
            intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER) -> End
            intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0 -> Stay
            else -> Move
        }

        /** The same request for the app's own task. */
        fun moved(intent: Intent): Intent = Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }
}
