package dev.errnolink.tsuzuki.sync

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

@OptIn(ExperimentalCoroutinesApi::class)
class HubGateTest {
    private val home = "http://192.168.1.5:10001"
    private val ad = HubAd("paired", home, "first")
    @AfterEach fun reset() = SyncActivity.idle()

    @Test
    fun `opening and resuming count exactly one probe per new sighting, no idle merges`() = runTest {
        suspend fun open(
            name: String,
            network: String? = "wifi",
            sighting: HubAd? = ad,
            local: Boolean = false,
            remote: Boolean = false,
            attempts: Int,
            merges: Int,
        ) {
            val gate = HubGate { currentTime }
            val requests = mutableListOf<String>()
            var address = home
            var mergeCount = 0
            var cursor = 10L
            repeat(2) {
                if (sighting == null) delay(2500)
                val seen = gate.observe(network, address, "paired", cursor, sighting,
                    onLink = { network != "away" },
                    probe = {
                        requests.add(it)
                        if (sighting == null) throw IOException("offline")
                        HubReply(sighting.id, remote)
                    },
                )
                if (seen != null) {
                    address = seen.address
                    if (seen.needsSync(cursor) { local && mergeCount == 0 }) {
                        mergeCount++
                        cursor++
                    }
                    gate.acknowledged(seen, cursor)
                }
                advanceTimeBy(10_000)
            }
            println("$name: probes=${requests.size}, merges=$mergeCount")
            assertEquals(attempts, requests.size, name)
            assertEquals(merges, mergeCount, name)
            if (attempts > 0) assertEquals(sighting?.address ?: home, requests.single())
        }
        open("mobile", null, null, attempts = 0, merges = 0)
        open("other Wi-Fi", "away", null, attempts = 0, merges = 0)
        open("PC off, network changed", sighting = null, attempts = 1, merges = 0)
        open("in sync", attempts = 1, merges = 0)
        open("phone changed", local = true, attempts = 1, merges = 1)
        open("PC changed", remote = true, attempts = 1, merges = 1)
        open("address changed", sighting = ad.copy(address = "http://192.168.1.8:10002"), attempts = 1, merges = 0)
        open("wrong id", sighting = ad.copy(id = "stranger"), attempts = 0, merges = 0)
    }

    @Test
    fun `a failure blocks that announcement for a while, not for good, and a fresh one is asked at once`() = runTest {
        val gate = HubGate { currentTime }
        var attempts = 0
        suspend fun attempt(sighting: HubAd?, network: String = "wifi") = gate.observe(network, home, ad.id, 1L, sighting, { true }) {
            attempts++
            HubReply(ad.id, false)
        }
        gate.failed(requireNotNull(attempt(ad)))
        assertNull(attempt(ad))
        assertNull(attempt(null))
        assertEquals(1, attempts)
        gate.failed(requireNotNull(attempt(ad.copy(instance = "second"))))
        assertEquals(3_000L, currentTime)
        assertNull(attempt(ad.copy(instance = "second")))
        assertEquals("new", attempt(ad.copy(instance = "second"), "new")?.network)
    }

    @Test
    fun `the pause doubles up to a quarter of an hour and ends with the first finished sync`() = runTest {
        val gate = HubGate { currentTime }
        suspend fun fail() {
            gate.failed(requireNotNull(gate.observe("wifi", home, ad.id, 1L, ad, { true }) { HubReply(ad.id, false) }))
        }
        val pauses = List(7) {
            fail()
            gate.waitMs("wifi").also { advanceTimeBy(it) } / 1000
        }
        assertEquals(listOf<Long>(30, 60, 120, 240, 480, 900, 900), pauses)
        assertEquals(0L, gate.waitMs("other"))
        fail()
        gate.succeeded()
        assertEquals(0L, gate.waitMs("wifi"))
        fail()
        assertEquals(30_000L, gate.waitMs("wifi"))
        gate.opened()
        assertEquals(0L, gate.waitMs("wifi"))
    }

    @Test
    fun `an open app asks again by itself when the pause is over, at the address last announced`() = runTest {
        val gate = HubGate { currentTime }
        val moved = ad.copy(address = "http://192.168.1.8:10002")
        val asked = mutableListOf<Pair<Long, String>>()
        var on = false
        val contacts = mutableListOf<HubContact>()
        backgroundScope.launch {
            gate.sightings(flow { emit(moved); awaitCancellation() }).collect { sighting ->
                gate.observe("wifi", home, ad.id, 1L, sighting, { true }) {
                    asked += currentTime / 1000 to it
                    if (!on) throw IOException("busy")
                    HubReply(ad.id, false)
                }?.let(contacts::add)
            }
        }
        advanceTimeBy(95_000)
        on = true
        advanceTimeBy(1_000_000)
        assertEquals(listOf<Long>(0, 30, 90, 210), asked.map { it.first })
        assertEquals(setOf(moved.address), asked.map { it.second }.toSet())
        assertEquals(ad.instance, contacts.single().instance)
    }

    @Test
    fun `a PC that is never announced is asked at its saved address, less and less often while it is off`() = runTest {
        val gate = HubGate { currentTime }
        val asked = mutableListOf<Long>()
        backgroundScope.launch {
            gate.sightings(emptyFlow()).collect { sighting ->
                gate.observe("wifi", home, ad.id, 1L, sighting, { true }) {
                    assertEquals(home, it)
                    asked += currentTime
                    throw IOException("off")
                }
            }
        }
        advanceTimeBy(3_600_000)
        assertEquals(listOf<Long>(2_500, 32_500, 92_500, 212_500, 452_500, 932_500, 1_832_500, 2_732_500), asked)
    }

    @Test
    fun `initial pairing never sends the token to a candidate at another address`() = runTest {
        val gate = HubGate { currentTime }
        assertNull(gate.observe("wifi", home, "", 1, ad.copy(address = "http://192.168.1.7:9000"), { true }) {
            error("unpaired destination")
        })
        val seen = gate.observe("wifi", home, "", 1, ad, { true }) { HubReply(ad.id, false) }
        assertEquals(ad.id, seen?.id)
        gate.lost(ad.instance)
        assertNull(gate.current("wifi", home, ad.id))
    }

    @Test
    fun `discovery proof binds challenge, hub and socket before comparing the cursor`() {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec("key".toByteArray(), "HmacSHA256")) }
        val binding = "tsuzuki-v1:paired:192.168.1.5:10001:nonce"
        fun sign(text: String) = Base64.getEncoder().encodeToString(mac.doFinal(text.toByteArray()))
        fun verify(host: String = home, nonce: String = "nonce", cursor: Long = 41) =
            HubProbe.verify(host, ad.id, "key", cursor, nonce, sign(binding), sign("$binding:41"))
        assertFalse(verify().changed)
        assertTrue(verify(cursor = 40).changed)
        assertThrows(IllegalStateException::class.java) { verify(host = "http://192.168.1.4:10001") }
        assertThrows(IllegalStateException::class.java) { verify(nonce = "replay") }
    }
}
