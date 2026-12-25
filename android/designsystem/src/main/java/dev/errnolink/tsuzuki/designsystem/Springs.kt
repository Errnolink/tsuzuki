package dev.errnolink.tsuzuki.designsystem

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.FloatAnimationSpec
import androidx.compose.animation.core.FloatSpringSpec
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * The app's one spring vocabulary (02-MOTION-SPEC §2). Every named spring lives here — Kasane's
 * response/damping conversions, the M3 spatial pair, and the physical TsuzukiMotion trio — so call
 * sites never define their own. Values are frozen at each spring's historical numbers; changing a
 * feel means changing it here, once.
 */
object KasaneSprings {
    /** lens.js FAST — M3E FastSpatial (k 800, ζ .6): presses and thumb moves, one visible bounce. */
    const val FastSpatialDamping = 0.6f
    const val FastSpatialStiffness = 801f

    /** Kasane `.bouncy` — control selection moves (the segmented lens). Response 0.42. */
    const val BouncyDamping = 0.68f
    const val BouncyStiffness = 224f

    /** Kasane `.snap` — back to rest after a cancelled gesture. Response 0.32. */
    const val SnapDamping = 0.86f
    const val SnapStiffness = 386f

    /** Kasane `.nav` — bar folds and the accessory move: critically damped, response 0.42. */
    const val NavDamping = 1f
    const val NavStiffness = 224f

    /** Kasane loader morph — 200 / 0.6, the M3E shape spring (may overshoot). */
    const val MorphDamping = 0.6f
    const val MorphStiffness = 987f

    /** Kasane nav `.nav` for bar folds; reduced motion snaps. */
    fun <T> nav(reduced: Boolean): FiniteAnimationSpec<T> =
        if (reduced) snap() else spring(dampingRatio = NavDamping, stiffness = NavStiffness)

    fun <T> fastSpatial(reduced: Boolean): FiniteAnimationSpec<T> =
        if (reduced) snap() else spring(dampingRatio = FastSpatialDamping, stiffness = FastSpatialStiffness)

    fun <T> bouncy(reduced: Boolean): FiniteAnimationSpec<T> =
        if (reduced) snap() else spring(dampingRatio = BouncyDamping, stiffness = BouncyStiffness)

    fun <T> settle(reduced: Boolean): FiniteAnimationSpec<T> =
        if (reduced) snap() else spring(dampingRatio = SnapDamping, stiffness = SnapStiffness)

    /** M3 spatial fast (k 700, ζ 0.9): presses, toggles, thumb moves, menu close. */
    fun <T> spatialFast(reduced: Boolean): FiniteAnimationSpec<T> =
        if (reduced) snap() else spring(dampingRatio = 0.9f, stiffness = 700f)

    /** M3 spatial soft (k 380, ζ 0.9): menus, morphs, search, selection bar. */
    fun <T> spatialSoft(reduced: Boolean): FiniteAnimationSpec<T> =
        if (reduced) snap() else spring(dampingRatio = 0.9f, stiffness = 380f)

    /** The press shape's release: the spatial-fast numbers under a name that says what it is for. */
    fun <T> pressRelease(reduced: Boolean): FiniteAnimationSpec<T> = spatialFast(reduced)

    /** Effects never overshoot: a Short4 Standard tween that rides spring-driven geometry. */
    fun <T> effects(): FiniteAnimationSpec<T> = tween(M3Motion.Short4, easing = M3Motion.Standard)

    /**
     * TsuzukiMotion's physical springs, kept at their k/c/mass numbers: press is stiffness 420,
     * damping 34, mass 0.7 (k 600, ζ ≈ 0.991 — critically damped); tab 400/38 (ζ 0.95).
     */
    fun <T> press(): SpringSpec<T> = physicalSpring(420f, 34f, 0.7f)

    fun <T> tab(): SpringSpec<T> = physicalSpring(400f, 38f)

    /** A sheet on its way, in pixels. [response] is one of [M3Motion.Calm]. */
    fun sheet(response: Float): SpringSpec<Float> = calm(response, threshold = 0.5f)

