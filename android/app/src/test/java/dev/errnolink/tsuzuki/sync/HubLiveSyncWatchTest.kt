package dev.errnolink.tsuzuki.sync

import android.app.Application
import android.content.ContextWrapper
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.work.Configuration
import androidx.work.WorkManager
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.sync.SyncManager
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.net.InetAddress
import java.net.ProxySelector
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import javax.net.SocketFactory
import kotlin.concurrent.thread

/** The watch over a paired PC that does not announce itself: one held request after the other. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class HubLiveSyncWatchTest {
    private val hub = "a".repeat(32)
    private val app get() = RuntimeEnvironment.getApplication()
    private val scope = Injekt
    private val proxies = ProxySelector.getDefault()
    private val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
    private val home = "http://127.0.0.1:${server.localPort}"

    /** The Wi-Fi of this machine, whose sockets are real. */
    private val wifi = mockk<Network> {
        every { socketFactory } returns SocketFactory.getDefault()
        every { networkHandle } returns 4711L
    }
    private val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        private val connectivity = mockk<ConnectivityManager>(relaxed = true) {
            every { activeNetwork } returns wifi
            every { getNetworkCapabilities(wifi) } returns mockk<NetworkCapabilities> {
                every { hasTransport(any()) } answers { firstArg<Int>() == NetworkCapabilities.TRANSPORT_WIFI }
                every { hasCapability(any()) } returns true
            }
        }

        override fun getApplicationContext() = this
        override fun getSystemService(name: String): Any? = if (name == CONNECTIVITY_SERVICE) connectivity else super.getSystemService(name)
    }
    private val prefs = testSyncPreferences().apply {
        syncService().set(SyncManager.SyncService.SYNCYOMI.value)
        configureServer(home, "key", "PC")
        rememberHub(hub, home)
    }

    @Before
    fun setUp() {
        // The picture tests close the network of their process, also for a socket to this machine.
        ProxySelector.setDefault(null)
        Injekt = InjektScope(DefaultRegistrar())
        Injekt.addSingleton<SyncPreferences>(prefs)
        // Nothing runs.
        if (!WorkManager.isInitialized()) {
            WorkManager.initialize(app, Configuration.Builder().setExecutor { }.setTaskExecutor(Executors.newSingleThreadExecutor()).build())
        }
    }

    @After
    fun tearDown() = runBlocking {
        server.close()
        ProxySelector.setDefault(proxies)
        HubLiveSync.gate.succeeded()
        Injekt = scope
    }

    /** Answers one request after the other with what [answer] gives for its number: the PC's id and its latest change. */
    private fun serve(answer: (Int) -> Pair<String, Long>): List<String> {
        val asked = CopyOnWriteArrayList<String>()
        thread(isDaemon = true) {
            runCatching {
                while (true) server.accept().use { socket ->
                    val lines = socket.getInputStream().bufferedReader()
                    asked += lines.readLine().substringAfter(' ').substringBefore(' ')
                    while (lines.readLine().isNotEmpty()) Unit
                    val (id, seq) = answer(asked.size)
                    val body = """{"seq":$seq}"""
                    socket.getOutputStream().write(
                        "HTTP/1.1 200 OK\r\nX-Tsuzuki-Hub: $id\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray(),
                    )
                }
            }
        }
        return asked
    }

    @Test
    fun `the watch goes on after a sync of the reader was acknowledged while its request was held`() = runTest {
        val lan = HubLan(context)
        val network = lan.active()!!
        val gate = HubLiveSync.gate
        val seen = gate.observe(lan.key(network), home, hub, 7, null, { true }) { HubReply(hub, false) }!!
        val asked = serve { count ->
            if (count == 1) {
                // The reader's own sync ends while the PC still holds the request, and is what the PC then tells about.
                runBlocking { gate.acknowledged(seen, 8) }
                prefs.syncCursor().set(8)
                hub to 8L
            } else {
                // Another PC at this address: the watch over this one is over.
                "b".repeat(32) to 8L
            }
        }
        prefs.syncCursor().set(7)

        HubLiveSync(context, prefs).waitWhilePresent(lan, network, seen)

        assertEquals(listOf("/api/sync/v2/version?since=7&wait=25", "/api/sync/v2/version?since=8&wait=25"), asked)
    }
}
