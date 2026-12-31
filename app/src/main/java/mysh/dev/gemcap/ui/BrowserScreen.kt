package mysh.dev.gemcap.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import mysh.dev.gemcap.BuildConfig
import mysh.dev.gemcap.data.FontSize
import mysh.dev.gemcap.data.SearchEngine
import mysh.dev.gemcap.data.ThemeMode
import mysh.dev.gemcap.domain.GeminiContent
import mysh.dev.gemcap.R
import mysh.dev.gemcap.domain.GeminiError
import mysh.dev.gemcap.ui.callbacks.BrowserCallbacks
import mysh.dev.gemcap.ui.callbacks.BrowserCallbacksImpl
import mysh.dev.gemcap.ui.console.ConsolePanel
import mysh.dev.gemcap.ui.components.CertificateWarningPage
import mysh.dev.gemcap.ui.components.ControlBar
import mysh.dev.gemcap.ui.components.DialogOrchestrator
import mysh.dev.gemcap.ui.components.TopTabStrip
import mysh.dev.gemcap.ui.components.cards.CHROME_PREVIEW_CROP_CONTROL_BAR_DP
import mysh.dev.gemcap.ui.components.cards.CHROME_PREVIEW_CROP_TAB_STRIP_DP
import androidx.media3.common.Player
import mysh.dev.gemcap.media.GemcapPlayerManager
import mysh.dev.gemcap.ui.content.ContentActions
import mysh.dev.gemcap.ui.content.ContentItem
import mysh.dev.gemcap.ui.content.FullscreenVideoDialog
import mysh.dev.gemcap.ui.content.rememberCachedTextStyles
import mysh.dev.gemcap.ui.model.ContentUiState
import mysh.dev.gemcap.ui.model.AddressBarState
import mysh.dev.gemcap.ui.model.ToolbarState
import mysh.dev.gemcap.ui.model.DialogsUiState
import mysh.dev.gemcap.domain.GeminiConstants.GEMTEXT_URL
import mysh.dev.gemcap.domain.GeminiConstants.HOME_URL
import mysh.dev.gemcap.ui.model.SearchState
import mysh.dev.gemcap.ui.model.TabState
import mysh.dev.gemcap.ui.model.TabsUiState
import mysh.dev.gemcap.ui.theme.rememberTabChrome
import mysh.dev.gemcap.util.ScreenshotUtils

private const val TAG = "Recomposition"
private val MAX_CONTENT_WIDTH = 680.dp

// Unified expanded-width threshold (600dp): the single boundary used by
// BrowserScreen (compact toolbar/chrome), TabSwitcherScreen (tablet grid)
// and any other width-expanded decision in these files, so they cannot
// disagree at exactly 600dp.
internal val EXPANDED_WIDTH = 600.dp

internal fun isExpandedWidth(maxWidth: Dp): Boolean = maxWidth >= EXPANDED_WIDTH

// Compact-height threshold: below this available height a landscape phone
// must not get tablet chrome (tab strip) just because its width is expanded.
internal val COMPACT_HEIGHT = 500.dp

internal fun isCompactHeight(height: Dp): Boolean = height < COMPACT_HEIGHT

private inline fun logRecomposition(message: () -> String) {
    if (BuildConfig.DEBUG) {
        Log.d(TAG, message())
    }
}

