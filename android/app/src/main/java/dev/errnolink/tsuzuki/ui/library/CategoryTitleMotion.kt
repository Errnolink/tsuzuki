package dev.errnolink.tsuzuki.ui.library

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.util.lerp
import dev.errnolink.tsuzuki.designsystem.M3Motion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** The other names, as a part of the size of the one in front. */
internal const val OtherNameScale = 0.65f

/** A name can be read from this alpha on. */
private const val Readable = 0.15f

/**
 * Where the names of the open row stand, in pixels from the front of the title: [starts] by place in
 * [row], and by place too how wide each name is in the large size, [whole] and [cut] to its room.
 */
internal data class CategoryPlaces(
    val row: List<Int>,
    val scroll: ScrollState,
    val starts: List<Float>,
    val whole: List<Float>,
    val cut: List<Float>,
    /** The room between two names. */
    val gap: Float,
    /** How far a name slides while it comes or goes. Less than [gap], so it never reaches the next one. */
    val slide: Float,
)

/** Travel and visibility of one name. Position and size are where it belongs plus what is left of the way there. */
@Stable
private class NameMotion(front: Boolean, seen: Float) {
    /** Belongs to the front of the title, whatever the row is scrolled to; otherwise to its place in the row. */
    var front by mutableStateOf(front)
    val seen = Animatable(seen)
    val travel = Animatable(1f)
    var fromX by mutableFloatStateOf(0f)
    var fromScale by mutableFloatStateOf(0f)
}

/**
 * The one movement behind opening, closing and picking. The names that stay behind fade first, the
 * one that leads goes to the front on [M3Motion.InOut] and the bracket comes in with it, all within
 * [M3Motion.Medium3]. Every change starts from what is on screen, so it can be cut short at any point.
 * All of it is read while drawing.
 */
@Stable
internal class CategoryTitleMotion(first: Int, private val scope: CoroutineScope) {
    /** The names on screen, also while they leave. */
    var row by mutableStateOf(listOf(first))
        private set
    private var lead by mutableStateOf(first)
    private val names = mutableStateMapOf(first to NameMotion(front = true, seen = 1f))

    /** The row keeps the scroll it had until its names are gone. */
    var scroll by mutableStateOf(ScrollState(0))
        private set

    /**
     * The row as it was last composed. Drawing goes by this and never by [row]: a frame can be drawn
     * between a change of [row] and its composition.
     */
    var places by mutableStateOf(CategoryPlaces(listOf(first), scroll, listOf(0f), listOf(0f), listOf(0f), 0f, 0f))
    private val bracket = Animatable(1f)
    private var bracketFrom by mutableFloatStateOf(Float.NaN)

    /** How much the name goes with a swipe of the covers. */
    private val follow = Animatable(1f)

    val resting: Boolean get() = row.size == 1
    private val alone: Boolean get() = places.row.size == 1
    val scrolled: Int get() = if (alone) 0 else places.scroll.value
    val bracketAlpha: Float get() = bracket.value
    val swiped: Float get() = follow.value

    private fun inRow(index: Int) = places.row.first() == index

    /** From the front of the title, before the row is scrolled. */
    fun x(index: Int): Float {
        if (alone) return 0f
        val name = names[index] ?: return 0f
        val rest = if (name.front) 0f else places.of(index, places.starts) - scrolled
        val slide = if (name.front || inRow(index)) 0f else (1f - name.seen.value) * places.slide
        return rest - slide + name.fromX * (1f - name.travel.value)
    }

    fun scale(index: Int): Float {
        if (alone) return 1f
        val name = names[index] ?: return 1f
        return restScale(index, name) + name.fromScale * (1f - name.travel.value)
    }

    private fun restScale(index: Int, name: NameMotion) = if (name.front || inRow(index)) 1f else OtherNameScale

    /** 0 while the name is small and written out, 1 when it is large and cut to its room. */
    fun cut(index: Int): Float = ((scale(index) - OtherNameScale) / (1f - OtherNameScale)).coerceIn(0f, 1f)

    private fun width(index: Int): Float =
        scale(index) * lerp(places.of(index, places.whole), places.of(index, places.cut), cut(index))

    fun alpha(index: Int): Float {
        if (alone) return 1f
        val seen = names[index]?.seen?.value ?: return 0f
        val leader = names[lead] ?: return seen
        if (index != lead) {
            // Nothing stays readable in the way of the name that travels.
            return if (leader.travel.value < 1f) seen * apart(index, lead) else seen
        }
        if (leader.travel.value < 1f) return seen
        // A name that appears at the front waits for the one that still stands there.
        var free = 1f
        for (other in places.row) {
            val left = names[other] ?: continue
            if (other == lead || !left.front) continue
            free = minOf(free, 1f - (1f - apart(other, lead)) * (left.seen.value / Readable).coerceAtMost(1f))
        }
        return seen * free
    }

