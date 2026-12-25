package dev.errnolink.tsuzuki.ui.shell

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.calculateTargetValue
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import dev.errnolink.tsuzuki.data.library.EarlierFinds
import dev.errnolink.tsuzuki.sync.SyncActivity
import eu.kanade.tachiyomi.data.LibraryUpdateStatus
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

/** How the page answers the finger. Everything in dp. */
internal object PullTravel {
    private const val Reach = 235f
    private const val Give = 250f

    /** From here on letting go starts an update. */
    const val Trigger = 92f

    /** From here on letting go shows what already runs. */
    const val Peek = 40f

    /** Letting go this far above where the page rests closes the gap. */
    const val Leave = 22f

    /** A finger this fast upwards closes it whatever the way, in dp a second. */
    const val LeaveSpeed = 500f

    /** Below the open gap the page follows at a quarter. */
    private const val Beyond = 0.25f

    /** How far the finger has come when the page is at [y]; [rest] is 0 for a closed gap. */
    fun finger(y: Float, rest: Float): Float = when {
        rest <= 0f -> -Give * ln(1f - (y / Reach).coerceAtMost(0.98f))
        y <= rest -> y
        else -> rest + (y - rest) / Beyond
    }

    fun page(finger: Float, rest: Float): Float = when {
        finger <= 0f -> 0f
        rest <= 0f -> Reach * (1f - exp(-finger / Give))
        finger <= rest -> finger
        else -> rest + (finger - rest) * Beyond
    }
}

/**
 * The gap above a page, and everything that is said there. The app has one for updates and syncing, which Library, Feed
 * and the release calendar share; a page that loads its own things has its own, see [ShellRefresh].
 * The finger, the springs and the work all move the page through this one object, so it can be caught at
 * any time and never has two owners. All lengths are in dp.
 */
@Stable
class PullPanelState internal constructor(open: Boolean = false) {
    /** How far the page is down now. Read it in drawing only. */
    var y by mutableFloatStateOf(0f)
        private set

    /** The gap is open, or on its way there. */
    var shown by mutableStateOf(open)
        private set

    /** The finger has the page. */
    internal var held by mutableStateOf(false)
        private set

    /** The gap's own heights, once its text has been measured: one line, and the covers under it. */
    internal var lineRoom by mutableFloatStateOf(59f)
    internal var coverRoom by mutableFloatStateOf(160f)

    /** What the line over the covers of an earlier update adds to [coverRoom]; 0 without them. */
    internal var labelRoom by mutableFloatStateOf(0f)

    internal var facts by mutableStateOf(PullFacts())
        private set

    /** What the gap keeps saying while it closes. */
    private var leaving by mutableStateOf<PullNote?>(null)

    /** Every take and every release, so that a finger that comes back within a frame still stops the page. */
    private var turn by mutableIntStateOf(0)
    internal var velocity = 0f
        private set

    /** Swiped away: what runs now goes on unseen until it is pulled out or something new is asked for. */
    private var hushed = false

    /** An update that began by itself while the gap showed something else. It stands aside until a pull looks at it. */
    private var unasked: LibraryUpdateStatus.Run.Working? = null

    private var asked by mutableStateOf<Ask?>(null)

    /** [Sync]: a sync that failed is tried again, alone. */
    private enum class Ask { Start, Look, Sync }

    /** True while the page shows its first line and nothing covers it. Set by the page that is on screen. */
    internal var atTop: () -> Boolean by mutableStateOf({ false })

    /** The pages that show this gap, the one on top last. The others lie under it, or are on their way out. */
    private val pages = mutableListOf<PullOwner>()

    internal fun enter(page: PullOwner) { pages += page; front() }

    internal fun exit(page: PullOwner) { pages -= page; front() }

    internal fun isFront(page: PullOwner): Boolean = pages.lastOrNull() === page

    private fun front() {
        val page = pages.lastOrNull()
        atTop = page?.atTop ?: { false }
        onAsk = page?.ask ?: {}
    }

    internal val note: PullNote
        get() {
            leaving?.let { if (!it.kind.running) return it }
            val now = pullNote(facts)
            // A finger that opens the gap looks at an update that runs, not at an old result. A sync does not stand in its way.
            return if (shown || now.kind.updating) now else leaving ?: now.takeIf { it.kind == PullKind.Pull } ?: PullNote(PullKind.Pull, words = facts.words)
        }

