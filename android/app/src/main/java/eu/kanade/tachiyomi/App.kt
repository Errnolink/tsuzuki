package eu.kanade.tachiyomi

import android.annotation.SuppressLint
import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Log
import android.webkit.WebView
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.work.Configuration
import androidx.work.WorkManager
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.memoryCacheMaxSizePercentWhileInBackground
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.allowRgb565
import coil3.request.crossfade
import coil3.util.DebugLogger
import com.elvishew.xlog.LogConfiguration
import com.elvishew.xlog.LogLevel
import com.elvishew.xlog.XLog
import com.elvishew.xlog.printer.AndroidPrinter
import com.elvishew.xlog.printer.Printer
import com.elvishew.xlog.printer.file.backup.NeverBackupStrategy
import com.elvishew.xlog.printer.file.naming.DateFileNameGenerator
import dev.mihon.injekt.patchInjekt
import dev.errnolink.tsuzuki.data.DbNullRepair
import dev.errnolink.tsuzuki.data.merge.store.MergeStore
import dev.errnolink.tsuzuki.data.merge.store.MergeStoreSwitch
import dev.errnolink.tsuzuki.data.library.PageTotals
import dev.errnolink.tsuzuki.ehentai.EhThumbnailFetcher
import dev.errnolink.tsuzuki.ehentai.EhThumbnailKeyer
import dev.errnolink.tsuzuki.mangadex.TrackingSyncJob
import dev.errnolink.tsuzuki.network.StoredCoverRepair
import dev.errnolink.tsuzuki.network.forPictures
import dev.errnolink.tsuzuki.reader.engine.decode.MaxBitmapBytesDecoderFactory
import dev.errnolink.tsuzuki.reader.engine.decode.OneDecodePerPage
import dev.errnolink.tsuzuki.reader.engine.decode.ReaderPageFetcher
import dev.errnolink.tsuzuki.reader.engine.decode.ReaderPageSplitFetcher
import dev.errnolink.tsuzuki.reader.engine.model.ReaderPageKeyer
import dev.errnolink.tsuzuki.reader.engine.model.ReaderPageSplitKeyer
import dev.errnolink.tsuzuki.sync.ExtensionSync
import dev.errnolink.tsuzuki.system.ExitHistory
import dev.errnolink.tsuzuki.system.PictureMemory
import dev.errnolink.tsuzuki.update.AppUpdateJob
import eu.kanade.domain.DomainModule
import eu.kanade.domain.KMKDomainModule
import eu.kanade.domain.SYDomainModule
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.setAppCompatDelegateThemeMode
import eu.kanade.tachiyomi.crash.CrashActivity
import eu.kanade.tachiyomi.crash.GlobalExceptionHandler
import eu.kanade.tachiyomi.data.coil.BufferedSourceFetcher
import eu.kanade.tachiyomi.data.coil.MangaCoverFetcher
import eu.kanade.tachiyomi.data.coil.MangaCoverKeyer
import eu.kanade.tachiyomi.data.coil.MangaCoverMetadata
import eu.kanade.tachiyomi.data.coil.MangaKeyer
import eu.kanade.tachiyomi.data.coil.TachiyomiImageDecoder
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.data.sync.SyncDataJob
import eu.kanade.tachiyomi.di.AppModule
import eu.kanade.tachiyomi.di.PreferenceModule
import eu.kanade.tachiyomi.di.SYPreferenceModule
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.ui.base.delegate.SecureActivityDelegate
import eu.kanade.tachiyomi.util.CrashLogUtil
import eu.kanade.tachiyomi.util.system.DeviceUtil
import eu.kanade.tachiyomi.util.system.GLUtil
import eu.kanade.tachiyomi.util.system.WebViewUtil
import eu.kanade.tachiyomi.util.system.animatorDurationScale
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.isDebugBuildType
import eu.kanade.tachiyomi.util.system.notify
import exh.log.EHLogLevel
import exh.log.EnhancedFilePrinter
import exh.log.XLogLogcatLogger
import exh.log.xLogD
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.CancellationException
import logcat.AndroidLogcatLogger
import logcat.LogPriority
import logcat.LogcatLogger
import mihon.core.migration.Migrator
import mihon.core.migration.migrations.migrations
import org.conscrypt.Conscrypt
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Database
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.i18n.MR
import tachiyomi.presentation.widget.WidgetManager
import timber.log.Timber
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import java.security.Security
import java.text.SimpleDateFormat
import java.util.Locale

