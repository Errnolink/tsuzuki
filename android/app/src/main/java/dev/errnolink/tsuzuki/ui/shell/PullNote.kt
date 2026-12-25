package dev.errnolink.tsuzuki.ui.shell

import androidx.compose.runtime.Immutable
import dev.errnolink.tsuzuki.data.library.EarlierFinds
import dev.errnolink.tsuzuki.data.library.MissReason
import dev.errnolink.tsuzuki.data.library.UpdateFind
import dev.errnolink.tsuzuki.data.library.UpdateMiss
import dev.errnolink.tsuzuki.sync.SyncActivity
import eu.kanade.tachiyomi.data.LibraryUpdateStatus

/** What the gap above the page can say. */
internal enum class PullKind(val running: Boolean = false, val passing: Boolean = false) {
    Pull,

    /** Asked for, and not begun. */
    Waiting(running = true),
    Checking(running = true),

    /** MangaDex follows or favourites, which find no chapters. */
    Updating(running = true),
    Syncing(running = true),
    Found,
    Nothing(passing = true),
    Updated(passing = true),
    Synced(passing = true),

    /** The update ended before it was through. */
    Broken,
    SyncBroken,

    /** What the page loads itself. */
    Loading(running = true),
    LoadBroken,
    ;

    /** An update runs or is about to. A sync is no answer to a pull. */
    val updating: Boolean get() = running && this != Syncing
}

@Immutable
internal data class PullNote(
    val kind: PullKind,
    val done: Int = 0,
    val total: Int = 0,
    val finds: List<UpdateFind> = emptyList(),
    val misses: List<UpdateMiss> = emptyList(),
    val missed: Int = misses.size,
    val reason: String? = null,
    /** Why a run that broke off stopped, as far as a reader can use it. */
    val fault: MissReason? = null,
    val retry: Boolean = false,
    /** Titles the update settings leave out of what was asked for. */
    val leftOut: Int = 0,
    /** What a page that loads its own things calls them. */
    val words: PullWords? = null,
    val cancel: Boolean = true,
    /** What the update before this one found, without what this one found too. */
    val earlier: EarlierFinds? = null,
) {
    val chapters: Int get() = finds.sumOf { it.chapters }

    /** What could not be checked, without a title that also brought chapters: that one stands once, in colour. */
    val greyed: List<UpdateMiss> get() = misses.filter { miss -> (finds + earlier?.finds.orEmpty()).none { it.cover.mangaId == miss.cover.mangaId } }

    val covers: Boolean get() = finds.isNotEmpty() || earlier != null || greyed.isNotEmpty() && !kind.running
    val failure: Boolean get() = kind == PullKind.Broken || kind == PullKind.SyncBroken || kind == PullKind.LoadBroken || kind == PullKind.Found && missed > 0

    companion object {
        val Pull = PullNote(PullKind.Pull)
    }
}

/** What a page loads itself, in whole sentences: "Loading Lantern Library", "Could not load Lantern Library". */
@Immutable
internal data class PullWords(val loading: String, val failed: String)

/** How that stands. */
@Immutable
internal sealed interface PullLoad {
    data object Idle : PullLoad
    data object Working : PullLoad

    /** [reason] in plain words. */
    data class Failed(val reason: String) : PullLoad
}

internal data class PullFacts(
    val update: LibraryUpdateStatus.Run = LibraryUpdateStatus.Run.Idle,
    val sync: SyncActivity.State = SyncActivity.Idle,
    /** The reader asked for an update and it has not begun yet. */
    val waiting: Boolean = false,
    val seenUpdate: LibraryUpdateStatus.Run? = null,
    val seenSync: SyncActivity.State? = null,
    /** The reader asked for a sync alone and it has not begun yet. */
    val syncWaiting: Boolean = false,
    /** Only for a page that loads its own things: its gap says nothing about updates and syncing. */
    val load: PullLoad? = null,
    val seenLoad: Boolean = false,
    val words: PullWords? = null,
    /** What it loads can be cancelled. */
    val cancel: Boolean = true,
    /** What the last update found, for one that is asked for now. A run that has begun has its own. */
    val earlier: EarlierFinds? = null,
)

/** The one thing to say, an update before a sync. A sync that nobody asked for works unseen. [PullNote.Pull] when there is nothing. */
internal fun pullNote(facts: PullFacts): PullNote {
    facts.load?.let { return loadNote(facts, it) }
    val update = facts.update
    val sync = facts.sync
    return updateNote(update.takeIf { it !== facts.seenUpdate })?.with(update.earlier)
        ?: PullNote(PullKind.Waiting, earlier = facts.earlier).takeIf { facts.waiting }
        ?: (sync as? SyncActivity.Failed)?.takeIf { it !== facts.seenSync }?.let { PullNote(PullKind.SyncBroken, reason = syncReason(it.reason), retry = true) }
        ?: PullNote(PullKind.Syncing).takeIf { sync is SyncActivity.Working && sync.userStarted }
        ?: PullNote(PullKind.Waiting).takeIf { facts.syncWaiting }
        ?: (sync as? SyncActivity.Done)?.takeIf { it !== facts.seenSync }?.let(::syncedNote)
        ?: PullNote.Pull
}

/** A title in both stands once, as new. */
private fun PullNote.with(earlier: EarlierFinds?): PullNote {
    if (earlier == null) return this
    val old = earlier.finds.filter { title -> finds.none { it.cover.mangaId == title.cover.mangaId } }
    return if (old.isEmpty()) this else copy(earlier = earlier.copy(finds = old))
}

private fun loadNote(facts: PullFacts, load: PullLoad): PullNote = when {
    load is PullLoad.Working || facts.waiting -> PullNote(PullKind.Loading, words = facts.words, cancel = facts.cancel)
    load is PullLoad.Failed && !facts.seenLoad -> PullNote(PullKind.LoadBroken, reason = load.reason, retry = true, words = facts.words)
    else -> PullNote(PullKind.Pull, words = facts.words)
}

private fun updateNote(update: LibraryUpdateStatus.Run?): PullNote? = when (update) {
    is LibraryUpdateStatus.Run.Working ->
        PullNote(
            if (update.chapters) PullKind.Checking else PullKind.Updating,
            update.done, update.total, update.finds, update.misses, leftOut = update.leftOut,
        )
    is LibraryUpdateStatus.Run.Failed ->
        PullNote(PullKind.Broken, finds = update.finds, misses = update.misses, missed = update.missed, retry = update.chapters, fault = update.reason)
    is LibraryUpdateStatus.Run.Done -> when {
        update.finds.isNotEmpty() || update.missed > 0 ->
            PullNote(PullKind.Found, finds = update.finds, misses = update.misses, missed = update.missed, retry = update.chapters && update.misses.isNotEmpty())
        update.chapters -> PullNote(PullKind.Nothing, leftOut = update.leftOut)
        else -> PullNote(PullKind.Updated)
    }
    else -> null
}

private fun syncedNote(sync: SyncActivity.Done): PullNote? = when {
    sync.brought.isNotEmpty() -> PullNote(PullKind.Found, finds = sync.brought)
    sync.userStarted -> PullNote(PullKind.Synced)
    else -> null
}

/** What kept most of [misses] back, and the source when it was a single one. */
internal fun missCause(misses: List<UpdateMiss>): Pair<MissReason, String?>? {
    val reason = misses.groupingBy { it.reason }.eachCount().maxByOrNull { it.value }?.key ?: return null
    return reason to misses.filter { it.reason == reason }.map { it.source }.distinct().singleOrNull()?.takeIf { it.isNotBlank() }
}
