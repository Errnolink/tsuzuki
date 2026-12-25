package dev.errnolink.tsuzuki.data.track

import eu.kanade.tachiyomi.data.track.myanimelist.MALTitleNotApproved
import eu.kanade.tachiyomi.network.HttpException
import java.io.IOException

/** Why a request to a tracker or to MangaDex failed, as far as it decides what to do next. */
enum class TrackerTrouble {
    /** Too many requests. The site takes more in a minute. */
    Busy,

    /** No connection, or the site is down or closed for now. Every other title would fail too. */
    Site,

    /** The site wants a new sign-in. */
    SignIn,

    /** Only this title, as far as anyone can tell. */
    Title,
    ;

    companion object {
        fun of(error: Throwable): TrackerTrouble {
            val causes = generateSequence(error) { it.cause }.take(8).toList()
            // A request wraps the reason that an interceptor gave, so the first exception alone says too little
            return when {
                causes.any { it is TrackerException } -> SignIn
                causes.any { it is MALTitleNotApproved } -> Title
                else -> when (causes.code()) {
                    null -> if (causes.any { it is IOException }) Site else Title
                    429 -> Busy
                    401 -> SignIn
                    403, 408, in 500..599 -> Site
                    else -> Title
                }
            }
        }

        /** The site answered, and it has no such title. */
        fun isNotFound(error: Throwable): Boolean =
            generateSequence(error) { it.cause }.take(8).toList().code() in setOf(404, 410)

        private fun List<Throwable>.code() = firstNotNullOfOrNull { (it as? HttpException)?.code }
    }
}

/** Null when the site says that it has no such title. Every other failure stays a failure. */
internal inline fun <T> nullIfNotFound(block: () -> T): T? = try {
    block()
} catch (e: Exception) {
    if (TrackerTrouble.isNotFound(e)) null else throw e
}
