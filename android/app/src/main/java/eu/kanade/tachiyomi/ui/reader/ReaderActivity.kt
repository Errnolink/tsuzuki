package eu.kanade.tachiyomi.ui.reader

import android.annotation.SuppressLint
import android.app.assist.AssistContent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.compose.runtime.LaunchedEffect
import dev.errnolink.tsuzuki.reader.engine.followCustomBrightness
import dev.errnolink.tsuzuki.reader.engine.runAutoScroll
import dev.errnolink.tsuzuki.designsystem.GlassContext
import dev.errnolink.tsuzuki.designsystem.GlassSurface
import dev.errnolink.tsuzuki.designsystem.ProgressRing
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.rememberGlassContext
import dev.errnolink.tsuzuki.ui.details.DetailDialog
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.core.content.getSystemService
import androidx.core.graphics.Insets
import androidx.core.net.toUri
import androidx.core.transition.doOnEnd
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.transition.platform.MaterialContainerTransform
import com.hippo.unifile.UniFile
import eu.kanade.core.util.ifSourcesLoaded
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.manga.model.readingMode
import dev.errnolink.tsuzuki.reader.readerCanvasArgb
import dev.errnolink.tsuzuki.reader.readerCanvasColor
import dev.errnolink.tsuzuki.reader.readerCanvasDark
import dev.errnolink.tsuzuki.ui.reader.ChapterListDialog
import eu.kanade.presentation.reader.DisplayRefreshHost
import dev.errnolink.tsuzuki.ui.reader.OrientationSelectDialog
import eu.kanade.presentation.reader.ReaderContentOverlay
import eu.kanade.presentation.reader.ReaderPageActionsDialog
import dev.errnolink.tsuzuki.ui.reader.ReaderLoadingSurface
import dev.errnolink.tsuzuki.ui.reader.readerChromeState
import dev.errnolink.tsuzuki.ui.reader.ReadingModeSelectDialog
import dev.errnolink.tsuzuki.ui.reader.ReaderAppBars
import tachiyomi.presentation.core.i18n.stringResource
import dev.errnolink.tsuzuki.ui.reader.ReaderSettingsDialog
import dev.errnolink.tsuzuki.ui.reader.ReadingModeNotice
import dev.errnolink.tsuzuki.ui.reader.resolveReadingModeNotice
import dev.errnolink.tsuzuki.ui.reader.stage.rememberStageAtRest
import dev.errnolink.tsuzuki.ui.reader.stage.rememberOpeningChapter
import eu.kanade.presentation.theme.TachiyomiTheme
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.coil.TachiyomiImageDecoder
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.databinding.ReaderActivityBinding
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.base.activity.BaseActivity
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel.SetAsCoverResult.AddToLibraryFirst
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel.SetAsCoverResult.Error
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel.SetAsCoverResult.Success
import eu.kanade.tachiyomi.ui.reader.loader.HttpPageLoader
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.setting.ReaderOrientation
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReaderSettingsScreenModel
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import eu.kanade.tachiyomi.ui.reader.viewer.pager.PagerConfig
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import eu.kanade.tachiyomi.util.system.animatorDurationScale
import eu.kanade.tachiyomi.util.system.isNightMode
import eu.kanade.tachiyomi.util.system.openInBrowser
import eu.kanade.tachiyomi.util.system.toShareIntent
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.view.setComposeContent
import exh.util.defaultReaderType
import exh.util.mangaType
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.Constants
import tachiyomi.core.common.i18n.pluralStringResource
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.ByteArrayOutputStream
/** Mirrors TsuzukiTheme's system reduced-motion policy (animator or transition scale disabled). */
private fun Context.animationsReduced(): Boolean =
    animatorDurationScale == 0f ||
        Settings.Global.getFloat(contentResolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 1f) == 0f

class ReaderActivity : BaseActivity() {

    companion object {

        fun newIntent(context: Context, mangaId: Long?, chapterId: Long?/* SY --> */, page: Int? = null/* SY <-- */): Intent {
            return Intent(context, ReaderActivity::class.java).apply {
                putExtra("manga", mangaId)
                putExtra("chapter", chapterId)
                // SY -->
                putExtra("page", page)
                // SY <--
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        }
    }

    private val readerPreferences = Injekt.get<ReaderPreferences>()
    private val preferences = Injekt.get<BasePreferences>()

    // A state, because on a turned screen the controls are composed before it exists.
    internal var composeReaderHost by mutableStateOf<dev.errnolink.tsuzuki.ui.reader.ComposeReaderHost?>(null)
        private set

    lateinit var binding: ReaderActivityBinding

    val viewModel by viewModels<ReaderViewModel>()
    private var assistUrl: String? = null

    // SY -->
    private val sourceManager = Injekt.get<SourceManager>()
    // SY <--

    /**
     * Configuration at reader level, like background color or forced orientation.
     */
    private var config: ReaderConfig? = null

    private val readerNotices = MutableStateFlow<dev.errnolink.tsuzuki.ui.reader.ReaderNotice?>(null)
    private var noticeSeq = 0L
    private var lastShownReadingMode: Pair<Long, Int>? = null
    private val displayRefreshHost = DisplayRefreshHost()

    private val windowInsetsController by lazy { WindowInsetsControllerCompat(window, window.decorView) }

    private var readerStage: dev.errnolink.tsuzuki.reader.ReaderTransition.Stage? = null
    private var menuLayerOpen = false

    /**
     * Back is the open in reverse: the predictive gesture scrubs the close flight (the reader
     * shrinking into its origin with the title page behind), release springs it back, commit
     * continues from the released pose (T6). Without a stage the default back applies.
     */
    private val readerBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackStarted(backEvent: BackEventCompat) {
            val stage = readerStage
            if (stage == null || !stage.canExit()) {
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
                isEnabled = true
                return
            }
            stage.beginScrub()
        }

        override fun handleOnBackProgressed(backEvent: BackEventCompat) {
            readerStage?.scrubTo(dev.errnolink.tsuzuki.reader.readerBackPose(backEvent.progress))
        }

        override fun handleOnBackCancelled() {
            readerStage?.releaseScrub()
        }

        override fun handleOnBackPressed() {
            finish()
        }
    }

