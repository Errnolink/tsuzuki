package dev.errnolink.tsuzuki.sync

import android.content.Context
import android.content.ContextWrapper
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.RouteInfo
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import io.mockk.every
import io.mockk.mockk
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assume.assumeTrue
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import kotlin.concurrent.thread

/**
 * The Windows app's own hub in a process of its own, with a library in a temporary folder.
 * Built from tests/Tsuzuki.HubRig of the Windows repository into `~/rig/new`, and `~/rig/old` from its release 0.2.1.
 */
internal class RealHub(
    private val build: String = "new",
    private val folder: File = Files.createTempDirectory("hub").toFile(),
    port: Int = 0,
    id: String? = null,
) : Closeable {
    private val process: Process
    private val lines: BufferedReader
    var info: JsonObject
        private set

    init {
        val program = program(build)
        assumeTrue("no hub at $program", if (windows) program.isFile else program.canExecute())
        process = ProcessBuilder(listOfNotNull(if (windows) "dotnet" else null, program.path, folder.path, port.toString(), id))
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        lines = process.inputStream.bufferedReader()
        info = answer()
    }

    val address get() = info.text("address")
    val port get() = info.long("port").toInt()
    val key get() = info.text("key")
    val id get() = info.text("id")
    val link get() = info.text("link")

    private fun answer(): JsonObject {
        val line = checkNotNull(lines.readLine()) { "the hub ended" }
        return Json.parseToJsonElement(line).jsonObject.also { check("error" !in it) { line } }
    }

    fun ask(vararg words: Any): JsonObject {
        process.outputStream.write((words.joinToString("\t") + "\n").toByteArray())
        process.outputStream.flush()
        return answer()
    }

    fun refresh() = ask("info").also { info = it }
    fun stop() { ask("stop") }
    fun start(port: Int) { info = ask("start", port) }
    fun read(manga: String, chapter: String, page: Int, done: Boolean = false) { ask("read", manga, chapter, page, done) }
    fun title(manga: String) = ask("title", manga)
    fun chapter(manga: String, chapter: String) = title(manga).getValue("chapters").jsonObject.getValue(chapter).jsonObject
    fun categories(manga: String) = title(manga).getValue("categories").jsonArray.map { it.jsonPrimitive.content }

    /** Pulls the plug. */
    fun kill() { process.destroyForcibly().waitFor() }

    /** The same PC and library after [kill]. */
    fun reborn() = RealHub(build, folder, port)

    override fun close() {
        process.outputStream.close()
        if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly()
    }

    companion object {
        private val windows = File.separatorChar == '\\'
        fun program(build: String) = File(
            System.getenv("TSUZUKI_HUB_RIG") ?: "${System.getProperty("user.home")}/rig",
            if (windows) "$build/Tsuzuki.HubRig.dll" else "$build/Tsuzuki.HubRig",
        )
    }
}

internal fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content
internal fun JsonObject.long(name: String) = getValue(name).jsonPrimitive.long
internal fun JsonObject.flag(name: String) = getValue(name).jsonPrimitive.boolean

/** One request of the phone with what went over the wire for it, headers included. */
internal data class Exchange(val request: String, val up: Long, val down: Long)

/** A phone on the Wi-Fi of this machine: real sockets and real mDNS packets behind Android's network services. */
internal class HomeWifi(base: Context, private val discovers: Boolean = true) : ContextWrapper(base) {
    @Volatile var connected = true
    @Volatile var attempts = 0
    /** Runs when the phone has sent this many bytes on one connection. */
    @Volatile var afterSending: Pair<Int, () -> Unit>? = null
    /** Runs when the answer to a merge arrives, before the phone sees it. */
    @Volatile var beforeMergeAnswer: (() -> Unit)? = null
    private val open = CopyOnWriteArrayList<Wire>()

    val sent: ByteArray get() = ByteArrayOutputStream().apply { open.forEach { write(it.up.toByteArray()) } }.toByteArray()

    val exchanges: List<Exchange> get() = open.flatMap(Wire::exchanges)

    fun forget() {
        attempts = 0
        open.forEach(Wire::mark)
    }

    private inner class Wire {
        val up = ByteArrayOutputStream()
        private val marks = CopyOnWriteArrayList<Triple<String, Long, Long>>()
        private var down = 0L
        private var hidden = 0

        @Synchronized fun wrote(bytes: ByteArray, offset: Int, length: Int) {
            val text = String(bytes, offset, minOf(length, 200), Charsets.ISO_8859_1)
            if (text.startsWith("GET ") || text.startsWith("POST ")) {
                marks += Triple(text.substringBefore(" HTTP").substringBefore("nonce"), up.size().toLong(), down)
            }
            up.write(bytes, offset, length)
            afterSending?.let { (count, action) -> if (up.size() >= count) { afterSending = null; action() } }
        }

        @Synchronized fun read(count: Int) { down += count }

        val merging get() = marks.lastOrNull()?.first?.contains("/merge") == true

        @Synchronized fun mark() { hidden = marks.size }

        @Synchronized fun exchanges(): List<Exchange> = marks.mapIndexed { i, (request, upFrom, downFrom) ->
            val next = marks.getOrNull(i + 1)
            Exchange(request, (next?.second ?: up.size().toLong()) - upFrom, (next?.third ?: down) - downFrom)
        }.drop(hidden)
    }