    /** Library filter menu rows (former MenuRowSpring): k 400 (Spring.StiffnessMediumLow), ζ 0.9. */
    fun <T> menuRow(): SpringSpec<T> = spring(dampingRatio = 0.9f, stiffness = 400f)

    /** Details hero glow pop (former GlowPopSpec): k 250, ζ 0.85. */
    fun <T> glowPop(): SpringSpec<T> = spring(dampingRatio = 0.85f, stiffness = 250f)

    /** Post-merge menu wobble (former WobbleSpring): k 900, ζ 0.5 — one bulge that rings out. */
    fun <T> wobble(): SpringSpec<T> = spring(dampingRatio = 0.5f, stiffness = 900f)

    /** Selection-mode check morph (former SelectionCheckSpring): k 816 (response 0.22 s), ζ 1. */
    fun <T> selectionCheck(): SpringSpec<T> = spring(dampingRatio = 1f, stiffness = 816f)

    /** Morphing search flight (former SearchFlightSpring): ζ 1 — never dips past either end. */
    fun <T> searchFlight(): SpringSpec<T> = calm(M3Motion.Calm.SearchField)

    /**
     * Kasane's SwiftUI-style springs (response in seconds, damping ratio) as Compose stiffness:
     * k = (2π / response)².
     */
    fun kasaneStiffness(responseSeconds: Float): Float =
        (2.0 * PI / responseSeconds.toDouble()).pow(2.0).toFloat()

    /** A spring without a bounce that takes [response] seconds, one of [M3Motion.Calm]. */
    private fun <T> calm(response: Float, threshold: T? = null): SpringSpec<T> = spring(1f, kasaneStiffness(response), threshold)

    /**
     * The title zoom (outside review 2026-11-19, from Apple's duration/bounce springs): no bounce,
     * one progress value for every layer. Snappy 0.36 s open and 0.30 s close. All of them land
     * without a last step, see [LandingSpring].
     */
    fun zoomOpen(): FloatAnimationSpec = LandingSpring(dampingRatio = 1f, stiffness = kasaneStiffness(0.36f))

    /** Close from the back button: 0.30 s, no bounce. */
    fun zoomBack(): FloatAnimationSpec = LandingSpring(dampingRatio = 1f, stiffness = kasaneStiffness(0.30f))

    /** Close after a committed swipe: 0.28 s with a touch of bounce (0.1), carrying the finger's speed. */
    fun zoomCommit(): FloatAnimationSpec = LandingSpring(dampingRatio = 0.9f, stiffness = kasaneStiffness(0.28f))

    /**
     * What drops out from under something and goes back into it: the status card. As good as there after 0.32 s, back in 0.26 s. [threshold] is in the unit that moves.
     */
    fun drop(opening: Boolean, reduced: Boolean, threshold: Float): AnimationSpec<Float> =
        if (reduced) snap() else spring(1f, kasaneStiffness(if (opening) 0.34f else 0.28f), threshold)

    /** A title's chapters in the Feed drop out from under its cover and go back into it, in pixels. */
    fun day(opening: Boolean, reduced: Boolean): AnimationSpec<Float> =
        if (reduced) snap() else calm(if (opening) M3Motion.Calm.DayOpen else M3Motion.Calm.DayClose, threshold = 0.5f)

    /** A cancelled swipe snaps back: 0.26 s, no bounce. */
    fun zoomSnap(): FloatAnimationSpec = LandingSpring(dampingRatio = 1f, stiffness = kasaneStiffness(0.26f))

    @Composable
    fun <T> bouncy(): FiniteAnimationSpec<T> = bouncy(TsuzukiTheme.motion.reduced)

    private fun <T> physicalSpring(stiffness: Float, damping: Float, mass: Float = 1f): SpringSpec<T> =
        spring(stiffness = stiffness / mass, dampingRatio = damping / (2f * sqrt(stiffness * mass)))
}

/** Keeps this on its way to wherever [target] is, from where it stands and at the speed it has. Does not return. */
suspend fun Animatable<Float, AnimationVector1D>.chase(spec: (target: Float) -> AnimationSpec<Float>, target: () -> Float): Unit = coroutineScope {
    snapshotFlow(target).collect { to -> launch { animateTo(to, spec(to)) } }
}