    /**
     * Called when the activity is created. Initializes the presenter and configuration.
     */
    override fun onCreate(savedInstanceState: Bundle?) {
        registerSecureActivity(this)
        readerStage = dev.errnolink.tsuzuki.reader.ReaderTransition.take(this)
        readerBackCallback.isEnabled = readerStage != null
        onBackPressedDispatcher.addCallback(this, readerBackCallback)
        val reduced = animationsReduced() || readerStage != null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(
                OVERRIDE_TRANSITION_OPEN,
                if (reduced) 0 else R.anim.reader_open_enter,
                if (reduced) 0 else R.anim.reader_open_exit,
            )
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(
                if (reduced) 0 else R.anim.reader_open_enter,
                if (reduced) 0 else R.anim.reader_open_exit,
            )
        }

        // The system-bar state is decided once, before the transition starts: the chrome opens
        // with the reader, so the bars stay up from the first frame and the style follows the
        // canvas the page will sit on (T4).
        val canvasStyle = if (readerCanvasDark(readerPreferences.readerTheme().get(), baseContext.isNightMode())) {
            SystemBarStyle.dark(Color.TRANSPARENT)
        } else {
            SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        }
        enableEdgeToEdge(statusBarStyle = canvasStyle, navigationBarStyle = canvasStyle)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
        windowInsetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        super.onCreate(savedInstanceState)

        binding = ReaderActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.setComposeOverlay()
        readerStage?.enter(binding.root)

        // Tsuzuki: a turned screen makes the activity again, with the reader as it was.
        val opens = viewModel.needsInit()
        if (opens) {
            if (!loadInitialChapter()) {
                finish()
                return
            }
        }

        config = ReaderConfig()
        // Tsuzuki: the reader opens on the page alone.
        setMenuVisibility(!opens && viewModel.state.value.menuVisible)

        // EXH -->
        enableExhAutoScroll()
        // EXH <--

        // Finish when incognito mode is disabled
        preferences.incognitoMode().changes()
            .drop(1)
            .onEach { if (!it) finish() }
            .launchIn(lifecycleScope)

        viewModel.state
            .map { it.isLoadingAdjacentChapter }
            .distinctUntilChanged()
            .onEach(::setProgressDialog)
            .launchIn(lifecycleScope)

        viewModel.state
            .map { it.manga }
            .distinctUntilChanged()
            .filterNotNull()
            .onEach { followManga() }
            .launchIn(lifecycleScope)

        // Tsuzuki: the reading sheet can change the way every series reads, and the open one follows.
        dev.errnolink.tsuzuki.ui.reader.sharedReadingModeChanges(readerPreferences) { viewModel.manga }
            .onEach { viewModel.setMangaReadingMode(ReadingMode.DEFAULT) }
            .launchIn(lifecycleScope)

        viewModel.state
            .map { it.viewerChapters }
            .distinctUntilChanged()
            .filterNotNull()
            .onEach(::setChapters)
            .launchIn(lifecycleScope)

