package mihon.data.extension.service

import dev.errnolink.tsuzuki.extension.ExtensionStoreProtoDecoder
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.okio.decodeFromBufferedSource
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import mihon.data.extension.model.NetworkExtensionStore
import mihon.data.extension.model.NetworkLegacyExtension
import mihon.data.extension.model.NetworkLegacyExtensionRepo
import mihon.data.extension.model.toAvailableExtensions
import mihon.domain.extension.model.ExtensionStore
import okio.BufferedSource
import okio.buffer
import okio.gzip
import tachiyomi.core.common.util.system.logcat
import kotlin.coroutines.cancellation.CancellationException

class ExtensionStoreService internal constructor(
    private val clientProvider: () -> okhttp3.OkHttpClient,
    private val json: Json,
    private val protoBuf: ProtoBuf,
) {
    constructor(
        network: NetworkHelper,
        json: Json,
        protoBuf: ProtoBuf,
    ) : this({ network.client }, json, protoBuf)

    private val client: okhttp3.OkHttpClient
        get() = clientProvider()

    suspend fun fetch(indexUrl: String): Result<ExtensionStore> {
        var updatedIndexUrl: String = indexUrl
        return try {
            // KMK -->
            val store = client.newCall(GET(updatedIndexUrl)).awaitSuccess().use { response ->
                val source = response.body.source().decompressIfGzipped()
                // KMK <--
                val networkStore = when (source.peek().readByte()) {
                    // "[..."
                    0x5B.toByte() -> run {
                        if (!indexUrl.endsWith("/index.min.json")) {
                            throw IllegalArgumentException("Provided legacy store url is not valid")
                        }
                        updatedIndexUrl = indexUrl.replace("/index.min.json", "/repo.json")
                        client.newCall(GET(updatedIndexUrl)).awaitSuccess().use {
                            json.decodeFromBufferedSource<NetworkLegacyExtensionRepo>(it.body.source())
                        }
                    }
                    // "{..."
                    0x7B.toByte() -> try {
                        json.decodeFromBufferedSource<NetworkLegacyExtensionRepo>(source.peek())
                        // KMK -->
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        // KMK <--
                        json.decodeFromBufferedSource<NetworkExtensionStore>(source)
                    }
                    else -> ExtensionStoreProtoDecoder.decodeStore(protoBuf, source.readByteArray())
                }

                if (networkStore is NetworkLegacyExtensionRepo && networkStore.indexV2 != null) {
                    return fetch(networkStore.indexV2)
                }

                networkStore.toExtensionStore(updatedIndexUrl)
            }
            Result.success(store)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) {
                "Failed to add extension store '$updatedIndexUrl'"
            }
            Result.failure(e)
        }
    }

    suspend fun getExtensions(store: ExtensionStore): Result<List<Extension.Available>> {
        if (!store.isTrustedForExtensions) {
            return Result.failure(
                IllegalStateException("Extension store '${store.name}' (${store.indexUrl}) is not approved"),
            )
        }
        return try {
            val listUrl = store.extensionListUrl
            val extensions = if (listUrl != null) {
                verifyPinnedStoreKey(store).getOrThrow()
                // KMK -->
                client.newCall(GET(listUrl)).awaitSuccess().use { response ->
                    val source = response.body.source().decompressIfGzipped()
                    // KMK <--
                    when (source.peek().readByte()) {
                        // "{..."
                        0x7B.toByte() -> json.decodeFromBufferedSource<NetworkExtensionStore.ExtensionList>(source)
                        else -> ExtensionStoreProtoDecoder.decodeExtensionList(
                            protoBuf,
                            source.readByteArray(),
                        )
                    }
                        .toAvailableExtensions(store)
                }
            } else if (!store.isLegacy) {
                // KMK -->
                client.newCall(GET(store.indexUrl)).awaitSuccess().use { response ->
                    val source = response.body.source().decompressIfGzipped()
                    // KMK <--
                    val networkStore = when (source.peek().readByte()) {
                        // "{..."
                        0x7B.toByte() -> json.decodeFromBufferedSource<NetworkExtensionStore>(source)
                        else -> ExtensionStoreProtoDecoder.decodeStore(protoBuf, source.readByteArray())
                    }
                    if (!mihon.domain.extension.model.isValidExtensionSigningKey(networkStore.signingKey) ||
                        !networkStore.signingKey.equals(store.signingKey, ignoreCase = true)
                    ) {
                        return Result.failure(
                            IllegalStateException(
                                "Pinned signing key mismatch for extension store '${store.name}' (${store.indexUrl})",
                            ),
                        )
                    }
                    val extensionList = networkStore.extensionList ?: run {
                        logcat(LogPriority.WARN) {
                            "Extension store '${store.name}' (${store.indexUrl}) has no extension list, skipping"
                        }
                        return Result.failure(
                            IllegalStateException("Extension store '${store.name}' has no extension list"),
                        )
                    }
                    extensionList.toAvailableExtensions(store)
                }
            } else {
                verifyPinnedStoreKey(store).getOrThrow()
                val storeBaseUrl = store.indexUrl.removeSuffix("/repo.json")
                // KMK -->
                client.newCall(GET("$storeBaseUrl/index.min.json")).awaitSuccess().use { response ->
                    val source = response.body.source()
                    // KMK <--
                    json.decodeFromBufferedSource<List<NetworkLegacyExtension>>(source)
                        .map { it.toAvailableExtension(store, storeBaseUrl) }
                }
            }
            Result.success(extensions)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun verifyPinnedStoreKey(store: ExtensionStore): Result<ExtensionStore> {
        return fetch(store.indexUrl).mapCatching { fetched ->
            if (!fetched.hasValidSigningKey ||
                !fetched.signingKey.equals(store.signingKey, ignoreCase = true)
            ) {
                throw IllegalStateException(
                    "Pinned signing key mismatch for extension store '${store.name}' (${store.indexUrl})",
                )
            }
            fetched
        }
    }

    private fun BufferedSource.decompressIfGzipped(): BufferedSource {
        val isGzip = peek().use { peeked ->
            try {
                peeked.readShort().toInt() == 0x1f8b
            } catch (_: Exception) {
                false
            }
        }

        return if (isGzip) gzip().buffer() else this
    }
}
