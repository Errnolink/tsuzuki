package dev.errnolink.tsuzuki.extension

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.FeatureInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.pm.SigningInfo
import dev.errnolink.tsuzuki.extension.ExtensionApkVerifier.RejectionReason
import dev.errnolink.tsuzuki.extension.ExtensionApkVerifier.VerificationResult
import dev.errnolink.tsuzuki.sync.ExtensionSync
import dev.errnolink.tsuzuki.sync.ExtensionSyncRules
import eu.kanade.domain.base.BasePreferences
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.model.InstallStep
import eu.kanade.tachiyomi.extension.model.identityKey
import eu.kanade.tachiyomi.extension.util.ExtensionInstaller
import eu.kanade.tachiyomi.extension.util.ExtensionLoader
import eu.kanade.tachiyomi.util.lang.Hash
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mihon.domain.extension.model.ExtensionStore
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class ExtensionApkVerificationTest {

    private lateinit var app: Application
    private lateinit var fakePm: PackageManager
    private lateinit var testContext: Context

    private val archiveInfos = mutableMapOf<String, PackageInfo?>()
    private val installedShared = mutableMapOf<String, PackageInfo>()
    private val startedActivities = mutableListOf<Intent>()
    private val startedServices = mutableListOf<Intent>()

    private val sigABytes = "cert-signer-A".toByteArray()
    private val sigBBytes = "cert-signer-B".toByteArray()
    private val hashA = Hash.sha256(sigABytes).lowercase()
    private val hashB = Hash.sha256(sigBBytes).lowercase()

    private lateinit var approvedStore: ExtensionStore
    private lateinit var unapprovedStore: ExtensionStore

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        File(app.filesDir, "exts").deleteRecursively()
        app.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
        archiveInfos.clear()
        installedShared.clear()
        startedActivities.clear()
        startedServices.clear()

        approvedStore = ExtensionStore(
            indexUrl = "https://store.invalid/index.json",
            name = "Approved Store",
            badgeLabel = "Approved",
            signingKey = hashA,
            contact = ExtensionStore.Contact("https://store.invalid", null),
            isLegacy = false,
            extensionListUrl = null,
            isApproved = true,
        )
        unapprovedStore = approvedStore.copy(
            indexUrl = "https://restored.invalid/index.json",
            name = "Restored Store",
            isApproved = false,
        )

        fakePm = mockk(relaxed = true)
        @Suppress("DEPRECATION")
        every { fakePm.getPackageArchiveInfo(any<String>(), any<Int>()) } answers {
            archiveInfos[firstArg()]
        }
        @Suppress("DEPRECATION")
        every { fakePm.getPackageInfo(any<String>(), any<Int>()) } answers {
            val pkg = firstArg<String>()
            installedShared[pkg] ?: throw PackageManager.NameNotFoundException(pkg)
        }

        testContext = object : ContextWrapper(app) {
            override fun getPackageManager(): PackageManager = fakePm
            override fun startActivity(intent: Intent) {
                startedActivities.add(intent)
            }
            override fun startForegroundService(service: Intent): android.content.ComponentName? {
                startedServices.add(service)
                return null
            }
            override fun startService(service: Intent): android.content.ComponentName? {
                startedServices.add(service)
                return null
            }
        }
    }

    @After
    fun tearDown() {
        File(app.filesDir, "exts").deleteRecursively()
        app.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    private fun signingInfo(
        signers: List<ByteArray>,
        multiple: Boolean = signers.size > 1,
    ): SigningInfo {
        val sigs = signers.map { Signature(it) }.toTypedArray()
        return mockk {
            every { hasMultipleSigners() } returns multiple
            every { apkContentsSigners } returns sigs
            every { signingCertificateHistory } returns sigs
        }
    }

    private fun pkgInfo(
        pkgName: String,
        versionCode: Long = 10L,
        signers: List<ByteArray>? = listOf(sigABytes),
        isExtension: Boolean = true,
        multipleSigners: Boolean = false,
    ): PackageInfo = PackageInfo().apply {
        packageName = pkgName
        longVersionCode = versionCode
        if (isExtension) {
            reqFeatures = arrayOf(
                FeatureInfo().apply { name = ExtensionApkVerifier.EXTENSION_FEATURE },
            )
        }
        if (signers != null) {
            signingInfo = signingInfo(signers, multiple = multipleSigners)
        }
    }

    private fun writeFile(file: File, content: String): File {
        file.parentFile?.mkdirs()
        file.writeText(content)
        return file
    }

    private fun availableExt(
        pkg: String = PKG,
        store: ExtensionStore = approvedStore,
    ): Extension.Available = Extension.Available(
        name = "Sample",
        pkgName = pkg,
        versionName = "1.4.20",
        versionCode = 20L,
        libVersion = 1.4,
        lang = "en",
        isNsfw = false,
        sources = emptyList(),
        apkUrl = "https://store.invalid/sample.apk",
        iconUrl = "https://store.invalid/sample.png",
        signatureHash = store.signingKey,
        storeName = store.name,
        store = store,
    )

    private fun fakeHttpClient(payload: ByteArray = "fake-apk-bytes".toByteArray()): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(payload.toResponseBody("application/vnd.android.package-archive".toMediaType()))
                    .build()
            }
            .build()

    @Test
    fun `rejects APK with substituted package name and preserves existing private install`() {
        val existingPrivate = writeFile(File(app.filesDir, "exts/$PKG.ext"), "existing-v1")
        archiveInfos[existingPrivate.absolutePath] = pkgInfo(PKG, versionCode = 10L, signers = listOf(sigABytes))

        val staged = writeFile(File(app.cacheDir, "staged.apk"), "malicious-other-pkg")
        archiveInfos[staged.absolutePath] = pkgInfo(OTHER_PKG, versionCode = 99L, signers = listOf(sigABytes))

        val result = ExtensionApkVerifier.verify(
            context = testContext,
            apkFile = staged,
            expectedPkgName = PKG,
            expectedSigningKey = hashA,
            expectedStoreIndexUrl = approvedStore.indexUrl,
            approvedStores = listOf(approvedStore),
            enforceNonDowngrade = true,
        )
        assertTrue(result is VerificationResult.Rejected)
        assertEquals(RejectionReason.PACKAGE_NAME_MISMATCH, (result as VerificationResult.Rejected).reason)

        val installed = ExtensionLoader.installPrivateExtensionFile(
            context = testContext,
            file = staged,
            expectedPkgName = PKG,
            expectedSigningKey = hashA,
            expectedStoreIndexUrl = approvedStore.indexUrl,
            approvedStores = listOf(approvedStore),
        )
        assertFalse(installed)
        assertEquals("existing-v1", existingPrivate.readText())
        assertFalse(File(app.filesDir, "exts/$OTHER_PKG.ext").exists())
    }

    @Test
    fun `rejects APK whose signing certificate does not match approved store and preserves existing install`() {
        val existingPrivate = writeFile(File(app.filesDir, "exts/$PKG.ext"), "existing-v1")
        archiveInfos[existingPrivate.absolutePath] = pkgInfo(PKG, versionCode = 10L, signers = listOf(sigABytes))

        val staged = writeFile(File(app.cacheDir, "wrong_signer.apk"), "wrong-signer-v2")
        archiveInfos[staged.absolutePath] = pkgInfo(PKG, versionCode = 20L, signers = listOf(sigBBytes))

        val result = ExtensionApkVerifier.verify(
            context = testContext,
            apkFile = staged,
            expectedPkgName = PKG,
            expectedSigningKey = hashA,
            expectedStoreIndexUrl = approvedStore.indexUrl,
            approvedStores = listOf(approvedStore),
            enforceNonDowngrade = true,
        )
        assertTrue(result is VerificationResult.Rejected)
        assertEquals(RejectionReason.APK_SIGNER_MISMATCH, (result as VerificationResult.Rejected).reason)

        assertFalse(
            ExtensionLoader.installPrivateExtensionFile(
                context = testContext,
                file = staged,
                expectedPkgName = PKG,
                expectedSigningKey = hashA,
                expectedStoreIndexUrl = approvedStore.indexUrl,
                approvedStores = listOf(approvedStore),
            ),
        )
        assertEquals("existing-v1", existingPrivate.readText())
    }

    @Test
    fun `rejects APK when installed shared or private signer differs from approved store signer`() {
        // Already installed as a shared extension signed by key B, while approved store is key A.
        installedShared[PKG] = pkgInfo(PKG, versionCode = 10L, signers = listOf(sigBBytes))
        val staged = writeFile(File(app.cacheDir, "store_a.apk"), "store-a-v20")
        archiveInfos[staged.absolutePath] = pkgInfo(PKG, versionCode = 20L, signers = listOf(sigABytes))

        val result = ExtensionApkVerifier.verify(
            context = testContext,
            apkFile = staged,
            expectedPkgName = PKG,
            expectedSigningKey = hashA,
            expectedStoreIndexUrl = approvedStore.indexUrl,
            approvedStores = listOf(approvedStore),
            enforceNonDowngrade = false,
        )
        assertTrue(result is VerificationResult.Rejected)
        assertEquals(RejectionReason.INSTALLED_SIGNER_MISMATCH, (result as VerificationResult.Rejected).reason)

        // Also verify private existing install signer mismatch preserves the existing file.
        installedShared.clear()
        val existingPrivate = writeFile(File(app.filesDir, "exts/$PKG.ext"), "installed-by-key-B")
        archiveInfos[existingPrivate.absolutePath] = pkgInfo(PKG, versionCode = 10L, signers = listOf(sigBBytes))

        assertFalse(
            ExtensionLoader.installPrivateExtensionFile(
                context = testContext,
                file = staged,
                expectedPkgName = PKG,
                expectedSigningKey = hashA,
                expectedStoreIndexUrl = approvedStore.indexUrl,
                approvedStores = listOf(approvedStore),
            ),
        )
        assertEquals("installed-by-key-B", existingPrivate.readText())
    }

    @Test
    fun `fails closed on unsigned, corrupt, non-extension, and unapproved-store APKs`() {
        val unsigned = writeFile(File(app.cacheDir, "unsigned.apk"), "unsigned")
        archiveInfos[unsigned.absolutePath] = pkgInfo(PKG, versionCode = 10L, signers = null)
        val unsignedResult = ExtensionApkVerifier.verify(
            testContext, unsigned, PKG, hashA, approvedStore.indexUrl, listOf(approvedStore), true,
        )
        assertEquals(RejectionReason.UNSIGNED_APK, (unsignedResult as VerificationResult.Rejected).reason)

        val corrupt = writeFile(File(app.cacheDir, "corrupt.apk"), "not-an-apk")
        archiveInfos[corrupt.absolutePath] = null
        val corruptResult = ExtensionApkVerifier.verify(
            testContext, corrupt, PKG, hashA, approvedStore.indexUrl, listOf(approvedStore), true,
        )
        assertEquals(RejectionReason.UNPARSEABLE_APK, (corruptResult as VerificationResult.Rejected).reason)

        val nonExt = writeFile(File(app.cacheDir, "non_ext.apk"), "regular-app")
        archiveInfos[nonExt.absolutePath] = pkgInfo(PKG, versionCode = 10L, signers = listOf(sigABytes), isExtension = false)
        val nonExtResult = ExtensionApkVerifier.verify(
            testContext, nonExt, PKG, hashA, approvedStore.indexUrl, listOf(approvedStore), true,
        )
        assertEquals(RejectionReason.NOT_AN_EXTENSION, (nonExtResult as VerificationResult.Rejected).reason)

        val validApk = writeFile(File(app.cacheDir, "valid_from_unapproved.apk"), "valid-bytes")
        archiveInfos[validApk.absolutePath] = pkgInfo(PKG, versionCode = 10L, signers = listOf(sigABytes))
        val unapprovedResult = ExtensionApkVerifier.verify(
            testContext, validApk, PKG, hashA, unapprovedStore.indexUrl, listOf(unapprovedStore), true,
        )
        assertEquals(RejectionReason.UNAPPROVED_STORE, (unapprovedResult as VerificationResult.Rejected).reason)
    }

    @Test
    fun `an extension listed before its store moved is installed when the approved key signed it`() = runBlocking {
        val moved = approvedStore.copy(indexUrl = "https://moved.invalid/index.json")
        val installer = ExtensionInstaller(
            context = testContext,
            httpClient = fakeHttpClient(),
            extensionInstaller = mockk {
                every { get() } returns BasePreferences.ExtensionInstaller.PRIVATE
            },
            getApprovedStores = { listOf(moved) },
        )
        val listed = availableExt()
        val apk = File(app.cacheDir, "extension_${listed.identityKey}.apk").absolutePath

        archiveInfos[apk] = pkgInfo(PKG, versionCode = 20L, signers = listOf(sigBBytes))
        assertEquals(InstallStep.Error, installer.finalStep(listed))
        assertFalse(File(app.filesDir, "exts/$PKG.ext").exists())

        archiveInfos[apk] = pkgInfo(PKG, versionCode = 20L, signers = listOf(sigABytes))
        assertEquals(InstallStep.Installed, installer.finalStep(listed))
        assertTrue(File(app.filesDir, "exts/$PKG.ext").exists())
    }

    private suspend fun ExtensionInstaller.finalStep(extension: Extension.Available): InstallStep = withTimeout(5_000) {
        downloadAndInstall(extension.apkUrl, extension).first { it.isCompleted() }
    }

    @Test
    fun `a moved store is only recognised by an approved key`() {
        val moved = approvedStore.copy(indexUrl = "https://moved.invalid/index.json")
        fun key(expected: String, vararg stores: ExtensionStore) =
            ExtensionApkVerifier.resolveApprovedSigningKey(expected, approvedStore.indexUrl, stores.toList())

        assertEquals(hashA, key(hashA, moved))
        assertNull(key(hashB, moved))
        assertNull(key(hashA, moved.copy(isApproved = false)))
        assertNull(key(hashA))
        // The store is still at its address, and there it has another key or waits for approval.
        assertNull(key(hashA, approvedStore.copy(signingKey = hashB), moved))
        assertNull(key(hashA, approvedStore.copy(isApproved = false), moved))
    }

    @Test
    fun `accepts valid extension APK on fresh private install and matching upgrade`() {
        val v1 = writeFile(File(app.cacheDir, "v1.apk"), "apk-v1-bytes")
        archiveInfos[v1.absolutePath] = pkgInfo(PKG, versionCode = 10L, signers = listOf(sigABytes))

        assertTrue(
            ExtensionLoader.installPrivateExtensionFile(
                context = testContext,
                file = v1,
                expectedPkgName = PKG,
                expectedSigningKey = hashA,
                expectedStoreIndexUrl = approvedStore.indexUrl,
                approvedStores = listOf(approvedStore),
            ),
        )
        val target = File(app.filesDir, "exts/$PKG.ext")
        assertTrue(target.isFile)
        assertEquals("apk-v1-bytes", target.readText())
        archiveInfos[target.absolutePath] = pkgInfo(PKG, versionCode = 10L, signers = listOf(sigABytes))

        // Downgrade rejected and v1 preserved.
        val v5 = writeFile(File(app.cacheDir, "v5.apk"), "apk-v5-downgrade")
        archiveInfos[v5.absolutePath] = pkgInfo(PKG, versionCode = 5L, signers = listOf(sigABytes))
        assertFalse(
            ExtensionLoader.installPrivateExtensionFile(
                context = testContext,
                file = v5,
                expectedPkgName = PKG,
                expectedSigningKey = hashA,
                expectedStoreIndexUrl = approvedStore.indexUrl,
                approvedStores = listOf(approvedStore),
            ),
        )
        assertEquals("apk-v1-bytes", target.readText())

        // Matching signer upgrade succeeds. Windows, unlike Android, refuses to rename over a
        // read-only file; elsewhere the target stays read-only, as it is on a phone.
        if (File.separatorChar == '\\') target.setWritable(true)
        val v20 = writeFile(File(app.cacheDir, "v20.apk"), "apk-v20-bytes")
        archiveInfos[v20.absolutePath] = pkgInfo(PKG, versionCode = 20L, signers = listOf(sigABytes))
        assertTrue(
            ExtensionLoader.installPrivateExtensionFile(
                context = testContext,
                file = v20,
                expectedPkgName = PKG,
                expectedSigningKey = hashA,
                expectedStoreIndexUrl = approvedStore.indexUrl,
                approvedStores = listOf(approvedStore),
            ),
        )
        assertEquals("apk-v20-bytes", target.readText())
    }

    @Test
    fun `a corrupt private extension is replaced by a verified APK only`() {
        val corrupt = writeFile(File(app.filesDir, "exts/$PKG.ext"), "corrupt")
        archiveInfos[corrupt.absolutePath] = null
        val staged = writeFile(File(app.cacheDir, "repair.apk"), "repaired")

        fun install() = ExtensionLoader.installPrivateExtensionFile(
            context = testContext,
            file = staged,
            expectedPkgName = PKG,
            expectedSigningKey = hashA,
            expectedStoreIndexUrl = approvedStore.indexUrl,
            approvedStores = listOf(approvedStore),
        )

        archiveInfos[staged.absolutePath] = pkgInfo(PKG, versionCode = 20L, signers = listOf(sigBBytes))
        assertFalse(install())
        assertEquals("corrupt", corrupt.readText())

        archiveInfos[staged.absolutePath] = pkgInfo(PKG, versionCode = 20L, signers = listOf(sigABytes))
        assertTrue(install())
        assertEquals("repaired", corrupt.readText())
    }

    @Test
    fun `ExtensionInstaller blocks invalid APK before launching LEGACY, PACKAGEINSTALLER, SHIZUKU, or PRIVATE installers`() = runBlocking {
        val ext = availableExt(PKG, approvedStore)
        val tmpPath = File(app.cacheDir, "extension_${ext.pkgName}_${ext.signatureHash}.apk").absolutePath
        val existingPrivate = writeFile(File(app.filesDir, "exts/$PKG.ext"), "existing-good-ext")
        archiveInfos[existingPrivate.absolutePath] = pkgInfo(PKG, versionCode = 10L, signers = listOf(sigABytes))

        // Downloaded APK is signed by wrong key B.
        archiveInfos[tmpPath] = pkgInfo(PKG, versionCode = 20L, signers = listOf(sigBBytes))

        val modes = listOf(
            BasePreferences.ExtensionInstaller.LEGACY,
            BasePreferences.ExtensionInstaller.PACKAGEINSTALLER,
            BasePreferences.ExtensionInstaller.SHIZUKU,
            BasePreferences.ExtensionInstaller.PRIVATE,
        )

        for (mode in modes) {
            startedActivities.clear()
            startedServices.clear()
            val prefStore = InMemoryPreferenceStore()
            val modePref = BasePreferences(testContext, prefStore).extensionInstaller()
            modePref.set(mode)

            val installer = ExtensionInstaller(
                context = testContext,
                extensionInstaller = modePref,
                httpClient = fakeHttpClient("bad-apk-$mode".toByteArray()),
                getApprovedStores = { listOf(approvedStore) },
                scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
            )

            val finalStep = withTimeout(5_000) {
                installer.downloadAndInstall(ext.apkUrl, ext).first {
                    it == InstallStep.Error || it == InstallStep.Installed || it == InstallStep.Installing
                }
            }

            assertEquals("Mode $mode must fail closed on wrong signer", InstallStep.Error, finalStep)
            assertTrue("Mode $mode must not start activity", startedActivities.isEmpty())
            assertTrue("Mode $mode must not start service", startedServices.isEmpty())
            assertNull(Shadows.shadowOf(app).nextStartedActivity)
            assertNull(Shadows.shadowOf(app).nextStartedService)
            assertFalse("Temp APK must be deleted in mode $mode", File(tmpPath).exists())
            assertEquals("existing-good-ext", existingPrivate.readText())
        }
    }

    @Test
    fun `a store package cannot address an unrelated cache file during manual or sync install`() = runBlocking {
        val ext = availableExt("folder/../unrelated", approvedStore)
        val installer = ExtensionInstaller(
            context = testContext,
            httpClient = fakeHttpClient(),
            extensionInstaller = mockk { every { get() } returns BasePreferences.ExtensionInstaller.PRIVATE },
            getApprovedStores = { listOf(approvedStore) },
        )
        val manual = writeFile(File(app.cacheDir, "unrelated_${ext.signatureHash}.apk"), "reader")
        val synced = writeFile(File(app.cacheDir, "unrelated.apk"), "reader")
        File(app.cacheDir, "extension_folder").mkdir()
        File(app.cacheDir, "ext_sync_folder").mkdir()
        assertEquals(InstallStep.Error, installer.finalStep(ext))
        ExtensionSync.installPrivatelyWith(testContext, fakeHttpClient(), ext, listOf(approvedStore))
        assertEquals("reader", manual.readText())
        assertEquals("reader", synced.readText())
    }

    @Test
    fun `ExtensionSync installPrivatelyWith verifies APK and preserves existing install on failure`() = runBlocking {
        val ext = availableExt(PKG, approvedStore)
        val existingPrivate = writeFile(File(app.filesDir, "exts/$PKG.ext"), "sync-existing")
        archiveInfos[existingPrivate.absolutePath] = pkgInfo(PKG, versionCode = 10L, signers = listOf(sigABytes))

        val syncTmp = File(app.cacheDir, "ext_sync_$PKG.apk")
        // Server serves a package-substituted APK.
        archiveInfos[syncTmp.absolutePath] = pkgInfo(OTHER_PKG, versionCode = 20L, signers = listOf(sigABytes))

        val failed = ExtensionSync.installPrivatelyWith(
            context = testContext,
            client = fakeHttpClient("substituted".toByteArray()),
            available = ext,
            approvedStores = listOf(approvedStore),
        )
        assertEquals(ExtensionSyncRules.Action.FAILED, failed.action)
        assertEquals("sync-existing", existingPrivate.readText())
        assertFalse(syncTmp.exists())

        // Server now serves valid matching APK -> sync install succeeds.
        archiveInfos[syncTmp.absolutePath] = pkgInfo(PKG, versionCode = 20L, signers = listOf(sigABytes))
        val succeeded = ExtensionSync.installPrivatelyWith(
            context = testContext,
            client = fakeHttpClient("valid-sync-v20".toByteArray()),
            available = ext,
            approvedStores = listOf(approvedStore),
        )
        assertEquals(ExtensionSyncRules.Action.INSTALLED, succeeded.action)
        assertArrayEquals("valid-sync-v20".toByteArray(), existingPrivate.readBytes())
        assertFalse(syncTmp.exists())
    }

    private companion object {
        const val PKG = "eu.kanade.tachiyomi.extension.en.sample"
        const val OTHER_PKG = "eu.kanade.tachiyomi.extension.en.impostor"
    }
}