    internal val rest: Float get() = if (!shown) 0f else if (note.covers) coverRoom + labelRoom else lineRoom

    /** Letting go now starts an update. Read in composition, so it must not change with every step of the finger. */
    internal val armed by derivedStateOf { held && !shown && y >= PullTravel.Trigger && note.kind == PullKind.Pull }

    /** What the last update found, when it is recent enough to be shown by one that starts now. */
    internal var earlier: () -> EarlierFinds? = { null }

    internal var onAsk: () -> Unit = {}
    internal var onCancel: (sync: Boolean) -> Unit = {}
    internal var onRetry: (updateIds: List<Long>?, sync: Boolean) -> Unit = { _, _ -> }

    // The finger

    /** Takes the page where it is, also in the middle of a spring. */
    internal fun hold() {
        if (held) return
        held = true
        velocity = 0f
        turn++
    }

    /** Moves the page with the finger and returns what it took of [delta]. */
    internal fun drag(delta: Float): Float {
        if (delta > 0 && !shown) leaving = null
        if (delta > 0) lookAside()
        val from = PullTravel.finger(y, rest)
        val to = (from + delta).coerceAtLeast(0f)
        hold()
        y = PullTravel.page(to, rest)
        return to - from
    }

    /** The finger has let go. True when the gap closes. */
    internal fun release(speed: Float): Boolean {
        if (!held) return false
        val open = shown
        velocity = speed
        if (!open) {
            when {
                pullNote(facts).kind.updating && y >= PullTravel.Peek -> show()
                armed -> ask()
            }
        } else if (y < rest - PullTravel.Leave || y < rest && speed < -PullTravel.LeaveSpeed) {
            leave()
        }
        held = false
        turn++
        return open && !shown
    }

    /** Takes the page the rest of the way up at the speed of the finger, and returns the speed that is left for the list. */
    internal suspend fun flingShut(speed: Float, decay: DecayAnimationSpec<Float>): Float {
        val from = y
        if (from <= 0f) return speed
        if (decay.calculateTargetValue(from, speed) > 0f) return 0f
        val mine = ++turn
        held = true
        var left = speed
        try {
            AnimationState(from, speed).animateDecay(decay) {
                if (turn != mine) {
                    left = 0f
                    cancelAnimation()
                    return@animateDecay
                }
                y = value.coerceAtLeast(0f)
                left = this.velocity
                if (value <= 0f) cancelAnimation()
            }
        } finally {
            if (turn == mine) {
                held = false
                velocity = if (y > 0f) left else 0f
                turn++
            }
        }
        return left
    }

    internal val moving: Boolean get() = !held && abs(y - rest) > 1f

    /** The page's own way: to where it rests, with the speed it has. */
    internal suspend fun move(reduced: Boolean) {
        snapshotFlow { Triple(turn, held, rest) }.collectLatest { (mine, held, rest) ->
            if (held) return@collectLatest
            if (y != rest) {
                animate(y, rest, velocity, if (reduced) Calm else Spring) { value, speed ->
                    if (turn != mine) return@animate
                    y = value.coerceAtLeast(0f)
                    velocity = speed
                }
            }
            velocity = 0f
            if (rest == 0f) leaving = null
        }
    }

    // What it says

    private fun show() {
        leaving = null
        hushed = false
        shown = true
    }

    private fun ask() {
        asked = Ask.Start
        // An old result has had its time.
        see()
        facts = facts.copy(waiting = true, earlier = earlier())
        show()
        onAsk()
    }

    /** For those who don't pull: a screen reader, or a button of the page. */
    internal fun start() {
        if (pullNote(facts).kind.updating) show() else ask()
    }

    /** A pull looks at what began by itself: from now on it is what the gap says. */
    private fun lookAside() {
        val run = unasked ?: return
        unasked = null
        facts = facts.copy(update = run)
    }

    /** An update was asked for while something runs. */
    internal fun look() {
        lookAside()
        if (!pullNote(facts.copy(waiting = false)).kind.running) {
            asked = Ask.Look
            facts = facts.copy(waiting = true, earlier = earlier())
        }
        show()
    }