class App :
    Application(),
    DefaultLifecycleObserver,
    SingletonImageLoader.Factory,
    Configuration.Provider {

    private val basePreferences: BasePreferences by injectLazy()

    private val disableIncognitoReceiver = DisableIncognitoReceiver()

    @SuppressLint("LaunchActivityFromNotification")
    override fun onCreate() {
        super<Application>.onCreate()
        dev.errnolink.tsuzuki.perf.PerfTimelineTracer.init(this)
        patchInjekt()
        // KMK -->
        if (isDebugBuildType) Timber.plant(Timber.DebugTree())
        // KMK <--

        GlobalExceptionHandler.initialize(applicationContext, CrashActivity::class.java)

        // TLS 1.3 support for Android < 10
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Security.insertProviderAt(Conscrypt.newProvider(), 1)
        }

        // Avoid potential crashes
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val process = getProcessName()
            if (packageName != process) WebView.setDataDirectorySuffix(process)
        }

        dev.errnolink.tsuzuki.perf.PerfTimelineTracer.measureStage("DI / Injekt modules") {
            Injekt.importModule(PreferenceModule(this))
            Injekt.importModule(AppModule(this))
            Injekt.importModule(DomainModule())
            // KMK -->
            Injekt.importModule(KMKDomainModule())
            // KMK <--
            // SY -->
            Injekt.importModule(SYPreferenceModule(this))
            Injekt.importModule(SYDomainModule())
            // SY <--
        }

        val scope = ProcessLifecycleOwner.get().lifecycleScope
        val repaired = Injekt.get<tachiyomi.data.DatabaseReady>().repairPending()
        scope.launchIO {
            try {
                dev.errnolink.tsuzuki.perf.PerfTimelineTracer.measureStage("DB null repair") {
                    val handler = tachiyomi.data.AndroidDatabaseHandler(Injekt.get(), Injekt.get())
                    DbNullRepair(handler, Injekt.get()).run()
                }
            } finally {
                repaired.complete(Unit)
            }
        }

        dev.errnolink.tsuzuki.perf.PerfTimelineTracer.markStage("AppModule pre-warm launched")
        scope.launchIO {
            dev.errnolink.tsuzuki.perf.PerfTimelineTracer.measureStage("AppModule pre-warm (IO)") {
                Injekt.get<Database>()
                Injekt.get<SourceManager>()
                Injekt.get<NetworkHelper>()
                Injekt.get<DownloadManager>()
                Injekt.get<GetCustomMangaInfo>()
            }
        }

        dev.errnolink.tsuzuki.perf.PerfTimelineTracer.measureStage("Logger init") {
            XLog.init(LogLevel.WARN, AndroidPrinter())
            if (!LogcatLogger.isInstalled) {
                val minLogPriority = when {
                    // KMK -->
                    EHLogLevel.isExtraLogging() -> LogPriority.VERBOSE
                    // KMK <--
                    BuildConfig.DEBUG -> LogPriority.DEBUG
                    else -> LogPriority.INFO
                }
                LogcatLogger.install()
                LogcatLogger.loggers += XLogLogcatLogger() // SY Redirect Logcat to XLog
                LogcatLogger.loggers += AndroidLogcatLogger(minLogPriority)
            }
        }

        dev.errnolink.tsuzuki.perf.PerfTimelineTracer.measureStage("Notification channels") {
            setupNotificationChannels()
        }

        ProcessLifecycleOwner.get().lifecycle.addObserver(this)
        ProcessLifecycleOwner.get().lifecycle.addObserver(dev.errnolink.tsuzuki.sync.HubLiveSync(this))
        PictureMemory.start(this)

        // Show notification to disable Incognito Mode when it's enabled
        basePreferences.incognitoMode().changes()
            .onEach { enabled ->
                if (enabled) {
                    disableIncognitoReceiver.register()
                    notify(
                        Notifications.ID_INCOGNITO_MODE,
                        Notifications.CHANNEL_INCOGNITO_MODE,
                    ) {
                        setContentTitle(stringResource(MR.strings.pref_incognito_mode))
                        setContentText(stringResource(MR.strings.notification_incognito_text))
                        setSmallIcon(R.drawable.ic_glasses_with_hat_24dp)
                        setColor(ContextCompat.getColor(applicationContext, R.color.ic_launcher))
                        setLargeIcon(BitmapFactory.decodeResource(applicationContext.resources, R.drawable.tsuzuki))
                        setOngoing(true)

                        val pendingIntent = PendingIntent.getBroadcast(
                            this@App,
                            0,
                            Intent(ACTION_DISABLE_INCOGNITO_MODE).setPackage(BuildConfig.APPLICATION_ID),
                            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
                        )
                        setContentIntent(pendingIntent)
                    }
                } else {
                    disableIncognitoReceiver.unregister()
                    cancelNotification(Notifications.ID_INCOGNITO_MODE)
                }
            }
            .launchIn(scope)

        dev.errnolink.tsuzuki.perf.PerfTimelineTracer.measureStage("Preferences & Theme") {
            basePreferences.hardwareBitmapThreshold().let { preference ->
                if (!preference.isSet()) preference.set(GLUtil.DEVICE_TEXTURE_LIMIT)
            }

            basePreferences.hardwareBitmapThreshold().changes()
                .onEach { ImageUtil.hardwareBitmapThreshold = it }
                .launchIn(scope)

            setAppCompatDelegateThemeMode(Injekt.get<UiPreferences>().themeMode().get())
        }

        scope.launchIO {
            MangaCoverMetadata.load()
            dev.errnolink.tsuzuki.mangadex.warmUpMangaDexHeroStatsCache()
        }

        // Not in the migrator: that skips an update with the same version code. Before WorkManager,
        // so a sync job that starts with the process already sees the values.
        Injekt.get<SyncPreferences>().keepExtensionSyncOnUpgrade()

        dev.errnolink.tsuzuki.perf.PerfTimelineTracer.measureStage("WorkManager init") {
            WorkManager.getInstance(this)
        }
        dev.errnolink.tsuzuki.perf.PerfTimelineTracer.measureStage("Migrator initialize") {
            initializeMigrator()
        }
        dev.errnolink.tsuzuki.perf.PerfTimelineTracer.markStage("Background startup tasks launched")
        scope.launchIO {
            setupExhLogging()
            ExitHistory(this@App, Injekt.get()).record()
            dev.errnolink.tsuzuki.system.StartupRelease.await()
            dev.errnolink.tsuzuki.perf.PerfTimelineTracer.measureStage("Migrator.await (background)") {
                Migrator.await()
            }
            dev.errnolink.tsuzuki.work.BatteryRule.renewOldWork(this@App)
            dev.errnolink.tsuzuki.perf.PerfTimelineTracer.measureStage("Page totals carry-over") {
                val legacyPagesPref = Injekt.get<PreferenceStore>()
                    .getString("pref_beta_now_reading_pages", "")
                val legacyValue = legacyPagesPref.get()
                if (legacyValue.isNotBlank()) {
                    PageTotals().carryOver(legacyValue)
                    legacyPagesPref.delete()
                }
            }
            // Covers and own texts of a merged title whose update was cut off right after its rows were written.
            if (MergeStoreSwitch.ENABLED) {
                try {
                    MergeStore().finishOpenWork()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR, e) { "Open work of merged titles waits for the next start" }
                }
            }
            dev.errnolink.tsuzuki.perf.PerfTimelineTracer.measureStage("Neko merge reconcile") {
                val summary = dev.errnolink.tsuzuki.mangadex.backup.NekoMergeReconciler.reconcileOnce()
                if (summary.touchedTitles > 0) {
                    logcat(LogPriority.INFO) { "Neko merge reconcile linked ${summary.linkedChapters} chapters across ${summary.touchedTitles} titles" }
                }
            }
            dev.errnolink.tsuzuki.perf.PerfTimelineTracer.measureStage("ExtensionSync onAppStart") {
                ExtensionSync.launchReconcile()
            }
            dev.errnolink.tsuzuki.mangadex.AutoTrackStartup.observeTrackerSignIns(this@App, scope)
            dev.errnolink.tsuzuki.data.SmartUpdatePlanner.observe(this@App, scope)
            dev.errnolink.tsuzuki.perf.PerfTimelineTracer.measureStage("AppUpdateJob onAppStart") {
                AppUpdateJob.setupDailyTask(this@App)
                AppUpdateJob.checkOnAppStart(this@App)
            }
            dev.errnolink.tsuzuki.perf.PerfTimelineTracer.measureStage("TrackingSyncJob onAppStart") {
                TrackingSyncJob.ensureScheduled(this@App)
            }
            WidgetManager(Injekt.get(), Injekt.get()).apply { init(scope) }
            dev.errnolink.tsuzuki.widget.NewChapterWidgetManager(this@App).start(scope)
            val syncPreferences: SyncPreferences = Injekt.get()
            val syncTriggerOpt = syncPreferences.getSyncTriggerOptions()
            if (syncPreferences.isSyncEnabled()) {
                SyncDataJob.setupTask(this@App)
                if (!syncPreferences.isPairedHub() && syncTriggerOpt.syncOnAppStart) {
                    SyncDataJob.startNow(this@App, delaySeconds = SyncDataJob.OPEN_DELAY_SECONDS)
                }
            }
        }
        dev.errnolink.tsuzuki.perf.PerfTimelineTracer.markStage("Application.onCreate end")
    }

    private fun initializeMigrator() {
        val preferenceStore = Injekt.get<PreferenceStore>()
        // SY -->
        val preference = preferenceStore.getInt(Preference.appStateKey("eh_last_version_code"), 0)
        // SY <--
        logcat { "Migration from ${preference.get()} to ${BuildConfig.VERSION_CODE}" }
        Migrator.initialize(
            old = preference.get(),
            new = BuildConfig.VERSION_CODE,
            migrations = migrations,
            onMigrationComplete = {
                logcat { "Updating last version to ${BuildConfig.VERSION_CODE}" }
                preference.set(BuildConfig.VERSION_CODE)
            },
        )
    }

    override val workManagerConfiguration: Configuration by lazy {
        Configuration.Builder()
            .setMinimumLoggingLevel(if (BuildConfig.DEBUG) Log.DEBUG else Log.INFO)
            .build()
    }

    override fun newImageLoader(context: Context): ImageLoader {
        return ImageLoader.Builder(this).apply {
            eventListenerFactory(dev.errnolink.tsuzuki.perf.PerfTimelineTracer.coilEventListenerFactory)
            val callFactoryLazy = lazy { Injekt.get<NetworkHelper>().client.forPictures() }
            components {
                add(StoredCoverRepair { SingletonImageLoader.get(this@App).diskCache })
                add(OneDecodePerPage())
                // NetworkFetcher.Factory
                add(OkHttpNetworkFetcherFactory(callFactoryLazy::value))
                // Decoder.Factory
                add(MaxBitmapBytesDecoderFactory())
                add(TachiyomiImageDecoder.Factory())
                // Fetcher.Factory
                add(ReaderPageFetcher.Factory())
                add(ReaderPageSplitFetcher.Factory())
                add(BufferedSourceFetcher.Factory())
                add(MangaCoverFetcher.MangaCoverFactory(callFactoryLazy))
                add(MangaCoverFetcher.MangaFactory(callFactoryLazy))
                add(EhThumbnailFetcher.Factory())
                // Keyer
                add(MangaCoverKeyer())
                add(MangaKeyer())
                add(EhThumbnailKeyer())
                add(ReaderPageKeyer())
                add(ReaderPageSplitKeyer())
            }

            diskCache {
                val stat = android.os.StatFs(context.cacheDir.absolutePath)
                val available = stat.availableBlocksLong * stat.blockSizeLong
                val floor = 512L * 1024 * 1024 // 512 MB floor
                val percentSize = (available * 0.05).toLong() // 5% of available space
                val ceiling = 2048L * 1024 * 1024 // 2 GB ceiling
                val maxBytes = maxOf(floor, percentSize).coerceAtMost(minOf(ceiling, available / 2))
                if (maxBytes > 0) {
                    DiskCache.Builder()
                        .directory(context.cacheDir.resolve("image_cache"))
                        .maxSizeBytes(maxBytes)
                        .build()
                } else {
                    null
                }
            }

            memoryCache(
                MemoryCache.Builder()
                    .maxSizePercent(context, 0.40)
                    .build(),
            )
            memoryCacheMaxSizePercentWhileInBackground(PictureMemory.BACKGROUND_SHARE)

            crossfade((300 * this@App.animatorDurationScale).toInt())
            allowRgb565(DeviceUtil.isLowRamDevice(this@App))
            // KMK -->
            if (EHLogLevel.isExtraLogging()) logger(DebugLogger())
            // KMK <--

            // Coil spawns a new thread for every image load by default
            fetcherCoroutineContext(Dispatchers.IO.limitedParallelism(8))
            decoderCoroutineContext(Dispatchers.IO.limitedParallelism(3))
        }
            .build()
    }

    override fun onStart(owner: LifecycleOwner) {
        SecureActivityDelegate.onApplicationStart()

        owner.lifecycleScope.launchIO {
            Migrator.await()
            val syncPreferences: SyncPreferences = Injekt.get()
            val syncTriggerOpt = syncPreferences.getSyncTriggerOptions()
            if (syncPreferences.isSyncEnabled() && !syncPreferences.isPairedHub() && syncTriggerOpt.syncOnAppResume) {
                SyncDataJob.startNow(this@App, delaySeconds = SyncDataJob.OPEN_DELAY_SECONDS)
            }
        }


    }

    override fun onStop(owner: LifecycleOwner) {
        SecureActivityDelegate.onApplicationStopped()


    }

    override fun getPackageName(): String {
        try {
            // Override the value passed as X-Requested-With in WebView requests
            // Tsuzuki: only the nearest callers on the asking thread, not the main thread's whole stack
            if (dev.errnolink.tsuzuki.perf.ChromiumCaller.isAsking()) return WebViewUtil.spoofedPackageName(applicationContext)
        } catch (_: Exception) {
        }

        return super.getPackageName()
    }

    private fun setupNotificationChannels() {
        try {
            Notifications.createChannels(this)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to modify notification channels" }
        }
    }

    // EXH
    private fun setupExhLogging() {
        EHLogLevel.init(
            this,
            // KMK -->
            isDebugBuildType = isDebugBuildType,
            // KMK <--
        )

        val logLevel = when {
            // KMK -->
            EHLogLevel.isExtremeLogging() -> LogLevel.ALL
            EHLogLevel.isExtraLogging() -> LogLevel.DEBUG
            // KMK <--
            else -> LogLevel.WARN
        }

        val logConfig = LogConfiguration.Builder()
            .logLevel(logLevel)
            .disableStackTrace()
            .disableBorder()
            .build()

        val printers = mutableListOf<Printer>(AndroidPrinter())

        val logFolder = Injekt.get<StorageManager>().getLogsDirectory()

        if (logFolder != null) {
            val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault())

            printers += EnhancedFilePrinter
                .Builder(logFolder) {
                    fileNameGenerator = object : DateFileNameGenerator() {
                        override fun generateFileName(logLevel: Int, timestamp: Long): String {
                            return super.generateFileName(
                                logLevel,
                                timestamp,
                            ) + "-${BuildConfig.BUILD_TYPE}.txt"
                        }
                    }
                    flattener { timeMillis, level, tag, message ->
                        "${dateFormat.format(timeMillis)} ${LogLevel.getShortLevelName(level)}/$tag: $message"
                    }
                    backupStrategy = NeverBackupStrategy()
                }
        }

        XLog.init(
            logConfig,
            *printers.toTypedArray(),
        )

        xLogD("Application booting...")
        xLogD(CrashLogUtil(applicationContext).getDebugInfo())
    }

    private inner class DisableIncognitoReceiver : BroadcastReceiver() {
        private var registered = false

        override fun onReceive(context: Context, intent: Intent) {
            basePreferences.incognitoMode().set(false)
        }

        fun register() {
            if (!registered) {
                ContextCompat.registerReceiver(
                    this@App,
                    this,
                    IntentFilter(ACTION_DISABLE_INCOGNITO_MODE),
                    ContextCompat.RECEIVER_NOT_EXPORTED,
                )
                registered = true
            }
        }

        fun unregister() {
            if (registered) {
                unregisterReceiver(this)
                registered = false
            }
        }
    }
}

private const val ACTION_DISABLE_INCOGNITO_MODE = "tachi.action.DISABLE_INCOGNITO_MODE"
