package dev.errnolink.tsuzuki.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.io.IOException
import java.net.InetAddress
import javax.net.SocketFactory
import kotlin.coroutines.resume

internal class HubLan(private val context: Context) {
    private val cm = requireNotNull(context.getSystemService(ConnectivityManager::class.java))
    private val boot = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)

    /** The Wi-Fi or Ethernet in use, also when a VPN or a local ad blocker lies on top of it. */
    fun active(): Network? {
        val default = cm.activeNetwork ?: return null
        if (!isVpn(default)) return default.takeIf(::isLan)
        @Suppress("DEPRECATION") // the callbacks that replace it can't answer right away
        return cm.allNetworks.firstOrNull { !isVpn(it) && isLan(it) }
    }

    private fun isVpn(network: Network) =
        cm.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) == false

    private fun isLan(network: Network) = cm.getNetworkCapabilities(network)?.let {
        it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    } == true

    /**
     * Sockets on [network] itself. Some VPNs forbid apps to go around them; then the connection goes
     * the way every other app's does, which reaches the LAN when the VPN allows it.
     */
    fun sockets(network: Network): SocketFactory {
        val direct = network.socketFactory
        return object : SocketFactory() {
            override fun createSocket(): Socket = try {
                direct.createSocket()
            } catch (e: IOException) {
                if (cm.activeNetwork?.let(::isVpn) != true) throw e
                getDefault().createSocket()
            }
            override fun createSocket(host: String, port: Int): Socket = connected(InetSocketAddress(host, port))
            override fun createSocket(host: InetAddress, port: Int): Socket = connected(InetSocketAddress(host, port))
            override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket =
                connected(InetSocketAddress(host, port), InetSocketAddress(local, localPort))
            override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket =
                connected(InetSocketAddress(host, port), InetSocketAddress(local, localPort))

            private fun connected(to: InetSocketAddress, from: InetSocketAddress? = null) = createSocket().apply {
                from?.let(::bind)
                connect(to)
            }
        }
    }

    fun key(network: Network): String = "$boot:${network.networkHandle}"

    fun networks(): Flow<Network?> = callbackFlow {
        fun callback() = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) { trySend(active()) }
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { trySend(active()) }
        }
        val default = callback()
        // Under a VPN the default network can stay the same while the Wi-Fi beneath it changes.
        val beneath = callback()
        cm.registerDefaultNetworkCallback(default)
        cm.registerNetworkCallback(
            NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(),
            beneath,
        )
        trySend(active())
        awaitClose {
            cm.unregisterNetworkCallback(default)
            cm.unregisterNetworkCallback(beneath)
        }
    }.distinctUntilChanged()

    fun onLink(network: Network, address: String): Boolean {
        val url = address.toHttpUrlOrNull() ?: return false
        if (network != active() || !url.host.matches(IPV4)) return false
        val ip = InetAddress.getByName(url.host)
        if (ip !is Inet4Address || ip.isMulticastAddress || ip.isAnyLocalAddress || ip.isLoopbackAddress) return false
        return cm.getLinkProperties(network)?.routes?.any {
            !it.isDefaultRoute && it.gateway?.isAnyLocalAddress != false && it.matches(ip)
        } == true
    }


    @Suppress("DEPRECATION") // serial resolution works back to API 26
    fun discover(network: Network, lost: suspend (String) -> Unit): Flow<HubAd> {
        val nsd = requireNotNull(context.getSystemService(NsdManager::class.java))
        return callbackFlow<Pair<NsdServiceInfo, Boolean>> {
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(type: String) = Unit
                override fun onDiscoveryStopped(type: String) { close() }
                override fun onStartDiscoveryFailed(type: String, code: Int) { close() }
                override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
                override fun onServiceFound(info: NsdServiceInfo) { trySend(info to true) }
                override fun onServiceLost(info: NsdServiceInfo) { trySend(info to false) }
            }
            try {
                if (Build.VERSION.SDK_INT >= 33) {
                    nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, network, context.mainExecutor, listener)
                } else {
                    nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
                }
            } catch (_: SecurityException) {
                close()
            }
            awaitClose {
                try { nsd.stopServiceDiscovery(listener) } catch (_: IllegalArgumentException) { /* not registered */ }
            }
        }.mapNotNull { (info, found) ->
            if (!found) {
                lost(info.serviceName)
                return@mapNotNull null
            }
            if (!info.serviceName.startsWith("tz-")) return@mapNotNull null
            val service = withTimeoutOrNull(2_000L) {
                suspendCancellableCoroutine<NsdServiceInfo?> { cont ->
                    try {
                        nsd.resolveService(info, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(info: NsdServiceInfo, code: Int) { cont.resume(null) }
                            override fun onServiceResolved(info: NsdServiceInfo) { cont.resume(info) }
                        })
                    } catch (_: SecurityException) {
                        cont.resume(null)
                    }
                }
            } ?: return@mapNotNull null
            val hub = service.attributes["id"]?.decodeToString() ?: return@mapNotNull null
            if (!hub.matches(HUB_ID) || service.port !in 1..65535) return@mapNotNull null
            val ip = service.host as? Inet4Address ?: return@mapNotNull null
            HubAd(hub, "http://${ip.hostAddress}:${service.port}", info.serviceName)
        }
    }

    private companion object {
        const val TYPE = "_tsuzuki._tcp."
        val IPV4 = Regex("[0-9]{1,3}(?:\\.[0-9]{1,3}){3}")
        val HUB_ID = Regex("[0-9a-f]{32}")
    }
}