/**
 * A spring on a 0..1 progress that arrives where it is going. A plain spring stops once it is
 * within 1 % of its target and jumps the rest; on a card that grows to the whole screen that is a
 * step of about 25 px in the last frame. Here the last tenth closes in on the target, so the end
 * is reached in the same time and at no speed. It starts, reverses and hands on its velocity like
 * the spring it wraps.
 */
class LandingSpring(dampingRatio: Float, stiffness: Float) : FloatAnimationSpec {
    private val spring = FloatSpringSpec(dampingRatio, stiffness, LandingEnd)

    override fun getDurationNanos(initialValue: Float, targetValue: Float, initialVelocity: Float): Long =
        spring.getDurationNanos(initialValue, targetValue, initialVelocity)

    override fun getEndVelocity(initialValue: Float, targetValue: Float, initialVelocity: Float): Float = 0f

    override fun getValueFromNanos(playTimeNanos: Long, initialValue: Float, targetValue: Float, initialVelocity: Float): Float {
        val left = targetValue - spring.getValueFromNanos(playTimeNanos, initialValue, targetValue, initialVelocity)
        return targetValue - left * landingShare(abs(left))
    }

    override fun getVelocityFromNanos(playTimeNanos: Long, initialValue: Float, targetValue: Float, initialVelocity: Float): Float {
        val left = abs(targetValue - spring.getValueFromNanos(playTimeNanos, initialValue, targetValue, initialVelocity))
        val velocity = spring.getVelocityFromNanos(playTimeNanos, initialValue, targetValue, initialVelocity)
        // The slope of the line above: d(left * share) / d(left).
        val t = ((left - LandingEnd) / (LandingStart - LandingEnd)).coerceIn(0f, 1f)
        val slope = 6f * t * (1f - t) / (LandingStart - LandingEnd)
        return velocity * (landingShare(left) + left * slope)
    }
}

/** How much of the distance that is [left] still shows: all of it until the last tenth, none at the end. */
private fun landingShare(left: Float): Float {
    val t = ((left - LandingEnd) / (LandingStart - LandingEnd)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/**
 * A page that slides: a spring without a bounce that lasts [response] seconds, one of [M3Motion.Calm]. It
 * runs on to half a percent of its way, and that little is spread over the whole of it, so nothing speeds
 * up near the end and the last frame does not step.
 */
class SlideSpring(response: Float) : FloatAnimationSpec {
    private val spring = FloatSpringSpec(1f, KasaneSprings.kasaneStiffness(response), 0.005f)

    override fun getDurationNanos(initialValue: Float, targetValue: Float, initialVelocity: Float): Long =
        spring.getDurationNanos(initialValue, targetValue, initialVelocity)

    override fun getEndVelocity(initialValue: Float, targetValue: Float, initialVelocity: Float): Float = 0f

    override fun getValueFromNanos(playTimeNanos: Long, initialValue: Float, targetValue: Float, initialVelocity: Float): Float {
        val end = getDurationNanos(initialValue, targetValue, initialVelocity)
        if (playTimeNanos >= end) return targetValue
        val short = targetValue - spring.getValueFromNanos(end, initialValue, targetValue, initialVelocity)
        val t = playTimeNanos / end.toFloat()
        return spring.getValueFromNanos(playTimeNanos, initialValue, targetValue, initialVelocity) + short * t * t * (3f - 2f * t)
    }

    override fun getVelocityFromNanos(playTimeNanos: Long, initialValue: Float, targetValue: Float, initialVelocity: Float): Float {
        val end = getDurationNanos(initialValue, targetValue, initialVelocity)
        if (playTimeNanos >= end) return 0f
        val short = targetValue - spring.getValueFromNanos(end, initialValue, targetValue, initialVelocity)
        val t = playTimeNanos / end.toFloat()
        return spring.getVelocityFromNanos(playTimeNanos, initialValue, targetValue, initialVelocity) + short * 6f * t * (1f - t) / (end / 1e9f)
    }
}

private const val LandingStart = 0.1f
private const val LandingEnd = 0.01f
