package dev.errnolink.tsuzuki.extension

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import mihon.data.extension.repository.ExtensionStoreRepositoryImpl
import mihon.data.extension.service.ExtensionStoreService
import mihon.domain.extension.model.ExtensionStore
import mihon.domain.extension.model.NO_SIGNING_KEY
import mihon.domain.extension.repository.ExtensionStoreKeyChangedException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.data.AndroidDatabaseHandler
import tachiyomi.data.Chapters
import tachiyomi.data.Database
import tachiyomi.data.DateColumnAdapter
import tachiyomi.data.History
import tachiyomi.data.Mangas
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.StringListColumnAdapter
import tachiyomi.data.UpdateStrategyColumnAdapter
import tachiyomi.data.data.newInstance
import tachiyomi.data.data.schema
import java.util.concurrent.atomic.AtomicInteger

class ExtensionStorePinningTest {

    private lateinit var db: Database
    private lateinit var handler: AndroidDatabaseHandler
    private val json = Json { ignoreUnknownKeys = true }
    private val protoBuf = ProtoBuf

    private val responses = mutableMapOf<String, String>()
    private val requestCount = AtomicInteger(0)
    private var whileFetching: (() -> Unit)? = null

    private val client = OkHttpClient.Builder()
        .addInterceptor { chain ->
            requestCount.incrementAndGet()
            val url = chain.request().url.toString()
            whileFetching?.invoke()
            val body = responses[url]
            if (body != null) {
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            } else {
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(404)
                    .message("Not Found")
                    .body("".toResponseBody("text/plain".toMediaType()))
                    .build()
            }
        }
        .build()

    private lateinit var service: ExtensionStoreService
    private lateinit var repository: ExtensionStoreRepositoryImpl

    @BeforeEach
    fun setUp() {
        responses.clear()
        requestCount.set(0)
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { Database::class.schema.create(it) }
        db = Database::class.newInstance(
            driver,
            Chapters.Adapter(MemoColumnAdapter),
            History.Adapter(DateColumnAdapter),
            Mangas.Adapter(StringListColumnAdapter, UpdateStrategyColumnAdapter, MemoColumnAdapter),
        )
        handler = AndroidDatabaseHandler(db, driver, Dispatchers.IO)
        service = ExtensionStoreService(clientProvider = { client }, json = json, protoBuf = protoBuf)
        repository = ExtensionStoreRepositoryImpl(service = service, handler = handler)
    }

    private fun v2StoreJson(
        name: String = "Pinned Store",
        signingKey: String = KEY_A,
        extensionListUrl: String? = null,
        includeInlineList: Boolean = extensionListUrl == null,
    ): String {
        val listJson = if (includeInlineList) {
            """
            "extensionList": {
              "extensions": [
                {
                  "name": "Example Ext",
                  "packageName": "eu.kanade.tachiyomi.extension.en.example",
                  "resources": {
                    "apkUrl": "https://store.invalid/example.apk",
                    "iconUrl": "https://store.invalid/example.png"
                  },
                  "extensionLib": "1.4",
                  "versionCode": 10,
                  "versionName": "1.4.10",
                  "contentWarning": "CONTENT_WARNING_SAFE",
                  "sources": [
                    { "id": 1, "name": "Example", "language": "en" }
                  ]
                }
              ]
            },
            """.trimIndent()
        } else {
            """"extensionList": null,"""
        }
        val listUrlJson = if (extensionListUrl != null) "\"$extensionListUrl\"" else "null"
        return """
            {
              "name": "$name",
              "badgeLabel": "$name",
              "signingKey": "$signingKey",
              "contact": { "website": "https://store.invalid", "discord": null },
              $listJson
              "extensionListUrl": $listUrlJson
            }
        """.trimIndent().trimStart()
    }

    private fun legacyRepoJson(
        name: String = "Legacy Store",
        signingKey: String = KEY_A,
        indexV2: String? = null,
    ): String {
        val v2Value = if (indexV2 != null) "\"$indexV2\"" else "null"
        return """
            {
              "index_v2": $v2Value,
              "meta": {
                "name": "$name",
                "shortName": "$name",
                "website": "https://legacy.invalid",
                "signingKeyFingerprint": "$signingKey"
              }
            }
        """.trimIndent().trimStart()
    }

