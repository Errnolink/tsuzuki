package dev.errnolink.tsuzuki.polish

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.Log
import androidx.work.Configuration
import cafe.adriel.voyager.core.annotation.InternalVoyagerApi
import cafe.adriel.voyager.core.model.ScreenModelStore
import coil3.EventListener
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.map.Mapper
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import dev.errnolink.tsuzuki.ehentai.EhThumbnailFetcher
import dev.errnolink.tsuzuki.ehentai.EhThumbnailKeyer
import dev.errnolink.tsuzuki.reader.engine.decode.OneDecodePerPage
import dev.errnolink.tsuzuki.reader.engine.decode.ReaderPageFetcher
import dev.errnolink.tsuzuki.reader.engine.decode.ReaderPageSplitFetcher
import dev.errnolink.tsuzuki.reader.engine.model.ReaderPageKeyer
import dev.errnolink.tsuzuki.reader.engine.model.ReaderPageSplitKeyer
import dev.errnolink.tsuzuki.ui.motion.MangaHero
import dev.errnolink.tsuzuki.mangabaka.covers.FakeBaka
import dev.errnolink.tsuzuki.mangabaka.covers.MangaBaka
import eu.kanade.domain.DomainModule
import eu.kanade.domain.KMKDomainModule
import eu.kanade.domain.SYDomainModule
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.coil.BufferedSourceFetcher
import eu.kanade.tachiyomi.data.coil.MangaCoverFetcher
import eu.kanade.tachiyomi.data.coil.MangaCoverKeyer
import eu.kanade.tachiyomi.data.coil.MangaKeyer
import eu.kanade.tachiyomi.di.AppModule
import eu.kanade.tachiyomi.di.PreferenceModule
import eu.kanade.tachiyomi.di.SYPreferenceModule
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.online.all.MangaDex
import kotlinx.coroutines.flow.MutableStateFlow
import mihon.core.migration.Migrator
import tachiyomi.data.Database
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.io.File
import java.io.IOException
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger

/** The app's own modules over a seeded database, with network access closed and no background jobs. */
class RenderApplication : Application(), SingletonImageLoader.Factory, Configuration.Provider {
    internal lateinit var art: SampleArt
    internal lateinit var sources: List<SampleSource>

    /** MangaBaka, which knows nothing until a scene tells it. */
    internal lateinit var baka: FakeBaka

    override val workManagerConfiguration: Configuration =
        Configuration.Builder().setMinimumLoggingLevel(Log.ERROR).setExecutor { }.setTaskExecutor(java.util.concurrent.Executors.newFixedThreadPool(2)).build()

    override fun onCreate() {
        // The native runtime looks up java.nio classes on first use and aborts the JVM if an interrupted image thread is first.
        Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).copyPixelsToBuffer(ByteBuffer.allocate(4))
        super.onCreate()
        closeNetwork()
        forgetScreens()
        forgetTouch()
        Window.forgetAll()
        // The registry outlives a test and would hand out the last app's preferences and database.
        Injekt = InjektScope(DefaultRegistrar())
        Injekt.importModule(PreferenceModule(this))
        Injekt.importModule(AppModule(this))
        Injekt.importModule(DomainModule())
        Injekt.importModule(KMKDomainModule())
        Injekt.importModule(SYPreferenceModule(this))
        Injekt.importModule(SYDomainModule())
        Migrator.initialize(old = 1, new = 1, migrations = emptyList(), onMigrationComplete = {})
        Injekt.get<BasePreferences>().shownOnboardingFlow().set(true)

