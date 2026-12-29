package eu.kanade.tachiyomi.ui.main

import android.animation.ValueAnimator
import android.app.SearchManager
import android.app.assist.AssistContent
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.animation.doOnEnd
import androidx.core.net.toUri
import androidx.core.splashscreen.SplashScreen
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.interpolator.view.animation.LinearOutSlowInInterpolator
import androidx.lifecycle.lifecycleScope
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.NavigatorDisposeBehavior
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.source.interactor.GetIncognitoState
import dev.errnolink.tsuzuki.ui.shell.LocalPullPanel
import dev.errnolink.tsuzuki.ui.shell.PullPanelHost
import dev.errnolink.tsuzuki.ui.linkcard.TitleArrival
import dev.errnolink.tsuzuki.ui.shell.PullPanelState
import dev.errnolink.tsuzuki.ui.shell.StatusFacts
import dev.errnolink.tsuzuki.ui.shell.StatusKind
import dev.errnolink.tsuzuki.ui.shell.StatusLayerHost
import dev.errnolink.tsuzuki.ui.shell.TaskPlace
import dev.errnolink.tsuzuki.ui.shell.WaitingIntents
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.presentation.more.settings.screen.browse.ExtensionStoresScreen
import eu.kanade.presentation.more.settings.screen.data.RestoreBackupScreen
import eu.kanade.presentation.util.AssistContentScreen
import dev.errnolink.tsuzuki.ui.motion.TsuzukiScreenTransition
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.BackupRestoreStatus
import eu.kanade.tachiyomi.data.LibraryUpdateStatus
import eu.kanade.tachiyomi.data.backup.create.BackupCreateJob
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.extension.api.ExtensionApi
import eu.kanade.tachiyomi.ui.base.activity.BaseActivity
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.browse.source.feed.SourceFeedScreen
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.deeplink.DeepLinkScreen
import eu.kanade.tachiyomi.ui.download.DownloadQueueScreen
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.more.OnboardingScreen
import dev.errnolink.tsuzuki.ui.settings.ExhConfigureDialog
import eu.kanade.tachiyomi.util.system.dpToPx
import eu.kanade.tachiyomi.util.system.isDebugBuildType
import eu.kanade.tachiyomi.util.view.setComposeContent
import exh.eh.EHentaiUpdateWorker
import exh.source.ExhPreferences
import exh.debug.DebugToggles
import exh.log.DebugModeOverlay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.core.migration.Migrator
import tachiyomi.core.common.Constants
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.backup.service.BackupPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy

class MainActivity : BaseActivity() {

    private val libraryPreferences: LibraryPreferences by injectLazy()
    private val preferences: BasePreferences by injectLazy()

    // KMK -->
    private val backupPreferences: BackupPreferences by injectLazy()
    private val syncPreferences: SyncPreferences by injectLazy()
    private val backupRestoreStatus: BackupRestoreStatus by injectLazy()
    private val libraryUpdateStatus: LibraryUpdateStatus by injectLazy()
    // KMK <--

    private val downloadCache: DownloadCache by injectLazy()
    private val downloadManager: DownloadManager by injectLazy()
    private val chapterCache: ChapterCache by injectLazy()

    private val getIncognitoState: GetIncognitoState by injectLazy()

    // SY -->
    private val exhPreferences: ExhPreferences by injectLazy()

    private var runExhConfigureDialog by mutableStateOf(false)
    // SY <--

    private var navigator: Navigator? = null

    private val waitingIntents = WaitingIntents(this)


    init {
        registerSecureActivity(this)
    }



    override fun onCreate(savedInstanceState: Bundle?) {
        dev.errnolink.tsuzuki.perf.PerfTimelineTracer.markStage("MainActivity.onCreate start")
        val isLaunch = savedInstanceState == null
        // Prevent splash screen showing up on configuration changes
        val splashScreen = if (isLaunch) installSplashScreen() else null

        super.onCreate(savedInstanceState)
        dev.errnolink.tsuzuki.perf.WindowRefreshRate(this).start()
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }

