package dev.errnolink.tsuzuki.polish

import android.app.Activity
import android.graphics.Rect
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import androidx.window.layout.WindowInfoTrackerDecorator
import androidx.window.layout.WindowLayoutInfo
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** A fold as Android describes it, in window pixels. */
internal data class SampleFold(
    override val bounds: Rect,
    override val state: FoldingFeature.State = FoldingFeature.State.HALF_OPENED,
    override val orientation: FoldingFeature.Orientation = FoldingFeature.Orientation.VERTICAL,
    /** A hinge between two screens. Glass that bends hides nothing. */
    val hinge: Boolean = false,
) : FoldingFeature {
    override val occlusionType get() = if (hinge) FoldingFeature.OcclusionType.FULL else FoldingFeature.OcclusionType.NONE

    // As in Jetpack's own feature: a hinge, or glass that is half closed.
    override val isSeparating get() = hinge || state == FoldingFeature.State.HALF_OPENED
}

/** What the system says about the fold of the window. It can change while an activity is open and stays for the next one. */
internal object SampleFolds {
    private val layout = MutableStateFlow(WindowLayoutInfo(emptyList()))

    /** Whether somebody asked. */
    var asked = 0
        private set

    fun install() {
        asked = 0
        WindowInfoTracker.overrideDecorator(object : WindowInfoTrackerDecorator {
            override fun decorate(tracker: WindowInfoTracker) = object : WindowInfoTracker {
                override fun windowLayoutInfo(activity: Activity): Flow<WindowLayoutInfo> = layout.also { asked++ }
            }
        })
    }

    fun set(fold: SampleFold?) { layout.value = WindowLayoutInfo(listOfNotNull(fold)) }

    fun remove() {
        set(null)
        WindowInfoTracker.reset()
    }

    /** An upright fold [gap] pixels wide in the middle of [room], whose density is 2. */
    fun middle(room: Room, gap: Int, hinge: Boolean = gap > 0, state: FoldingFeature.State = FoldingFeature.State.HALF_OPENED) =
        SampleFold(Rect(room.width - gap / 2, 0, room.width + gap / 2, room.height * 2), state, hinge = hinge)
}