        art = SampleArt(File(System.getProperty("java.io.tmpdir"), "tsuzuki-sample-art-${System.nanoTime()}-${android.os.Process.myPid()}"))
        sources = listOf("Lantern Library" to "en", "Harbor Comics" to "en", "Quiet Press" to "en", "Atelier Nord" to "fr", "Papel Verde" to "es")
            .mapIndexed { index, (name, lang) -> SampleSource(name, lang, index * 4, art) }
        val preferences = Injekt.get<SourcePreferences>()
        preferences.enabledLanguages().set(setOf("en", "fr", "es", "all"))
        preferences.pinnedSources().set(setOf(sources[0].id.toString(), sources[1].id.toString()))
        installSources()
        baka = FakeBaka()
        MangaBaka.shared = baka.api
        seed(Injekt.get<Database>(), sources, art, System.currentTimeMillis())
    }

    /**
     * The extension loader finds no packages here, so the sample sources go straight into its registry.
     * A source in [withoutIcon] has none, one in [clearIcon] a round one on nothing. [untrusted] names extensions that wait for trust.
     */
    internal fun installSources(
        shown: List<SampleSource> = sources,
        withoutIcon: Set<String> = emptySet(),
        clearIcon: Set<String> = emptySet(),
        untrusted: List<String> = emptyList(),
        /** The one that is MangaDex. */
        dex: String? = null,
    ) {
        val icons = registry<MutableMap<String, Drawable>>("iconMap")
        icons.clear()
        shown.forEachIndexed { index, source ->
            if (source.name !in withoutIcon) icons[source.packageName()] = if (source.name in clearIcon) clearIcon() else art.icon(index, source.name)
        }
        registry<MutableStateFlow<Map<String, Extension.Untrusted>>>("untrustedExtensionMapFlow").value = untrusted.associate { name ->
            val pkg = "sample.untrusted.${name.lowercase().replace(' ', '.')}"
            pkg to Extension.Untrusted(name, pkg, "1.4.2", 2, 1.5, "unknown")
        }
        registry<MutableStateFlow<Map<String, Extension.Installed>>>("installedExtensionMapFlow").value = shown.associate { source ->
            val pkg = source.packageName()
            pkg to Extension.Installed(
                name = source.name, pkgName = pkg, versionName = "1.4.2", versionCode = 2, libVersion = 1.5,
                lang = source.lang, isNsfw = false, signatureHash = "sample", storeName = "Sample store", pkgFactory = null,
                sources = listOf(if (source.name == dex) MangaDex(source, this) else source), icon = null, isShared = false,
            )
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> registry(field: String): T =
        ExtensionManager::class.java.getDeclaredField(field).apply { isAccessible = true }.get(Injekt.get<ExtensionManager>()) as T

    private fun clearIcon(): Drawable {
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawCircle(48f, 48f, 34f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2E9E6B.toInt() })
        return BitmapDrawable(resources, bitmap)
    }

    private fun SampleSource.packageName() = "sample.$lang.${name.lowercase().replace(' ', '.')}"

    /**
     * Voyager keeps the models of screens for the whole process, and a home that closed on another tab leaves the
     * library's there. The next library would show the last app's database.
     */
    @OptIn(InternalVoyagerApi::class)
    internal fun forgetScreens() {
        @Suppress("UNCHECKED_CAST")
        val models = ScreenModelStore::class.java.getMethod("getScreenModels").invoke(ScreenModelStore) as MutableMap<String, *>
        // A key is the screen, the type of the model and a tag.
        models.keys.map { it.substringBeforeLast(':').substringBeforeLast(':') }.distinct().forEach(ScreenModelStore::onDisposeNavigator)
        models.clear()
    }

    /**
     * The app keeps the last touch for the whole process, and the clock starts anew with each test: a finger of an
     * earlier test would count as one of just now, and a title opened by a key would fly out of its cover.
     */
    private fun forgetTouch() = MangaHero::class.java.getDeclaredField("lastDown").apply { isAccessible = true }.set(MangaHero, null)

    private fun closeNetwork() {
        ProxySelector.setDefault(object : ProxySelector() {
            override fun select(uri: URI?): List<Proxy> = throw IllegalStateException("Network is closed in renders")
            override fun connectFailed(uri: URI?, address: SocketAddress?, error: IOException?) = Unit
        })
    }

    override fun newImageLoader(context: Context): ImageLoader {
        val calls = lazy { Injekt.get<NetworkHelper>().client }
        return ImageLoader.Builder(this).components {
            add(Mapper<String, File> { address, _ -> sampleDexCover(address) ?: sampleBakaCover(address) })
            add(OneDecodePerPage())
            add(ReaderPageFetcher.Factory())
            add(ReaderPageSplitFetcher.Factory())
            add(BufferedSourceFetcher.Factory())
            add(MangaCoverFetcher.MangaCoverFactory(calls))
            add(MangaCoverFetcher.MangaFactory(calls))
            add(EhThumbnailFetcher.Factory())
            add(MangaCoverKeyer())
            add(MangaKeyer())
            add(EhThumbnailKeyer())
            add(ReaderPageKeyer())
            add(ReaderPageSplitKeyer())
        }.eventListener(PendingImages).build()
    }
}

/** Counts image requests in flight, so a render waits for its covers. */
internal object PendingImages : EventListener() {
    val count = AtomicInteger()
    val done = AtomicInteger()
    override fun onStart(request: ImageRequest) { count.incrementAndGet() }
    override fun onCancel(request: ImageRequest) { count.decrementAndGet() }
    override fun onError(request: ImageRequest, result: ErrorResult) {
        count.decrementAndGet()
        println("NOTE image failed: ${request.data} ${result.throwable}")
    }
    override fun onSuccess(request: ImageRequest, result: SuccessResult) { count.decrementAndGet(); done.incrementAndGet() }
}