        // Do not let the launcher create a new activity http://stackoverflow.com/questions/16283079
        when (TaskPlace.of(isTaskRoot, intent)) {
            TaskPlace.Stay -> Unit
            TaskPlace.End -> {
                finish()
                return
            }
            TaskPlace.Move -> {
                // First the end: an activity that still stands would be given the intent back.
                finish()
                startActivity(TaskPlace.moved(intent))
                return
            }
        }
        waitingIntents.open(savedInstanceState)
        dev.errnolink.tsuzuki.perf.PerfTimelineTracer.attachToWindow(this)

        // Keep the upgrade barrier across recreation, without blocking input or lifecycle callbacks.
        var ready = false
        splashScreen?.setKeepOnScreenCondition { !ready }
        setSplashScreenExitAnimation(splashScreen)
        lifecycleScope.launch {
            Migrator.awaitAndRelease()
            showHome(isLaunch)
            ready = true
        }
    }

    private fun showHome(isLaunch: Boolean) {
        // SY -->
        @Suppress("KotlinConstantConditions")
        val hasDebugOverlay = (isDebugBuildType || BuildConfig.BUILD_TYPE == "releaseTest")
        // SY <--

        dev.errnolink.tsuzuki.perf.PerfTimelineTracer.markStage("MainActivity.setContent start")
        setComposeContent {
            androidx.compose.runtime.CompositionLocalProvider(
                dev.errnolink.tsuzuki.designsystem.LocalWindowWidthClass provides dev.errnolink.tsuzuki.designsystem.rememberWindowWidthClass(),
            ) {
            val context = LocalContext.current

            var incognito by remember { mutableStateOf(getIncognitoState.await(null)) }
            val downloadOnly by preferences.downloadedOnly().collectAsState()
            val indexing by downloadCache.isInitializing.collectAsState()
            val downloadQueue by downloadManager.queueState.collectAsState()
            val downloadsRunning by downloadManager.isDownloaderRunning.collectAsState(initial = false)
            // KMK -->
            val restoringState by backupRestoreStatus.isActive.collectAsState()
            val restoringProgressBanner by backupPreferences.showRestoringProgressBanner().collectAsState()
            val syncingProgressBanner by syncPreferences.showSyncingProgressBanner().collectAsState()
            val updatingProgressBanner by libraryPreferences.showUpdatingProgressBanner().collectAsState()
            val restoring = restoringState && restoringProgressBanner
            val restoringProgress by backupRestoreStatus.progress.collectAsState()
            // KMK <--

            val shellDark = dev.errnolink.tsuzuki.designsystem.TsuzukiTheme.colors.isDark
            LaunchedEffect(shellDark) {
                val style = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { shellDark }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    window.isStatusBarContrastEnforced = false
                    window.isNavigationBarContrastEnforced = false
                }
            }

            Navigator(
                screen = HomeScreen,
                disposeBehavior = NavigatorDisposeBehavior(disposeNestedNavigators = false, disposeSteps = true),
            ) { navigator ->
                LaunchedEffect(navigator) {
                    this@MainActivity.navigator = navigator

                    if (isLaunch) {
                        // Reset Incognito Mode on relaunch
                        preferences.incognitoMode().set(false)

                        // SY -->
                        // Upload settings warning + gallery update scheduler. Upstream
                        // defers these until after first paint (initWhenIdle); first
                        // composition is the equivalent idle point in the shell.
                        if (exhPreferences.enableExhentai().get() &&
                            exhPreferences.exhShowSettingsUploadWarning().get()
                        ) {
                            runExhConfigureDialog = true
                        }
                        EHentaiUpdateWorker.scheduleBackground(this@MainActivity)
                        // SY <--
                    }
                }
                LaunchedEffect(navigator.lastItem) {
                    (
                        (navigator.lastItem as? BrowseSourceScreen)?.sourceId
                            // KMK -->
                            ?: (navigator.lastItem as? SourceFeedScreen)?.sourceId
                        // KMK <--
                        )
                        .let(getIncognitoState::subscribe)
                        .collectLatest { incognito = it }
                }

                val statusLayer = remember { dev.errnolink.tsuzuki.ui.shell.StatusLayerState() }
                val pullPanel = androidx.compose.runtime.saveable.rememberSaveable(saver = PullPanelState.Saver) { PullPanelState() }
                // Whoever comes back from a title finds the page as it always is.
                LaunchedEffect(navigator.lastItem) { if (navigator.lastItem is MangaScreen) pullPanel.leave() }
                androidx.compose.runtime.CompositionLocalProvider(
                    dev.errnolink.tsuzuki.ui.shell.LocalStatusLayer provides statusLayer,
                    LocalPullPanel provides pullPanel,
                ) {
                Box(
                    Modifier.fillMaxSize().background(dev.errnolink.tsuzuki.designsystem.TsuzukiTheme.colors.background),
                ) {
                    TsuzukiScreenTransition(navigator = navigator, modifier = Modifier.fillMaxSize())
                    PullPanelHost(pullPanel, libraryUpdateStatus, showUpdates = updatingProgressBanner, showSync = syncingProgressBanner)
                    StatusLayerHost(
                        state = statusLayer,
                        facts = StatusFacts(
                            restoring = restoring,
                            restored = restoringProgress,
                            downloads = downloadQueue.size,
                            downloading = downloadsRunning,
                            indexing = indexing,
                            incognito = incognito,
                            downloadedOnly = downloadOnly,
                        ),
                        openDownloadQueue = { if (navigator.lastItem != DownloadQueueScreen) navigator.push(DownloadQueueScreen) },
                        turnOff = { kind -> (if (kind == StatusKind.Incognito) preferences.incognitoMode() else preferences.downloadedOnly()).set(false) },
                    )
                }
                }

                // Pop source-related screens when incognito mode is turned off
                LaunchedEffect(Unit) {
                    preferences.incognitoMode().changes()
                        .drop(1)
                        .filter { !it }
                        .onEach {
                            val currentScreen = navigator.lastItem
                            if (currentScreen is BrowseSourceScreen ||
                                (currentScreen is MangaScreen && currentScreen.fromSource)
                            ) {
                                navigator.popUntilRoot()
                            }
                        }
                        .launchIn(this)

                }

                // The start screen, and whatever comes later.
                LaunchedEffect(navigator) {
                    waitingIntents.handleEach {
                        handleIntentAction(it, navigator)
                        TitleArrival.shown(navigator)
                    }
                }

                // KMK -->
                RearmJobs()
                // KMK <--
                CheckForUpdates()
                ShowOnboarding()
            }

            // SY -->
            if (hasDebugOverlay) {
                val isDebugOverlayEnabled by remember {
                    DebugToggles.ENABLE_DEBUG_OVERLAY.asPref(lifecycleScope)
                }
                if (isDebugOverlayEnabled) {
                    DebugModeOverlay()
                }
            }
            // SY <--

            // KMK -->
            dev.errnolink.tsuzuki.sync.PairPromptHost()
            dev.errnolink.tsuzuki.ui.settings.MergeUpdateHost()
            // KMK <--

            // SY -->
            ExhConfigureDialog(run = runExhConfigureDialog, onRunning = { runExhConfigureDialog = false })
            // SY <--

            }
        }
        dev.errnolink.tsuzuki.perf.PerfTimelineTracer.markStage("MainActivity.setContent end")

        dev.errnolink.tsuzuki.perf.PerfTimelineTracer.markStage("Splash releases at first frame")

        if (isLaunch && libraryPreferences.autoClearChapterCache().get()) {
            lifecycleScope.launchIO {
                chapterCache.clear()
            }
        }
    }


    override fun onProvideAssistContent(outContent: AssistContent) {
        super.onProvideAssistContent(outContent)
        when (val screen = navigator?.lastItem) {
            is AssistContentScreen -> {
                screen.onProvideAssistUrl()?.let { outContent.webUri = it.toUri() }
            }
        }
    }

    // KMK -->
    @Composable
    private fun RearmJobs() {
        val context = LocalContext.current

        LaunchedEffect(Unit) {
            launchIO {
                try {
                    if (!LibraryUpdateJob.isPeriodicUpdateScheduled(context)) {
                        LibraryUpdateJob.setupTask(context)
                    }
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR, e)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            context,
                            stringResource(KMR.strings.job_failed_schedule_update_check, stringResource(MR.strings.unknown_error)),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
                try {
                    if (!BackupCreateJob.isPeriodicBackupScheduled(context)) {
                        BackupCreateJob.setupTask(context)
                    }
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR, e)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            context,
                            stringResource(KMR.strings.job_failed_schedule_backup_check, stringResource(MR.strings.unknown_error)),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }
        }
    }
    // KMK <--

    @Composable
    private fun CheckForUpdates() {
        val context = LocalContext.current
        // Extensions updates
        LaunchedEffect(Unit) {
            try {
                ExtensionApi().checkForUpdates(context)
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e)
            }
        }
    }

    @Composable
    private fun ShowOnboarding() {
        val navigator = LocalNavigator.currentOrThrow

        LaunchedEffect(Unit) {
            if (!preferences.shownOnboardingFlow().get() && navigator.lastItem !is OnboardingScreen) {
                navigator.push(OnboardingScreen())
            }
        }
    }

    /**
     * Sets custom splash screen exit animation on devices prior to Android 12.
     *
     * When custom animation is used, status and navigation bar color will be set to transparent and will be restored
     * after the animation is finished.
     */
    @Suppress("Deprecation")
    private fun setSplashScreenExitAnimation(splashScreen: SplashScreen?) {
        val root = findViewById<View>(android.R.id.content)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && splashScreen != null) {
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT

            splashScreen.setOnExitAnimationListener { splashProvider ->
                splashProvider.iconView.translationY = 0F

                val activityAnim = ValueAnimator.ofFloat(1F, 0F).apply {
                    interpolator = LinearOutSlowInInterpolator()
                    duration = SPLASH_EXIT_ANIM_DURATION
                    addUpdateListener { va ->
                        val value = va.animatedValue as Float
                        root.translationY = value * 16.dpToPx
                    }
                }

                val splashAnim = ValueAnimator.ofFloat(1F, 0F).apply {
                    interpolator = FastOutSlowInInterpolator()
                    duration = SPLASH_EXIT_ANIM_DURATION
                    addUpdateListener { va ->
                        val value = va.animatedValue as Float
                        splashProvider.view.alpha = value
                    }
                    doOnEnd {
                        splashProvider.remove()
                    }
                }

                activityAnim.start()
                splashAnim.start()
            }
        }
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        dev.errnolink.tsuzuki.perf.PerfTimelineTracer.onTouchEvent(ev)
        return super.dispatchTouchEvent(ev)
    }

    private suspend fun handleIntentAction(intent: Intent, navigator: Navigator): Boolean {
        val notificationId = intent.getIntExtra("notificationId", -1)
        if (notificationId > -1) {
            NotificationReceiver.dismissNotification(
                applicationContext,
                notificationId,
                intent.getIntExtra("groupId", 0),
            )
        }
        if (dev.errnolink.tsuzuki.mangadex.MangaDexIntents.handle(intent, navigator)) {
            return true
        }
        // KMK -->
        if (dev.errnolink.tsuzuki.sync.PairDeepLink.handle(intent)) {
            return true
        }
        // KMK <--

        val tabToOpen = when (intent.action) {
            Constants.SHORTCUT_LIBRARY -> HomeScreen.Tab.Library()
            Constants.SHORTCUT_MANGA -> {
                // The title page finds a title that moved. Asking here would hold every link back behind the start's work.
                val idToOpen = intent.extras?.getLong(Constants.MANGA_EXTRA) ?: return false
                navigator.popUntilRoot()
                HomeScreen.Tab.Library(idToOpen)
            }
            Constants.SHORTCUT_UPDATES -> HomeScreen.Tab.Updates
            Constants.SHORTCUT_HISTORY -> HomeScreen.Tab.History
            Constants.SHORTCUT_SOURCES -> HomeScreen.Tab.Browse(false)
            Constants.SHORTCUT_EXTENSIONS -> HomeScreen.Tab.Browse(true)
            Constants.SHORTCUT_DOWNLOADS -> {
                navigator.popUntilRoot()
                HomeScreen.Tab.More(toDownloads = true)
            }
            // KMK -->
            Constants.SHORTCUT_LIBRARY_UPDATE_ERRORS -> {
                navigator.popUntilRoot()
                HomeScreen.Tab.More(toDownloads = false, toLibraryUpdateErrors = true)
            }
            // KMK <--
            Intent.ACTION_SEARCH, Intent.ACTION_SEND, "com.google.android.gms.actions.SEARCH_ACTION" -> {
                // If the intent match the "standard" Android search intent
                // or the Google-specific search intent (triggered by saying or typing "search *query* on *Tachiyomi*" in Google Search/Google Assistant)

                // Get the search query provided in extras, and if not null, perform a global search with it.
                val query = intent.getStringExtra(SearchManager.QUERY) ?: intent.getStringExtra(Intent.EXTRA_TEXT)
                if (!query.isNullOrEmpty()) {
                    navigator.popUntilRoot()
                    navigator.push(DeepLinkScreen(query))
                }
                null
            }
            INTENT_SEARCH -> {
                val query = intent.getStringExtra(INTENT_SEARCH_QUERY)
                if (!query.isNullOrEmpty()) {
                    val filter = intent.getStringExtra(INTENT_SEARCH_FILTER)
                    navigator.popUntilRoot()
                    navigator.push(GlobalSearchScreen(query, filter))
                }
                null
            }
            Intent.ACTION_VIEW -> {
                // Handling opening of backup files
                if (intent.data.toString().endsWith(".tachibk")) {
                    navigator.popUntilRoot()
                    navigator.push(RestoreBackupScreen(intent.data.toString()))
                }
                // Deep link to add extension store
                else if (intent.isAddExtensionStoreIntent()) {
                    intent.data?.getQueryParameter("url")?.let { repoUrl ->
                        navigator.popUntilRoot()
                        navigator.push(ExtensionStoresScreen(repoUrl))
                    }
                }
                null
            }
            else -> return false
        }

        if (tabToOpen != null) {
            openTab(tabToOpen, navigator)
        }

        return true
    }

    /** A tab is on the home page, so whatever stands on it goes, also what comes while the tab waits. The first run is not left early. */
    private suspend fun openTab(tab: HomeScreen.Tab, navigator: Navigator) = coroutineScope {
        fun uncover() { if (navigator.lastItem != HomeScreen && navigator.lastItem !is OnboardingScreen) navigator.popUntilRoot() }
        uncover()
        val covered = launch { snapshotFlow { navigator.lastItem }.collect { uncover() } }
        HomeScreen.openTab(tab)
        covered.cancel()
    }

    private fun Intent.isAddExtensionStoreIntent(): Boolean {
        return (scheme == "tachiyomi" && data?.host == "add-repo") ||
            (scheme == "mihon" && data?.host == "extension-store")
    }

    companion object {
        const val INTENT_SEARCH = "eu.kanade.tachiyomi.SEARCH"
        const val INTENT_SEARCH_QUERY = "query"
        const val INTENT_SEARCH_FILTER = "filter"
    }
}

// Splash screen
private const val SPLASH_EXIT_ANIM_DURATION = 400L // ms