@Composable
fun BrowserScreen(
    modifier: Modifier = Modifier,
    viewModel: BrowserViewModel = viewModel(),
    onThemeModeChanged: (ThemeMode) -> Unit = {},
    onFontSizeChanged: (FontSize) -> Unit = {}
) {
    logRecomposition { ">>> BrowserScreen (root)" }

    // Switcher visibility is ViewModel-owned PanelState (see
    // BrowserViewModel.showTabSwitcher): retained across rotation, reset
    // on process death — unlike rememberSaveable it cannot reopen over
    // blank previews of freshly restored tabs.
    val view = LocalView.current
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current

    val callbacks = remember(viewModel, onThemeModeChanged, onFontSizeChanged, view, density) {
        BrowserCallbacksImpl(
            viewModel = viewModel,
            onThemeModeChanged = onThemeModeChanged,
            onFontSizeChanged = onFontSizeChanged,
            view = view,
            density = density
        )
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(viewModel, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                viewModel.persistTabSession()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val context = LocalContext.current
        val permissionLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { /* best-effort — playback works without notification */ }

        LaunchedEffect(viewModel.playerManager.player) {
            if (viewModel.playerManager.player != null &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED
            ) {
                permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    val tabsState by remember {
        derivedStateOf {
            TabsUiState(
                tabs = viewModel.tabs.toImmutableList(),
                activeTabId = viewModel.activeTabId,
                activeTab = viewModel.activeTab
            )
        }
    }

    val windowInfo = LocalWindowInfo.current
    val isCompactMode = !isExpandedWidth(with(density) { windowInfo.containerSize.width.toDp() })
    val heightIsCompact = isCompactHeight(with(density) { windowInfo.containerSize.height.toDp() })

    val addressBarState by remember {
        derivedStateOf {
            val tab = viewModel.activeTab
            AddressBarState(
                tabId = tab?.id,
                navigationGeneration = viewModel.addressNavigationGeneration,
                url = tab?.url ?: "",
                hasSecureConnection = tab?.currentServerCertInfo?.isTrusted == true,
                hasCertificateException = tab?.currentServerCertInfo?.isTrusted == false,
                autocomplete = viewModel.autocompleteState
            )
        }
    }

    val toolbarState by remember(isCompactMode) {
        derivedStateOf {
            val tab = viewModel.activeTab
            ToolbarState(
                canGoBack = tab?.canGoBack() ?: false,
                canGoForward = tab?.canGoForward() ?: false,
                tabCount = viewModel.tabs.size,
                isCompactMode = isCompactMode,
                isBookmarked = viewModel.isCurrentPageBookmarked,
                showMenu = viewModel.panelState.showMenu,
                searchActive = viewModel.searchState.isActive,
                searchQuery = viewModel.searchState.query,
                hasActiveIdentity = viewModel.hasActiveIdentityForCurrentUrl,
                searchResultCount = viewModel.searchState.results.size,
                searchCurrentIndex = viewModel.searchState.currentResultIndex
            )
        }
    }

    val dialogsState by remember {
        derivedStateOf {
            DialogsUiState(
                dialogState = viewModel.dialogState,
                panelState = viewModel.panelState,
                settingsState = viewModel.settingsState,
                certificateState = viewModel.certificateState,
                bookmarks = viewModel.bookmarks,
                history = viewModel.history,
                currentHost = viewModel.getCurrentHost(),
                currentPath = viewModel.getCurrentPath()
            )
        }
    }

    val contentState by remember {
        derivedStateOf {
            ContentUiState(
                activeTab = viewModel.activeTab,
                searchState = viewModel.searchState
            )
        }
    }

    val snackbarHostState = viewModel.snackbarHostState

    // Capture the still-displayed active tab into its preview (same
    // drawToBitmap mechanism as the switcher-open capture). Must run
    // BEFORE any switch-away state change, while the outgoing tab is the
    // last laid-out frame — capturing at content-list dispose would draw
    // the incoming tab/blank frame. A failed capture keeps any existing
    // preview instead of clearing it.
    // ScreenshotUtils drawToBitmaps the full edge-to-edge window and
    // crops topCropDp from its top. Crop exactly the chrome above the
    // content instead of its fixed 110dp default: safeDrawing top
    // inset + 56dp ControlBar (+ 48dp TopTabStrip when not compact).
    // Compact chrome is only ~inset+56dp, so 110dp ate past the 16dp
    // content padding and clipped the heading; wide chrome is
    // ~inset+104dp, so 110dp left a toolbar sliver. The tab-strip part is
    // also omitted at compact height, matching BrowserControlBar hiding the
    // strip there. Computed here in
    // composition (safeDrawing is a @Composable read); the capture
    // lambda below only uses the resulting plain Int.
    val previewTopCropDp = kotlin.math.ceil(
        WindowInsets.safeDrawing.getTop(density) / density.density
    ).toInt() + CHROME_PREVIEW_CROP_CONTROL_BAR_DP +
        if (isCompactMode || heightIsCompact) 0 else CHROME_PREVIEW_CROP_TAB_STRIP_DP

    val captureActiveTabPreview: () -> Unit = {
        val topCropDp = previewTopCropDp
        val bitmap = ScreenshotUtils.captureAndCropScreenshot(view, density, topCropDp)
        if (bitmap != null) {
            viewModel.activeTab?.previewBitmap = bitmap
        }
    }

    BrowserScaffold(
        modifier = modifier,
        tabsState = tabsState,
        addressBarState = addressBarState,
        toolbarState = toolbarState,
        dialogsState = dialogsState,
        contentState = contentState,
        showTabSwitcher = viewModel.panelState.showTabSwitcher,
        onCaptureActiveTabPreview = captureActiveTabPreview,
        onShowTabSwitcher = {
            captureActiveTabPreview()
            // Hide the IME (e.g. floating suggestion pill) so it does not
            // leak over the switcher grid; clearing focus hides it.
            focusManager.clearFocus()
            viewModel.showTabSwitcher()
        },
        onDismissTabSwitcher = { viewModel.dismissTabSwitcher() },
        snackbarHostState = snackbarHostState,
        callbacks = callbacks,
        playerManager = viewModel.playerManager,
        fullscreenVideoPlayer = viewModel.fullscreenVideoPlayer,
        onEnterFullscreenVideo = viewModel::enterFullscreenVideo,
        onExitFullscreenVideo = viewModel::exitFullscreenVideo,
        consolePanel = { ConsoleContent(viewModel, callbacks) }
    )
}

@Composable
private fun BrowserScaffold(
    modifier: Modifier,
    tabsState: TabsUiState,
    addressBarState: AddressBarState,
    toolbarState: ToolbarState,
    dialogsState: DialogsUiState,
    contentState: ContentUiState,
    showTabSwitcher: Boolean,
    onShowTabSwitcher: () -> Unit,
    onDismissTabSwitcher: () -> Unit,
    onCaptureActiveTabPreview: () -> Unit,
    snackbarHostState: SnackbarHostState,
    callbacks: BrowserCallbacks,
    playerManager: GemcapPlayerManager,
    // Fullscreen-video open state is ViewModel-held (see BrowserViewModel)
    // so the dialog survives rotation/activity recreation; the only
    // trigger remains EmbeddedMediaContent's onFullscreen callback.
    fullscreenVideoPlayer: Player?,
    onEnterFullscreenVideo: (Player) -> Unit,
    onExitFullscreenVideo: () -> Unit,
    consolePanel: @Composable () -> Unit
) {
    logRecomposition { ">>> BrowserScaffold" }

    // "Edit address" requests from the error page: incrementing focuses the
    // address bar with its current text selected (see AddressBar, which
    // consumes each value exactly once). Saveable so the counter survives
    // recreation in lockstep with AddressBar's saveable last-handled marker:
    // a restored stale value compares equal there and does not refire, while
    // an increment that landed just before recreation is not lost.
    var addressFocusRequest by rememberSaveable { mutableIntStateOf(0) }
    val activeTab = contentState.activeTab
    val panelState = dialogsState.panelState
    val homePageUrl = normalizeHomeUrl(
        rawUrl = dialogsState.settingsState.homePage,
        searchEngine = dialogsState.settingsState.searchEngine
    )
    val canGoBack = activeTab?.canGoBack() == true
    val isAtHome = activeTab?.url == homePageUrl
    val shouldGoHome = activeTab != null && !canGoBack && !isAtHome

    // Back precedence (last composed enabled handler wins): Dialog windows
    // first, then later-composed surfaces (tab switcher, panel screens,
    // prompt sheet), then AddressBar's focused-edit handler, then this
    // root history/search handler. The console handler composed directly
    // below this one therefore wins over it while the console is open;
    // this handler is additionally disabled while the console is up so
    // history back can never fire underneath the console panel (the
    // load-bearing gate — the dedicated handler is the second layer).
    // Another agent's ConsoleSheet may also register a handler even later;
    // either way it closes the console, never history.
    PredictiveBackHandler(
        enabled = (toolbarState.searchActive || canGoBack || shouldGoHome) &&
                !showTabSwitcher &&
                !panelState.showBookmarks &&
                !panelState.showHistory &&
                !panelState.showSettings &&
                !panelState.showConsole
    ) { progress ->
        try {
            // No visual response during gesture progress; collecting the
            // flow registers this as a predictive-back handled gesture so
            // the system does not play the "app closing" animation.
            progress.collect { }
            // Gesture completed: same action the old BackHandler ran.
            // Re-check the panel/console gates at completion time (a
            // gesture can start in the same frame a panel opens) so the
            // history action can never land underneath an open surface.
            if (showTabSwitcher || panelState.showBookmarks || panelState.showHistory ||
                panelState.showSettings || panelState.showConsole
            ) {
                return@PredictiveBackHandler
            }
            when {
                toolbarState.searchActive -> callbacks.onToggleSearch()
                canGoBack -> callbacks.onBack()
                shouldGoHome -> callbacks.onHome()
            }
        } catch (e: CancellationException) {
            // Gesture cancelled: no action, just propagate cancellation.
            throw e
        }
    }

    BackHandler(enabled = panelState.showConsole) {
        callbacks.onDismissConsole()
    }

    // Single outermost Box: Scaffold first, then the tab switcher and the
    // DialogOrchestrator full-screen panels, and the SnackbarHost LAST so
    // snackbars draw above those panels instead of expiring unseen beneath
    // them (true Dialog windows still own their windows above everything).
    Box(modifier = modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            contentWindowInsets = WindowInsets.safeDrawing.only(
                WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom
            ),
            topBar = {
                BrowserControlBar(
                    tabsState = tabsState,
                    addressBarState = addressBarState,
                    toolbarState = toolbarState,
                    onShowTabSwitcher = onShowTabSwitcher,
                    callbacks = callbacks,
                    addressFocusRequest = addressFocusRequest,
                    onCaptureActiveTabPreview = onCaptureActiveTabPreview
                )
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
            ) {
                BrowserContent(
                    activeTab = activeTab,
                    searchState = contentState.searchState,
                    callbacks = callbacks,
                    playerManager = playerManager,
                    onFullscreen = onEnterFullscreenVideo,
                    onEditAddress = { addressFocusRequest++ },
                    onCaptureActiveTabPreview = onCaptureActiveTabPreview,
                    modifier = Modifier.weight(1f)
                )
                if (panelState.showConsole) {
                    consolePanel()
                }
            }
        }

        if (showTabSwitcher) {
            TabSwitcherOverlay(
                tabs = tabsState.tabs,
                activeTabId = tabsState.activeTabId,
                onDismiss = onDismissTabSwitcher,
                callbacks = callbacks
            )
        }

        DialogOrchestrator(
            dialogState = dialogsState.dialogState,
            panelState = panelState,
            settingsState = dialogsState.settingsState,
            certificateState = dialogsState.certificateState,
            bookmarks = dialogsState.bookmarks,
            history = dialogsState.history,
            currentHost = dialogsState.currentHost,
            currentPath = dialogsState.currentPath,
            currentPageUrl = activeTab?.url ?: "",
            callbacks = callbacks
        )

        fullscreenVideoPlayer?.let { player ->
            FullscreenVideoDialog(
                player = player,
                onDismiss = onExitFullscreenVideo
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(
                        WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal
                    )
                )
        )
    }
}

private fun normalizeHomeUrl(rawUrl: String, searchEngine: SearchEngine): String {
    val trimmed = rawUrl.trim()
    if (trimmed == HOME_URL || trimmed == GEMTEXT_URL) {
        return trimmed
    }
    if (trimmed.contains("://")) {
        return trimmed
    }
    val looksLikeUrl = trimmed.contains(".") && !trimmed.contains(" ") && !trimmed.startsWith(".")
    return if (looksLikeUrl) {
        "gemini://$trimmed"
    } else {
        searchEngine.buildSearchUrl(trimmed)
    }
}


/**
 * Top bar with tabs and controls. Recomposition here means: url/canGoBack/canGoForward changed.
 */
@Composable
private fun BrowserControlBar(
    tabsState: TabsUiState,
    addressBarState: AddressBarState,
    toolbarState: ToolbarState,
    onShowTabSwitcher: () -> Unit,
    callbacks: BrowserCallbacks,
    addressFocusRequest: Int = 0,
    onCaptureActiveTabPreview: () -> Unit = {}
) {
    logRecomposition { ">>> BrowserControlBar" }

    // Compact height (e.g. landscape phone): hide the tab strip even when
    // the width is expanded, so tablet chrome does not eat the short axis.
    val density = LocalDensity.current
    val windowInfo = LocalWindowInfo.current
    val heightIsCompact = isCompactHeight(with(density) { windowInfo.containerSize.height.toDp() })

    Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(
            modifier = Modifier.windowInsetsPadding(
                WindowInsets.safeDrawing.only(
                    WindowInsetsSides.Top + WindowInsetsSides.Horizontal
                )
            )
        ) {
            if (!toolbarState.isCompactMode && !heightIsCompact) {
                TabStripSection(
                    tabs = tabsState.tabs,
                    activeTabId = tabsState.activeTabId,
                    callbacks = callbacks,
                    onCaptureActiveTabPreview = onCaptureActiveTabPreview
                )
            }

            if (addressBarState.url.isNotEmpty() || tabsState.activeTab != null) {
                ControlBarSection(
                    addressBarState = addressBarState,
                    toolbarState = toolbarState,
                    onShowTabSwitcher = onShowTabSwitcher,
                    callbacks = callbacks,
                    addressFocusRequest = addressFocusRequest,
                    onCaptureActiveTabPreview = onCaptureActiveTabPreview
                )
            }
        }
    }
}

/**
 * Tab strip section. Recomposition here means: tabs list changed.
 */
@Composable
private fun TabStripSection(
    tabs: ImmutableList<TabState>,
    activeTabId: String?,
    callbacks: BrowserCallbacks,
    onCaptureActiveTabPreview: () -> Unit = {}
) {
    logRecomposition { ">>> TabStripSection" }

    // Capture-on-switch-away: snapshot the outgoing tab before the switch
    // while it is still displayed. Closing a tab needs no preview (the tab
    // is discarded). Switcher-mediated switches need no capture here: the
    // switcher-open capture already snapshotted the active tab, and the
    // grid covers the view at selection time.
    TopTabStrip(
        tabs = tabs,
        activeTabId = activeTabId,
        onTabSelected = { id ->
            if (id != activeTabId) onCaptureActiveTabPreview()
            callbacks.onSelectTab(id)
        },
        onTabClosed = { callbacks.onCloseTab(it) },
        onNewTab = {
            onCaptureActiveTabPreview()
            callbacks.onNewTab()
        }
    )
}

@Composable
private fun ControlBarSection(
    addressBarState: AddressBarState,
    toolbarState: ToolbarState,
    onShowTabSwitcher: () -> Unit,
    callbacks: BrowserCallbacks,
    addressFocusRequest: Int = 0,
    onCaptureActiveTabPreview: () -> Unit = {}
) {
    logRecomposition { ">>> ControlBarSection (url=${addressBarState.url})" }

    ControlBar(
        addressBarState = addressBarState,
        toolbarState = toolbarState,
        onShowTabSwitcher = onShowTabSwitcher,
        callbacks = callbacks,
        addressFocusRequest = addressFocusRequest,
        onCaptureActiveTabPreview = onCaptureActiveTabPreview
    )
}

@Composable
private fun BrowserContent(
    activeTab: TabState?,
    searchState: SearchState,
    callbacks: BrowserCallbacks,
    playerManager: GemcapPlayerManager,
    onFullscreen: (Player) -> Unit,
    onEditAddress: () -> Unit = {},
    onCaptureActiveTabPreview: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    logRecomposition {
        ">>> BrowserContent (isLoading=${activeTab?.isLoading}, hasError=${activeTab?.error != null})"
    }

    val focusManager = LocalFocusManager.current

    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = {
                        focusManager.clearFocus()
                        callbacks.onSuggestionsDismiss()
                    }
                )
            }
    ) {

        when {
            activeTab == null -> {
                Text(stringResource(R.string.no_tabs_open), modifier = Modifier.align(Alignment.Center))
            }

            activeTab.isLoading && activeTab.content.isEmpty() -> {
                LoadingIndicator(modifier = Modifier.align(Alignment.Center))
            }

            activeTab.error != null -> {
                val error = activeTab.error!!
                val warning = error.certificateInterstitial
                if (warning != null) {
                    key(activeTab.id) {
                        CertificateWarningPage(
                            interstitial = warning,
                            onProceed = { callbacks.onProceedCertificateWarning(activeTab.id, warning) },
                            onLeave = { callbacks.onLeaveCertificateWarning(activeTab.id, warning) }
                        )
                    }
                } else {
                    ErrorDisplay(
                        error = error,
                        onRetry = { callbacks.onRefresh() },
                        onEditAddress = onEditAddress,
                        modifier = Modifier.align(Alignment.Center)
                    )
                }
            }

            else -> {
                GeminiContentList(
                    tab = activeTab,
                    content = activeTab.content,
                    isLoading = activeTab.isLoading,
                    searchState = searchState,
                    callbacks = callbacks,
                    playerManager = playerManager,
                    onFullscreen = onFullscreen,
                    onCaptureActiveTabPreview = onCaptureActiveTabPreview
                )
            }
        }
    }
}

