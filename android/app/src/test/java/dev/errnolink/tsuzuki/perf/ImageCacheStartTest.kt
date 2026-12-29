package dev.errnolink.tsuzuki.perf

import android.content.Context
import android.content.ContextWrapper
import dev.errnolink.tsuzuki.data.backup.WholeApplication
import eu.kanade.tachiyomi.App
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.shadows.ShadowStatFs
import java.security.Provider
import java.security.Security

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = WholeApplication::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class ImageCacheStartTest {
    @Before
    fun provideKeyStore() {
        Security.addProvider(object : Provider("StartTestKeyStore", 1.0, "") {
            init { put("KeyStore.AndroidKeyStore", "sun.security.pkcs12.PKCS12KeyStore") }
        })
    }

    @After
    fun releaseKeyStore() {
        Security.removeProvider("StartTestKeyStore")
    }

    @Test
    fun `a full disk still allows images in memory and a later start can cache on disk`() {
        val app = App()
        ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
            .apply { isAccessible = true }
            .invoke(app, RuntimeEnvironment.getApplication().baseContext)
        ShadowStatFs.registerStats(app.cacheDir, 100_000, 0, 0)
        val full = app.newImageLoader(app)
        try {
            assertNotNull(full.memoryCache)
            assertNull(full.diskCache)
        } finally {
            full.shutdown()
        }
        ShadowStatFs.registerStats(app.cacheDir, 100_000, 50_000, 50_000)
        val normal = app.newImageLoader(app)
        try {
            assertNotNull(normal.diskCache)
        } finally {
            normal.shutdown()
        }
    }
}