    /** Closes the gap. What was said has been read; what runs goes on. */
    fun leave() {
        if (!shown) return
        close(pullNote(facts))
        see()
    }

    /** A result that needs nobody has been up long enough. What waited behind it takes its place. */
    internal fun passed() {
        val now = pullNote(facts)
        if (!shown || !now.kind.passing) return
        if (now.kind == PullKind.Synced) SeenResults.sync = facts.sync else SeenResults.update = facts.update
        val next = facts.copy(seenUpdate = SeenResults.update, seenSync = SeenResults.sync)
        if (pullNote(next).kind == PullKind.Pull) close(now)
        facts = next
    }

    private fun close(saying: PullNote) {
        // What began by itself goes on unseen from here, as if the gap had been closed when it began.
        lookAside()
        leaving = saying
        shown = false
        // With nothing left to run there is nothing to keep quiet about. A quiet sync was never on show and may still bring something.
        hushed = asked != null || facts.update is LibraryUpdateStatus.Run.Working || facts.sync.let { it is SyncActivity.Working && it.userStarted }
    }

    internal fun cancel() {
        val now = pullNote(facts)
        val sync = now.kind == PullKind.Syncing || asked == Ask.Sync
        asked = null
        close(now)
        facts = facts.copy(waiting = false, syncWaiting = false)
        onCancel(sync)
    }

    internal fun retry() {
        val now = pullNote(facts)
        val sync = now.kind == PullKind.SyncBroken
        val ids = now.misses.map { it.cover.mangaId }.takeIf { it.isNotEmpty() && now.kind == PullKind.Found }
        asked = if (sync) Ask.Sync else Ask.Start
        see()
        facts = facts.copy(waiting = !sync, syncWaiting = sync, earlier = earlier())
        onRetry(ids, sync)
    }

    /** The gap is open for work that has not shown itself, or has ended since. */
    internal val lookingForNothing: Boolean get() = asked == Ask.Look || asked == Ask.Sync && facts.sync !is SyncActivity.Working || facts.load != null && facts.waiting

    /** Nobody took the wish: the work never began, or what ran has ended. */
    internal fun giveUp() {
        asked = null
        val before = pullNote(facts)
        // A load that failed so fast that nobody saw it begin still says so.
        facts = facts.copy(waiting = false, syncWaiting = false, seenLoad = false)
        if (shown && pullNote(facts).kind == PullKind.Pull) close(before)
    }

    /** For a page that loads its own things, before anything else. A failure from before is on the page already. */
    internal fun begin(load: PullLoad, words: PullWords, cancel: Boolean) {
        facts = PullFacts(load = load, seenLoad = !shown, words = words, cancel = cancel)
        if (shown && pullNote(facts).kind == PullKind.Pull) shown = false
    }

    /** What the page loads has another name. What was said about the last one goes, when it is [another] thing altogether. */
    internal fun call(words: PullWords, cancel: Boolean, another: Boolean) {
        if (another) leave()
        if (facts.words != words || facts.cancel != cancel) facts = facts.copy(words = words, cancel = cancel)
    }

    /** What the page loads has moved on. It opens nothing by itself: only a pull does. */
    internal fun take(load: PullLoad) {
        val before = facts
        if (load == before.load) return
        asked = null
        // It ends while the finger pulls it out: the reader is looking at it.
        if (load is PullLoad.Failed && held && !shown && y > 0f) show()
        facts = before.copy(load = load, waiting = false, seenLoad = !shown)
        // Done, without a word.
        if (shown && pullNote(facts).kind == PullKind.Pull) close(pullNote(before))
    }

    /** Results that ended before this screen existed are old news, unless the gap was open for them. */
    internal fun begin(update: LibraryUpdateStatus.Run, sync: SyncActivity.State) {
        unasked = null
        if (!shown) {
            if (update is LibraryUpdateStatus.Run.Done || update is LibraryUpdateStatus.Run.Failed) SeenResults.update = update
            if (sync is SyncActivity.Done) SeenResults.sync = sync
        }
        facts = PullFacts(update, sync, seenUpdate = SeenResults.update, seenSync = SeenResults.sync)
        if (shown && pullNote(facts).kind == PullKind.Pull) shown = false
    }

