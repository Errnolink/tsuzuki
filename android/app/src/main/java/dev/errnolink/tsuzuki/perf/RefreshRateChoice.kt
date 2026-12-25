package dev.errnolink.tsuzuki.perf

import android.os.Build

/** What the system says about adaptive refresh on one display. */
enum class AdaptiveAnswer { Yes, No, CanNotAnswer }

/** How the main window gets its refresh rate on one display. */
enum class RefreshRateWay {
    /** The highest rate all the time, the power saving balance off. */
    Forced,

    /** The highest rate only while the window draws, the balance left on. */
    Adaptive,

    /** Nothing is asked: the display has no more than 60 Hz. */
    Untouched,
}

data class RefreshRateChoice(val way: RefreshRateWay, val maxRate: Float, val reason: String) {

    companion object {
        fun of(maxRate: Float, answer: AdaptiveAnswer): RefreshRateChoice = when {
            maxRate <= 60f -> RefreshRateChoice(RefreshRateWay.Untouched, maxRate, "the display has no more than 60 Hz")
            answer == AdaptiveAnswer.Yes ->
                RefreshRateChoice(RefreshRateWay.Adaptive, maxRate, "the system says the display supports adaptive refresh")
            answer == AdaptiveAnswer.No ->
                RefreshRateChoice(RefreshRateWay.Forced, maxRate, "the system says the display does not support adaptive refresh")
            else -> RefreshRateChoice(RefreshRateWay.Forced, maxRate, "this Android version can not say whether the display supports it")
        }
    }
}

/**
 * Asks only where the question exists, from Android 16 on. Android 15 may have such a display but has no public
 * way to say so. A phone whose system fails to answer counts as one that can not.
 */
fun adaptiveAnswer(sdk: Int = Build.VERSION.SDK_INT, ask: () -> Boolean): AdaptiveAnswer {
    if (sdk < Build.VERSION_CODES.BAKLAVA) return AdaptiveAnswer.CanNotAnswer
    return try {
        if (ask()) AdaptiveAnswer.Yes else AdaptiveAnswer.No
    } catch (_: RuntimeException) {
        AdaptiveAnswer.CanNotAnswer
    } catch (_: LinkageError) {
        AdaptiveAnswer.CanNotAnswer
    }
}
