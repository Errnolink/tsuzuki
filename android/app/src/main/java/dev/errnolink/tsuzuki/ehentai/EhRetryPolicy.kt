package dev.errnolink.tsuzuki.ehentai

/** What went wrong with an image. */
sealed interface EhProblem {
    data object LostConnection : EhProblem

    /** Any answer that is not an image, with the pause it asks for. */
    data class Status(val code: Int, val asked: Long? = null) : EhProblem
}

/** How often and how fast a failed image is asked for again. */
object EhRetryPolicy {
    const val RETRIES = 3

    /** A site that wants a longer pause is not waited for. */
    const val LONGEST_ASKED = 20_000L
    private const val FIRST_WAIT = 500L
    private const val LONGEST_WAIT = 15_000L

    /**
     * Milliseconds before the next try, or null to stop.
     *
     * @param retries how often this image was tried again already.
     * @param tooMany whether one of those tries followed a 429, which is forgiven once.
     * @param sameAddress whether the next try goes to the same address, which a plain refusal makes pointless.
     */
    fun wait(problem: EhProblem, retries: Int, tooMany: Boolean, sameAddress: Boolean): Long? {
        if (retries >= RETRIES) return null
        val backoff = (FIRST_WAIT shl retries).coerceAtMost(LONGEST_WAIT)
        return when (problem) {
            EhProblem.LostConnection -> backoff
            is EhProblem.Status -> when {
                (problem.asked ?: 0) > LONGEST_ASKED -> null
                problem.code == 429 && tooMany -> null
                problem.code !in 500..599 && problem.code != 429 && sameAddress -> null
                else -> maxOf(backoff, problem.asked ?: 0)
            }
        }
    }
}