    private fun legacyIndexJson(): String = """
        [
          {
            "name": "Tachiyomi: Legacy Ext",
            "pkg": "eu.kanade.tachiyomi.extension.en.legacy",
            "apk": "legacy.apk",
            "lang": "en",
            "code": 5,
            "version": "1.4.5",
            "nsfw": 0,
            "sources": [
              { "name": "Legacy", "lang": "en", "id": 2, "baseUrl": "https://legacy.invalid" }
            ]
          }
        ]
    """.trimIndent()

    @Test
    fun `insert pins signing key and rejects key change while retaining previous approved row`() = runBlocking {
        val url = "https://store.invalid/index.json"
        responses[url] = v2StoreJson(name = "Original Name", signingKey = KEY_A)

        val first = repository.insert(url)
        assertTrue(first.isSuccess)
        val initial = repository.getAll().single()
        assertEquals("Original Name", initial.name)
        assertEquals(KEY_A, initial.signingKey)
        assertTrue(initial.isApproved)

        // Server rotates signing key and changes name.
        responses[url] = v2StoreJson(name = "Hijacked Store", signingKey = KEY_B)
        val second = repository.insert(url)
        assertTrue(second.isFailure)

        // Previous approved row must remain completely intact.
        val retained = repository.getAll().single()
        assertEquals("Original Name", retained.name)
        assertEquals(KEY_A, retained.signingKey)
        assertTrue(retained.isApproved)
    }

    @Test
    fun `refreshAll rejects signing key change and retains previous approved row`() = runBlocking {
        val url = "https://store.invalid/index.json"
        responses[url] = v2StoreJson(name = "Trusted Store", signingKey = KEY_A)
        assertTrue(repository.insert(url).isSuccess)

        // Matching key updates metadata cleanly.
        responses[url] = v2StoreJson(name = "Trusted Store v2", signingKey = KEY_A.uppercase())
        repository.refreshAll()
        val updated = repository.getAll().single()
        assertEquals("Trusted Store v2", updated.name)
        assertEquals(KEY_A, updated.signingKey)
        assertTrue(updated.isApproved)

        // Key change on refresh must be rejected and previous row retained.
        responses[url] = v2StoreJson(name = "Evil Store", signingKey = KEY_B)
        repository.refreshAll()
        val retained = repository.getAll().single()
        assertEquals("Trusted Store v2", retained.name)
        assertEquals(KEY_A, retained.signingKey)
        assertTrue(retained.isApproved)
    }

    @Test
    fun `refreshAll rejects signing key change behind legacy indexV2 redirect and retains original row`() = runBlocking {
        val legacyUrl = "https://legacy.invalid/repo.json"
        val v2Url = "https://store.invalid/v2/index.json"
        responses[legacyUrl] = legacyRepoJson(name = "Legacy Store", signingKey = KEY_A)
        assertTrue(repository.insert(legacyUrl).isSuccess)

        // Legacy repo now redirects to a v2 index signed by a different key.
        responses[legacyUrl] = legacyRepoJson(name = "Legacy Store", signingKey = KEY_A, indexV2 = v2Url)
        responses[v2Url] = v2StoreJson(name = "Hijacked v2", signingKey = KEY_B)

        repository.refreshAll()

        val stores = repository.getAll()
        assertEquals(1, stores.size)
        assertEquals(legacyUrl, stores.single().indexUrl)
        assertEquals("Legacy Store", stores.single().name)
        assertEquals(KEY_A, stores.single().signingKey)
        assertTrue(stores.single().isApproved)
    }

    @Test
    fun `refreshAll does not bring back a store removed while it was being fetched`() = runBlocking {
        val url = "https://store.invalid/index.json"
        responses[url] = v2StoreJson(signingKey = KEY_A)
        assertTrue(repository.insert(url).isSuccess)

        whileFetching = { db.extension_storeQueries.delete(url) }
        repository.refreshAll()

        assertEquals(emptyList<ExtensionStore>(), repository.getAll())
    }

