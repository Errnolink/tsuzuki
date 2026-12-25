package dev.errnolink.tsuzuki.perf

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import eu.kanade.tachiyomi.App
import org.chromium.base.BuildInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import kotlin.concurrent.thread

/** The package name is asked for all the time: the web view gets a neutral one, everyone else the real one, and quickly. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class PackageNameTest {
    /** The real [App], attached but not started. */
    private val app: Context by lazy {
        App().also {
            ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
                .apply { isAccessible = true }
                .invoke(it, RuntimeEnvironment.getApplication().baseContext)
        }
    }

    @Test
    fun `only the web view gets the neutral name`() {
        val real = app.packageName
        assertNotEquals(real, BuildInfo(app).packageName)
        assertNotEquals(real, BuildInfo.getAll(app))
        assertEquals(real, BuildInfo.somethingElse(app))
    }

    @Test
    fun `only the web view gets the neutral name on an older Android too`() {
        org.robolectric.util.ReflectionHelpers.setStaticField(android.os.Build.VERSION::class.java, "SDK_INT", 33)
        `only the web view gets the neutral name`()
        println("MEASURE package name, one question 150 calls deep the older way: ${deep(150)} ns")
    }

    @Test
    fun `a web view that starts on another thread gets the neutral name too`() {
        var name = ""
        thread { name = BuildInfo.getAll(app) }.join()
        assertNotEquals(app.packageName, name)
    }

    @Test
    fun `other threads get the real name while the web view starts on the main thread`() {
        val real = app.packageName
        check(Looper.myLooper() == Looper.getMainLooper())
        var seen = ""
        BuildInfo(object : ContextWrapper(app) {
            override fun getPackageName(): String {
                thread { seen = app.packageName }.join()
                return real
            }
        })
        assertEquals(real, seen)
    }

    @Test
    fun `asking is cheap deep inside a screen`() {
        println("MEASURE package name, one question 150 calls deep: ${deep(150)} ns")
    }

    /** A first composition is some 150 calls deep when it asks. */
    private fun deep(levels: Int): Long = if (levels > 0) deep(levels - 1) else {
        repeat(2_000) { app.packageName }
        val from = System.nanoTime()
        repeat(2_000) { app.packageName }
        (System.nanoTime() - from) / 2_000
    }
}
