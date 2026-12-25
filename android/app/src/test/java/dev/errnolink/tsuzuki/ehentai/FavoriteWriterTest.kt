package dev.errnolink.tsuzuki.ehentai

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Against a real server on this machine, because OkHttp has retries of its own below the writer's. */
@OptIn(ExperimentalCoroutinesApi::class)
class FavoriteWriterTest {
    private val server = LocalServer()

    @AfterEach
    fun tearDown() = server.close()

    @Test
    fun `a 503 with a zero retry-after is not sent again behind the writer's back`() = runTest {
        server.answer = { server.http("503 Busy", "busy", "Retry-After: 0") }
        assertFalse(writer { testScheduler.currentTime }.send(write()))

        assertEquals(3, server.bodies.size)
        assertTrue(currentTime >= 8_000)
    }

    @Test
    fun `a write whose answer was lost goes out at most three times and always the same`() = runTest {
        assertFalse(writer { testScheduler.currentTime }.send(write()))
        assertEquals(List(3) { "favcat=2&update=1" }, server.bodies)
    }

    @Test
    fun `the next write waits until the time the site asked for is over`() = runTest {
        server.answer = { n -> if (n <= 3) server.http("503 Busy", "busy", "Retry-After: 30") else server.http("200 OK", "<script>window.close();</script>") }
        val writer = writer { testScheduler.currentTime }
        assertFalse(writer.send(write()))
        val failed = currentTime

        assertTrue(writer.send(write()))
        assertEquals(30_000, currentTime - failed)
    }

    private fun writer(now: () -> Long) = FavoriteWriter(OkHttpClient(), now)

    private fun write() = Request.Builder().url(server.url)
        .post(FormBody.Builder().add("favcat", "2").add("update", "1").build()).build()
}
