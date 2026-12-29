package dev.errnolink.tsuzuki.update

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.pm.SigningInfo
import io.mockk.every
import io.mockk.mockk
import android.os.Build
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tachiyomi.core.common.preference.AndroidPreferenceStore
import java.io.File
import java.util.Properties

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class UpdateSigningIdentityTest {
    @Test
    fun `only a newer APK for this package without a known signer mismatch reaches the installer`() {
        val context: Context = RuntimeEnvironment.getApplication()
        val pm = mockk<PackageManager>()
        val owner = object : ContextWrapper(context) {
            override fun getPackageManager() = pm
        }
        val apk = File(context.cacheDir, "update.apk")
        fun info(name: String, version: Long, vararg keys: String) = PackageInfo().apply {
            packageName = name
            longVersionCode = version
            if (keys.isNotEmpty()) {
                val signatures = keys.map { Signature(it.toByteArray()) }.toTypedArray()
                signingInfo = mockk<SigningInfo> { every { apkContentsSigners } returns signatures }
            }
        }
        val installed = info(owner.packageName, eu.kanade.tachiyomi.BuildConfig.VERSION_CODE.toLong(), "current")
        every { pm.getPackageInfo(owner.packageName, any<Int>()) } returns installed
        fun accepts(candidate: PackageInfo): Boolean {
            every { pm.getPackageArchiveInfo(apk.path, any<Int>()) } answers {
                // Android 10 and 13 don't collect archive certificates without the legacy flag.
                @Suppress("DEPRECATION")
                if (secondArg<Int>() and PackageManager.GET_SIGNATURES == 0) {
                    info(candidate.packageName, candidate.longVersionCode)
                } else {
                    candidate
                }
            }
            return AppDownloadWorker.isUpdate(owner, apk)
        }
        val next = installed.longVersionCode + 1
        assertTrue(accepts(info(owner.packageName, next, "current")))
        assertFalse(accepts(info("different.app", next, "current")))
        assertFalse(accepts(info(owner.packageName, next, "other")))
        assertFalse(accepts(info(owner.packageName, next, "other", "current")))
        // When the system cannot expose a certificate, the Android installer still checks it.
        assertTrue(accepts(info(owner.packageName, next)))
        @Suppress("DEPRECATION")
        val legacy = info(owner.packageName, next).apply { signatures = arrayOf(Signature("other".toByteArray())) }
        assertFalse(accepts(legacy))
        assertFalse(accepts(info(owner.packageName, next - 1, "current")))
    }
}

/** The updater on a phone with Android 10, the oldest the app runs on, with releases it can and can not install. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class UpdateForOldPhoneTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val preferences = UpdatePreferences(AndroidPreferenceStore(context))
    private val notifications = shadowOf(context.getSystemService(NotificationManager::class.java))

    private fun check(vararg releases: Pair<String, String>): CheckResult = runBlocking {
        val answer = releases.joinToString(",", "[", "]") { (tag, notes) ->
            """{"tag_name":"$tag","body":"$notes","html_url":"https://example.invalid/$tag",
               "assets":[{"name":"tsuzuki-universal.apk","browser_download_url":"${address(tag)}"}]}"""
        }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(answer.toResponseBody()).build()
        }.build()
        AppUpdateChecker(client, preferences).checkForUpdate(
            applicationId = "dev.errnolink.tsuzuki",
            supportedAbis = arrayOf("arm64-v8a"),
            currentVersionCode = 50L,
            currentVersionName = "0.4.0",
        )
    }

    private fun address(tag: String) = "https://github.com/Errnolink/tsuzuki/releases/download/$tag/tsuzuki-universal.apk"

    @Test
    fun `a release for Android 11 is not offered on Android 10`() {
        assertFalse(check("v0.5.0" to "Faster.\\n\\nRequires Android 11 or newer") is CheckResult.NewUpdate)
    }

    @Test
    @Config(sdk = [30])
    fun `the same release is offered on Android 11`() {
        assertTrue(check("v0.5.0" to "Faster.\\n\\nRequires Android 11 or newer") is CheckResult.NewUpdate)
    }

    @Test
    fun `the last release for Android 10 is offered below a newer one that does not fit`() {
        val result = check("v0.5.0" to "Requires Android 11", "v0.4.1" to "The last one for Android 10")
        assertEquals("0.4.1", (result as CheckResult.NewUpdate).candidate.versionName)
    }

    @Test
    fun `without a line in the notes the APK decides, and is fetched once`() {
        assertTrue(check("v0.5.0" to "Faster") is CheckResult.NewUpdate)
        val apk = File(context.cacheDir, "update.apk").apply { writeText("as downloaded") }
        testApk().copyTo(apk, overwrite = true)
        val needed = context.applicationInfo.minSdkVersion

        assertTrue(AppDownloadWorker.refuse(context, apk, address("v0.5.0"), "0.5.0", needed - 1, preferences))
        assertFalse(apk.exists())
        assertEquals(1, notifications.size())
        assertEquals(mapOf(address("v0.5.0") to needed), preferences.learnedSdks())
    }

    @Test
    fun `an APK that turned out too new is not offered again`() {
        preferences.learnSdk(address("v0.5.0"), 30)
        assertEquals(CheckResult.NeedsNewerAndroid("0.5.0", 30), check("v0.5.0" to "Faster"))
        // A later release is looked at on its own
        assertTrue(check("v0.5.1" to "Fits again", "v0.5.0" to "Faster") is CheckResult.NewUpdate)
    }

    @Test
    fun `an APK this phone can install is kept`() {
        val apk = testApk().copyTo(File(context.cacheDir, "update.apk"), overwrite = true)
        val needed = context.applicationInfo.minSdkVersion
        assertEquals(needed, AndroidRequirement.fromApk(apk))
        assertFalse(AppDownloadWorker.refuse(context, apk, address("v0.5.0"), "0.5.0", needed, preferences))
        assertTrue(apk.exists())
        assertEquals(0, notifications.size())
    }

    @Test
    fun `a broken download is no reason to refuse`() {
        val apk = File(context.cacheDir, "update.apk").apply { writeText("not an APK") }
        assertNull(AndroidRequirement.fromApk(apk))
        assertFalse(AppDownloadWorker.refuse(context, apk, address("v0.5.0"), "0.5.0", Build.VERSION.SDK_INT, preferences))
    }

    @Test
    fun `it is said once, and again only for a still newer Android`() {
        val notifier = UpdateNotifier(context)
        fun say(version: String, sdk: Int): Int {
            context.getSystemService(NotificationManager::class.java).cancelAll()
            notifier.sayNeedsNewerAndroid(CheckResult.NeedsNewerAndroid(version, sdk), preferences)
            return notifications.size()
        }
        assertEquals(1, say("0.5.0", 30))
        assertEquals(0, say("0.5.0", 30))
        assertEquals(0, say("0.5.1", 30))
        assertEquals(1, say("0.6.0", 31))
    }

    @Test
    fun `with notifications off nothing counts as said`() {
        notifications.setNotificationsEnabled(false)
        UpdateNotifier(context).sayNeedsNewerAndroid(CheckResult.NeedsNewerAndroid("0.5.0", 30), preferences)
        assertEquals(0, preferences.saidNeedsSdk().get())
    }

    /** The resources of the app under test, packed by the real build tools with the app's own manifest. */
    private fun testApk(): File {
        val build = Properties().apply {
            UpdateForOldPhoneTest::class.java.classLoader!!.getResourceAsStream("com/android/tools/test_config.properties").use(::load)
        }
        return File(build.getProperty("android_resource_apk"))
    }
}