    /** The work has moved on. */
    internal fun take(latest: LibraryUpdateStatus.Run, sync: SyncActivity.State, showUpdates: Boolean = true, showSync: Boolean = true) {
        val before = facts
        // An update that began by itself under an open gap replaces nothing that is on show: it stands aside until a pull
        // looks at it, and how it ended is never said over what the reader has.
        val update = when {
            latest.userStarted -> latest.also { unasked = null }
            unasked != null -> before.update.also { if (latest !is LibraryUpdateStatus.Run.Working) unasked = null }
            shown && latest is LibraryUpdateStatus.Run.Working && before.update !is LibraryUpdateStatus.Run.Working -> before.update.also { unasked = latest }
            else -> latest
        }
        val working = update is LibraryUpdateStatus.Run.Working
        val syncing = sync is SyncActivity.Working && sync.userStarted
        val startsNow = working && before.update !is LibraryUpdateStatus.Run.Working
        val syncStartsNow = syncing && before.sync !is SyncActivity.Working
        val syncEnds = sync !== before.sync && (sync is SyncActivity.Failed || sync is SyncActivity.Done)
        val updateEnds = update !== before.update && (update is LibraryUpdateStatus.Run.Failed || update is LibraryUpdateStatus.Run.Done)

        // So quick that its beginning was never seen.
        val atOnce = updateEnds && before.update !is LibraryUpdateStatus.Run.Working && update.userStarted && showUpdates ||
            syncEnds && before.sync !is SyncActivity.Working && sync.userStarted && showSync
        if (atOnce && !shown && !hushed) show()
        // It ends while the finger pulls it out: the reader is looking at it.
        if (held && !shown && y > 0f && updateEnds && pullNote(before).kind.updating) show()

        // The update has come, or the sync that was tried again has ended, either way. How a sync ends is no answer to
        // someone who waits for an update.
        if (working || updateEnds || syncEnds && asked == Ask.Sync) asked = null
        if (updateEnds && !shown) SeenResults.update = update
        if (syncEnds && !shown && (hushed || sync is SyncActivity.Done && sync.brought.isEmpty())) SeenResults.sync = sync
        facts = PullFacts(update, sync, asked == Ask.Start || asked == Ask.Look, SeenResults.update, SeenResults.sync, asked == Ask.Sync, earlier = before.earlier)

        if (!hushed && !shown) {
            if (startsNow && update.userStarted && showUpdates || syncStartsNow && sync.userStarted && showSync) show()
        }
        // Whatever was open has ended without a word, as after a cancel.
        if (shown && pullNote(facts).kind == PullKind.Pull) close(pullNote(before))
        if (hushed && !working && !syncing && asked == null) hushed = false
    }

    /** What nobody asked for, and is worth a look: a sync that brought chapters or needs the reader. */
    internal val pending: Boolean
        get() = !shown && !held && y == 0f && !hushed && pullNote(facts).kind.let { it == PullKind.SyncBroken || it == PullKind.Found }

    internal fun showPending() {
        if (pending) show()
    }

    private fun see() {
        if (facts.update !is LibraryUpdateStatus.Run.Working) SeenResults.update = facts.update
        if (facts.sync !is SyncActivity.Working) SeenResults.sync = facts.sync
        facts = facts.copy(seenUpdate = SeenResults.update, seenSync = SeenResults.sync, seenLoad = facts.load !is PullLoad.Working)
    }

    companion object {
        internal val Spring = spring(dampingRatio = 0.837f, stiffness = 260f, visibilityThreshold = 0.2f)
        internal val Calm: FiniteAnimationSpec<Float> = spring(dampingRatio = 1f, stiffness = 900f, visibilityThreshold = 0.2f)
        internal val Saver = Saver<PullPanelState, Boolean>({ it.shown }, { PullPanelState(it) })
    }
}

/** A page that shows the gap: whether it stands at its top, and what a pull on it starts. */
internal class PullOwner(val atTop: () -> Boolean, val ask: () -> Unit)

val LocalPullPanel = staticCompositionLocalOf<PullPanelState?> { null }

/** Results that were read stay read when the window is made again. */
internal object SeenResults {
    var update: LibraryUpdateStatus.Run? = null
    var sync: SyncActivity.State? = null
}
