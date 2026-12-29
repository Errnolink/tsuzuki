package dev.errnolink.tsuzuki.sync

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PairLinkParserTest {

    @Test
    fun `parses a valid link with name`() {
        assertEquals(
            PairRequest(
                host = "http://192.168.1.5:7351",
                key = "K7Q2-M9XD-4HPT",
                name = "Living room PC",
            ),
            parsePairLink(
                "tsuzuki://pair?host=http%3A%2F%2F192.168.1.5%3A7351&key=K7Q2-M9XD-4HPT&name=Living%20room%20PC",
            ),
        )
    }

    @Test
    fun `parses a url-encoded host without a name`() {
        assertEquals(
            PairRequest(host = "http://10.0.0.2:8080", key = "abc123", name = null),
            parsePairLink("tsuzuki://pair?host=http%3A%2F%2F10.0.0.2%3A8080&key=abc123"),
        )
    }

    @Test
    fun `accepts a raw unencoded host`() {
        assertEquals(
            PairRequest(host = "http://192.168.1.20:7351", key = "k", name = null),
            parsePairLink("tsuzuki://pair?host=http://192.168.1.20:7351&key=k"),
        )
    }

    @Test
    fun `strips a trailing slash from the host`() {
        assertEquals(
            PairRequest(host = "http://192.168.1.5:7351", key = "abc123", name = null),
            parsePairLink("tsuzuki://pair?host=http%3A%2F%2F192.168.1.5%3A7351%2F&key=abc123"),
        )
    }

    @Test
    fun `missing key is rejected`() {
        assertNull(parsePairLink("tsuzuki://pair?host=http%3A%2F%2F192.168.1.5%3A7351&name=PC"))
        assertNull(parsePairLink("tsuzuki://pair?host=http%3A%2F%2F192.168.1.5%3A7351&key=&name=PC"))
    }

    @Test
    fun `non-http host is rejected`() {
        assertNull(parsePairLink("tsuzuki://pair?host=ftp%3A%2F%2F192.168.1.5&key=abc123"))
        assertNull(parsePairLink("tsuzuki://pair?host=http%3A%2F%2F&key=abc123"))
    }

    @Test
    fun `wrong scheme is rejected`() {
        assertNull(
            parsePairLink(
                "syncyomi://pair?host=http%3A%2F%2F192.168.1.5%3A7351&key=abc123",
            ),
        )
        assertNull(
            parsePairLink(
                "https://example.com/pair?host=http%3A%2F%2F192.168.1.5%3A7351&key=abc123",
            ),
        )
    }

    @Test
    fun `wrong link host is rejected`() {
        assertNull(parsePairLink("tsuzuki://device?host=http%3A%2F%2F192.168.1.5&key=abc123"))
    }

    @Test
    fun `garbage is rejected`() {
        assertNull(parsePairLink(""))
        assertNull(parsePairLink("not a link"))
        assertNull(parsePairLink("tsuzuki://pair"))
    }

    @Test
    fun `host with user info query or fragment is rejected`() {
        assertNull(parsePairLink("tsuzuki://pair?host=http%3A%2F%2Fuser%40192.168.1.5%3A7351&key=k"))
        assertNull(parsePairLink("tsuzuki://pair?host=http%3A%2F%2Fuser%3Apass%40192.168.1.5%3A7351&key=k"))
        assertNull(parsePairLink("tsuzuki://pair?host=http%3A%2F%2F%40192.168.1.5%3A7351&key=k"))
        assertNull(parsePairLink("tsuzuki://pair?host=http%3A%2F%2F192.168.1.5%3A7351%3Fa%3D1&key=k"))
        assertNull(parsePairLink("tsuzuki://pair?host=http%3A%2F%2F192.168.1.5%3A7351%23frag&key=k"))
    }

    @Test
    fun `private network and tailscale addresses have no public warning`() {
        val local = listOf(
            "http://192.168.1.5:7351",
            "http://10.0.0.2:7351",
            "http://172.16.0.5:7351",
            "http://172.31.255.1:7351",
            "http://100.64.0.1:7351",
            "http://100.100.100.100:7351",
            "http://100.127.255.254:7351",
            "http://[fd7a:115c:a1e0::1]:7351",
            "http://pc.tail1234.ts.net:7351",
            "http://desktop.local:7351",
        )
        for (address in local) {
            assertTrue(isPrivateOrTailscaleHost(address), address)
            val req = parsePairLink("tsuzuki://pair?host=$address&key=k&name=Home")!!
            val details = buildPairPromptDetails(req, existingHost = null, existingName = null)
            assertEquals(address, details.address)
            assertNull(details.publicWarning, address)
            assertNull(details.replaceWarning, address)
        }
    }

    @Test
    fun `public addresses show the address and an extra warning`() {
        val publicHosts = listOf(
            "https://attacker.example",
            "http://1.1.1.1:7351",
            "http://100.63.0.1:7351",
            "http://100.128.0.1:7351",
            "http://172.32.0.1:7351",
            "http://192.169.0.1:7351",
        )
        for (address in publicHosts) {
            assertFalse(isPrivateOrTailscaleHost(address), address)
            val req = parsePairLink("tsuzuki://pair?host=$address&key=k&name=MyPC")!!
            val details = buildPairPromptDetails(req, existingHost = null, existingName = null)
            assertEquals(address, details.address)
            assertNotNull(details.publicWarning, address)
        }
    }

    @Test
    fun `replacing an existing pairing shows a warning naming the current server`() {
        val req = parsePairLink("tsuzuki://pair?host=http://192.168.1.9:7351&key=k&name=NewPC")!!
        val details = buildPairPromptDetails(req, existingHost = "http://192.168.1.5:7351", existingName = "OldPC")

        assertEquals("http://192.168.1.9:7351", details.address)
        assertNotNull(details.replaceWarning)
        assertTrue(details.replaceWarning!!.contains("OldPC"))
        assertTrue(details.replaceWarning!!.contains("192.168.1.5"))
        assertNull(details.publicWarning)
    }
}
