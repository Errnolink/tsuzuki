package dev.errnolink.tsuzuki.extension

import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import mihon.data.extension.model.NetworkExtensionStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class ExtensionStoreProtoDecoderTest {

    private val protoBuf = ProtoBuf { encodeDefaults = false }

    @Test
    fun `decodes both Keiyoushi schema and Aniyomi Yuzono varint-8 schema without losing sources`() {
        val sampleSource = NetworkExtensionStore.Source(
            id = 42L,
            name = "Sample Source",
            language = "en",
            homeUrl = "https://example.org",
        )
        val keiyoushiStore = NetworkExtensionStore(
            name = "Keiyoushi",
            badgeLabel = "KEI",
            signingKey = "abc123",
            contact = NetworkExtensionStore.Contact("https://example.org", null),
            extensionList = NetworkExtensionStore.ExtensionList(
                extensions = listOf(
                    NetworkExtensionStore.Extension(
                        name = "Ext One",
                        packageName = "eu.kanade.tachiyomi.extension.en.one",
                        resources = NetworkExtensionStore.Resources("apk", "icon"),
                        extensionLib = "1.4",
                        versionCode = 10L,
                        versionName = "1.4.10",
                        contentWarning = NetworkExtensionStore.ContentWarning.SAFE,
                        sources = listOf(sampleSource),
                    ),
                ),
            ),
            extensionListUrl = null,
        )

        val keiyoushiBytes = protoBuf.encodeToByteArray(keiyoushiStore)
        assertEquals(keiyoushiStore, ExtensionStoreProtoDecoder.decodeStore(protoBuf, keiyoushiBytes))

        val yuzonoStore = ExtensionStoreProtoDecoder.AniyomiStore(
            name = "Yūzōnō",
            badgeLabel = "YZ",
            signingKey = "def456",
            contact = NetworkExtensionStore.Contact("https://yuzono.example", null),
            extensionList = ExtensionStoreProtoDecoder.AniyomiExtensionList(
                extensions = listOf(
                    ExtensionStoreProtoDecoder.AniyomiExtension(
                        name = "Yuzono Ext",
                        packageName = "eu.kanade.tachiyomi.extension.all.yuzono",
                        resources = NetworkExtensionStore.Resources("apk2", "icon2"),
                        extensionLib = "1.4",
                        versionCode = 20L,
                        versionName = "1.4.20",
                        contentWarning = NetworkExtensionStore.ContentWarning.SAFE,
                        hasReadmeOrFlag = 1L,
                        sources = listOf(sampleSource),
                    ),
                ),
            ),
            extensionListUrl = null,
        )
        val yuzonoBytes = protoBuf.encodeToByteArray(yuzonoStore)

        // Upstream decoder fails with SerializationException on Aniyomi field 8 varint.
        assertThrows(SerializationException::class.java) {
            protoBuf.decodeFromByteArray<NetworkExtensionStore>(yuzonoBytes)
        }

        val decoded = ExtensionStoreProtoDecoder.decodeStore(protoBuf, yuzonoBytes)
        assertEquals("Yūzōnō", decoded.name)
        assertEquals(listOf(sampleSource), decoded.extensionList?.extensions?.single()?.sources)

        val listBytes = protoBuf.encodeToByteArray(yuzonoStore.extensionList!!)
        val decodedList = ExtensionStoreProtoDecoder.decodeExtensionList(protoBuf, listBytes)
        assertEquals(listOf(sampleSource), decodedList.extensions.single().sources)
    }
}