    @Test
    fun `refreshAll reports the stores that moved`() = runBlocking {
        val legacyUrl = "https://legacy.invalid/repo.json"
        val v2Url = "https://store.invalid/v2/index.json"
        val keylessUrl = "https://keyless.invalid/repo.json"
        val keylessV2Url = "https://keyless.invalid/v2/index.json"
        responses[legacyUrl] = legacyRepoJson(signingKey = KEY_A)
        assertTrue(repository.insert(legacyUrl).isSuccess)
        repository.insertFromPreference(keylessUrl, "Migrated Pref")
        assertEquals(emptyMap<String, String>(), repository.refreshAll())

        responses[legacyUrl] = legacyRepoJson(signingKey = KEY_A, indexV2 = v2Url)
        responses[v2Url] = v2StoreJson(signingKey = KEY_A)
        responses[keylessUrl] = legacyRepoJson(signingKey = KEY_B, indexV2 = keylessV2Url)
        responses[keylessV2Url] = v2StoreJson(signingKey = KEY_B)

        assertEquals(mapOf(legacyUrl to v2Url, keylessUrl to keylessV2Url), repository.refreshAll())
        assertEquals(setOf(v2Url, keylessV2Url), repository.getAll().map { it.indexUrl }.toSet())
    }

    @Test
    fun `refreshAll skips unapproved restored store without network request or auto-approval`() = runBlocking {
        val url = "https://restored.invalid/index.json"
        db.extension_storeQueries.upsert(
            indexUrl = url,
            name = "Restored Store",
            badgeLabel = "Restored",
            signingKey = KEY_A,
            contactWebsite = "https://restored.invalid",
            contactDiscord = null,
            isLegacy = false,
            extensionListUrl = null,
            approved = false,
        )
        responses[url] = v2StoreJson(name = "Updated Remote", signingKey = KEY_A)

        repository.refreshAll()

        assertEquals(0, requestCount.get())
        val row = repository.getAll().single()
        assertFalse(row.isApproved)
        assertEquals("Restored Store", row.name)
    }

    @Test
    fun `getExtensions rejects v2 inline index when signing key changes`() = runBlocking {
        val url = "https://store.invalid/index.json"
        val pinnedStore = ExtensionStore(
            indexUrl = url,
            name = "Pinned Store",
            badgeLabel = "Pinned",
            signingKey = KEY_A,
            contact = ExtensionStore.Contact("https://store.invalid", null),
            isLegacy = false,
            extensionListUrl = null,
            isApproved = true,
        )

        responses[url] = v2StoreJson(signingKey = KEY_A)
        val ok = service.getExtensions(pinnedStore)
        assertTrue(ok.isSuccess)
        assertEquals(1, ok.getOrThrow().size)

        // Server silently rotates key in inline index response.
        responses[url] = v2StoreJson(signingKey = KEY_B)
        val rejected = service.getExtensions(pinnedStore)
        assertTrue(rejected.isFailure)
    }

    @Test
    fun `getExtensions rejects legacy index when repo signing key changes`() = runBlocking {
        val repoUrl = "https://legacy.invalid/repo.json"
        val indexUrl = "https://legacy.invalid/index.min.json"
        val pinnedLegacy = ExtensionStore(
            indexUrl = repoUrl,
            name = "Legacy Store",
            badgeLabel = "Legacy",
            signingKey = KEY_A,
            contact = ExtensionStore.Contact("https://legacy.invalid", null),
            isLegacy = true,
            extensionListUrl = null,
            isApproved = true,
        )

        responses[repoUrl] = legacyRepoJson(signingKey = KEY_A)
        responses[indexUrl] = legacyIndexJson()
        val ok = service.getExtensions(pinnedLegacy)
        assertTrue(ok.isSuccess)
        assertEquals(1, ok.getOrThrow().size)

        // Repo signing key rotates while index.min.json remains available.
        responses[repoUrl] = legacyRepoJson(signingKey = KEY_B)
        val rejected = service.getExtensions(pinnedLegacy)
        assertTrue(rejected.isFailure)
    }

