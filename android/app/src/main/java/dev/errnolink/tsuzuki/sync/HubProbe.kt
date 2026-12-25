package dev.errnolink.tsuzuki.sync

import eu.kanade.tachiyomi.network.await
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.ConnectionPool
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.Proxy
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.net.SocketFactory

/** Never trust a public service name with the API key. Check the peer on this socket first. */
internal class HubProbe(sockets: SocketFactory) {
    private val client = base.newBuilder().socketFactory(sockets).build()

    suspend fun checkPeer(address: String, id: String, token: String, cursor: Long): HubReply {
        if (id.isEmpty()) return version(address, token, cursor, hold = false)
        val nonce = UUID.randomUUID().toString().replace("-", "")
        val request = Request.Builder().url("$address/.well-known/tsuzuki?nonce=$nonce").build()
        return client.newCall(request).await().use { response ->
            check(response.isSuccessful) { "Hub discovery failed (HTTP ${response.code})" }
            val body = Json.parseToJsonElement(response.peekBody(1024).string()).jsonObject
            verify(address, id, token, cursor, nonce, body.getValue("proof").jsonPrimitive.content, body.getValue("cursor").jsonPrimitive.content)
        }
    }

    suspend fun version(address: String, token: String, cursor: Long, hold: Boolean): HubReply {
        val query = if (hold) "?since=$cursor&wait=25" else ""
        val request = Request.Builder().url("$address/api/sync/v2/version$query").header("X-API-Token", token).build()
        val call = client.newCall(request)
        if (hold) call.timeout().timeout(35, TimeUnit.SECONDS)
        return call.await().use { response ->
            if (response.code == 401 || response.code == 403) throw SyncRefused("Hub refused the key (HTTP ${response.code})")
            check(response.isSuccessful) { "Hub version failed (HTTP ${response.code})" }
            val seq = Json.parseToJsonElement(response.peekBody(1024).string()).jsonObject.getValue("seq").jsonPrimitive.long
            HubReply(response.header("X-Tsuzuki-Hub").orEmpty(), seq != cursor)
        }
    }

    companion object {
        private val base by lazy {
            // Every question gets its own connection. A kept one may lead to a PC that has restarted since or to
            // the last Wi-Fi, and then a PC that is there would count as away for half a minute.
            OkHttpClient.Builder().proxy(Proxy.NO_PROXY).followRedirects(false).retryOnConnectionFailure(false)
                .connectionPool(ConnectionPool(0, 1, TimeUnit.NANOSECONDS))
                .connectTimeout(3, TimeUnit.SECONDS).callTimeout(5, TimeUnit.SECONDS)
                .readTimeout(35, TimeUnit.SECONDS).build()
        }

        internal fun verify(address: String, id: String, token: String, cursor: Long, nonce: String, proof: String, stamp: String): HubReply {
            val url = address.toHttpUrl()
            val binding = "tsuzuki-v1:$id:${url.host}:${url.port}:$nonce"
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(token.toByteArray(), "HmacSHA256"))
            fun matches(input: String, encoded: String) = MessageDigest.isEqual(
                mac.doFinal(input.toByteArray()), Base64.getDecoder().decode(encoded),
            )
            if (!matches(binding, proof)) throw SyncRefused("Hub identity check failed")
            return HubReply(id, !matches("$binding:$cursor", stamp))
        }
    }
}
