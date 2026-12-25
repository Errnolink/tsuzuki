package dev.errnolink.tsuzuki.sync

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.sync.SyncDataJob
import eu.kanade.tachiyomi.data.sync.SyncManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowSystemClock
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.io.IOException
import java.time.Duration
import java.util.concurrent.Executors

/** When automatic sync goes looking for the paired PC. The cases come from the review of 23 December. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class HubReachTest {
    private val home = "http://192.168.1.5:10001"
    private val hub = "a".repeat(32)
    private val ad = HubAd(hub, home, "tz-1")
    private val app get() = RuntimeEnvironment.getApplication()
    private val cm get() = app.getSystemService(ConnectivityManager::class.java)
    private val scope = Injekt
    private val prefs = testSyncPreferences().apply {
        syncService().set(SyncManager.SyncService.SYNCYOMI.value)
        configureServer(home, "key", "PC")
        rememberHub(hub, home)
    }

    @Before
    fun setUp() {
        Injekt = InjektScope(DefaultRegistrar())
        Injekt.addSingleton<SyncPreferences>(prefs)
        // Nothing runs; the tests look at what was handed to WorkManager.
        if (!WorkManager.isInitialized()) {
            WorkManager.initialize(app, Configuration.Builder().setExecutor { }.setTaskExecutor(Executors.newSingleThreadExecutor()).build())
        }
        // It outlives a test, and so do the jobs in it.
        WorkManager.getInstance(app).run {
            cancelAllWork().result.get()
            pruneWork().result.get()
        }
    }

    @After
    fun tearDown() = runBlocking {
        HubLiveSync.gate.succeeded()
        Injekt = scope
    }

    private fun connect(network: Network, vararg transports: Int, vpn: Boolean = false) {
        val caps = ShadowNetworkCapabilities.newInstance()
        transports.forEach { shadowOf(caps).addTransportType(it) }
        if (vpn) {
            shadowOf(caps).removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        } else {
            shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        }
        shadowOf(cm).setNetworkCapabilities(network, caps)
    }

    private fun wifi() = connect(cm.activeNetwork!!, NetworkCapabilities.TRANSPORT_WIFI)

    private suspend fun HubGate.meet(network: String, ad: HubAd?): HubContact? =
        observe(network, home, hub, 7, ad, { true }) { HubReply(hub, false) }

    private fun queued(): List<WorkInfo> =
        WorkManager.getInstance(app).getWorkInfosByTag("SyncDataJob").get().filter { it.state == WorkInfo.State.ENQUEUED }

    @Test
    fun `a chapter read after six quiet minutes still sets off a sync`() = runBlocking {
        wifi()
        val lan = HubLan(app)
        val key = lan.key(lan.active()!!)
        val seen = HubLiveSync.gate.meet(key, ad)!!
        HubLiveSync.gate.acknowledged(seen, 7)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(331))
        assertNull("control: the contact has run out", HubLiveSync.gate.current(key, home, hub))
        SyncDataJob.startNow(app)
        assertEquals(0L, queued().single().initialDelayMillis)
    }

    @Test
    fun `a chapter read while the PC is left alone goes out afterwards, and off the LAN nothing is queued`() = runBlocking {
        connect(cm.activeNetwork!!, NetworkCapabilities.TRANSPORT_CELLULAR)
        SyncDataJob.startNow(app)
        assertTrue(queued().isEmpty())
        wifi()
        val lan = HubLan(app)
        HubLiveSync.gate.failed(HubLiveSync.gate.meet(lan.key(lan.active()!!), ad)!!)
        SyncDataJob.startNow(app)
        assertEquals(31_000L, queued().single().initialDelayMillis)
        // The PC is back before that: the waiting job must not hold up the push.
        HubLiveSync.gate.meet(lan.key(lan.active()!!), ad.copy(instance = "tz-2"))!!.let { HubLiveSync.gate.acknowledged(it, 7) }
        SyncDataJob.startNow(app)
        assertEquals(setOf(0L, 31_000L), queued().map { it.initialDelayMillis }.toSet())
    }

    @Test
    fun `one failed merge doesn't end syncing with that PC`() = runBlocking {
        var now = 0L
        val gate = HubGate { now }
        val seen = gate.meet("wifi", ad)!!
        SyncFailurePolicy.report(IOException("reset"), manual = false, seen = seen, gate = gate, health = SyncHealth(prefs)) {}
        assertNull(gate.meet("wifi", ad))
        now += 30_000
        assertNotNull(gate.meet("wifi", ad))
    }

    @Test
    fun `a PC that can't be discovered syncs more than once per Wi-Fi connection`() = runBlocking {
        assertNotNull(HubGate { 0 }.meet("wifi", null))
        // The app is started again on the same connection.
        assertNotNull(HubGate { 0 }.meet("wifi", null))
        var now = 0L
        val gate = HubGate { now }
        assertNotNull(gate.meet("wifi", null))
        now += 331_000
        assertNotNull(gate.meet("wifi", null))
    }

    @Test
    fun `Wi-Fi under a VPN or ad blocker is still Wi-Fi`() {
        wifi()
        val beneath = cm.activeNetwork!!
        assertEquals("control", beneath, HubLan(app).active())
        val vpn = ShadowNetwork.newInstance(77)
        val default = object : android.content.ContextWrapper(app) {
            override fun getSystemService(name: String): Any = if (name != CONNECTIVITY_SERVICE) app.getSystemService(name) else
                io.mockk.spyk(cm) {
                    io.mockk.every { activeNetwork } returns vpn
                    io.mockk.every { allNetworks } returns arrayOf(vpn, beneath)
                }
        }
        connect(vpn, NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.TRANSPORT_VPN, vpn = true)
        assertEquals(beneath, HubLan(default).active())
        connect(beneath, NetworkCapabilities.TRANSPORT_CELLULAR)
        assertNull("a VPN over mobile data is no LAN", HubLan(default).active())
    }
}
