package eu.kanade.tachiyomi.data.track.mangabaka

import eu.kanade.tachiyomi.data.database.models.Track

internal fun Track.toApiStatus() = when (status) {
    MangaBaka.CONSIDERING -> "considering"
    MangaBaka.COMPLETED -> "completed"
    MangaBaka.DROPPED -> "dropped"
    MangaBaka.PAUSED -> "paused"
    MangaBaka.PLAN_TO_READ -> "plan_to_read"
    MangaBaka.READING -> "reading"
    MangaBaka.REREADING -> "rereading"
    else -> throw NotImplementedError("Unknown status: $status")
}

/** Null for a status that the site added since. */
internal fun statusOf(state: String?): Long? = when (state) {
    "considering" -> MangaBaka.CONSIDERING
    "completed" -> MangaBaka.COMPLETED
    "dropped" -> MangaBaka.DROPPED
    "paused" -> MangaBaka.PAUSED
    "plan_to_read" -> MangaBaka.PLAN_TO_READ
    "reading" -> MangaBaka.READING
    "rereading" -> MangaBaka.REREADING
    else -> null
}
