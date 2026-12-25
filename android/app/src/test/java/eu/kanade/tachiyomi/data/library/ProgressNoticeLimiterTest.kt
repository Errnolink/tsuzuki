package eu.kanade.tachiyomi.data.library

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ProgressNoticeLimiterTest {

    @Test
    fun `keeps newest pending progress and publishes terminal state`() {
        val limiter = ProgressNoticeLimiter(intervalMillis = 1_000L)

        assertEquals(1, limiter.offer(emptyList(), current = 1, total = 10, now = 0L)?.current)
        assertNull(limiter.offer(emptyList(), current = 2, total = 10, now = 100L))
        assertEquals(3, limiter.offer(emptyList(), current = 3, total = 10, now = 1_000L)?.current)
        assertEquals(10, limiter.offer(emptyList(), current = 10, total = 10, now = 1_100L)?.current)
    }

    @Test
    fun `clear drops a pending notice`() {
        val limiter = ProgressNoticeLimiter(intervalMillis = 1_000L)

        limiter.offer(emptyList(), current = 1, total = 10, now = 0L)
        limiter.offer(emptyList(), current = 2, total = 10, now = 100L)
        limiter.clear()

        assertNull(limiter.offer(emptyList(), current = 3, total = 10, now = 200L))
    }
}
