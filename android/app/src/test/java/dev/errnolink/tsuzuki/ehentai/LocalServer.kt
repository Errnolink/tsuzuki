package dev.errnolink.tsuzuki.ehentai

import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** A server on this machine, for what happens below OkHttp's own interceptors. One request per connection. */
internal class LocalServer : AutoCloseable {
    private val socket = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
    val url = "http://${socket.inetAddress.hostAddress}:${socket.localPort}/"
    val bodies = CopyOnWriteArrayList<String>()

    /** The first line and the headers of every request. */
    val heads = CopyOnWriteArrayList<List<String>>()

    /** The raw answer to request n, or null to drop the connection after the request was read. */
    @Volatile var answer: (Int) -> String? = { null }

    // The render tests close the network for the whole process, so this machine is let through while the server runs
    private val before: ProxySelector? = ProxySelector.getDefault()

    init {
        ProxySelector.setDefault(object : ProxySelector() {
            override fun select(uri: URI): List<Proxy> =
                if (uri.port == socket.localPort) listOf(Proxy.NO_PROXY) else before?.select(uri).orEmpty()
            override fun connectFailed(uri: URI?, address: SocketAddress?, error: IOException?) = Unit
        })
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                client.use {
                    val input = it.getInputStream().bufferedReader()
                    val head = generateSequence { input.readLine()?.ifEmpty { null } }.toList()
                    val length = head.firstOrNull { line -> line.startsWith("Content-Length", true) }
                        ?.substringAfter(": ")?.toInt() ?: 0
                    heads += head
                    bodies += String(CharArray(length) { input.read().toChar() })
                    answer(bodies.size)?.let { text -> it.getOutputStream().write(text.toByteArray()) }
                }
            }
        }
    }

    fun http(status: String, body: String, header: String = "X: y") =
        "HTTP/1.1 $status\r\n$header\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"

    override fun close() {
        ProxySelector.setDefault(before)
        socket.close()
    }
}
