package dev.errnolink.tsuzuki.perf

import android.app.Application
import android.content.ContentResolver
import android.content.pm.PackageManager
import android.os.Looper
import eu.kanade.domain.DomainModule
import eu.kanade.domain.KMKDomainModule
import eu.kanade.domain.SYDomainModule
import eu.kanade.domain.source.interactor.GetIncognitoState
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.di.AppModule
import eu.kanade.tachiyomi.di.PreferenceModule
import eu.kanade.tachiyomi.di.SYPreferenceModule
import eu.kanade.tachiyomi.source.Source
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StoragePreferences
import tachiyomi.source.local.LocalSource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** The app's own modules on a phone where loading the installed extensions takes [LOAD_MILLIS]. */
class SlowExtensionsApplication : Application() {
    val extensionLoads = CopyOnWriteArrayList<Boolean>()
    val folderQuestions = CopyOnWriteArrayList<Boolean>()

    override fun onCreate() {
        super.onCreate()
        Injekt = InjektScope(DefaultRegistrar())
        Injekt.importModule(PreferenceModule(this))
        Injekt.importModule(AppModule(this))
        Injekt.importModule(DomainModule())
        Injekt.importModule(KMKDomainModule())
        Injekt.importModule(SYPreferenceModule(this))
        Injekt.importModule(SYDomainModule())
        Injekt.get<StoragePreferences>().baseStorageDirectory()
            .set("content://com.android.externalstorage.documents/tree/primary%3ATsuzuki")
    }

    override fun getPackageManager(): PackageManager {
        if (calledBy("ExtensionLoader", "loadExtensions")) {
            extensionLoads += Looper.myLooper() == Looper.getMainLooper()
            Thread.sleep(LOAD_MILLIS)
        }
        return super.getPackageManager()
    }

    override fun getContentResolver(): ContentResolver {
        if (calledBy("StorageManager", "getBaseDir")) folderQuestions += Looper.myLooper() == Looper.getMainLooper()
        return super.getContentResolver()
    }

    private fun calledBy(owner: String, method: String) =
        Throwable().stackTrace.any { it.className.endsWith(".$owner") && it.methodName == method }

    companion object {
        const val LOAD_MILLIS = 400L
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = SlowExtensionsApplication::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class FirstScreenLoadTest {
    private val app get() = RuntimeEnvironment.getApplication() as SlowExtensionsApplication

    /** What the first composition asks for before it can draw. */
    private fun firstScreen() {
        Injekt.get<GetIncognitoState>().await(null)
        Injekt.get<DownloadCache>().isInitializing.value
        Injekt.get<DownloadManager>().queueState.value
        Injekt.get<SourceManager>()
    }

    @Test
    fun `the first screen waits for neither the extensions nor the storage folder`() {
        val from = System.nanoTime()
        firstScreen()
        val millis = (System.nanoTime() - from) / 1_000_000
        println("MEASURE main thread before the first screen, extensions taking ${SlowExtensionsApplication.LOAD_MILLIS} ms: $millis ms")

        runBlocking { withTimeout(20_000) { Injekt.get<SourceManager>().isInitialized.first { it } } }
        assertEquals("extensions loaded once, off the main thread", listOf(false), app.extensionLoads.distinct())
        assertTrue("storage folder opened on the main thread", app.folderQuestions.none { it })
    }

    @Test
    fun `whoever looks a source up still gets it after the extensions are loaded`() {
        val sources = Injekt.get<SourceManager>()
        sources.get(1L)
        assertTrue("the lookup answered before the extensions were loaded", app.extensionLoads.isNotEmpty())
        runBlocking { withTimeout(20_000) { sources.isInitialized.first { it } } }
        assertEquals(sources.getAll().size, runBlocking { sources.sources.first() }.size)
        assertTrue(sources.getAll().isNotEmpty())
    }

    /** A notification opens a title: the app gets its sources ready in the background and the page asks for one, once. */
    @Test
    fun `a title opened while the extensions load finds its source`() {
        thread { Injekt.get<SourceManager>() }
        var found: Source? = null
        thread {
            val sources = Injekt.get<SourceManager>()
            Thread.sleep(300) // The title and its chapters from the database
            found = sources.get(LocalSource.ID)
        }.join()
        assertNotNull("the page was told that its source is not installed", found)
    }

    @Test
    fun `everyone who asks during the start gets the sources, on any thread`() {
        val sources = Injekt.get<SourceManager>()
        val answers = CopyOnWriteArrayList<Pair<String, Boolean>>()
        val asking = List(8) { i ->
            thread { answers += "thread $i" to (sources.getOrStub(LocalSource.ID) !is StubSource && sources.getAll().isNotEmpty()) }
        }
        answers += "main thread" to (sources.get(LocalSource.ID) != null)
        asking.forEach { it.join(20_000) }
        assertEquals(9, answers.size)
        assertEquals(emptyList<String>(), answers.filterNot { it.second }.map { it.first })
        assertEquals("extensions loaded once", 1, app.extensionLoads.size)
    }
}
