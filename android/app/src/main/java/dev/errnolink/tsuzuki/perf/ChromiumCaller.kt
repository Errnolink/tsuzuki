package dev.errnolink.tsuzuki.perf

import android.os.Build
import androidx.annotation.RequiresApi

/**
 * Whether the web view is asking for the app's package name, which it sends along with every page request.
 *
 * Android and its libraries ask for the package name all the time, so this looks at the nearest callers only and at the
 * asking thread only. Reading another thread's stack would stop that thread at each question.
 */
internal object ChromiumCaller {
    /** Chromium asks from its own constructor or getter, a few calls away at most. */
    private const val NEAREST = 24

    private val classes = arrayOf("org.chromium.base.BuildInfo", "org.chromium.base.ApkInfo")
    private val methods = arrayOf("getAll", "getPackageName", "<init>")

    fun isAsking(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        Walker.isAsking()
    } else {
        val frames = Throwable().stackTrace
        (0 until minOf(frames.size, NEAREST)).any { matches(frames[it].className, frames[it].methodName) }
    }

    private fun matches(className: String, methodName: String) =
        classes.any { it.equals(className, ignoreCase = true) } && methods.any { it.equals(methodName, ignoreCase = true) }

    /** Reads frames one by one instead of describing the whole stack first. */
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private object Walker {
        private val walker = StackWalker.getInstance()

        fun isAsking(): Boolean = walker.walk { frames ->
            frames.limit(NEAREST.toLong()).anyMatch { matches(it.className, it.methodName) }
        }
    }
}
