package dev.errnolink.tsuzuki.data.track

import eu.kanade.domain.track.store.DelayedTrackingStore
import eu.kanade.tachiyomi.data.track.BaseTracker
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.track.interactor.GetTracks
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Whose account it is. One of [marks] is enough to know somebody again: people change their names. */
class TrackerPerson(val name: String, val marks: Set<String>) {
    companion object {
        fun id(id: Any) = "id:$id"
        fun name(name: String) = "name:${name.lowercase()}"
    }
}

/**
 * Keeps one person's reading out of another person's list. A new sign-in for a login that is still there must be by the
 * same person. After a log out anybody may sign in, and progress that waited for the last person waits until they are back.
 */
internal class TrackerOwner(private val tracker: BaseTracker, private val marksOf: (username: String) -> Set<String>) {
    private val preferences get() = Injekt.get<PreferenceStore>()
    private val last get() = preferences.getStringSet(Preference.appStateKey("tracker_owner_${tracker.id}"), emptySet())
    private val setAside get() = preferences.getStringSet(Preference.appStateKey("tracker_set_aside_${tracker.id}"), emptySet())

    private fun marks(): Set<String> {
        val named = tracker.getUsername().ifEmpty { return last.get() }.let(marksOf)
        return last.get().let { if (it.any(named::contains)) it + named else named }
    }

    private fun isSame(person: TrackerPerson) = marks().let { it.isEmpty() || it.any(person.marks::contains) }

    fun check(person: TrackerPerson) {
        if (tracker.isLoggedIn && !isSame(person)) {
            throw TrackerException(TrackerSignIn.otherAccount(tracker, person.name))
        }
    }

    fun keep(person: TrackerPerson) = last.set(if (isSame(person)) marks() + person.marks else person.marks)

    fun beforeLogOut() = last.set(marks())

    /** Nobody is signed in and [person] is not who was: what waited for the last person must not reach [person]'s list. */
    suspend fun makeRoomFor(person: TrackerPerson) {
        if (tracker.isLoggedIn || isSame(person)) return
        val store = Injekt.get<DelayedTrackingStore>()
        val marks = marks()
        store.getItems().filter { Injekt.get<GetTracks>().awaitOne(it.trackId)?.trackerId == tracker.id }.forEach {
            setAside.set(setAside.get() + (listOf(it.trackId, it.lastChapterRead) + marks).joinToString("\n"))
            store.remove(it.trackId)
        }
    }

    fun bringBack(person: TrackerPerson) {
        val store = Injekt.get<DelayedTrackingStore>()
        val theirs = setAside.get().filter { it.split('\n').drop(2).any(person.marks::contains) }
        theirs.forEach { entry -> entry.split('\n').let { store.add(it[0].toLong(), it[1].toDouble()) } }
        if (theirs.isNotEmpty()) setAside.set(setAside.get() - theirs.toSet())
    }
}
