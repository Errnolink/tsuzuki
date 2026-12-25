package dev.errnolink.tsuzuki.ehentai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EhRetryPolicyTest {
    private fun wait(problem: EhProblem, retries: Int = 0, tooMany: Boolean = false, sameAddress: Boolean = false) =
        EhRetryPolicy.wait(problem, retries, tooMany, sameAddress)

    @Test
    fun `waits double and end after three tries`() {
        for (problem in listOf(EhProblem.LostConnection, EhProblem.Status(502))) {
            assertEquals(listOf(500L, 1000L, 2000L, null), (0..3).map { wait(problem, it) })
        }
    }

    @Test
    fun `too many requests is forgiven once`() {
        assertEquals(500L, wait(EhProblem.Status(429)))
        assertNull(wait(EhProblem.Status(429), retries = 1, tooMany = true))
    }

    @Test
    fun `a pause of up to twenty seconds is kept and a longer one stops`() {
        assertEquals(20_000L, wait(EhProblem.Status(503, asked = 20_000)))
        assertEquals(500L, wait(EhProblem.Status(503, asked = 0)))
        assertNull(wait(EhProblem.Status(503, asked = 20_001)))
        assertNull(wait(EhProblem.Status(429, asked = 60_000)))
    }

    @Test
    fun `a refused address is only worth another try when there is another address`() {
        assertEquals(500L, wait(EhProblem.Status(404)))
        assertNull(wait(EhProblem.Status(404), sameAddress = true))
        assertEquals(500L, wait(EhProblem.Status(502), sameAddress = true))
    }

    @Test
    fun `the site's own words are read`() {
        val ban = "Your IP address has been temporarily banned for excessive pageloads. The ban expires in " +
            "2 days and 23 hours and 59 minutes and 12 seconds"
        assertTrue(EhWords.isBan(ban))
        assertEquals(((2 * 24 + 23) * 60 + 59) * 60_000L + 12_000, EhWords.banLength(ban))
        assertNull(EhWords.banLength("Your IP address has been temporarily banned"))
        assertFalse(EhWords.isBan("Favorites Your IP address has been temporarily banned"))
        assertTrue(EhWords.isImageLimit("You have exceeded your image viewing limits. Note that you can reset them"))
    }
}
