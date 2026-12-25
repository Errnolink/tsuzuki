package dev.errnolink.tsuzuki.ui.reader

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import androidx.compose.ui.util.lerp
import kotlin.math.roundToInt

/**
 * How tall the reading sheet is at this moment. The sheet and the reader's page above it both take
 * their size from here, so they move as one and the page is never behind the sheet, not even halfway.
 */
@Stable
internal class SheetRoom {
    private class Leg(val key: Any, val from: Float, val to: Int, done: Boolean) {
        val way = Animatable(if (done) 1f else 0f)
        val height: Float get() = lerp(from, to.toFloat(), way.value).coerceAtLeast(0f)
    }

    private var leg by mutableStateOf<Leg?>(null)
    private var fresh = true

    /** In pixels; zero until the sheet was drawn once. */
    val height: Float get() = leg?.height ?: 0f

    /** The sheet left: the next time it opens at its own height, without a way to it. */
    fun leave() { fresh = true }

    /** The height for a page of the sheet that wants [wanted]. A new page, or one that [glides], gets there on a spring. */
    fun fit(wanted: Int, key: Any, glides: Boolean): Int {
        val now = Snapshot.withoutReadObservation { leg }
        if (now == null || fresh || now.to != wanted || now.key != key) {
            val still = fresh || now == null || (now.key == key && !glides && now.way.targetValue == now.way.value)
            val from = if (still) wanted.toFloat() else Snapshot.withoutReadObservation { now!!.height }
            fresh = false
            leg = Leg(key, from, wanted, done = still)
        }
        return height.roundToInt()
    }

    @Composable
    fun Glide(reduced: Boolean) {
        val at = leg ?: return
        LaunchedEffect(at) {
            if (reduced) at.way.snapTo(1f) else at.way.animateTo(1f, spring(0.9f, 380f))
        }
    }
}

/** Gives the content the height [room] has for it at this moment, from the top down. */
internal fun Modifier.inRoom(room: SheetRoom, key: Any, glides: Boolean): Modifier = clipToBounds().layout { measurable, constraints ->
    val content = measurable.measure(constraints)
    layout(content.width, room.fit(content.height, key, glides).coerceIn(constraints.minHeight, constraints.maxHeight)) { content.place(0, 0) }
}