    @Test
    fun `getExtensions rejects split extension list when store signing key changes`() = runBlocking {
        val storeUrl = "https://store.invalid/meta.json"
        val listUrl = "https://store.invalid/list.json"
        val pinnedSplit = ExtensionStore(
            indexUrl = storeUrl,
            name = "Split Store",
            badgeLabel = "Split",
            signingKey = KEY_A,
            contact = ExtensionStore.Contact("https://store.invalid", null),
            isLegacy = false,
            extensionListUrl = listUrl,
            isApproved = true,
        )

        responses[storeUrl] = v2StoreJson(signingKey = KEY_A, extensionListUrl = listUrl, includeInlineList = false)
        responses[listUrl] = """
            {
              "extensions": [
                {
                  "name": "Split Ext",
                  "packageName": "eu.kanade.tachiyomi.extension.en.split",
                  "resources": {
                    "apkUrl": "https://store.invalid/split.apk",
                    "iconUrl": "https://store.invalid/split.png"
                  },
                  "extensionLib": "1.4",
                  "versionCode": 1,
                  "versionName": "1.4.1",
                  "contentWarning": "CONTENT_WARNING_SAFE",
                  "sources": [{ "id": 3, "name": "Split", "language": "en" }]
                }
              ]
            }
        """.trimIndent()
        assertTrue(service.getExtensions(pinnedSplit).isSuccess)

        responses[storeUrl] = v2StoreJson(signingKey = KEY_B, extensionListUrl = listUrl, includeInlineList = false)
        assertTrue(service.getExtensions(pinnedSplit).isFailure)
    }

    @Test
    fun `fetchExtensions ignores unapproved stores until independently approved`() = runBlocking {
        val url = "https://restored.invalid/index.json"
        db.extension_storeQueries.upsert(
            indexUrl = url,
            name = "Restored Store",
            badgeLabel = "Restored",
            signingKey = KEY_A,
            contactWebsite = "https://restored.invalid",
            contactDiscord = null,
            isLegacy = false,
            extensionListUrl = null,
            approved = false,
        )
        responses[url] = v2StoreJson(signingKey = KEY_A)

        // Unapproved restored store must not be queried or returned.
        val beforeApproval = repository.fetchExtensions(emptySet())
        assertTrue(beforeApproval.isEmpty())
        assertEquals(0, requestCount.get())

        // Independent user approval enables it.
        assertTrue(repository.approve(url, KEY_A).isSuccess)
        val afterApproval = repository.fetchExtensions(emptySet())
        assertEquals(1, afterApproval.size)
        assertEquals("eu.kanade.tachiyomi.extension.en.example", afterApproval.single().pkgName)
    }

    @Test
    fun `a failed store is reported even when another store offers an update`() = runBlocking {
        val first = "https://first.invalid/index.json"
        val second = "https://second.invalid/index.json"
        for (url in listOf(first, second)) {
            db.extension_storeQueries.upsert(url, url, url, KEY_A, url, null, false, null, true)
            responses[url] = v2StoreJson(signingKey = KEY_A)
        }
        assertEquals(2, repository.fetchExtensions(emptySet()).size)
        responses.remove(first)
        responses[second] = v2StoreJson(signingKey = KEY_A).replace("extension.en.example", "extension.en.changed")
        val failures = mutableListOf<Throwable>()
        val mixed = repository.fetchExtensions(emptySet()) { failures += it }
        assertEquals(listOf("changed"), mixed.map { it.pkgName.substringAfterLast('.') })
        assertEquals(1, failures.size)
        repository.fetchExtensions(setOf(first)) { failures += it }
        assertEquals(1, failures.size)
    }

    @Test
    fun `approve rejects stores without valid signing key`() = runBlocking {
        val url = "https://pref.invalid/repo.json"
        repository.insertFromPreference(url, "Migrated Pref")

        val row = repository.getAll().single()
        assertFalse(row.isApproved)
        assertEquals(NO_SIGNING_KEY, row.signingKey)

        assertTrue(repository.approve(url, NO_SIGNING_KEY).isFailure)
        assertFalse(repository.getAll().single().isApproved)
    }

    @Test
    fun `refreshAll gives a store without a key its key but leaves approval to the user`() = runBlocking {
        val url = "https://pref.invalid/index.json"
        repository.insertFromPreference(url, "Migrated Pref")

        // Unreachable: the store stays as it is.
        repository.refreshAll()
        assertEquals(NO_SIGNING_KEY, repository.getAll().single().signingKey)

        responses[url] = v2StoreJson(name = "Recovered Store", signingKey = KEY_A)
        repository.refreshAll()

        val recovered = repository.getAll().single()
        assertEquals("Recovered Store", recovered.name)
        assertEquals(KEY_A, recovered.signingKey)
        assertFalse(recovered.isApproved)

        assertTrue(repository.approve(url, KEY_A).isSuccess)
        assertTrue(repository.getAll().single().isTrustedForExtensions)
    }

