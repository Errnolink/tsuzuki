package dev.errnolink.tsuzuki.extension

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import mihon.data.extension.model.NetworkExtensionStore

/**
 * Decodes extension store protobuf payloads across both standard Keiyoushi schema
 * (`Extension` field 8 = `sources`) and Yūzōnō/Aniyomi mirror schema (`Extension` field 8 = varint
 * flag, field 9 = `sources`).
 */
object ExtensionStoreProtoDecoder {

    @Serializable
    internal data class AniyomiStore(
        @ProtoNumber(1) val name: String = "",
        @ProtoNumber(2) val badgeLabel: String = "",
        @ProtoNumber(3) val signingKey: String = "",
        @ProtoNumber(4) val contact: NetworkExtensionStore.Contact = NetworkExtensionStore.Contact("", null),
        @ProtoNumber(101) val extensionList: AniyomiExtensionList? = null,
        @ProtoNumber(102) val extensionListUrl: String? = null,
    ) {
        fun toNetworkExtensionStore(): NetworkExtensionStore = NetworkExtensionStore(
            name = name,
            badgeLabel = badgeLabel,
            signingKey = signingKey,
            contact = contact,
            extensionList = extensionList?.toNetworkExtensionList(),
            extensionListUrl = extensionListUrl,
        )
    }

    @Serializable
    internal data class AniyomiExtensionList(
        @ProtoNumber(1) val extensions: List<AniyomiExtension> = emptyList(),
    ) {
        fun toNetworkExtensionList(): NetworkExtensionStore.ExtensionList =
            NetworkExtensionStore.ExtensionList(extensions.map { it.toNetworkExtension() })
    }

    @Serializable
    internal data class AniyomiExtension(
        @ProtoNumber(1) val name: String = "",
        @ProtoNumber(2) val packageName: String = "",
        @ProtoNumber(3) val resources: NetworkExtensionStore.Resources = NetworkExtensionStore.Resources("", ""),
        @ProtoNumber(4) val extensionLib: String = "",
        @ProtoNumber(5) val versionCode: Long = 0L,
        @ProtoNumber(6) val versionName: String = "",
        @ProtoNumber(7) val contentWarning: NetworkExtensionStore.ContentWarning = NetworkExtensionStore.ContentWarning.UNSPECIFIED,
        @ProtoNumber(8) val hasReadmeOrFlag: Long = 0L,
        @ProtoNumber(9) val sources: List<NetworkExtensionStore.Source> = emptyList(),
    ) {
        fun toNetworkExtension(): NetworkExtensionStore.Extension = NetworkExtensionStore.Extension(
            name = name,
            packageName = packageName,
            resources = resources,
            extensionLib = extensionLib,
            versionCode = versionCode,
            versionName = versionName,
            contentWarning = contentWarning,
            sources = sources,
        )
    }

    fun decodeStore(protoBuf: ProtoBuf, bytes: ByteArray): NetworkExtensionStore {
        return try {
            protoBuf.decodeFromByteArray<NetworkExtensionStore>(bytes)
        } catch (primaryError: SerializationException) {
            try {
                protoBuf.decodeFromByteArray<AniyomiStore>(bytes).toNetworkExtensionStore()
            } catch (_: SerializationException) {
                throw primaryError
            }
        }
    }

    fun decodeExtensionList(protoBuf: ProtoBuf, bytes: ByteArray): NetworkExtensionStore.ExtensionList {
        return try {
            protoBuf.decodeFromByteArray<NetworkExtensionStore.ExtensionList>(bytes)
        } catch (primaryError: SerializationException) {
            try {
                protoBuf.decodeFromByteArray<AniyomiExtensionList>(bytes).toNetworkExtensionList()
            } catch (_: SerializationException) {
                throw primaryError
            }
        }
    }
}
