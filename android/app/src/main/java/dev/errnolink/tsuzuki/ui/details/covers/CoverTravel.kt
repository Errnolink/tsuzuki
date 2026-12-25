package dev.errnolink.tsuzuki.ui.details.covers

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** The title page, its cover lifted off it, and all covers. Each step back leads to the one before. */
internal enum class CoverStep { Page, Big, Gallery }

/**
 * Where the covers stand between the title page (0), the lifted cover (1) and all covers (2). The finger, a tap, the
 * system's back and the springs all move this one [position], so each can take over from the other midway.
 *
 * @property rise how far the grid comes up from the lifted cover to all covers, in px, so that it stays under the finger.
 * @property height the height of the screen in px, by which a pull down is judged.
 * @property flingSpeed the speed in px/s from which a swipe counts whatever its length.
 */
@Stable
internal class CoverTravel(step: CoverStep = CoverStep.Page) {
    var position by mutableFloatStateOf(step.ordinal.toFloat())
        private set

    /** How far the big cover is pulled down towards the title page, in px. */
    var pull by mutableFloatStateOf(0f)
        private set

    /** The step it rests on or moves to. */
    var step by mutableStateOf(step)
        private set
    var hasGallery by mutableStateOf(step == CoverStep.Gallery)
    var rise = 1f
    var height = 1f
    var flingSpeed = 1000f

    var held = false
        private set
    private var heldFrom = CoverStep.Big
    private var movement: Job? = null

    /** How fast [position] changes by itself, handed on when something else takes over midway. */
    private var speed = 0f
    private var peekFrom: Float? = null

    /** 0 at rest, 1 when the big cover is pulled a whole screen down. */
    val pulled: Float get() = (pull / height).coerceIn(0f, 1f)

    /** A finger takes hold. Nothing to hold while the cover still flies to or from the title page. */
    fun grab(): Boolean {
        if (position < 1f) return false
        movement?.cancel()
        speed = 0f
        held = true
        heldFrom = if (position > 1.5f) CoverStep.Gallery else CoverStep.Big
        return true
    }

    /** Moves with the finger, [dy] px down. Returns how much of it was used. */
    fun drag(dy: Float): Float {
        if (!held) return 0f
        val from = if (position > 1f) (position - 1f) * rise else -pull
        val lowest = if (heldFrom == CoverStep.Gallery) 0f else -height
        val highest = if (hasGallery || position > 1f) rise else 0f
        val to = (from - dy).coerceIn(lowest, highest)
        position = 1f + (to / rise).coerceAtLeast(0f)
        pull = (-to).coerceAtLeast(0f)
        return from - to
    }

    /** The step a finger that lets go at [velocity] px/s, positive downwards, leaves it to. */
    fun target(velocity: Float): CoverStep = when {
        position > 1f -> when {
            velocity <= -flingSpeed -> CoverStep.Gallery
            velocity >= flingSpeed -> CoverStep.Big
            heldFrom == CoverStep.Gallery -> if (position < 2f - Enough) CoverStep.Big else CoverStep.Gallery
            else -> if (position > 1f + Enough) CoverStep.Gallery else CoverStep.Big
        }
        pull > 0f && velocity > -flingSpeed && (velocity >= flingSpeed || pulled > EnoughDown) -> CoverStep.Page
        heldFrom == CoverStep.Gallery && position >= 2f -> CoverStep.Gallery
        else -> CoverStep.Big
    }

    /** Lets go. Returns where it goes from here, for [moveTo]. */
    fun letGo(velocity: Float): CoverStep = target(velocity).also { held = false }

    /** The step before the one it rests on or moves to, or null on the title page. */
    fun back(): CoverStep? = CoverStep.entries.getOrNull(step.ordinal - 1)

    /** Shows a little of where the system's back would lead. */
    fun peekBack(progress: Float) {
        movement?.cancel()
        speed = 0f
        val from = peekFrom ?: position.also { peekFrom = it }
        when (step) {
            CoverStep.Gallery -> position = 1f + (from - 1f).coerceAtLeast(0f) * (1f - Peek * progress)
            // The way it came, so that letting go only goes on with it.
            CoverStep.Big -> if (pull == 0f) position = from.coerceAtMost(1f) * (1f - Peek * progress)
            CoverStep.Page -> Unit
        }
    }

    fun jumpTo(target: CoverStep) {
        movement?.cancel()
        step = target
        speed = 0f
        peekFrom = null
        pull = 0f
        position = target.ordinal.toFloat()
    }

    fun moveTo(target: CoverStep, scope: CoroutineScope, spec: FiniteAnimationSpec<Float>, velocity: Float = 0f, onArrived: () -> Unit = {}) {
        movement?.cancel()
        step = target
        peekFrom = null
        movement = scope.launch {
            coroutineScope {
                // On the way to the title page the cover flies from where the finger left it.
                if (pull > 0f && target != CoverStep.Page) {
                    launch { animate(pull, 0f, animationSpec = spec) { value, _ -> pull = value.coerceAtLeast(0f) } }
                }
                launch {
                    val from = if (velocity == 0f || position < 1f) speed else if (target == CoverStep.Page || pull > 0f) 0f else -velocity / rise
                    val low = if (position < 1f || target == CoverStep.Page) 0f else 1f
                    val high = if (target == CoverStep.Gallery || position > 1f) 2f else 1f
                    animate(position, target.ordinal.toFloat(), from, spec) { value, now ->
                        position = value.coerceIn(low, high)
                        speed = now
                    }
                    speed = 0f
                }
            }
            if (target == CoverStep.Page) pull = 0f
            onArrived()
        }
    }

    private companion object {
        /** The part of the way after which a slow finger has made its mind up. */
        const val Enough = 0.28f
        const val EnoughDown = 0.14f
        const val Peek = 0.12f
    }
}