    @Test
    fun `a keyless store that moved does not touch the store at its new address`() = runBlocking {
        val legacyUrl = "https://legacy.invalid/repo.json"
        val v2Url = "https://store.invalid/v2/index.json"
        responses[v2Url] = v2StoreJson(name = "Approved v2", signingKey = KEY_A)
        assertTrue(repository.insert(v2Url).isSuccess)
        repository.insertFromPreference(legacyUrl, "Migrated Pref")
        responses[legacyUrl] = legacyRepoJson(signingKey = KEY_B, indexV2 = v2Url)
        responses[v2Url] = v2StoreJson(name = "Hijacked v2", signingKey = KEY_B)

        repository.refreshAll()

        val store = repository.getAll().single()
        assertEquals(v2Url, store.indexUrl)
        assertEquals("Approved v2", store.name)
        assertEquals(KEY_A, store.signingKey)
        assertTrue(store.isApproved)
    }

    @Test
    fun `approve trusts only the key that was shown`() = runBlocking {
        val url = "https://restored.invalid/index.json"
        // The dialog showed KEY_A; a sync replaced the pending row with KEY_B before the tap.
        db.extension_storeQueries.upsert(
            indexUrl = url,
            name = "Replaced Store",
            badgeLabel = "Replaced",
            signingKey = KEY_B,
            contactWebsite = "https://restored.invalid",
            contactDiscord = null,
            isLegacy = false,
            extensionListUrl = null,
            approved = false,
        )

        val error = repository.approve(url, KEY_A).exceptionOrNull()

        assertEquals(KEY_B, (error as ExtensionStoreKeyChangedException).current.signingKey)
        assertFalse(repository.getAll().single().isApproved)

        assertTrue(repository.approve(url, KEY_B).isSuccess)
        assertTrue(repository.getAll().single().isApproved)
    }

    @Test
    fun `migration 57 approves existing rows except those without a key`() {
        val migrationDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        Database::class.schema.create(migrationDriver)
        migrationDriver.execute(null, "DROP TABLE extension_store", 0)
        migrationDriver.execute(
            null,
            """
            CREATE TABLE extension_store(
                index_url TEXT NOT NULL PRIMARY KEY,
                name TEXT NOT NULL,
                badge_label TEXT NOT NULL,
                signing_key TEXT NOT NULL,
                contact_website TEXT NOT NULL,
                contact_discord TEXT,
                is_legacy INTEGER NOT NULL,
                extension_list_url TEXT
            )
            """.trimIndent(),
            0,
        )
        migrationDriver.execute(
            null,
            """
            INSERT INTO extension_store(
                index_url, name, badge_label, signing_key, contact_website, contact_discord, is_legacy, extension_list_url
            ) VALUES (
                'https://pre57.invalid/index.json', 'Pre-57 Store', 'Pre57', '$KEY_A', 'https://pre57.invalid', NULL, 0, NULL
            ), (
                'https://keyless.invalid/index.json', 'Keyless', 'Keyless', '$NO_SIGNING_KEY', 'https://keyless.invalid', NULL, 0, NULL
            ), (
                'https://blank.invalid/index.json', 'Blank', 'Blank', '', 'https://blank.invalid', NULL, 0, NULL
            )
            """.trimIndent(),
            0,
        )
        Database::class.schema.migrate(migrationDriver, 57, 58)

        val migratedDb = Database::class.newInstance(
            migrationDriver,
            Chapters.Adapter(MemoColumnAdapter),
            History.Adapter(DateColumnAdapter),
            Mangas.Adapter(StringListColumnAdapter, UpdateStrategyColumnAdapter, MemoColumnAdapter),
        )
        val row = migratedDb.extension_storeQueries.get("https://pre57.invalid/index.json").executeAsOne()
        assertTrue(row.approved)
        assertEquals(KEY_A, row.signing_key)
        assertFalse(migratedDb.extension_storeQueries.get("https://keyless.invalid/index.json").executeAsOne().approved)
        assertFalse(migratedDb.extension_storeQueries.get("https://blank.invalid/index.json").executeAsOne().approved)
    }

    private companion object {
        const val KEY_A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        const val KEY_B = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
    }
}