@Composable
private fun LoadingIndicator(modifier: Modifier = Modifier) {
    logRecomposition { ">>> LoadingIndicator" }
    CircularProgressIndicator(
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite }
    )
}

@Composable
private fun ErrorDisplay(
    error: GeminiError,
    onRetry: () -> Unit,
    onEditAddress: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    logRecomposition { ">>> ErrorDisplay" }
    // Scrollable when the content is taller than the window (landscape /
    // large font scales) so Try Again / Edit address stay reachable
    // instead of clipping off-screen. heightIn(min = maxHeight) keeps
    // the centered appearance when the content fits: the viewport-tall
    // column centers its children; when the content is taller the
    // column grows to the content height, so Arrangement.Center has no
    // leftover to distribute and clips nothing at either end.
    BoxWithConstraints(
        modifier = modifier.fillMaxSize().padding(16.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = if (error.isTemporary) Icons.Default.Info else Icons.Default.Close,
                contentDescription = null,
                tint = if (error.isTemporary) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = error.title,
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )
            if (error.statusCode != 0) {
                Text(
                    text = "Status ${error.statusCode}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
            if (error.message.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = error.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
            if (error.canRetry) {
                Button(onClick = onRetry) {
                    Text("Try Again")
                }
                Spacer(modifier = Modifier.height(8.dp))
            }
            OutlinedButton(onClick = onEditAddress) {
                Text("Edit address")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GeminiContentList(
    tab: TabState,
    content: ImmutableList<GeminiContent>,
    isLoading: Boolean,
    searchState: SearchState,
    callbacks: BrowserCallbacks,
    playerManager: GemcapPlayerManager,
    onFullscreen: (Player) -> Unit,
    onCaptureActiveTabPreview: () -> Unit = {}
) {
    logRecomposition { ">>> GeminiContentList (${content.size} items)" }

    val capsuleStyle = rememberTabChrome(tab.capsuleIdentity).capsuleStyle
    val cachedStyles = rememberCachedTextStyles(capsuleStyle)
    val contentBackground = capsuleStyle?.backgroundColor
        ?: MaterialTheme.colorScheme.background
    val currentPageUrl = tab.displayedUrl
    // Key list state by the displayed visit, not just its URL, so two visits to
    // the same URL restore (and save) their own scroll positions independently.
    val currentVisitId = tab.displayedHistoryVisitId
    // The per-visit store is the single scroll source: snapshotFlow below
    // writes it continuously and the DisposableEffect flush writes it
    // synchronously on dispose (after the saver's onSaveInstanceState
    // snapshot, so a fling frame settling during recreation is captured
    // by the flush, not lost to an older saver anchor). No saver: after
    // process death tab/visit ids are freshly minted UUIDs that never
    // match a saved slot, and restore comes from the persisted session
    // seeding this same store.
    val listState = remember(tab.id, currentVisitId, currentPageUrl) {
        val scrollPosition = tab.getScrollPositionForVisit(currentVisitId, currentPageUrl)
        LazyListState(
            firstVisibleItemIndex = scrollPosition.firstVisibleItemIndex,
            firstVisibleItemScrollOffset = scrollPosition.firstVisibleItemScrollOffset
        )
    }
    val pullToRefreshState = rememberPullToRefreshState()
    val scope = rememberCoroutineScope()

    LaunchedEffect(tab.id, currentVisitId, currentPageUrl, listState) {
        snapshotFlow {
            Triple(
                listState.firstVisibleItemIndex,
                listState.firstVisibleItemScrollOffset,
                // Don't persist a never-laid-out state's placeholder anchor;
                // including this flag re-emits once real items are measured.
                listState.layoutInfo.totalItemsCount > 0
            )
        }
            .distinctUntilChanged()
            .collectLatest { (index, offset, hasMeasuredItems) ->
                if (!hasMeasuredItems) return@collectLatest
                tab.saveScrollPositionForVisit(
                    visitId = currentVisitId,
                    pageUrl = currentPageUrl,
                    firstVisibleItemIndex = index,
                    firstVisibleItemScrollOffset = offset
                )
                callbacks.onTabSessionStateChanged()
            }
    }

    // Synchronous flush on dispose: the snapshotFlow collector above is
    // cancelled when this leaves composition (navigation, tab switch, or
    // activity recreation) and can lose the final position. Captured
    // tab/visit/url keys attribute the flush to the owning visit, so
    // per-visit independence and session persistence keep working.
    DisposableEffect(tab.id, currentVisitId, currentPageUrl, listState) {
        onDispose {
            // Same visit retargeted to a new URL by a redirect resets that
            // visit's scroll; don't overwrite the reset with the old page's.
            val wasRedirectRetarget = currentVisitId != null &&
                currentVisitId == tab.displayedHistoryVisitId &&
                currentPageUrl != tab.displayedUrl
            if (!wasRedirectRetarget && listState.layoutInfo.totalItemsCount > 0) {
                tab.saveScrollPositionForVisit(
                    visitId = currentVisitId,
                    pageUrl = currentPageUrl,
                    firstVisibleItemIndex = listState.firstVisibleItemIndex,
                    firstVisibleItemScrollOffset = listState.firstVisibleItemScrollOffset
                )
                callbacks.onTabSessionStateChanged()
            }
        }
    }

    val selectedResultItemIndex = searchState.results.getOrNull(searchState.currentResultIndex)
    LaunchedEffect(listState, selectedResultItemIndex, searchState.selectionRequestId, content.size) {
        val target = selectedResultItemIndex ?: return@LaunchedEffect
        if (target !in content.indices) return@LaunchedEffect
        // Debounce the jump: selectionRequestId bumps on every keystroke,
        // restarting this effect, so scrolling immediately yanked the view
        // to each partial query's first match -- and a final no-match query
        // left the user stranded at the last intermediate match. Waiting
        // lets each keystroke cancel the pending scroll; only the settled
        // query scrolls (highlight/count in SearchManager stay live). Nav
        // next/previous also lands after this pause.
        delay(250)
        if (target !in content.indices) return@LaunchedEffect
        // Far targets must jump instantly: animateScrollToItem only teleports
        // after its first bound-distance spring loop, and this effect restarts
        // (cancelling the animation) on every keystroke via selectionRequestId,
        // so a far match crawled a bound at a time and never landed while
        // typing. Near targets keep the smooth animation.
        val firstVisible = listState.firstVisibleItemIndex
        val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: firstVisible
        val viewportCount = listState.layoutInfo.visibleItemsInfo.size.coerceAtLeast(1)
        val isNear = target in (firstVisible - viewportCount)..(lastVisible + viewportCount)
        if (isNear) {
            listState.animateScrollToItem(target)
        } else {
            listState.scrollToItem(target)
        }
    }

    val contentActions = remember(callbacks, playerManager, tab.id) {
        ContentActions(
            onLinkClick = callbacks::onLinkClick,
            // Opening an image activates a new tab: capture the outgoing
            // tab first, while it is still displayed. (Open-in-new-tab for
            // links does not switch tabs, so it needs no capture.)
            onOpenImageInNewTab = { url ->
                onCaptureActiveTabPreview()
                callbacks.onOpenImageInNewTab(url)
            },
            onCopyLink = callbacks::onCopyLink,
            onOpenInNewTab = callbacks::onOpenInNewTab,
            onLoadEmbeddedMedia = callbacks::onLoadEmbeddedMedia,
            onPlayEmbeddedMedia = callbacks::onPlayEmbeddedMedia,
            onCollapseEmbeddedMedia = callbacks::onCollapseEmbeddedMedia,
            onDownloadEmbeddedMedia = callbacks::onDownloadEmbeddedMedia,
            playerManager = playerManager,
            onFullscreen = onFullscreen,
            activeTabId = tab.id
        )
    }

    // Find + keyboard (e.g. after rotating with Find open): reserve the IME
    // height as extra bottom content padding so the highlighted match can
    // scroll clear of the keyboard instead of hiding underneath it. The
    // IME inset height is 0 when the keyboard is hidden, so this is a
    // no-op then (and whenever search is inactive).
    val density = LocalDensity.current
    val imeBottomPadding = if (searchState.isActive) {
        with(density) { WindowInsets.ime.getBottom(density).toDp() }
    } else {
        0.dp
    }

    // For some reason "PullToRefreshBox" is an experimental API, so we have to opt-in
    PullToRefreshBox(
        isRefreshing = isLoading,
        onRefresh = { callbacks.onRefresh() },
        state = pullToRefreshState,
        modifier = Modifier.pointerInput(pullToRefreshState, isLoading) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Final)
                    if (event.type != PointerEventType.Release) {
                        continue
                    }
                    if (isLoading || pullToRefreshState.distanceFraction <= 0f) {
                        continue
                    }
                    scope.launch {
                        // Allow nested scroll to handle release when it can.
                        yield()
                        if (pullToRefreshState.isAnimating) {
                            return@launch
                        }
                        if (pullToRefreshState.distanceFraction >= 1f) {
                            pullToRefreshState.animateToThreshold()
                            callbacks.onRefresh()
                        } else {
                            pullToRefreshState.animateToHidden()
                        }
                    }
                }
            }
        }
    ) {
        SelectionContainer {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(contentBackground),
                contentAlignment = Alignment.TopCenter
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    contentPadding = PaddingValues(top = 16.dp, bottom = 16.dp + imeBottomPadding),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    itemsIndexed(
                        items = content, key = { _, item -> item.id }) { index, item ->
                        val highlight =
                            searchState.query.isNotBlank() && index == selectedResultItemIndex
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = Alignment.TopCenter
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(MAX_CONTENT_WIDTH)
                            ) {
                                ContentItem(
                                    item = item,
                                    styles = cachedStyles,
                                    searchQuery = searchState.query,
                                    highlight = highlight,
                                    actions = contentActions
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TabSwitcherOverlay(
    tabs: ImmutableList<TabState>,
    activeTabId: String?,
    onDismiss: () -> Unit,
    callbacks: BrowserCallbacks
) {
    logRecomposition { ">>> TabSwitcherOverlay" }

    // No capture-on-switch here: the switcher is covering the view at
    // selection time (capturing would snapshot the grid), and the
    // switcher-open capture already snapshotted the outgoing active tab.
    TabSwitcherScreen(
        tabs = tabs,
        activeTabId = activeTabId,
        onTabSelected = { callbacks.onSelectTab(it) },
        onTabClosed = { callbacks.onCloseTab(it) },
        onNewTab = { callbacks.onNewTab() },
        onDismiss = onDismiss
    )
}

/**
 * Isolated recomposition scope for the console panel.
 * Reading consoleEntries/consoleErrorCount here avoids triggering
 * recomposition of BrowserScreen and BrowserScaffold on every new log entry.
 */
@Composable
private fun ConsoleContent(
    viewModel: BrowserViewModel,
    callbacks: BrowserCallbacks
) {
    ConsolePanel(
        entries = viewModel.consoleEntries,
        errorCount = viewModel.consoleErrorCount,
        developerMode = viewModel.settingsState.developerMode,
        onClose = { callbacks.onDismissConsole() },
        onClear = { callbacks.onClearConsole() },
        onLogcatTabSelected = { callbacks.onStartLogcat() },
        onLogcatTabDeselected = { callbacks.onStopLogcat() }
    )
}