        viewModel.eventFlow
            .onEach { event ->
                when (event) {
                    ReaderViewModel.Event.ReloadViewerChapters -> {
                        followManga()
                        viewModel.state.value.viewerChapters?.let(::setChapters)
                    }
                    ReaderViewModel.Event.PageChanged -> {
                        displayRefreshHost.flash()
                    }
                    is ReaderViewModel.Event.SetOrientation -> {
                        setOrientation(event.orientation)
                    }
                    is ReaderViewModel.Event.SavedImage -> {
                        onSaveImageResult(event.result)
                    }
                    is ReaderViewModel.Event.ShareImage -> {
                        onShareImageResult(event.uri, event.page /* SY --> */, event.secondPage /* SY <-- */)
                    }
                    is ReaderViewModel.Event.CopyImage -> {
                        onCopyImageResult(event.uri)
                    }
                    is ReaderViewModel.Event.SetCoverResult -> {
                        onSetAsCoverResult(event.result)
                    }
                }
            }
            .launchIn(lifecycleScope)
    }

    private fun ReaderActivityBinding.setComposeOverlay(): Unit = composeOverlay.setComposeContent {
        // KMK -->
        TachiyomiTheme {
            val isMenuOpen = dev.errnolink.tsuzuki.designsystem.isMenuLayerOpen()
            androidx.compose.runtime.SideEffect { menuLayerOpen = isMenuOpen }
            // From the state itself: the controls and sheets of the stage are no menu layer.
            LaunchedEffect(isMenuOpen) { viewModel.state.collect { keepFocusOffPages(!canInterceptReaderKeys()) } }
            androidx.compose.runtime.CompositionLocalProvider(
                dev.errnolink.tsuzuki.designsystem.LocalWindowWidthClass provides dev.errnolink.tsuzuki.designsystem.rememberWindowWidthClass(),
            ) {
            val glass = rememberGlassContext()
            val readerBackground by readerPreferences.readerTheme().collectAsState()
            val systemDark = remember(LocalConfiguration.current) { isNightMode() }
            val darkCanvas = readerCanvasDark(readerBackground, systemDark)
            LaunchedEffect(darkCanvas) {
                val style = if (darkCanvas) SystemBarStyle.dark(Color.TRANSPARENT) else
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    window.isNavigationBarContrastEnforced = false
                    window.isStatusBarContrastEnforced = false
                }
            }
            // KMK <--
            val state by remember { viewModel.state.readerChromeState() }
                .collectAsState(viewModel.state.value)
            val viewerChapters by remember {
                viewModel.state.map { it.viewerChapters }.distinctUntilChanged()
            }.collectAsState(initial = viewModel.state.value.viewerChapters)
            val currentChapter = viewerChapters?.currChapter
            val currentChapterState by remember(currentChapter) {
                currentChapter?.stateFlow ?: MutableStateFlow(ReaderChapter.State.Wait)
            }.collectAsState()
            val firstPage = (currentChapterState as? ReaderChapter.State.Loaded)?.pages?.let { pages ->
                pages.getOrNull(currentChapter?.requestedPage?.coerceIn(0, pages.lastIndex) ?: 0)
            }
            val firstPageStatus by remember(firstPage) {
                firstPage?.statusFlow ?: MutableStateFlow<Page.State?>(null)
            }.collectAsState()
            var opened by remember { mutableStateOf(false) }
            val firstPageSettled = firstPageStatus == Page.State.Ready || firstPageStatus is Page.State.Error
            if (!opened && (firstPageSettled || currentChapterState is ReaderChapter.State.Error)) {
                androidx.compose.runtime.SideEffect { opened = true }
            }
            val coldOpen = !opened && state.initialLoadError == null
            val settingsScreenModel = remember {
                ReaderSettingsScreenModel(
                    readerState = viewModel.state,
                    onChangeReadingMode = viewModel::setMangaReadingMode,
                    onChangeOrientation = viewModel::setMangaOrientationType,
                )
            }

            val notice by readerNotices.collectAsState(initial = null)
            val onDismissRequest = viewModel::closeDialog

            Box(modifier = Modifier.fillMaxSize()) {
                androidx.compose.animation.AnimatedVisibility(
                    visible = coldOpen,
                    enter = androidx.compose.animation.EnterTransition.None,
                    exit = androidx.compose.animation.fadeOut(
                        androidx.compose.animation.core.tween(
                            dev.errnolink.tsuzuki.designsystem.M3Motion.Short4,
                            delayMillis = dev.errnolink.tsuzuki.designsystem.M3Motion.Short2,
                            easing = dev.errnolink.tsuzuki.designsystem.M3Motion.Standard,
                        ),
                    ),
                ) {
                    ReaderLoadingSurface(
                        canvasColor = readerCanvasColor(
                            readerBackground,
                            systemDark,
                        ),
                        dark = darkCanvas,
                        loading = coldOpen,
                        modifier = Modifier.fillMaxSize(),
                        title = state.manga?.title,
                        chapter = rememberOpeningChapter(intent.extras?.getLong("chapter", -1) ?: -1),
                    )
                }
                state.initialLoadError?.let { errorMessage ->
                    val webViewUrl = remember(errorMessage, state.manga) { viewModel.getInitialWebViewUrl() }
                    dev.errnolink.tsuzuki.ui.reader.viewer.ReaderInitialErrorOverlay(
                        message = errorMessage,
                        onRetry = {
                            viewModel.clearInitialLoadError()
                            loadInitialChapter()
                        },
                        onOpenInWebView = webViewUrl?.let { url ->
                            {
                                val manga = viewModel.manga
                                val source = viewModel.getSource()
                                if (manga != null && source != null) {
                                    startActivity(WebViewActivity.newIntent(this@ReaderActivity, url, source.id, manga.title))
                                }
                            }
                        },
                        onBack = ::finish,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                dev.errnolink.tsuzuki.ui.reader.ReaderPageMirror(
                    page = readerContainer,
                    glass = glass,
                    active = state.menuVisible && rememberStageAtRest(composeReaderHost?.stage),
                    pageKey = state.currentPage,
                    modifier = Modifier.fillMaxSize(),
                )
                ContentOverlay(state = state)

                // The chrome's scheme follows the canvas the page sits on, with the app's glass (U2),
                // at the reader's minimum tint. The reading-mode notice shares it: a small pill
                // under the top row, never over the slider.
                val morphSources = dev.errnolink.tsuzuki.ui.reader.rememberReaderMorphSources()
                androidx.compose.runtime.CompositionLocalProvider(
                    dev.errnolink.tsuzuki.ui.reader.LocalReaderMorphSources provides morphSources,
                ) {
                    dev.errnolink.tsuzuki.ui.reader.ReaderChromeTheme(canvasDark = darkCanvas || composeReaderHost != null) {
                        AppBars(state = state, glass = glass, chromeReady = !coldOpen)
                        dev.errnolink.tsuzuki.ui.reader.ReaderNotice(
                            notice = notice,
                            glass = glass,
                            onConsumed = { readerNotices.value = null },
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility)
                                .padding(top = 8.dp + 52.dp + 10.dp),
                        )

                        var chapters by remember {
                            mutableStateOf<kotlinx.collections.immutable.ImmutableList<eu.kanade.tachiyomi.ui.reader.chapter.ReaderChapterItem>>(
                                kotlinx.collections.immutable.persistentListOf(),
                            )
                        }
                        val chaptersOpen = state.dialog is ReaderViewModel.Dialog.ChapterList
                        remember(state.dialog) {
                            if (chaptersOpen) chapters = viewModel.getChapters().toImmutableList()
                        }
                        // Tsuzuki: a stage puts its chapter list together while the controls rest, and drops it with them.
                        val readerStage = composeReaderHost?.stage
                        if (readerStage != null) {
                            val resting = rememberStageAtRest(readerStage) && state.dialog == null && morphSources.cards.card == null
                            LaunchedEffect(resting, state.menuVisible, state.manga, currentChapter?.chapter?.id) {
                                if (resting) {
                                    chapters = withContext(Dispatchers.Default) { viewModel.getChapters().toImmutableList() }
                                } else if (!state.menuVisible && state.dialog == null) {
                                    chapters = kotlinx.collections.immutable.persistentListOf()
                                }
                            }
                        }
                        dev.errnolink.tsuzuki.ui.reader.ChapterListDialog(
                            visible = chaptersOpen,
                            onDismissRequest = onDismissRequest,
                            chapters = chapters,
                            onClickChapter = {
                                viewModel.loadNewChapterFromDialog(it)
                                onDismissRequest()
                            },
                            onBookmark = { chapter ->
                                viewModel.toggleBookmark(chapter.id, !chapter.bookmark)
                                chapters = chapters.map {
                                    if (it.chapter.id == chapter.id) {
                                        it.copy(chapter = chapter.copy(bookmark = !chapter.bookmark))
                                    } else {
                                        it
                                    }
                                }.toImmutableList()
                            },
                            onDownloadAction = { chapter, action ->
                                viewModel.handleDownloadAction(chapter, action)
                            },
                        )

                        dev.errnolink.tsuzuki.ui.reader.ReaderSettingsDialog(
                            visible = state.dialog is ReaderViewModel.Dialog.Settings,
                            onDismissRequest = onDismissRequest,
                            onShowMenus = { setMenuVisibility(true) },
                            screenModel = settingsScreenModel,
                        )
                    }
                }
            }
            when (state.dialog) {
                is ReaderViewModel.Dialog.Loading -> {
                    // Cold open renders the ReaderLoadingSurface instead; the dialog only
                    // covers adjacent-chapter loads while pages are already on screen.
                    if (!coldOpen) {
                        BackHandler { onDismissRequest() }
                        Box(
                            Modifier.fillMaxSize(),
                            contentAlignment = Alignment.TopCenter,
                        ) {
                            GlassSurface(
                                null,
                                Modifier
                                    .statusBarsPadding()
                                    .padding(top = 16.dp)
                                    .alpha(
                                        animateFloatAsState(
                                            targetValue = 1f,
                                            animationSpec = tween(160),
                                            label = "Loading HUD fade in",
                                        ).value,
                                    ),
                                shape = RoundedCornerShape(50),
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    ProgressRing(0f, stringResource(MR.strings.loading), Modifier.size(18.dp))
                                    TsuzukiText(
                                        stringResource(MR.strings.loading),
                                        style = TsuzukiTheme.typography.footnote,
                                        color = TsuzukiTheme.colors.text,
                                    )
                                }
                            }
                        }
                    }
                }

                is ReaderViewModel.Dialog.Settings -> Unit

                is ReaderViewModel.Dialog.ReadingModeSelect -> {
                    ReadingModeSelectDialog(
                        onDismissRequest = onDismissRequest,
                        screenModel = settingsScreenModel,
                    )
                }

                is ReaderViewModel.Dialog.OrientationModeSelect -> {
                    OrientationSelectDialog(
                        onDismissRequest = onDismissRequest,
                        screenModel = settingsScreenModel,
                        onChange = { stringRes ->
                            showReaderNotice(stringRes)
                        },
                    )
                }

                is ReaderViewModel.Dialog.PageActions -> {
                    ReaderPageActionsDialog(
                        onDismissRequest = onDismissRequest,
                        onSetAsCover = viewModel::setAsCover,
                        onShare = viewModel::shareImage,
                        // SY -->
                        onSave = { extra ->
                            viewModel.saveImage(extra)
                        },
                        onShareCombined = viewModel::shareImages,
                        onSaveCombined = {
                            viewModel.saveImages()
                        },
                        hasExtraPage = (state.dialog as? ReaderViewModel.Dialog.PageActions)?.extraPage != null,
                    )
                }

                is ReaderViewModel.Dialog.ChapterList -> Unit

                ReaderViewModel.Dialog.AutoScrollHelp -> DetailDialog(
                    title = stringResource(SYMR.strings.eh_autoscroll_help),
                    onDismissRequest = onDismissRequest,
                    confirmLabel = stringResource(MR.strings.action_ok),
                    onConfirm = onDismissRequest,
                ) {
                    TsuzukiText(stringResource(SYMR.strings.eh_autoscroll_help_message), style = TsuzukiTheme.typography.callout, color = TsuzukiTheme.colors.secondary)
                }

                ReaderViewModel.Dialog.BoostPageHelp -> DetailDialog(
                    title = stringResource(SYMR.strings.eh_boost_page_help),
                    onDismissRequest = onDismissRequest,
                    confirmLabel = stringResource(MR.strings.action_ok),
                    onConfirm = onDismissRequest,
                ) {
                    TsuzukiText(stringResource(SYMR.strings.eh_boost_page_help_message), style = TsuzukiTheme.typography.callout, color = TsuzukiTheme.colors.secondary)
                }

                ReaderViewModel.Dialog.RetryAllHelp -> DetailDialog(
                    title = stringResource(SYMR.strings.eh_retry_all_help),
                    onDismissRequest = onDismissRequest,
                    confirmLabel = stringResource(MR.strings.action_ok),
                    onConfirm = onDismissRequest,
                ) {
                    TsuzukiText(stringResource(SYMR.strings.eh_retry_all_help_message), style = TsuzukiTheme.typography.callout, color = TsuzukiTheme.colors.secondary)
                }
                // SY <--
                null -> {}
            }
            }
        }
    }

    /**
     * Called when the activity is destroyed. Cleans up the viewer, configuration and any view.
     */
    override fun onDestroy() {
        super.onDestroy()
        composeReaderHost?.destroy()
        composeReaderHost = null
        config = null
        readerNotices.value = null
    }

    override fun onPause() {
        if (!isFinishing && readerStage?.isExiting != true) {
            lifecycleScope.launchNonCancellable {
                viewModel.flushReaderState(dev.errnolink.tsuzuki.reader.ReaderSyncEvent.Pause)
            }
        }


        super.onPause()
    }

    /**
     * Set menu visibility again on activity resume to apply immersive mode again if needed.
     * Helps with rotations.
     */
    override fun onResume() {
        super.onResume()
        viewModel.restartReadTimer()


        setMenuVisibility(viewModel.state.value.menuVisible)
    }

    /**
     * Called when the window focus changes. It sets the menu visibility to the last known state
     * to apply immersive mode again if needed.
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            setMenuVisibility(viewModel.state.value.menuVisible)
        }
    }

    override fun onProvideAssistContent(outContent: AssistContent) {
        super.onProvideAssistContent(outContent)
        assistUrl?.let { outContent.webUri = it.toUri() }
    }

    /**
     * Called when the user clicks the back key or the button on the toolbar. The call is
     * delegated to the presenter.
     */
    override fun finish() {
        val stage = readerStage
        if (stage?.isExiting == true) return
        if (stage != null && stage.canExit() && !isFinishing) {
            viewModel.onActivityFinish()
            stage.exit {
                readerStage = null
                super.finish()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
                } else {
                    @Suppress("DEPRECATION")
                    overridePendingTransition(0, 0)
                }
            }
            return
        }
        viewModel.onActivityFinish()
        super.finish()
        val reduced = animationsReduced()
        val enter = if (reduced) 0 else R.anim.reader_close_enter
        val exit = if (reduced) 0 else R.anim.reader_close_exit
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, enter, exit)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(enter, exit)
        }
    }

    private fun canInterceptReaderKeys(): Boolean {
        val state = viewModel.state.value
        return dev.errnolink.tsuzuki.reader.engine.viewer.ReaderKeyNavigation.shouldInterceptNavigationKey(
            menuVisible = state.menuVisible,
            dialogOpen = state.dialog != null,
            overlayOpen = menuLayerOpen,
            ehUtilsVisible = state.ehUtilsVisible,
            initialErrorVisible = state.initialLoadError != null,
        )
    }

    /** While controls are open the keys belong to them, and a page that has the focus would scroll behind them. */
    private fun keepFocusOffPages(off: Boolean) {
        val pages = binding.readerContainer
        val wanted = if (off) ViewGroup.FOCUS_BLOCK_DESCENDANTS else ViewGroup.FOCUS_BEFORE_DESCENDANTS
        if (pages.descendantFocusability == wanted) return
        pages.descendantFocusability = wanted
        if (off) pages.findFocus()?.clearFocus()
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (!canInterceptReaderKeys()) return super.onKeyUp(keyCode, event)
        if (keyCode == KeyEvent.KEYCODE_N) {
            loadNextChapter()
            return true
        } else if (keyCode == KeyEvent.KEYCODE_P) {
            loadPreviousChapter()
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    /**
     * Dispatches a key event. If the viewer doesn't handle it, call the default implementation.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!canInterceptReaderKeys() && event.keyCode != KeyEvent.KEYCODE_MENU) {
            return super.dispatchKeyEvent(event)
        }
        val handled = composeReaderHost?.handleKeyEvent(event) ?: false
        return handled || super.dispatchKeyEvent(event)
    }

    /**
     * Dispatches a generic motion event. If the viewer doesn't handle it, call the default
     * implementation.
     */
    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        val handled = composeReaderHost?.handleGenericMotionEvent(event) ?: false
        return handled || super.dispatchGenericMotionEvent(event)
    }

    @Composable
    private fun ContentOverlay(state: ReaderViewModel.State) {
        val flashOnPageChange by readerPreferences.flashOnPageChange().collectAsState()

        val colorOverlayEnabled by readerPreferences.colorFilter().collectAsState()
        val colorOverlay by readerPreferences.colorFilterValue().collectAsState()
        val colorOverlayMode by readerPreferences.colorFilterMode().collectAsState()
        val colorOverlayBlendMode = remember(colorOverlayMode) {
            ReaderPreferences.ColorFilterMode.getOrNull(colorOverlayMode)?.second
        }

        ReaderContentOverlay(
            brightness = state.brightnessOverlayValue,
            color = colorOverlay.takeIf { colorOverlayEnabled },
            colorBlendMode = colorOverlayBlendMode,
        )

        if (flashOnPageChange) {
            DisplayRefreshHost(hostState = displayRefreshHost)
        }
    }

    @Composable
    fun AppBars(state: ReaderViewModel.State, glass: GlassContext, chromeReady: Boolean = true) {
        if (!ifSourcesLoaded()) {
            return
        }

        ReaderAppBars(
            state = dev.errnolink.tsuzuki.ui.reader.rememberReaderBarsState(
                reader = state,
                model = viewModel,
                host = composeReaderHost,
                visible = state.menuVisible && chromeReady,
            ),
            actions = barsActions,
            readerState = viewModel.state,
            glass = glass,
        )
    }

    /** Tsuzuki: what the reader's bars can ask for. */
    private val barsActions by lazy(LazyThreadSafetyMode.NONE) {
        dev.errnolink.tsuzuki.ui.reader.ReaderBarsActions(
            back = onBackPressedDispatcher::onBackPressed,
            previousChapter = ::loadPreviousChapter,
            nextChapter = ::loadNextChapter,
            goToPage = ::jumpToPageIndex,
            goToStripShare = { composeReaderHost?.moveToWebtoonFraction(it) },
            goToStripPlace = ::jumpToWebtoonPosition,
            openChapterList = viewModel::openChapterListDialog,
            openSettings = viewModel::openSettingsDialog,
            openReadingMode = viewModel::openReadingModeSelectDialog,
            openOrientation = viewModel::openOrientationModeSelectDialog,
            openInWebView = ::openChapterInWebView,
            openInBrowser = ::openChapterInBrowser,
            share = ::shareChapter,
            toggleCrop = {
                val enabled = viewModel.toggleCropBorders()
                showReaderNotice(if (enabled) MR.strings.on else MR.strings.off)
            },
            changePageLayout = {
                if (readerPreferences.pageLayout().get() == PagerConfig.PageLayout.AUTOMATIC) {
                    composeReaderHost?.toggleDoublePages()
                } else {
                    readerPreferences.pageLayout().set(1 - readerPreferences.pageLayout().get())
                }
            },
            shiftDoublePages = ::shiftDoublePages,
            saveCapture = { page, pngBytes -> viewModel.saveCapturedBitmap(page, pngBytes) },
            shareCapture = viewModel::shareCapturedBitmap,
            tools = dev.errnolink.tsuzuki.ui.reader.ReaderToolsActions(
                setVisible = viewModel::showEhUtils,
                setAutoScroll = viewModel::toggleAutoScroll,
                setInterval = viewModel::setAutoScrollFrequency,
                explainAutoScroll = viewModel::openAutoScrollHelpDialog,
                retryAll = ::exhRetryAll,
                explainRetryAll = viewModel::openRetryAllHelp,
                boostPage = ::exhBoostPage,
                explainBoostPage = viewModel::openBoostPageHelp,
            ),
        )
    }

    // KMK -->

    // EXH -->
    private fun enableExhAutoScroll() {
        lifecycleScope.launch {
            runAutoScroll(
                interval = readerPreferences.autoscrollInterval().changes(),
                enabled = viewModel.state.map { it.autoScroll }.distinctUntilChanged(),
                menuVisible = viewModel.state.map { it.menuVisible }.distinctUntilChanged(),
                lifecycle = lifecycle,
                onTick = { composeReaderHost?.autoscrollTick() },
            )
        }
    }

    private fun exhRetryAll() {
        var retried = 0

        viewModel.state.value.viewerChapters
            ?.currChapter
            ?.pages
            ?.forEachIndexed { _, page ->
                var shouldQueuePage = false
                if (page.status is Page.State.Error) {
                    shouldQueuePage = true
                } /*else if (page.status == Page.State.LoadPage ||
                                    page.status == Page.State.DownloadImage) {
                                // Do nothing
                            }*/

                if (shouldQueuePage) {
                    page.status = Page.State.Queue
                } else {
                    return@forEachIndexed
                }

                val loader = page.chapter.pageLoader
                if (page.index == exhCurrentpage()?.index && loader is HttpPageLoader) {
                    loader.boostPage(page)
                } else {
                    loader?.retryPage(page)
                }

                retried++
            }

        toast(pluralStringResource(SYMR.plurals.eh_retry_toast, retried, retried))
    }

    private fun exhBoostPage() {
        if (composeReaderHost == null) return
        val curPage = exhCurrentpage() ?: run {
            toast(SYMR.strings.eh_boost_page_invalid)
            return
        }

        if (curPage.status is Page.State.Error) {
            toast(SYMR.strings.eh_boost_page_errored)
        } else if (curPage.status == Page.State.LoadPage || curPage.status == Page.State.DownloadImage) {
            toast(SYMR.strings.eh_boost_page_downloading)
        } else if (curPage.status == Page.State.Ready) {
            toast(SYMR.strings.eh_boost_page_downloaded)
        } else {
            val loader = (viewModel.state.value.viewerChapters?.currChapter?.pageLoader as? HttpPageLoader)
            if (loader != null) {
                loader.boostPage(curPage)
                toast(SYMR.strings.eh_boost_boosted)
            } else {
                toast(SYMR.strings.eh_boost_invalid_loader)
            }
        }
    }

    private fun exhCurrentpage(): ReaderPage? = composeReaderHost?.lastSelectedKomikkuPage

    fun reloadChapters(doublePages: Boolean, force: Boolean = false) {
        composeReaderHost?.setDoublePages(doublePages)
    }

    private fun shiftDoublePages() {
        composeReaderHost?.shiftDoublePages()
    }
    // EXH <--

    /**
     * Sets the visibility of the menu according to [visible].
     */
    private fun setMenuVisibility(visible: Boolean) {
        viewModel.showMenus(visible)
        if (visible) {
            windowInsetsController.show(WindowInsetsCompat.Type.systemBars())
        } else if (readerPreferences.fullscreen().get()) {
            windowInsetsController.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    /** The series and the way of reading [composeReaderHost] was made for. */
    private var viewerFor: Pair<Long, Int>? = null

    private fun viewerWanted() = (viewModel.state.value.manga?.id ?: -1L) to viewModel.getMangaReadingMode()

    /** Whatever else changed about the series, its viewer stays: a new one lays out and loads every page again. */
    private fun followManga() {
        if (viewModel.state.value.manga == null) return
        if (composeReaderHost == null || viewerFor != viewerWanted()) updateViewer() else setOrientation(viewModel.getMangaOrientation())
    }

    /**
     * Called from the presenter when a manga is ready. Mounts the Compose reader as sole viewer.
     */
    private fun updateViewer() {
        val before = composeReaderHost
        val hadHost = before != null
        before?.destroy()
        binding.readerContainer.removeAllViews()
        viewerFor = viewerWanted()
        val host = dev.errnolink.tsuzuki.ui.reader.ComposeReaderHost(
            activity = this,
            showTapZonesOnStart = !hadHost && readerPreferences.showNavigationOverlayOnStart().get(),
            keptStage = before?.stage,
        )
        composeReaderHost = host
        if (window.sharedElementEnterTransition is MaterialContainerTransform) {
            // Wait until transition is complete to avoid crash on API 26
            window.sharedElementEnterTransition.doOnEnd {
                setOrientation(viewModel.getMangaOrientation())
            }
        } else {
            setOrientation(viewModel.getMangaOrientation())
        }
        updateViewerInset(readerPreferences.fullscreen().get(), readerPreferences.drawUnderCutout().get())
        binding.readerContainer.addView(host.view)
        val manga = viewModel.state.value.manga
        val defaultReaderType = manga?.defaultReaderType(
            manga.mangaType(sourceName = sourceManager.get(manga.source)?.name),
        )
        val modeKey = viewerWanted()
        // Tsuzuki: the reader names the mode when it changes, not on every opening.
        if (!hadHost) lastShownReadingMode = modeKey
        when (
            resolveReadingModeNotice(
                modeChanged = lastShownReadingMode != modeKey,
                autoWebtoon = readerPreferences.useAutoWebtoon().get() &&
                    (manga?.readingMode?.toInt() ?: ReadingMode.DEFAULT.flagValue) == ReadingMode.DEFAULT.flagValue &&
                    defaultReaderType != null &&
                    defaultReaderType == ReadingMode.WEBTOON.flagValue,
                showMode = readerPreferences.showReadingMode().get(),
            )
        ) {
            ReadingModeNotice.AutoWebtoon -> {
                lastShownReadingMode = modeKey
                showReaderNotice(SYMR.strings.eh_auto_webtoon_snack)
            }

            ReadingModeNotice.Mode -> {
                lastShownReadingMode = modeKey
                showReadingModeToast(modeKey.second)
            }

            ReadingModeNotice.None -> Unit
        }
        startPostponedEnterTransition()
    }

    private fun openMangaScreen() {
        viewModel.manga?.id?.let { id ->
            startActivity(
                Intent(this, MainActivity::class.java).apply {
                    action = Constants.SHORTCUT_MANGA
                    putExtra(Constants.MANGA_EXTRA, id)
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                },
            )
        }
    }

    private fun openChapterInWebView() {
        val manga = viewModel.manga ?: return
        val source = viewModel.getSource() ?: return
        assistUrl?.let {
            val intent = WebViewActivity.newIntent(this@ReaderActivity, it, source.id, manga.title)
            startActivity(intent)
        }
    }

    private fun openChapterInBrowser() {
        assistUrl?.let {
            openInBrowser(it.toUri(), forceDefaultBrowser = false)
        }
    }

    private fun shareChapter() {
        assistUrl?.let {
            val intent = it.toUri().toShareIntent(this, type = "text/plain")
            startActivity(intent)
        }
    }

    /** The in-app reader notice (reading mode, orientation, quick toggles): a pill under the top row (T5). */
    private fun showReaderNotice(stringRes: dev.icerock.moko.resources.StringResource) {
        readerNotices.value = dev.errnolink.tsuzuki.ui.reader.ReaderNotice(stringRes, ++noticeSeq)
    }

    private fun showReadingModeToast(mode: Int) {
        try {
            showReaderNotice(ReadingMode.fromPreference(mode).stringRes)
        } catch (_: ArrayIndexOutOfBoundsException) {
            logcat(LogPriority.ERROR) { "Unknown reading mode: $mode" }
        }
    }

    /**
     * Called from the presenter whenever a new [viewerChapters] have been set. It delegates the
     * method to the current viewer, but also set the subtitle on the toolbar, and
     * hides or disables the reader prev/next buttons if there's a prev or next chapter
     */
    @SuppressLint("RestrictedApi")
    private fun setChapters(viewerChapters: ViewerChapters) {
        val state = viewModel.state.value
        if (state.indexChapterToShift != null && state.indexPageToShift != null) {
            viewModel.setIndexChapterToShift(null)
            viewModel.setIndexPageToShift(null)
        }
        composeReaderHost?.setChapters(viewerChapters)

        lifecycleScope.launchIO {
            viewModel.getChapterUrl()?.let { url ->
                assistUrl = url
            }
        }

    }

    private fun loadInitialChapter(): Boolean {
        val manga = intent.extras?.getLong("manga", -1) ?: -1L
        val chapter = intent.extras?.getLong("chapter", -1) ?: -1L
        // SY -->
        val page = intent.extras?.getInt("page", -1).takeUnless { it == -1 }
        // SY <--
        if (manga == -1L || chapter == -1L) {
            return false
        }
        NotificationReceiver.dismissNotification(this, manga.hashCode(), Notifications.ID_NEW_CHAPTERS)

        lifecycleScope.launchNonCancellable {
            val initResult = viewModel.init(manga, chapter/* SY --> */, page/* SY <-- */)
            if (!initResult.getOrDefault(false)) {
                val exception = initResult.exceptionOrNull() ?: IllegalStateException("Unknown err")
                withUIContext {
                    setInitialChapterError(exception)
                }
            }
        }
        return true
    }

    /**
     * Called from the presenter if the initial load couldn't load the pages of the chapter. Keeps
     * the reader open on an in-reader error card with Retry and Open in WebView actions.
     */
    private fun setInitialChapterError(error: Throwable) {
        logcat(LogPriority.ERROR, error)
        viewModel.setInitialLoadError(error)
    }

    /**
     * Called from the presenter whenever it's loading the next or previous chapter. It shows or
     * dismisses a non-cancellable dialog to prevent user interaction according to the value of
     * [show]. This is only used when the next/previous buttons on the toolbar are clicked; the
     * other cases are handled with chapter transitions on the viewers and chapter preloading.
     */
    private fun setProgressDialog(show: Boolean) {
        if (show) {
            viewModel.showLoadingDialog()
        } else if (viewModel.state.value.dialog is ReaderViewModel.Dialog.Loading) {
            // Only its own: a turned screen reports "not loading" first, and must not close an open sheet.
            viewModel.closeDialog()
        }
    }

    /**
     * Moves the viewer to the given page [index]. It does nothing if the viewer is null or the
     * page is not found.
     */
    private fun moveToPageIndex(index: Int) {
        composeReaderHost?.moveToPageIndex(index)
    }

    /** Jumps the viewer to the given page [index] (scrubber, go-to page, overview). */
    private fun jumpToPageIndex(index: Int) {
        composeReaderHost?.jumpToPageIndex(index)
    }

    /** Seeks the Webtoon viewer continuously to a sub-page offset from the side minimap. */
    private fun jumpToWebtoonPosition(pageIndex: Int, inPageFraction: Float) {
        composeReaderHost?.jumpToWebtoonPosition(pageIndex, inPageFraction)
    }

    /**
     * Tells the presenter to load the next chapter and mark it as active. The progress dialog
     * should be automatically shown. Also used by the Compose reader host.
     */
    fun loadNextChapter() =
        loadNextChapter(dev.errnolink.tsuzuki.reader.engine.model.ChapterNavTarget.Resume)

    fun loadNextChapter(navTarget: dev.errnolink.tsuzuki.reader.engine.model.ChapterNavTarget) {
        lifecycleScope.launch {
            if (viewModel.loadNextChapter(navTarget)) {
                val targetIndex = viewModel.state.value.currentChapter?.requestedPage ?: 0
                moveToPageIndex(targetIndex)
            }
        }
    }

    /**
     * Tells the presenter to load the previous chapter and mark it as active. The progress dialog
     * should be automatically shown. Also used by the Compose reader host.
     */
    fun loadPreviousChapter() =
        loadPreviousChapter(dev.errnolink.tsuzuki.reader.engine.model.ChapterNavTarget.Resume)

    fun loadPreviousChapter(navTarget: dev.errnolink.tsuzuki.reader.engine.model.ChapterNavTarget) {
        lifecycleScope.launch {
            if (viewModel.loadPreviousChapter(navTarget)) {
                val targetIndex = viewModel.state.value.currentChapter?.requestedPage ?: 0
                moveToPageIndex(targetIndex)
            }
        }
    }

    /**
     * Called from the viewer whenever a [page] is marked as active. It updates the values of the
     * bottom menu and delegates the change to the presenter.
     */
    fun onPageSelected(page: ReaderPage, hasExtraPage: Boolean = false) {
        // SY -->
        val currentPageText = if (hasExtraPage) {
            val invertDoublePage = readerPreferences.invertDoublePages().get()
            if ((resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_LTR) xor
                invertDoublePage
            ) {
                "${page.number}-${page.number + 1}"
            } else {
                "${page.number + 1}-${page.number}"
            }
        } else {
            "${page.number}"
        }
        // SY <--
        viewModel.onPageSelected(page, /* SY --> */ currentPageText, hasExtraPage /* SY <-- */)
    }

    /**
     * Called from the viewer whenever a [page] is long clicked. A bottom sheet with a list of
     * actions to perform is shown.
     */
    fun onPageLongTap(page: ReaderPage, /* SY --> */ extraPage: ReaderPage? = null /* SY <-- */) {
        viewModel.openPageDialog(page, /* SY --> */ extraPage /* SY <-- */)
    }

    /**
     * Called from the viewer when the given [chapter] should be preloaded. It should be called when
     * the viewer is reaching the beginning or end of a chapter or the transition page is active.
     */
    fun requestPreloadChapter(chapter: ReaderChapter) {
        lifecycleScope.launchIO { viewModel.preload(chapter) }
    }

    /**
     * Called from the viewer to toggle the visibility of the menu. It's implemented on the
     * viewer because each one implements its own touch and key events.
     */
    fun toggleMenu() {
        setMenuVisibility(!viewModel.state.value.menuVisible)
    }

    /**
     * Called from the viewer to show the menu.
     */
    fun showMenu() {
        if (!viewModel.state.value.menuVisible) {
            setMenuVisibility(true)
        }
    }

    /**
     * Called from the viewer to hide the menu.
     */
    fun hideMenu() {
        if (viewModel.state.value.menuVisible) {
            setMenuVisibility(false)
        }
    }

    /**
     * Called from the presenter when a page is ready to be shared. It shows Android's default
     * sharing tool.
     */
    fun onShareImageResult(uri: Uri, page: ReaderPage /* SY --> */, secondPage: ReaderPage? = null /* SY <-- */) {
        val manga = viewModel.manga ?: return
        val chapter = page.chapter.chapter

        val intent = uri.toShareIntent(
            context = applicationContext,
            message = // SY -->
            if (secondPage != null) {
                stringResource(
                    SYMR.strings.share_pages_info,
                    manga.title,
                    chapter.name,
                    if (resources.configuration.layoutDirection ==
                        View.LAYOUT_DIRECTION_LTR
                    ) {
                        "${page.number}-${page.number + 1}"
                    } else {
                        "${page.number + 1}-${page.number}"
                    },
                )
            } else {
                // SY <--
                stringResource(MR.strings.share_page_info, manga.title, chapter.name, page.number)
            },
        )
        startActivity(intent)
    }

    private fun onCopyImageResult(uri: Uri) {
        val clipboardManager = applicationContext.getSystemService<ClipboardManager>() ?: return
        val clipData = ClipData.newUri(applicationContext.contentResolver, "", uri)
        clipboardManager.setPrimaryClip(clipData)
    }

    /**
     * Called from the presenter when a page is saved or fails. It shows a message or logs the
     * event depending on the [result].
     */
    private fun onSaveImageResult(result: ReaderViewModel.SaveImageResult) {
        when (result) {
            is ReaderViewModel.SaveImageResult.Success -> {
                toast(MR.strings.picture_saved)
            }
            is ReaderViewModel.SaveImageResult.Error -> {
                logcat(LogPriority.ERROR, result.error)
            }
        }
    }

    /**
     * Called from the presenter when a page is set as cover or fails. It shows a different message
     * depending on the [result].
     */
    private fun onSetAsCoverResult(result: ReaderViewModel.SetAsCoverResult) {
        toast(
            when (result) {
                Success -> MR.strings.cover_updated
                AddToLibraryFirst -> MR.strings.notification_first_add_to_library
                Error -> MR.strings.notification_cover_update_failed
            },
        )
    }

    /**
     * Forces the user preferred [orientation] on the activity.
     */
    private fun setOrientation(orientation: Int) {
        val newOrientation = ReaderOrientation.fromPreference(orientation)
        if (newOrientation.flag != requestedOrientation) {
            requestedOrientation = newOrientation.flag
        }
    }

    /**
     * Updates viewer inset depending on fullscreen reader preferences.
     */
    private fun updateViewerInset(fullscreen: Boolean, drawUnderCutout: Boolean) {
        if (!::binding.isInitialized) return
        val view = binding.readerContainer

        view.applyInsetsPadding(ViewCompat.getRootWindowInsets(view), fullscreen, drawUnderCutout)
        ViewCompat.setOnApplyWindowInsetsListener(view) { view, windowInsets ->
            view.applyInsetsPadding(windowInsets, fullscreen, drawUnderCutout)
            windowInsets
        }
    }

    private fun View.applyInsetsPadding(
        windowInsets: WindowInsetsCompat?,
        fullscreen: Boolean,
        drawUnderCutout: Boolean,
    ) {
        val insets = when {
            !fullscreen -> windowInsets?.getInsets(WindowInsetsCompat.Type.systemBars())
            !drawUnderCutout -> windowInsets?.getInsets(WindowInsetsCompat.Type.displayCutout())
            else -> null
        }
            ?: Insets.NONE

        setPadding(insets.left, insets.top, insets.right, insets.bottom)
    }

    /**
     * Class that handles the user preferences of the reader.
     */
    private inner class ReaderConfig {

        /*
         * Initializes the reader subscriptions.
         */
        init {
            readerPreferences.readerTheme().changes()
                .onEach { theme ->
                    binding.readerContainer.setBackgroundColor(readerCanvasArgb(theme, baseContext.isNightMode()))
                }
                .launchIn(lifecycleScope)

            preferences.displayProfile().changes()
                .onEach { setDisplayProfile(it) }
                .launchIn(lifecycleScope)

            readerPreferences.keepScreenOn().changes()
                .onEach(::setKeepScreenOn)
                .launchIn(lifecycleScope)

            lifecycleScope.launch {
                followCustomBrightness(
                    enabled = readerPreferences.customBrightness().changes(),
                    value = readerPreferences.customBrightnessValue().changes(),
                    lifecycle = lifecycle,
                    onValue = ::setCustomBrightnessValue,
                )
            }

            combine(
                readerPreferences.fullscreen().changes(),
                readerPreferences.drawUnderCutout().changes(),
            ) { fullscreen, drawUnderCutout -> fullscreen to drawUnderCutout }
                .onEach { (fullscreen, drawUnderCutout) ->
                    updateViewerInset(fullscreen, drawUnderCutout)
                }
                .launchIn(lifecycleScope)

            // SY -->
            readerPreferences.pageLayout().changes()
                .drop(1)
                .onEach {
                    viewModel.setDoublePages(viewModel.state.value.doublePages)
                }
                .launchIn(lifecycleScope)

            readerPreferences.dualPageSplitPaged().changes()
                .drop(1)
                .onEach {
                    if (composeReaderHost == null) return@onEach
                    reloadChapters(
                        !it &&
                            when (readerPreferences.pageLayout().get()) {
                                PagerConfig.PageLayout.DOUBLE_PAGES -> true
                                PagerConfig.PageLayout.AUTOMATIC ->
                                    resources.configuration.orientation ==
                                        Configuration.ORIENTATION_LANDSCAPE
                                else -> false
                            },
                        true,
                    )
                }
                .launchIn(lifecycleScope)
            // SY <--
        }

        /**
         * Sets the display profile to [path].
         */
        private fun setDisplayProfile(path: String) {
            val file = UniFile.fromUri(baseContext, path.toUri())
            if (file != null && file.exists()) {
                val inputStream = file.openInputStream()
                val outputStream = ByteArrayOutputStream()
                inputStream.use { input ->
                    outputStream.use { output ->
                        input.copyTo(output)
                    }
                }
                val data = outputStream.toByteArray()
                TachiyomiImageDecoder.displayProfile = data
            }
        }

        /**
         * Sets the keep screen on mode according to [enabled].
         */
        private fun setKeepScreenOn(enabled: Boolean) {
            if (enabled) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }

        /**
         * Sets the brightness of the screen. Range is [-75, 100].
         * From -75 to -1 a semi-transparent black view is overlaid with the minimum brightness.
         * From 1 to 100 it sets that value as brightness.
         * 0 sets system brightness and hides the overlay.
         */
        private fun setCustomBrightnessValue(value: Int) {
            // Calculate and set reader brightness.
            val readerBrightness = when {
                value > 0 -> {
                    value / 100f
                }
                value < 0 -> {
                    0.01f
                }
                else -> WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }
            window.attributes = window.attributes.apply { screenBrightness = readerBrightness }

            viewModel.setBrightnessOverlayValue(value)
        }
    }

}