    private inner class CountingSocket : Socket() {
        private val wire = Wire().also(open::add)

        override fun connect(endpoint: java.net.SocketAddress?, timeout: Int) {
            attempts++
            super.connect(endpoint, timeout)
        }

        override fun getOutputStream(): OutputStream = object : FilterOutputStream(super.getOutputStream()) {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) {
                out.write(b, off, len)
                wire.wrote(b, off, len)
            }
        }

        override fun getInputStream(): InputStream = object : FilterInputStream(super.getInputStream()) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val count = super.read(b, off, len)
                if (count > 0) {
                    if (wire.merging) beforeMergeAnswer?.let { beforeMergeAnswer = null; it() }
                    wire.read(count)
                }
                return count
            }
        }
    }

    private val sockets = object : SocketFactory() {
        override fun createSocket(): Socket = CountingSocket()
        override fun createSocket(host: String, port: Int) = CountingSocket().apply { connect(InetSocketAddress(host, port)) }
        override fun createSocket(host: InetAddress, port: Int) = CountingSocket().apply { connect(InetSocketAddress(host, port)) }
        override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int) = createSocket(host, port)
        override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int) = createSocket(host, port)
    }

    private val network = mockk<Network> {
        every { socketFactory } returns sockets
        every { networkHandle } returns 4711L
    }
    private val connectivity = mockk<ConnectivityManager>(relaxed = true) {
        every { activeNetwork } answers { network.takeIf { connected } }
        every { getNetworkCapabilities(network) } returns mockk<NetworkCapabilities> {
            every { hasTransport(any()) } answers { firstArg<Int>() == NetworkCapabilities.TRANSPORT_WIFI }
            every { hasCapability(any()) } returns true
        }
        every { getLinkProperties(network) } returns mockk<LinkProperties> {
            every { routes } returns listOf(
                mockk<RouteInfo> {
                    every { isDefaultRoute } returns false
                    every { gateway } returns null
                    every { matches(any()) } returns true
                },
            )
        }
    }
    private val searches = java.util.concurrent.ConcurrentHashMap<NsdManager.DiscoveryListener, MulticastSocket>()
    private val discovery = mockk<NsdManager>(relaxed = true) {
        every { discoverServices(any<String>(), any<Int>(), any<Network>(), any<Executor>(), any()) } answers {
            if (discovers) search(arg(4))
        }
        every { stopServiceDiscovery(any()) } answers { searches.remove(firstArg())?.close() }
        every { resolveService(any<NsdServiceInfo>(), any<NsdManager.ResolveListener>()) } answers {
            secondArg<NsdManager.ResolveListener>().onServiceResolved(firstArg())
        }
    }

    override fun getApplicationContext(): Context = this
    override fun getSystemService(name: String): Any? = when (name) {
        CONNECTIVITY_SERVICE -> connectivity
        NSD_SERVICE -> discovery
        else -> super.getSystemService(name)
    }

    private fun search(listener: NsdManager.DiscoveryListener) {
        val socket = MulticastSocket(5353)
        searches[listener] = socket
        val group = InetSocketAddress("224.0.0.251", 5353)
        socket.networkInterface = lan
        socket.joinGroup(group, lan)
        thread(isDaemon = true) {
            runCatching {
                val packet = DatagramPacket(ByteArray(2048), 2048)
                while (true) {
                    packet.length = 2048
                    socket.receive(packet)
                    val (ad, gone) = runCatching { announcement(packet.data.copyOf(packet.length)) }.getOrNull() ?: continue
                    if (gone) listener.onServiceLost(ad) else listener.onServiceFound(ad)
                }
            }
        }
        val query = ByteArrayOutputStream()
        DataOutputStream(query).run {
            intArrayOf(0, 0, 1, 0, 0, 0).forEach(::writeShort)
            "_tsuzuki._tcp.local".split('.').forEach { writeByte(it.length); writeBytes(it) }
            writeByte(0); writeShort(12); writeShort(1)
        }
        socket.send(DatagramPacket(query.toByteArray(), query.size(), group))
    }

    private fun announcement(packet: ByteArray): Pair<NsdServiceInfo, Boolean>? {
        val data = DataInputStream(packet.inputStream())
        data.readShort()
        if (data.readUnsignedShort() and 0x8000 == 0) return null
        data.readShort()
        val answers = data.readUnsignedShort()
        data.readInt()
        fun name() = generateSequence { data.readUnsignedByte().takeIf { it > 0 }?.let { String(data.readNBytes(it)) } }.joinToString(".")
        val info = NsdServiceInfo()
        var gone = false
        repeat(answers) {
            val owner = name()
            val type = data.readUnsignedShort()
            data.readShort()
            gone = data.readInt() == 0
            val body = data.readNBytes(data.readUnsignedShort())
            when (type) {
                33 -> {
                    info.serviceName = owner.substringBefore("._tsuzuki")
                    info.port = (body[4].toInt() and 255 shl 8) or (body[5].toInt() and 255)
                }
                16 -> String(body, 1, body.size - 1).split('=').let { info.setAttribute(it[0], it[1]) }
                1 -> info.host = InetAddress.getByAddress(body)
            }
        }
        return info to gone
    }

    private companion object {
        val lan: NetworkInterface = NetworkInterface.getNetworkInterfaces().asSequence().first { card ->
            card.isUp && !card.isLoopback && card.supportsMulticast() && card.inetAddresses.asSequence().any { it.isSiteLocalAddress }
        }
    }
}