    /**
     * Where the last name that can be read ends. The buttons that wait for this need a few frames to
     * appear, so a name that travels counts as [ahead] further along.
     */
    fun end(ahead: Float): Float = places.row.maxOf {
        when {
            alpha(it) <= Readable -> 0f
            it == lead && (names[it]?.travel?.value ?: 1f) < 1f -> x(it) + width(it) - ahead
            else -> x(it) + width(it)
        }
    }

    /** 1 with the usual room between two names, 0 when they touch. */
    private fun apart(a: Int, b: Int): Float {
        val room = maxOf(x(a) - x(b) - width(b), x(b) - x(a) - width(a))
        return (room / (places.gap * 0.6f).coerceAtLeast(1f)).coerceIn(0f, 1f)
    }

    /** The bracket stands behind the leading name; when another name takes over in place, it slides across. */
    fun bracketShift(): Float {
        val leader = names[lead]
        if (alone || bracketFrom.isNaN() || leader == null || leader.travel.value < 1f) return 0f
        return (bracketFrom - x(lead) - width(lead)) * (1f - leader.seen.value)
    }

    /** Goes to the state asked for and returns when it is there. */
    suspend fun go(open: Boolean, order: List<Int>, next: Int, followsCovers: Boolean, newScroll: ScrollState, reduced: Boolean) {
        fun Animatable<Float, AnimationVector1D>.to(target: Float, spec: FiniteAnimationSpec<Float>) {
            if (targetValue == target && (isRunning || value == target)) return
            // Not in the caller, which ends with the next change: a movement whose goal stays goes on.
            scope.launch(start = CoroutineStart.UNDISPATCHED) { animateTo(target, if (reduced) snap() else spec) }
        }
        fun Animatable<Float, AnimationVector1D>.leave() = to(0f, tween(M3Motion.Short3, easing = M3Motion.Standard))
        fun Animatable<Float, AnimationVector1D>.enter() =
            to(1f, tween(M3Motion.Medium2, M3Motion.Short1, M3Motion.Standard))

        follow.to(if (followsCovers && !open) 1f else 0f, tween(M3Motion.Short2, easing = M3Motion.Standard))
        if (next != lead) {
            if (resting && followsCovers && !open) {
                // The swipe has faded the old name out and brings this one in.
                names[next] = NameMotion(front = true, seen = 1f)
                lead = next
                row = listOf(next)
            } else {
                bracketFrom = x(lead) + width(lead)
                names[lead]?.travel?.let { if (it.value < 1f) it.stop() }
                if (next !in row) {
                    names[next] = NameMotion(front = true, seen = 0f)
                    row = row + next
                }
                lead = next
            }
        }
        val leader = names.getOrPut(lead) { NameMotion(front = true, seen = 1f) }
        val others = row - lead
        if (open) {
            // Names on their way out can only turn round while they still stand where they will stand again.
            if (row != order || others.any { names[it]?.front == true } || leader.front && scroll.value != 0) {
                others.forEach { names[it]?.seen?.leave() }
                snapshotFlow { others.all { (names[it]?.seen?.value ?: 0f) == 0f } }.first { it }
                (order - lead).forEach { names[it] = NameMotion(front = false, seen = 0f) }
                scroll = newScroll
                row = order
            }
            leader.seen.enter()
            (order - lead).forEach { names[it]?.seen?.enter() }
            bracket.to(0f, tween(M3Motion.Short2, easing = M3Motion.Standard))
            snapshotFlow { places.row == order && places.scroll === scroll }.first { it }
            // First in the row and at its start is the same place, and from here it scrolls with the others.
            leader.front = false
            return
        }
        others.forEach { names[it]?.seen?.leave() }
        if (!leader.front) {
            val x = x(lead)
            val scale = scale(lead) - 1f
            leader.front = true
            if (leader.seen.value > 0f && (x != 0f || scale != 0f)) {
                leader.fromX = x
                leader.fromScale = scale
                leader.travel.snapTo(0f)
                leader.travel.to(1f, tween(M3Motion.Medium3, easing = M3Motion.InOut))
            }
        }
        // Stopped on the way when another name took over, and asked for again.
        leader.travel.to(1f, tween(M3Motion.Medium3, easing = M3Motion.InOut))
        leader.seen.enter()
        bracket.to(1f, tween(M3Motion.Medium1, M3Motion.Short2, M3Motion.Standard))
        snapshotFlow {
            leader.travel.value == 1f && leader.seen.value == 1f && bracket.value == 1f &&
                others.all { (names[it]?.seen?.value ?: 0f) == 0f }
        }.first { it }
        bracketFrom = Float.NaN
        row = listOf(lead)
    }

    private fun CategoryPlaces.of(index: Int, values: List<Float>): Float =
        row.indexOf(index).let { if (it < 0) 0f else values[it] }
}
