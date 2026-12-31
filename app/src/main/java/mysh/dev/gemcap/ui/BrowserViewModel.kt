package mysh.dev.gemcap.ui

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.View
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Density
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.Player
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mysh.dev.gemcap.data.BrowserRepository
import mysh.dev.gemcap.ui.managers.ConsoleManager
import mysh.dev.gemcap.ui.managers.LogcatReader
import mysh.dev.gemcap.data.ClientCertRepository
import mysh.dev.gemcap.media.GemcapPlayerManager
import java.io.File
import mysh.dev.gemcap.data.FontSize
import mysh.dev.gemcap.data.IdentityImportStoreResult
import mysh.dev.gemcap.data.ImportResult
import mysh.dev.gemcap.data.SearchEngine
import mysh.dev.gemcap.data.SettingsRepository
import mysh.dev.gemcap.data.TabHistoryEntrySession
import mysh.dev.gemcap.data.TabSession
import mysh.dev.gemcap.data.TabSessionState
import mysh.dev.gemcap.data.ThemeMode
import mysh.dev.gemcap.domain.Bookmark
import mysh.dev.gemcap.domain.CapsuleIdentityGenerator
import mysh.dev.gemcap.domain.ClientCertificate
import mysh.dev.gemcap.domain.DownloadPromptState
import mysh.dev.gemcap.domain.GeminiContent
import mysh.dev.gemcap.domain.GeminiError
import mysh.dev.gemcap.domain.GeminiParser
import mysh.dev.gemcap.domain.GeminiResponse
import mysh.dev.gemcap.domain.HistoryEntry
import mysh.dev.gemcap.domain.IdentityUsage
import mysh.dev.gemcap.domain.ServerCertInfo
import mysh.dev.gemcap.domain.StableByteArray
import mysh.dev.gemcap.domain.ServerCertificateInterstitial
import mysh.dev.gemcap.network.BackoffManager
import mysh.dev.gemcap.network.DEFAULT_MAX_RESPONSE_BODY_BYTES
import mysh.dev.gemcap.network.CertificateGenerator
import mysh.dev.gemcap.network.GeminiClient
import mysh.dev.gemcap.network.GeminiFetchResult
import mysh.dev.gemcap.network.IdentityParams
import mysh.dev.gemcap.network.ResponseTooLargeException
import mysh.dev.gemcap.network.UriTooLongException
import mysh.dev.gemcap.ui.managers.BookmarkManager
import mysh.dev.gemcap.ui.managers.CertificateManager
import mysh.dev.gemcap.ui.managers.DialogManager
import mysh.dev.gemcap.ui.managers.EmbeddedMediaCache
import mysh.dev.gemcap.ui.managers.HistoryManager
import mysh.dev.gemcap.ui.managers.SearchManager
import mysh.dev.gemcap.ui.managers.SettingsManager
import mysh.dev.gemcap.ui.managers.TabManager
import mysh.dev.gemcap.ui.model.AutocompleteState
import mysh.dev.gemcap.ui.model.CertificateState
import mysh.dev.gemcap.ui.model.DialogState
import mysh.dev.gemcap.domain.GeminiConstants.GEMTEXT_URL
import mysh.dev.gemcap.domain.GeminiConstants.HOME_URL
import mysh.dev.gemcap.ui.model.PanelState
import mysh.dev.gemcap.ui.model.SearchState
import mysh.dev.gemcap.ui.model.SettingsState
import mysh.dev.gemcap.ui.model.HistoryAddition
import mysh.dev.gemcap.ui.model.HistoryVisit
import mysh.dev.gemcap.ui.model.TabState
import mysh.dev.gemcap.ui.model.pageTitleFromUrl
import mysh.dev.gemcap.R
import mysh.dev.gemcap.util.DownloadUtils
import mysh.dev.gemcap.util.GeminiUri
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URISyntaxException
import java.net.UnknownHostException
import java.nio.charset.Charset
import java.security.cert.CertificateException
import javax.net.ssl.SSLException

// Don't you love when one view model literally controls everything?
// TODO: try to refactor it
class BrowserViewModel(application: Application) : AndroidViewModel(application) {
    companion object {
        private const val EMBEDDED_MEDIA_CACHE_MAX_BYTES = 50 * 1024 * 1024
        private const val EMBEDDED_MEDIA_CACHE_TTL_MILLIS = 30L * 60L * 1000L
        private const val IMAGE_IN_MEMORY_MAX_BYTES = 8L * 1024L * 1024L
        private const val TAB_HISTORY_PERSIST_LIMIT = 50
        private const val TAB_SESSION_PERSIST_DEBOUNCE_MILLIS = 400L
    }

    private val certRepository = ClientCertRepository(application)
    private val consoleManager = ConsoleManager(
        getPanelState = { panelState },
        updatePanelState = { panelState = it }
    )
    private val logcatReader = LogcatReader(
        logger = consoleManager,
        scope = viewModelScope
    )
    private val client = GeminiClient(application, certRepository.getIdentityStorage(), consoleLogger = consoleManager)
    private val repository = BrowserRepository(application)
    private val settingsRepository = SettingsRepository(application)
    private val certGenerator = CertificateGenerator(certRepository.getIdentityStorage(), certRepository)
    private val backoffManager = BackoffManager()
    private val clipboardManager = application.getSystemService(ClipboardManager::class.java)
    private val embeddedMediaCache = EmbeddedMediaCache(
        maxBytes = EMBEDDED_MEDIA_CACHE_MAX_BYTES,
        ttlMillis = EMBEDDED_MEDIA_CACHE_TTL_MILLIS
    )
    val playerManager = GemcapPlayerManager(application)

    // Track loading jobs per tab for cancellation
    private val loadingJobs = mutableMapOf<String, Job>()
    private val embeddedMediaLoadingJobs = mutableMapOf<String, Job>()
    private var tabSessionPersistJob: Job? = null

    // Panel state (shared across managers)
    var panelState by mutableStateOf(PanelState())
        private set

    val snackbarHostState = SnackbarHostState()

    // Fullscreen-video open state, held here (not in composition) so the
    // fullscreen dialog survives rotation/activity recreation. The player
    // itself is the shared GemcapPlayerManager player, so holding its
    // reference keeps the dialog bound to the same playback.
    var fullscreenVideoPlayer by mutableStateOf<Player?>(null)
        private set

    val isFullscreenVideo: Boolean
        get() = fullscreenVideoPlayer != null

    fun enterFullscreenVideo(player: Player) {
        fullscreenVideoPlayer = player
    }

    fun exitFullscreenVideo() {
        fullscreenVideoPlayer = null
    }


    // Managers
    private val settingsManager = SettingsManager(
        settingsRepository = settingsRepository,
        getPanelState = { panelState },
        updatePanelState = { panelState = it }
    )

    private val tabManager = TabManager(
        getHomePage = { settingsManager.getHomePage() },
        onTabChanged = ::schedulePersistTabSession
    )

    private val searchManager = SearchManager()

    private val historyManager = HistoryManager(
        repository = repository,
        scope = viewModelScope,
        getPanelState = { panelState },
        updatePanelState = { panelState = it }
    )

    private val bookmarkManager = BookmarkManager(
        application = application,
        repository = repository,
        getPanelState = { panelState },
        updatePanelState = { panelState = it }
    )

    private val dialogManager = DialogManager(
        backoffManager = backoffManager,
        scope = viewModelScope,
        // Retry the tab that originated the backoff; if it was closed (or a
        // newer load superseded it) resolveOriginTab drops the retry. The
        // retry resumes the original load's history visit (historyAddition),
        // like a cert/input resume, so a re-prompt after the retry keeps the
        // original created-flag instead of leaving a phantom forward visit
        // on cancel, and a success retargets that one visit on redirect.
        onBackoffExpired = { url, originTabId, generation,
                             historyVisitId, historyCreated, resumeAddToHistory ->
            val tab = resolveOriginTab(originTabId, generation)
            if (tab != null) {
                tab.updateUrl(url)
                loadPageRequest(
                    addToHistory = resumeAddToHistory,
                    forceReload = true,
                    resetAddressDraft = false,
                    tab = tab,
                    historyAddition = historyVisitId?.let {
                        HistoryAddition(it, historyCreated)
                    }
                )
            }
        }
    )

    private val certificateManager = CertificateManager(
        certRepository = certRepository,
        certGenerator = certGenerator,
        scope = viewModelScope,
        getDialogState = { dialogManager.getState() },
        updateDialogState = { dialogManager.updateState(it) },
        getPanelState = { panelState },
        updatePanelState = { panelState = it },
        onError = { error, originTabId, generation ->
            val tab = resolveOriginTab(originTabId, generation)
            if (tab != null) {
                dismissSearchForPageReplacement(tab)
                tab.error = error
            }
        },
        onCertificateSelected = { url, alias, originTabId, generation, historyVisitId, historyCreated, resumeAddToHistory ->
            // Apply the chosen identity only to the tab whose load asked for
            // a certificate, never to the tab active at selection time.
            val tab = resolveOriginTab(originTabId, generation)
            if (tab != null) {
                tab.updateUrl(url)
                // Resume the ORIGINAL load's history visit (retarget on
                // redirect) instead of appending a new entry, so a redirect
                // chain interrupted by cert-required still counts as one
                // visit and back/forward-origin loads keep the forward stack.
                loadPageRequest(
                    addToHistory = resumeAddToHistory,
                    identity = RequestIdentity(alias),
                    tab = tab,
                    historyAddition = historyVisitId?.let { HistoryAddition(it, historyCreated) }
                )
            }
        }
    )

    private data class RequestIdentity(val alias: String?)

    // Identity override captured by an input prompt, keyed by originating tab
    // id. A null identity means "no override" (auto-match on submit).
    private data class PendingInputRequest(
        val generation: Long,
        val identity: RequestIdentity?
    )

    private val pendingInputRequests = mutableMapOf<String, PendingInputRequest>()

    // Monotonic load generation per tab. Prompts, certificate requests, and
    // backoff retries capture the generation of the load that produced them
    // and are dropped if a newer load has superseded it in that tab.
    private val loadGenerations = mutableMapOf<String, Long>()

    private fun nextLoadGeneration(tabId: String): Long {
        val next = (loadGenerations[tabId] ?: 0L) + 1
        loadGenerations[tabId] = next
        return next
    }

    private fun currentLoadGeneration(tabId: String): Long = loadGenerations[tabId] ?: 0L

    // Incremented on every user-initiated embedded-media play/load action.
    // A background download completion captures it at enqueue time and only
    // auto-plays when it still matches, so a completion can never override a
    // newer play/load decision (or the user having left the tab).
    private var playGeneration: Long = 0

    // Whether the shared player currently holds a VIDEO item (set at every
    // VM play call site, which knows the item's mime type). Audio keeps
    // playing in the background; video pauses on process ON_STOP below.
    private var currentPlaybackIsVideo: Boolean = false

    private fun releasePlayer() {
        playerManager.release()
        currentPlaybackIsVideo = false
    }

    private fun isCurrentPlaybackVideo(): Boolean {
        if (currentPlaybackIsVideo) return true
        val key = playerManager.currentMediaKey ?: return false
        val tabId = key.substringBefore(":")
        val itemId = key.substringAfter(":").toIntOrNull() ?: return false
        val item = tabManager.tabs.find { it.id == tabId }
            ?.content?.filterIsInstance<GeminiContent.EmbeddedMedia>()
            ?.firstOrNull { it.id == itemId } ?: return false
        return item.mimeType.startsWith("video/")
    }

    // Process-level stop detection (the ON_STOP equivalent) without any
    // composition-lifecycle dependency: when the last started activity
    // stops, the app is backgrounded, so pause video (never audio). The
    // started-count keeps a rotation (old activity stopped after the new
    // one started) from counting as a background stop.
    private var startedActivityCount: Int = 0

    private val activityLifecycleCallbacks =
        object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                startedActivityCount++
            }

            override fun onActivityStopped(activity: Activity) {
                startedActivityCount--
                if (startedActivityCount <= 0) {
                    startedActivityCount = 0
                    if (isCurrentPlaybackVideo()) {
                        playerManager.player?.takeIf { it.isPlaying }?.pause()
                    }
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: android.os.Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: android.os.Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }

    /**
     * Forward entries truncated by a fresh navigation's eager addToHistory,
     * kept so cancelling the resulting prompt/cert dialog can restore them
     * after the displayed visit (see restoreDisplayedPageAfterPromptCancel).
     * [generation] is the load generation that owns the snapshot;
     * [promptVisitId] is the visit the owning dialog is waiting on, used to
     * match resume loads (input/cert/backoff) that carry that visit.
     *
     * Lifecycle: captured into [pendingForwardSnapshots] at eager-add time
     * (before truncation), promoted to [promptForwardSnapshots] only when
     * that load ends in an input/cert/backoff dialog. Discarded on
     * success/error/cert-warning, on cancel (after restore), on tab close,
     * and on any other navigation. A resume load (submit / cert selection /
     * backoff expiry) carrying [promptVisitId] consumes the active snapshot
     * back into pending for its own generation, so a *chained* prompt can
     * still restore on cancel and a successful resume discards it.
     */
    private data class ForwardStackSnapshot(
        val generation: Long,
        val promptVisitId: String?,
        val visits: List<HistoryVisit>
    )

    private val pendingForwardSnapshots = mutableMapOf<String, ForwardStackSnapshot>()
    private val promptForwardSnapshots = mutableMapOf<String, ForwardStackSnapshot>()

    private fun discardForwardSnapshots(tabId: String) {
        pendingForwardSnapshots.remove(tabId)
        promptForwardSnapshots.remove(tabId)
    }

    private fun discardPendingForwardSnapshot(tabId: String, generation: Long) {
        if (pendingForwardSnapshots[tabId]?.generation == generation) {
            pendingForwardSnapshots.remove(tabId)
        }
    }

    private fun promotePendingForwardSnapshot(
        tabId: String,
        generation: Long,
        visitId: String?
    ) {
        val pending = pendingForwardSnapshots.remove(tabId) ?: return
        if (pending.generation == generation && visitId != null) {
            promptForwardSnapshots[tabId] =
                pending.copy(generation = generation, promptVisitId = visitId)
        }
    }

    /**
     * Resolve the tab that originated a deferred request (input prompt,
     * certificate selection, backoff retry, identity-generation result).
     * Returns null if that tab was closed or superseded by a newer load, so
     * callers drop the result instead of applying it to the active tab.
     * An UNBOUND request (originTabId == null) also returns null: producers
     * are required to pass binding (the manager params have no defaults), so
     * an unbound value here is a bug and must fail safe (drop) rather than
     * silently resurrecting the apply-to-active-tab behavior.
     */
    private fun resolveOriginTab(originTabId: String?, requestGeneration: Long): TabState? {
        if (originTabId == null) return null
        val tab = tabManager.tabs.find { it.id == originTabId } ?: return null
        if (currentLoadGeneration(originTabId) != requestGeneration) return null
        return tab
    }

    // Expose manager states
    val tabs get() = tabManager.tabs
    val activeTabId: String? get() = tabManager.activeTabId
    val activeTab: TabState? get() = tabManager.activeTab

    // Any explicit navigation abandons the current address draft, regardless of its UI entry point.
    var addressNavigationGeneration by mutableIntStateOf(0)
        private set

    val searchState: SearchState get() = searchManager.searchState
    val dialogState: DialogState get() = dialogManager.getState()
    val autocompleteState: AutocompleteState get() = historyManager.autocompleteState
    val settingsState: SettingsState get() = settingsManager.settingsState
    val certificateState: CertificateState get() = certificateManager.certificateState
    val bookmarks: ImmutableList<Bookmark> get() = bookmarkManager.bookmarks
    val history: ImmutableList<HistoryEntry> get() = historyManager.history
    val isCurrentPageBookmarked: Boolean
        get() = activeTab?.url?.let(bookmarkManager::isBookmarked) ?: false
    val consoleEntries get() = consoleManager.entries
    val consoleErrorCount get() = consoleManager.errorCount

    val hasActiveIdentityForCurrentUrl: Boolean
        get() = activeTab?.url?.let { url: String -> certificateManager.hasActiveIdentityForUrl(url) }
            ?: false

    private sealed class FetchResult {
        data class Success(
            val response: GeminiResponse,
            val finalUrl: String,
            val serverCertInfo: ServerCertInfo?
        ) : FetchResult()

        data class InputRequired(
            val promptText: String,
            val targetUrl: String,
            val isSensitive: Boolean,
            val identity: RequestIdentity
        ) : FetchResult()

        data class CertificateWarning(val interstitial: ServerCertificateInterstitial) : FetchResult()

        data class CertificateRequired(val statusCode: Int, val meta: String, val url: String) :
            FetchResult()

        data class SlowDown(val meta: String, val url: String) : FetchResult()
        data class Error(val error: GeminiError) : FetchResult()
    }
    private sealed class EmbeddedMediaFetchResult {
        data class Success(val response: GeminiResponse) :
            EmbeddedMediaFetchResult()
        data class Error(val message: String) : EmbeddedMediaFetchResult()
    }

    private sealed class RedirectLoopResult<out T> {
        data class Complete<T>(val value: T) : RedirectLoopResult<T>()
        data class Redirect(val statusCode: Int, val targetUrl: String) : RedirectLoopResult<Nothing>()
    }
    private val restoredTabSession = settingsRepository.tabSession

    init {
        // Per-tab prompt ownership: DialogManager surfaces a prompt
        // immediately only when it belongs to the tab active right now.
        dialogManager.activeTabIdProvider = { activeTab?.id }
        // Pause video (never audio) when the whole app backgrounds, even if
        // no video card is composed; registered here so it does not depend
        // on any card's composition-lifecycle effect.
        getApplication<Application>().registerActivityLifecycleCallbacks(activityLifecycleCallbacks)
        historyManager.refresh()
        // Recover titles for sessions written before history entries included a title.
        val historyTitles = historyManager.history
            .filter { it.title.isNotBlank() && it.title != "New Tab" }
            .distinctBy { it.url }
            .associate { it.url to it.title }
        tabManager.initialize(
            initialTabs = restoredTabSession?.tabs.orEmpty(),
            activeIndex = restoredTabSession?.activeTabIndex ?: 0,
            historyTitles = historyTitles
        )
        bookmarkManager.refresh()
        certificateManager.refresh()
        if (certRepository.consumeBetaMigrationNotice()) {
            viewModelScope.launch {
                snackbarHostState.showSnackbar(getApplication<Application>().getString(R.string.identity_migration_notice))
            }
        }
        if (restoredTabSession == null) {
            loadPage(addToHistory = true, resetAddressDraft = false)
        } else {
            reloadRestoredTabs()
        }
    }

    // Console
    fun toggleConsole() {
        if (panelState.showConsole) {
            consoleManager.dismissConsole()
            logcatReader.stop()
        } else {
            consoleManager.showConsole()
        }
    }

    fun dismissConsole() {
        consoleManager.dismissConsole()
        logcatReader.stop()
    }

    fun clearConsole() = consoleManager.clear()
    fun startLogcat() = logcatReader.start()
    fun stopLogcat() = logcatReader.stop()

    override fun onCleared() {
        super.onCleared()
        getApplication<Application>().unregisterActivityLifecycleCallbacks(activityLifecycleCallbacks)
        logcatReader.stop()
        releasePlayer()
        // Clean up temp media files
        File(getApplication<Application>().cacheDir, "media").deleteRecursively()
    }

    /** Temp files backing embedded media in [content] (not yet deleted). */
    private fun tempMediaFilePaths(content: ImmutableList<GeminiContent>): List<String> =
        content.filterIsInstance<GeminiContent.EmbeddedMedia>()
            .mapNotNull { it.dataFilePath }

    private fun deleteTempMediaFiles(paths: Collection<String>) {
        paths.forEach { path -> runCatching { File(path).delete() } }
    }

    /** Delete any temp files backing embedded media in the given tab's current content. */
    private fun cleanupTempMediaFiles(tab: TabState) {
        deleteTempMediaFiles(tempMediaFilePaths(tab.content))
    }

    private fun reloadRestoredTabs() {
        // Only load the active tab immediately; other tabs load on first selection
        activeTabId ?: return
        loadPage(addToHistory = false, resetAddressDraft = false)
    }

    // Search delegation
    fun toggleSearch() = searchManager.toggleSearch()
    fun search(query: String) = searchManager.search(
        query, activeTab?.let { if (it.error == null) it.content else emptyList() }
    )

    private fun dismissSearchForPageReplacement(tab: TabState) {
        // Find belongs to the displayed page in the active tab. A user can reopen
        // Find on the old page while a request is pending, including a reload.
        if (tab.id == activeTabId) searchManager.dismissSearch()
    }
    fun goToNextResult() = searchManager.goToNextResult()
    fun goToPreviousResult() = searchManager.goToPreviousResult()

    // Tab delegation
    private fun dismissTabTransientState() {
        searchManager.dismissSearch()
        historyManager.clearAutocomplete()
    }

    fun addNewTab() {
        dismissTabTransientState()
        tabManager.addNewTab()
        activeTab?.id?.let { dialogManager.promotePendingPromptForTab(it) }
        loadPage(addToHistory = true)
    }

    fun closeTab(tabId: String) {
        val closingActiveTab = activeTabId == tabId
        if (closingActiveTab) dismissTabTransientState()
        val replacesLastTab = closingActiveTab && tabManager.tabs.size == 1
        loadingJobs[tabId]?.cancel()
        loadingJobs.remove(tabId)
        // Drop deferred requests bound to the closing tab so they can never
        // be delivered to another tab, and dismiss any dialog showing them.
        pendingInputRequests.remove(tabId)
        discardForwardSnapshots(tabId)
        loadGenerations.remove(tabId)
        if (dialogManager.getInputPrompt()?.originTabId == tabId) {
            dialogManager.dismissInputPrompt()
        }
        dialogManager.clearPendingInputPromptForTab(tabId)
        if (dialogState.certificateRequired?.originTabId == tabId) {
            certificateManager.dismissCertificateRequired()
        }
        if (dialogState.backoff?.originTabId == tabId) {
            dialogManager.cancelBackoff()
        }
        if (dialogState.downloadPrompt?.originTabId == tabId) {
            dialogManager.dismissDownloadPrompt()
        }
        cancelEmbeddedMediaJobsForTab(tabId)
        if (playerManager.currentMediaKey?.startsWith("${tabId}:") == true) {
            releasePlayer()
        }
        tabManager.tabs.find { it.id == tabId }?.let { cleanupTempMediaFiles(it) }
        tabManager.closeTab(tabId)
        if (replacesLastTab) {
            loadPage(addToHistory = true)
        } else if (closingActiveTab) {
            loadActiveTabIfNeeded()
            activeTab?.id?.let { dialogManager.promotePendingPromptForTab(it) }
        }
    }

    fun selectTab(tabId: String) {
        if (tabId != activeTabId) dismissTabTransientState()
        tabManager.selectTab(tabId)
        loadActiveTabIfNeeded()
        dialogManager.promotePendingPromptForTab(tabId)
    }

    private fun loadActiveTabIfNeeded() {
        // Restored background tabs load the first time they become active.
        // The empty-body check also covers tabs whose displayed page body was
        // evicted from the shared page cache while in the background: their
        // title/history/scroll survive, and the page is refetched here.
        val tab = activeTab ?: return
        if (!tab.isLoading && tab.content.isEmpty() && tab.error == null && tab.rawBody == null) {
            loadPage(addToHistory = false, resetAddressDraft = false)
        }
    }

    fun onUrlChange(newUrl: String) {
        historyManager.updateSuggestions(newUrl)
    }

    /**
     * Address-bar submit. A blank/whitespace-only submission is a no-op:
     * without this guard it fell through to a search-engine URL with an
     * empty query (trailing '?') and navigated there.
     */
    fun onGo(url: String) {
        if (url.isBlank()) return
        activeTab?.updateUrl(url)
        loadPage(addToHistory = true)
    }

    fun selectSuggestion(entry: HistoryEntry) {
        if (entry.url.isBlank()) return
        activeTab?.updateUrl(entry.url)
        historyManager.clearAutocomplete()
        loadPage(addToHistory = true)
    }

    fun dismissSuggestions() = historyManager.dismissSuggestions()

    // Input handling
    fun submitInput(userInput: String) {
        val prompt = dialogManager.getInputPrompt() ?: return
        dialogManager.dismissInputPrompt()

        // The answer belongs to the tab that issued the prompt, captured when
        // the prompt was created -- never to the tab active at submit time.
        // Remove the pending entry FIRST so every exit path (resolve failure,
        // generation mismatch) leaves nothing stale behind.
        val pending = prompt.originTabId?.let { pendingInputRequests.remove(it) }
        val tab = resolveOriginTab(prompt.originTabId, prompt.requestGeneration) ?: return
        if (prompt.originTabId != null && pending?.generation != prompt.requestGeneration) return
        val identity = pending?.identity

        val targetUrl = prompt.targetUrl
        val newUrl = GeminiUri.buildInputUrl(targetUrl, userInput)

        if (prompt.isSensitive) {
            tab.updateUrl(targetUrl)
            // Pass the prompt's historyAddition like the non-sensitive branch:
            // loadPageRequest suppresses retargeting while sensitiveUrl is set
            // (and every sensitive result masks URLs to the public targetUrl),
            // so the real submitted URL is never written to history, but the
            // visit's created-flag survives into chained prompts/cert/backoff
            // dialogs. Without it a cancelled chained prompt was treated as a
            // pre-existing visit and left the fresh visit as a phantom forward
            // entry. Submitting also consumes the forward-stack snapshot via
            // the resume transfer in loadPageRequest.
            loadPageRequest(
                addToHistory = prompt.resumeAddToHistory,
                forceReload = true,
                sensitiveUrl = newUrl,
                identity = identity,
                tab = tab,
                historyAddition = prompt.historyVisitId?.let {
                    HistoryAddition(it, prompt.historyCreatedNewEntry)
                }
            )
        } else {
            tab.updateUrl(newUrl)
            // Resume the visit the originating load created (if any) so a
            // redirect after the input still coalesces into one visit and a
            // back/forward-origin prompt doesn't truncate forward history.
            loadPageRequest(
                addToHistory = prompt.resumeAddToHistory,
                identity = identity,
                tab = tab,
                historyAddition = prompt.historyVisitId?.let {
                    HistoryAddition(it, prompt.historyCreatedNewEntry)
                }
            )
        }
    }

    fun dismissInputPrompt() {
        val prompt = dialogManager.getInputPrompt()
        prompt?.originTabId?.let { pendingInputRequests.remove(it) }
        dialogManager.dismissInputPrompt()
        // Only a prompt that still owns its tab may restore it; a stale prompt
        // dismissed after a newer load must not clobber that load's tab.url/index.
        if (prompt != null) {
            resolveOriginTab(prompt.originTabId, prompt.requestGeneration)?.let { tab ->
                restoreDisplayedPageAfterPromptCancel(
                    tab, prompt.historyVisitId, prompt.historyCreatedNewEntry, prompt.targetUrl,
                    prompt.requestGeneration,
                    fromBackForwardResume = !prompt.resumeAddToHistory
                )
            }
        }
    }

    /**
     * Cancelled prompt/cert navigation: the user never leaves the displayed
     * page, so that page becomes current again instead of leaving the address
     * bar and historyIndex on the never-displayed prompt/cert target.
     * - Always restore tab.url to displayedUrl (address bar matches content),
     *   plus the displayed page's server-cert info from its cached page (the
     *   cancelled load cleared it, which would otherwise gray out the lock).
     * - Fresh navigation eagerly created the current visit for the target:
     *   drop that phantom visit so Back/Forward from the displayed page behave
     *   sequentially and cannot re-fire the prompt (or resurrect it via a
     *   persisted session). Forward entries the eager visit truncated at load
     *   start are restored from the snapshot captured before that truncation
     *   (see ForwardStackSnapshot), provided this prompt's generation still
     *   owns the active snapshot and the prompt visit is still current.
     * - Back/forward-origin prompt used a pre-existing visit: keep that visit
     *   in the stack (Back/Forward can still reach and retry it), but move
     *   the current entry back to the displayed visit so Back/Forward continue
     *   from the page on screen, not from the never-displayed prompt visit.
     * - Reload prompt (visit is the displayed visit) and local `?`-link
     *   prompts (no eager visit): keep the current entry untouched.
     * - If the displayed page has no live body (an earlier error cleared
     *   it and the retry that produced this prompt cleared the error),
     *   restoring the URL alone would leave a blank page. When the
     *   displayed URL is not the prompt/cert target, reload it (the page
     *   cache serves it when present). When it is the target, reloading
     *   would immediately re-fire the same prompt/cert, so show a
     *   "Navigation cancelled" error page instead of a blank page.
     *   Both branches are guarded by empty content + no error + not
     *   already loading, so a normal cancel with content on screen (and
     *   any in-flight load) is untouched.
     */
    private fun restoreDisplayedPageAfterPromptCancel(
        tab: TabState,
        historyVisitId: String?,
        historyCreatedNewEntry: Boolean,
        promptUrl: String?,
        requestGeneration: Long,
        fromBackForwardResume: Boolean = false
    ) {
        val displayedVisitId = tab.displayedHistoryVisitId
        // Any cancel consumes this tab's active snapshot: it is restored only
        // in the fresh-visit branch below when generation + visit still match
        // (callers already verified the generation via resolveOriginTab);
        // in every other case it is discarded so it cannot leak into a later
        // navigation in this tab.
        val activeSnapshot = promptForwardSnapshots.remove(tab.id)
        val snapshotToRestore = activeSnapshot?.takeIf {
            it.generation == requestGeneration && it.promptVisitId == historyVisitId
        }?.visits
        if (historyVisitId != null && historyVisitId != displayedVisitId) {
            if (fromBackForwardResume && promptUrl != null) {
                // Back/forward landed on this prompt/cert visit and the user
                // cancelled: stay on that visit with a cancelled error so
                // the next Back/Forward continues past it, instead of
                // resurrecting the page backed away from (Back -> picker ->
                // Cancel -> same page loop).
                tab.restoreCurrentHistoryVisit(historyVisitId)
                tab.updateDisplayedUrl(
                    promptUrl,
                    tab.getCachedPage(promptUrl)?.serverCertInfo
                )
                tab.updateUrl(promptUrl)
                // This branch commits a replacement (cancelled-error) display,
                // so the old page's temp media files are no longer referenced.
                deleteTempMediaFiles(tempMediaFilePaths(tab.content))
                tab.content = persistentListOf()
                tab.rawBody = null
                tab.error = GeminiError(
                    statusCode = 0,
                    message = "Navigation cancelled",
                    isTemporary = true,
                    canRetry = true
                )
                schedulePersistTabSession()
                return
            }
            if (historyCreatedNewEntry) {
                val promptVisitIsCurrent =
                    tab.currentHistoryVisitId() == historyVisitId
                tab.removeHistoryVisit(historyVisitId)
                if (promptVisitIsCurrent && snapshotToRestore != null) {
                    tab.restoreForwardStackAfterVisit(displayedVisitId, snapshotToRestore)
                } else if (displayedVisitId != null &&
                    tab.currentHistoryVisitId() != displayedVisitId
                ) {
                    // Prompt visit was already coalesced away (adjacent-duplicate
                    // drop on a chained resume) or was not current: realign the
                    // index with the page still on screen.
                    tab.restoreCurrentHistoryVisit(displayedVisitId)
                }
            } else if (displayedVisitId != null) {
                tab.restoreCurrentHistoryVisit(displayedVisitId)
            }
        }
        if (tab.displayedUrl.isNotBlank()) {
            tab.updateUrl(tab.displayedUrl)
            // The cancelled load cleared the displayed page's server-cert
            // info at load start (clearServerCertInfo), so restoring the URL
            // alone leaves currentServerCertInfo null and the address-bar
            // lock a gray info icon. Restore it from the cached page for the
            // displayed URL: the PageCache.serverCertInfo that handleSuccess
            // stored next to updateDisplayedUrl(finalUrl, result.serverCertInfo)
            // and that applyCachedPage reapplies on a cache navigation (the
            // same source a refresh without a network fetch recomputes from).
            // Content/rawBody are left untouched (still the displayed page's).
            tab.getCachedPage(tab.displayedUrl)?.serverCertInfo?.let { certInfo ->
                tab.updateDisplayedUrl(tab.displayedUrl, certInfo)
            }
        }
        schedulePersistTabSession()
        if (!tab.isLoading && tab.error == null && tab.content.isEmpty() && tab.rawBody == null) {
            val displayedUrl = tab.displayedUrl
            when {
                displayedUrl.isNotBlank() && displayedUrl != promptUrl -> {
                    loadPageRequest(
                        addToHistory = false,
                        forceReload = false,
                        resetAddressDraft = false,
                        tab = tab
                    )
                }
                displayedUrl.isNotBlank() && displayedUrl == promptUrl -> {
                    tab.error = GeminiError(
                        statusCode = 0,
                        message = "Navigation cancelled",
                        isTemporary = true,
                        canRetry = true
                    )
                    schedulePersistTabSession()
                }
            }
        }
    }

    // An approval belongs to the currently visible warning in its original tab.
    private fun currentWarningTab(tabId: String, interstitial: ServerCertificateInterstitial): TabState? =
        activeTab?.takeIf {
            it.id == tabId && !it.isLoading &&
                it.url == interstitial.pendingUrl && it.displayedUrl == interstitial.pendingUrl &&
                it.error?.certificateInterstitial === interstitial
        }

    fun proceedCertificateWarning(tabId: String, interstitial: ServerCertificateInterstitial) {
        currentWarningTab(tabId, interstitial) ?: return
        client.allowCertificateException(interstitial.warning)
        loadPageRequest(forceReload = true, identity = RequestIdentity(interstitial.clientIdentityAlias))
    }

    fun leaveCertificateWarning(tabId: String, interstitial: ServerCertificateInterstitial) {
        val tab = currentWarningTab(tabId, interstitial) ?: return
        if (tab.canGoBack()) goBack() else {
            tab.updateUrl(HOME_URL)
            loadPage(addToHistory = true)
        }
    }

    // Download handling
    fun confirmDownload() {
        val state = dialogManager.getDownloadPrompt() ?: return
        dialogManager.dismissDownloadPrompt()
        // A bound download whose tab closed or was superseded is dropped
        // rather than saved under whatever context is now showing.
        if (state.originTabId != null &&
            resolveOriginTab(state.originTabId, state.requestGeneration) == null
        ) {
            return
        }

        // Save off the main thread (mirrors embedded-media downloads); the
        // snackbar message is still posted on Main afterwards, in order.
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                DownloadUtils.saveToDownloads(
                    context = getApplication(),
                    data = state.data,
                    fileName = state.fileName,
                    mimeType = state.mimeType
                )
            }
            val app = getApplication<Application>()
            dialogManager.setDownloadMessage(
                result.fold(
                    onSuccess = { app.getString(R.string.download_saved, it) },
                    onFailure = { app.getString(R.string.download_failed, it.message ?: it.toString()) }
                )
            )
        }
    }

    fun dismissDownloadPrompt() = dialogManager.dismissDownloadPrompt()
    fun schedulePersistTabSession() {
        tabSessionPersistJob?.cancel()
        tabSessionPersistJob = viewModelScope.launch {
            delay(TAB_SESSION_PERSIST_DEBOUNCE_MILLIS)
            persistTabSession()
        }
    }
    fun onTabSessionStateChanged() = schedulePersistTabSession()
    fun persistTabSession() {
        tabSessionPersistJob?.cancel()
        tabSessionPersistJob = null
        val currentTabs = tabManager.tabs
        if (currentTabs.isEmpty()) {
            settingsRepository.tabSession = null
            return
        }
        val activeIndex = currentTabs.indexOfFirst { it.id == tabManager.activeTabId }
            .let { index -> if (index >= 0) index else 0 }
        settingsRepository.tabSession = TabSession(
            tabs = currentTabs.mapNotNull { tab ->
                val window = tab.buildPersistedHistoryWindow(TAB_HISTORY_PERSIST_LIMIT)
                if (window.entries.isEmpty()) {
                    return@mapNotNull null
                }
                TabSessionState(
                    entries = window.entries.map { entry ->
                        TabHistoryEntrySession(
                            url = entry.url.trim().ifBlank { settingsManager.getHomePage() },
                            scrollIndex = entry.scrollPosition.firstVisibleItemIndex,
                            scrollOffset = entry.scrollPosition.firstVisibleItemScrollOffset,
                            title = entry.title ?: tab.getPageTitle(entry.url),
                            recordedGlobally = entry.recordedGlobally
                        )
                    },
                    currentIndex = window.currentIndex.coerceIn(0, window.entries.lastIndex)
                )
            },
            activeTabIndex = activeIndex
        )
    }

    private fun loadLocalPage(url: String): String? {
        val assetName = when (url) {
            HOME_URL -> "home.gmi"
            GEMTEXT_URL -> "gemtext.gmi"
            else -> return null
        }
        return try {
            getApplication<Application>().assets.open(assetName).bufferedReader()
                .use { it.readText() }
        } catch (e: Exception) {
            Log.e("BrowserViewModel", "Failed to load local page: $url", e)
            null
        }
    }

    private suspend fun fetchWithRedirects(
        initialUrl: String,
        maxRedirects: Int = 5,
        certAlias: String? = null,
        sensitiveReturnUrl: String? = null
    ): FetchResult {
        return followRedirects(
            initialUrl = initialUrl,
            certAlias = certAlias,
            maxRedirects = maxRedirects,
            sensitive = sensitiveReturnUrl != null,
            mapResult = { fetchResult, currentUrl, currentAlias ->
                val publicUrl = sensitiveReturnUrl ?: currentUrl
                when (fetchResult) {
                    is GeminiFetchResult.Error -> {
                        val mappedError = mappedLoadError(
                            fetchResult.exception,
                            urlForHost = currentUrl,
                            sensitive = sensitiveReturnUrl != null
                        )
                        RedirectLoopResult.Complete(
                            FetchResult.Error(
                                GeminiError(
                                    statusCode = 0,
                                    message = mappedError.message,
                                    isTemporary = mappedError.isTemporary,
                                    canRetry = mappedError.canRetry
                                )
                            )
                        )
                    }

                    is GeminiFetchResult.CertificateWarning ->
                        RedirectLoopResult.Complete(
                            FetchResult.CertificateWarning(
                                if (sensitiveReturnUrl != null) fetchResult.interstitial.copy(pendingUrl = publicUrl)
                                else fetchResult.interstitial
                            )
                        )

                    is GeminiFetchResult.CertificateRequired -> {
                        RedirectLoopResult.Complete(
                            FetchResult.CertificateRequired(
                                statusCode = fetchResult.statusCode,
                                meta = if (sensitiveReturnUrl != null) "Client certificate required" else fetchResult.meta,
                                url = sensitiveReturnUrl ?: fetchResult.url
                            )
                        )
                    }

                    is GeminiFetchResult.Success -> {
                        val response = fetchResult.response
                        when (response.status) {
                            in 10..19 -> {
                                RedirectLoopResult.Complete(
                                    FetchResult.InputRequired(
                                        promptText = if (sensitiveReturnUrl != null) "" else response.meta,
                                        targetUrl = publicUrl,
                                        isSensitive = sensitiveReturnUrl != null || response.status == 11,
                                        identity = RequestIdentity(currentAlias)
                                    )
                                )
                            }

                            in 30..39 -> {
                                RedirectLoopResult.Redirect(
                                    statusCode = response.status,
                                    targetUrl = response.meta
                                )
                            }

                            44 -> {
                                RedirectLoopResult.Complete(
                                    FetchResult.SlowDown(
                                        meta = if (sensitiveReturnUrl != null) "" else response.meta,
                                        url = publicUrl
                                    )
                                )
                            }

                            in 40..49 -> {
                                RedirectLoopResult.Complete(
                                    FetchResult.Error(
                                        GeminiError(
                                            statusCode = response.status,
                                            message = if (sensitiveReturnUrl != null) "Sensitive request failed" else response.meta,
                                            isTemporary = true,
                                            canRetry = true
                                        )
                                    )
                                )
                            }

                            in 50..59 -> {
                                RedirectLoopResult.Complete(
                                    FetchResult.Error(
                                        GeminiError(
                                            statusCode = response.status,
                                            message = if (sensitiveReturnUrl != null) "Sensitive request failed" else response.meta,
                                            isTemporary = false,
                                            canRetry = false
                                        )
                                    )
                                )
                            }

                            in 20..29 -> {
                                dialogManager.clearBackoff(publicUrl)
                                RedirectLoopResult.Complete(
                                    FetchResult.Success(
                                        response,
                                        publicUrl,
                                        fetchResult.serverCertInfo
                                    )
                                )
                            }

                            else -> {
                                RedirectLoopResult.Complete(
                                    FetchResult.Error(
                                        GeminiError(
                                            statusCode = response.status,
                                            message = if (sensitiveReturnUrl != null) "Sensitive request failed"
                                                else response.meta.ifBlank { "Unknown status code" },
                                            isTemporary = true,
                                            canRetry = true
                                        )
                                    )
                                )
                            }
                        }
                    }
                }
            },
            onInvalidRedirect = { statusCode, message ->
                FetchResult.Error(
                    GeminiError(
                        statusCode = statusCode,
                        message = message,
                        isTemporary = true,
                        canRetry = false
                    )
                )
            },
            onTooManyRedirects = { redirectLimit ->
                FetchResult.Error(
                    GeminiError(
                        statusCode = 0,
                        message = "Too many redirects (max $redirectLimit)",
                        isTemporary = true,
                        canRetry = false
                    )
                )
            }
        )
    }

    private data class PreparedGemtext(
        val rawBody: String,
        val content: ImmutableList<GeminiContent>,
        val title: String
    )

    private fun buildPreparedGemtext(bodyString: String, baseUrl: String): PreparedGemtext {
        val parsedContent = GeminiParser.parse(bodyString, baseUrl = baseUrl).toImmutableList()
        return PreparedGemtext(
            rawBody = bodyString,
            content = parsedContent,
            title = parsedContent.filterIsInstance<GeminiContent.Heading>()
                .firstOrNull { it.level == 1 && it.text.isNotBlank() }?.text
                ?: pageTitleFromUrl(baseUrl)
        )
    }

    private suspend fun prepareGemtext(body: ByteArray?, baseUrl: String): PreparedGemtext =
        withContext(Dispatchers.Default) {
            buildPreparedGemtext(body?.toString(Charsets.UTF_8) ?: "", baseUrl)
        }

    private suspend fun prepareGemtext(bodyText: String, baseUrl: String): PreparedGemtext =
        withContext(Dispatchers.Default) { buildPreparedGemtext(bodyText, baseUrl) }

    /**
     * One redirect policy for every success path (direct, certificate-warning,
     * cert/input resumes): the visit the load already created/reused adopts
     * the final URL in place. Appending the final URL as a new entry for a
     * REUSED current entry (self-reopen that redirects) corrupts history —
     * a later Back reloads the chain and retargets that entry too, yielding
     * adjacent duplicates. Replace-in-place is the single consistent rule.
     */
    private fun retargetHistoryAfterRedirect(
        tab: TabState,
        finalUrl: String,
        addToHistory: Boolean,
        historyVisit: HistoryAddition?,
        sensitive: Boolean = false
    ) {
        // Sensitive loads already mask every result URL to the public target,
        // so finalUrl should never be the real (query-bearing) URL here; guard
        // anyway so a masking regression can never write it into history.
        if (sensitive) return
        when {
            historyVisit != null -> tab.replaceHistoryVisitUrl(historyVisit.visitId, finalUrl)
            addToHistory -> tab.addToHistory(finalUrl)
            else -> tab.replaceCurrentHistoryUrl(finalUrl)
        }
    }

    /** Charset from a `; charset=` meta parameter, UTF-8 on any problem. */
    private fun charsetFromMeta(metaLower: String): Charset {
        val charsetParam = metaLower.split(";").drop(1)
            .firstOrNull { it.trim().startsWith("charset=") }
            ?.substringAfter("=")
            ?.trim()
            ?.trim('"')
        if (charsetParam.isNullOrBlank()) return Charsets.UTF_8
        return try {
            Charset.forName(charsetParam)
        } catch (_: Exception) {
            Charsets.UTF_8
        }
    }

    /**
     * Record [url] in global history on this visit's first successful
     * display: always when the load added to history, otherwise when the
     * visit was never recorded (background-tab activation loads and Try
     * Again reloads after a failed first visit, both addToHistory=false).
     * Marks the visit so ordinary refreshes of an already-recorded visit
     * are not recorded again. about: URLs are excluded by HistoryManager.
     */
    private fun recordGlobalHistoryOnFirstSuccess(
        tab: TabState,
        url: String,
        addToHistory: Boolean,
        historyVisit: HistoryAddition?
    ) {
        val visit = historyVisit?.let { tab.historyVisitById(it.visitId) }
            ?: tab.currentHistoryVisitId()?.let { tab.historyVisitById(it) }
        if (addToHistory || (visit != null && !visit.recordedGlobally)) {
            historyManager.record(url, tab.title)
            visit?.recordedGlobally = true
        }
    }

    private suspend fun handleSuccess(
        result: FetchResult.Success,
        tab: TabState,
        targetUrl: String,
        addToHistory: Boolean,
        sensitive: Boolean,
        historyVisit: HistoryAddition? = null,
        requestGeneration: Long
    ) {
        val response = result.response
        val finalUrl = result.finalUrl
        val metaLower = response.meta.lowercase()
        val mimeType = metaLower.split(";").first().trim()

        // Decode/parse off the main thread, before mutating tab state, so a load that is
        // superseded while parsing can be discarded without touching the current page.
        val preparedGemtext = if (mimeType == "text/gemini" || mimeType.isEmpty()) {
            prepareGemtext(response.body, finalUrl)
        } else {
            null
        }
        val preparedTextBody = if (preparedGemtext == null && mimeType.startsWith("text/")) {
            // text/plain honors a charset parameter in the meta; every other
            // text type (and text/gemini above) stays UTF-8 per spec.
            val charset = if (mimeType.startsWith("text/plain")) {
                charsetFromMeta(metaLower)
            } else {
                Charsets.UTF_8
            }
            withContext(Dispatchers.Default) { response.body?.toString(charset) ?: "" }
        } else {
            null
        }
        currentCoroutineContext().ensureActive()
        if (loadingJobs[tab.id] != currentCoroutineContext()[Job]) {
            throw CancellationException("Page load superseded")
        }
        // Only now — past the supersession guard — may a still-live load
        // mutate state (Find dismissal included; doing it before the guard
        // killed Find the user reopened on the still-displayed page).
        dismissSearchForPageReplacement(tab)

        if (finalUrl != targetUrl) {
            tab.updateUrl(finalUrl)
            // The redirect chain is one visit: retarget the entry created for the
            // requested URL (or the current back/forward entry) to the final URL
            // instead of appending a second entry the user would Back through.
            // (Sensitive loads mask finalUrl to the requested URL, so never enter here.)
            retargetHistoryAfterRedirect(tab, finalUrl, addToHistory, historyVisit, sensitive)
        }
        tab.capsuleIdentity = CapsuleIdentityGenerator.fromUrl(finalUrl)

        when {
            mimeType.startsWith("image/") -> handleImageResponse(response, tab, finalUrl, mimeType)
            preparedGemtext != null -> handleGemtextResponse(preparedGemtext, tab)
            preparedTextBody != null -> handleTextResponse(preparedTextBody, tab, finalUrl, mimeType)
            else -> handleDownloadResponse(response, tab, finalUrl, mimeType, requestGeneration)
        }

        tab.updateDisplayedUrl(finalUrl, result.serverCertInfo)
        if (sensitive) return

        tab.cachePage(
            finalUrl, tab.content, tab.rawBody, tab.title, tab.capsuleIdentity, result.serverCertInfo
        )
        if (!addToHistory && finalUrl != targetUrl) {
            // The history visit now carries finalUrl; keep the requested URL's
            // title in the fallback map for any other visit to it.
            tab.rememberPageTitle(targetUrl, tab.title)
        }
        schedulePersistTabSession()
        recordGlobalHistoryOnFirstSuccess(tab, finalUrl, addToHistory, historyVisit)
    }

    private fun handleImageResponse(
        response: GeminiResponse,
        tab: TabState,
        finalUrl: String,
        mimeType: String
    ) {
        val imageBytes = response.body ?: ByteArray(0)
        tab.rawBody = null
        tab.content = listOf(
            GeminiContent.Image(
                id = 0,
                data = StableByteArray(imageBytes),
                mimeType = mimeType,
                url = finalUrl
            )
        ).toImmutableList()
        tab.title = finalUrl.substringAfterLast("/").ifEmpty { "Image" }
    }

    private fun handleGemtextResponse(prepared: PreparedGemtext, tab: TabState) {
        tab.rawBody = prepared.rawBody
        tab.content = prepared.content
        tab.title = prepared.title
    }

    private fun handleTextResponse(
        bodyString: String,
        tab: TabState,
        finalUrl: String,
        mimeType: String
    ) {
        tab.rawBody = bodyString
        tab.content = listOf(
            GeminiContent.Preformatted(id = 0, text = bodyString, alt = mimeType)
        ).toImmutableList()
        tab.title = finalUrl.substringAfterLast("/").ifEmpty { finalUrl.removePrefix("gemini://") }
    }

    private fun handleDownloadResponse(
        response: GeminiResponse,
        tab: TabState,
        finalUrl: String,
        mimeType: String,
        requestGeneration: Long
    ) {
        val data = response.body ?: ByteArray(0)
        val fileName = DownloadUtils.suggestFileName(finalUrl, mimeType)
        dialogManager.showDownloadPrompt(
            DownloadPromptState(
                url = finalUrl,
                fileName = fileName,
                mimeType = mimeType,
                data = data,
                originTabId = tab.id,
                requestGeneration = requestGeneration
            )
        )
        tab.content = listOf(
            GeminiContent.Text(id = 0, text = getApplication<Application>().getString(R.string.download_available, fileName))
        ).toImmutableList()
        tab.title = fileName
    }

    private data class MappedLoadError(
        val message: String,
        val canRetry: Boolean,
        val isTemporary: Boolean
    )

    /**
     * Maps a fetch/load exception to the short message shown on the error
     * page (raw technical detail stays in the log/console only) and decides
     * whether manual Try Again can help. Deterministic failures (URI too
     * long, invalid address, oversize body) fail again identically, so they
     * are non-retryable (and non-temporary); everything else keeps retry.
     * Timeouts keep GeminiClient's phase wording, rebuilt from that phase
     * alone (see [sanitizedTimeoutMessage]); no raw cause text is forwarded
     * — cause messages are used only for kind detection here. Sensitive
     * loads never expose host/query detail: the message is masked, while
     * the retry decision still follows the failure kind.
     */
    private fun mappedLoadError(
        exception: Exception,
        urlForHost: String?,
        sensitive: Boolean
    ): MappedLoadError {
        val host = urlForHost?.let { url ->
            runCatching { URI(url).host }.getOrNull()
        }
        var timeoutMessage: String? = null
        var unknownHostMessage: String? = null
        var sawSsl = false
        var sawConnect = false
        val messages = StringBuilder()
        var cause: Throwable? = exception
        while (cause != null) {
            when (cause) {
                is UriTooLongException -> return masked(
                    MappedLoadError("Address too long", canRetry = false, isTemporary = false),
                    sensitive
                )
                is ResponseTooLargeException -> return masked(
                    MappedLoadError("Response too large", canRetry = false, isTemporary = false),
                    sensitive
                )
                is URISyntaxException -> return masked(
                    MappedLoadError("Invalid address", canRetry = false, isTemporary = false),
                    sensitive
                )
                is SocketTimeoutException -> {
                    if (timeoutMessage == null) {
                        timeoutMessage = sanitizedTimeoutMessage(cause.message)
                    }
                }
                is UnknownHostException -> {
                    if (unknownHostMessage == null) {
                        val resolvedHost = host
                            ?: sanitizedHostName(cause.message)
                        unknownHostMessage = if (resolvedHost != null) {
                            "Could not resolve $resolvedHost"
                        } else {
                            "Could not resolve host"
                        }
                    }
                }
                is SSLException, is CertificateException -> sawSsl = true
                is ConnectException -> sawConnect = true
            }
            cause.message?.let { messages.append(it).append(' ') }
            cause = cause.cause
        }
        val chainMessages = messages.toString()
        val mapped = when {
            timeoutMessage != null -> MappedLoadError(timeoutMessage, canRetry = true, isTemporary = true)
            unknownHostMessage != null -> MappedLoadError(unknownHostMessage, canRetry = true, isTemporary = true)
            sawSsl || chainMessages.contains("Secure connection failed") ->
                MappedLoadError("Secure connection failed", canRetry = true, isTemporary = true)
            sawConnect -> MappedLoadError(
                message = if (host != null) "Could not connect to $host" else "Could not connect",
                canRetry = true,
                isTemporary = true
            )
            chainMessages.contains("exceeds max size") || chainMessages.contains("exceeds max file size") ->
                MappedLoadError("Response too large", canRetry = false, isTemporary = false)
            chainMessages.contains("URI exceeds maximum length") ->
                MappedLoadError("Address too long", canRetry = false, isTemporary = false)
            chainMessages.contains("Invalid address") ||
                chainMessages.contains("Expected a Gemini URL") ||
                chainMessages.contains("Invalid Host") ->
                MappedLoadError("Invalid address", canRetry = false, isTemporary = false)
            chainMessages.startsWith("Connection timed out") ->
                MappedLoadError(sanitizedTimeoutMessage(chainMessages), canRetry = true, isTemporary = true)
            else -> MappedLoadError("Connection failed", canRetry = true, isTemporary = true)
        }
        return masked(mapped, sensitive)
    }

    /**
     * Rebuilds the timeout wording from GeminiClient's phase alone. Only
     * the phases GeminiClient itself emits (in fetchInternal and
     * userFacingException) survive, re-composed as a constant candidate;
     * any other/trailing text in the raw message (cause detail appended
     * after it, BoringSSL/socket text, URLs) is dropped, yielding the
     * plain "Connection timed out".
     */
    private fun sanitizedTimeoutMessage(rawMessage: String?): String {
        val knownPhases = listOf(
            "opening socket",
            "DNS resolution",
            "TCP connection",
            "TLS handshake",
            "server certificate verification",
            "sending Gemini request",
            "reading Gemini response"
        )
        val message = rawMessage?.trim() ?: return "Connection timed out"
        for (phase in knownPhases) {
            val candidate = "Connection timed out during $phase"
            if (message == candidate ||
                (message.startsWith(candidate) && message[candidate.length].isWhitespace())
            ) {
                return candidate
            }
        }
        return "Connection timed out"
    }

    /**
     * Host name only, for the UnknownHostException message fallback (used
     * when no URL host is available): letters/digits/dot/hyphen/underscore
     * with at least one letter or digit, else null so callers show the
     * generic "Could not resolve host".
     */
    private fun sanitizedHostName(rawMessage: String?): String? {
        val candidate = rawMessage?.trim()
        if (candidate.isNullOrBlank() || !candidate.any { it.isLetterOrDigit() }) return null
        return candidate.takeIf {
            it.all { ch -> ch.isLetterOrDigit() || ch == '.' || ch == '-' || ch == '_' }
        }
    }

    private fun masked(mapped: MappedLoadError, sensitive: Boolean): MappedLoadError =
        if (sensitive) mapped.copy(message = "Sensitive request failed") else mapped

    private fun handleLoadError(tab: TabState, targetUrl: String, error: GeminiError) {
        dismissSearchForPageReplacement(tab)
        // The visible error belongs to the navigation target, not the last successful page.
        // Keep previous successful pages in the cache for Back/Forward.
        tab.title = tab.getPageTitle(targetUrl) ?: pageTitleFromUrl(targetUrl)
        tab.rememberPageTitle(targetUrl, tab.title)
        tab.capsuleIdentity = CapsuleIdentityGenerator.fromUrl(targetUrl)
        tab.content = persistentListOf()
        tab.rawBody = null
        tab.updateDisplayedUrl(targetUrl)
        tab.error = error
        schedulePersistTabSession()
    }

    fun loadPage(
        addToHistory: Boolean = false,
        forceReload: Boolean = false,
        resetAddressDraft: Boolean = true
    ) = loadPageRequest(addToHistory, forceReload, resetAddressDraft)

    private fun loadPageRequest(
        addToHistory: Boolean = false,
        forceReload: Boolean = false,
        resetAddressDraft: Boolean = true,
        sensitiveUrl: String? = null,
        identity: RequestIdentity? = null,
        // Explicit target for deferred requests (input submit, certificate
        // selection, backoff retry) whose originating tab may no longer be
        // active. Defaults to the active tab for immediate navigations.
        tab: TabState? = null,
        // Resume of a deferred request (cert/input): the visit the original
        // load created/reused. When set, no eager history entry is added;
        // redirect success retargets this visit instead.
        historyAddition: HistoryAddition? = null
    ) {
        val currentTab = tab ?: activeTab ?: return
        // Only foreground navigations reset the (global) address draft; a
        // background tab's deferred load must not clobber it.
        if (resetAddressDraft && currentTab.id == activeTabId) {
            addressNavigationGeneration++
            historyManager.clearAutocomplete()
        }
        val tabId = currentTab.id
        val requestGeneration = nextLoadGeneration(tabId)
        // This load supersedes any prompt that load was waiting on: drop its
        // pending identity so it can't linger or be submitted late. (Deferred
        // resumes already removed their own pending entry before calling.)
        pendingInputRequests.remove(tabId)
        dialogManager.clearPendingInputPromptForTab(tabId)

        // Forward-snapshot lifecycle entry rule: a superseded load's pending
        // snapshot is dropped. The active (prompt-owned) snapshot is consumed
        // here too: if this load resumes the prompt's visit (input submit,
        // cert selection, backoff expiry all pass it as historyAddition) it
        // moves to pending under the new generation, so the resume's outcome
        // decides (success/error discard, chained dialog re-promotes); any
        // other navigation discards it outright.
        pendingForwardSnapshots.remove(tabId)
        val activeForwardSnapshot = promptForwardSnapshots.remove(tabId)
        if (activeForwardSnapshot != null && historyAddition != null &&
            activeForwardSnapshot.promptVisitId == historyAddition.visitId
        ) {
            pendingForwardSnapshots[tabId] =
                activeForwardSnapshot.copy(generation = requestGeneration)
        }

        loadingJobs[tabId]?.cancel()
        cancelEmbeddedMediaJobsForTab(tabId)
        // Capture (do NOT delete yet) the displayed page's temp media files.
        // They are deleted only when this load commits a replacement display
        // (remote success, error page, cache apply, local page), so a
        // prompt/cert cancel restoring the displayed page keeps its files.
        val replacedContentMediaPaths = tempMediaFilePaths(currentTab.content)

        // Register the job before execution; local and cached loads can finish synchronously.
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            var targetUrl = currentTab.url.trim()
            val isLocalPage = targetUrl == HOME_URL || targetUrl == GEMTEXT_URL

            // Check if input looks like a domain/URL or a search query
            if (!isLocalPage && !targetUrl.contains("://")) {
                val looksLikeUrl = targetUrl.contains(".") && !targetUrl.contains(" ") && !targetUrl.startsWith(".")
                targetUrl = if (looksLikeUrl) {
                    "gemini://$targetUrl"
                } else {
                    settingsManager.getSearchEngine().buildSearchUrl(targetUrl)
                }
            }

            if (targetUrl != currentTab.displayedUrl) dismissSearchForPageReplacement(currentTab)

            var historyVisit: HistoryAddition? = when {
                // Deferred resume: visit already exists from the original load.
                // Retarget it to the submitted URL now, before fetching: on a
                // direct success handleSuccess never retargets (finalUrl ==
                // targetUrl), so without this the entry keeps the query-less
                // prompt (or pre-cert/pre-redirect) URL and Back/Forward to it
                // reloads that URL and re-fires the prompt/cert dialog. A
                // redirect or cert warning afterwards still retargets this
                // same visit to the final URL, keeping one visit per chain.
                // In-place retarget also preserves the forward stack for
                // back/forward-origin resumes. Sensitive loads DO pass a
                // historyAddition (to preserve its created-flag into chained
                // dialogs) but the retarget is suppressed and targetUrl here
                // is the public URL, so the real sensitive URL is never
                // written to history.
                historyAddition != null -> {
                    if (sensitiveUrl == null) {
                        historyAddition.let {
                            currentTab.replaceHistoryVisitUrl(it.visitId, targetUrl)
                        }
                        schedulePersistTabSession()
                    }
                    historyAddition
                }
                addToHistory -> {
                    // Capture the forward stack BEFORE addToHistory truncates
                    // it (only kept if this add creates the new entry and the
                    // load ends in a prompt/cert/backoff dialog; see
                    // ForwardStackSnapshot). Forward visits are pre-existing
                    // public history entries; sensitive loads store only their
                    // masked public target in a visit, so no sensitive query
                    // URL can enter this snapshot.
                    val forwardSnapshot = currentTab.snapshotForwardStack()
                    val addition = currentTab.addToHistory(targetUrl)
                    if (addition.createdNewEntry && forwardSnapshot.isNotEmpty()) {
                        pendingForwardSnapshots[tabId] = ForwardStackSnapshot(
                            generation = requestGeneration,
                            promptVisitId = addition.visitId,
                            visits = forwardSnapshot
                        )
                    }
                    schedulePersistTabSession()
                    addition
                }
                else -> {
                    currentTab.updateUrl(targetUrl)
                    null
                }
            }

            /*
               TODO: probably add sort of a enum in the future if we are going to have more than 1
               gemtext page included with the app
             */
            if (isLocalPage) {
                currentTab.clearServerCertInfo()
                try {
                    currentTab.isLoading = true
                    if (forceReload) {
                        currentTab.error = null
                    }
                    val localContent = withContext(Dispatchers.IO) { loadLocalPage(targetUrl) }
                    val prepared = localContent?.let { prepareGemtext(it, targetUrl) }
                    ensureActive()
                    if (loadingJobs[tabId] != coroutineContext[Job]) {
                        throw CancellationException("Page load superseded")
                    }
                    dismissSearchForPageReplacement(currentTab)
                    currentTab.capsuleIdentity = CapsuleIdentityGenerator.fromUrl(targetUrl)
                    if (prepared != null) {
                        currentTab.rawBody = prepared.rawBody
                        currentTab.content = prepared.content
                        currentTab.title = prepared.title
                        currentTab.error = null
                        currentTab.updateDisplayedUrl(targetUrl)
                        currentTab.cachePage(
                            targetUrl,
                            currentTab.content,
                            currentTab.rawBody,
                            currentTab.title,
                            currentTab.capsuleIdentity
                        )
                        schedulePersistTabSession()
                        deleteTempMediaFiles(replacedContentMediaPaths)
                    } else {
                        handleLoadError(currentTab, targetUrl, GeminiError(
                            statusCode = 0,
                            message = "Local page not found (how?): $targetUrl",
                            isTemporary = false,
                            canRetry = false
                        ))
                        deleteTempMediaFiles(replacedContentMediaPaths)
                    }
                    // Local outcomes never re-promote a snapshot (see
                    // ForwardStackSnapshot lifecycle).
                    discardPendingForwardSnapshot(tabId, requestGeneration)
                    return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Mirror the remote path: a local parse failure shows an
                    // error page instead of crashing, unless superseded.
                    currentCoroutineContext().ensureActive()
                    if (loadingJobs[tabId] != currentCoroutineContext()[Job]) {
                        throw CancellationException("Page load superseded")
                    }
                    discardPendingForwardSnapshot(tabId, requestGeneration)
                    val mappedLocalError = mappedLoadError(e, targetUrl, sensitive = false)
                    handleLoadError(
                        currentTab, targetUrl, GeminiError(
                            statusCode = 0,
                            message = if (mappedLocalError.message == "Connection failed") {
                                "Local page failed to load"
                            } else {
                                mappedLocalError.message
                            },
                            isTemporary = mappedLocalError.isTemporary,
                            canRetry = mappedLocalError.canRetry
                        )
                    )
                    deleteTempMediaFiles(replacedContentMediaPaths)
                } finally {
                    if (loadingJobs[tabId] == coroutineContext[Job]) {
                        currentTab.isLoading = false
                        loadingJobs.remove(tabId)
                    }
                }
            }

            if (!addToHistory && !forceReload) {
                // Null means absent or evicted from the shared bounded cache;
                // fall through and refetch rather than applying a stale body.
                val cached = currentTab.getCachedPage(targetUrl)
                if (cached != null) {
                    discardPendingForwardSnapshot(tabId, requestGeneration)
                    try {
                        dismissSearchForPageReplacement(currentTab)
                        currentTab.applyCachedPage(targetUrl, cached)
                        deleteTempMediaFiles(replacedContentMediaPaths)
                        recordGlobalHistoryOnFirstSuccess(
                            currentTab, targetUrl, addToHistory, historyVisit
                        )
                    } finally {
                        if (loadingJobs[tabId] == coroutineContext[Job]) {
                            currentTab.isLoading = false
                            loadingJobs.remove(tabId)
                        }
                    }
                    return@launch
                }
            }

            currentTab.clearServerCertInfo()
            currentTab.isLoading = true
            currentTab.error = null

            try {
                val uri = URI(targetUrl)
                val selectedAlias = if (identity != null) identity.alias else {
                    certificateManager.findBestMatch(
                        uri.host ?: "",
                        if (uri.port == -1) 1965 else uri.port,
                        uri.path.ifEmpty { "/" }
                    )
                }
                val result = fetchWithRedirects(
                    sensitiveUrl ?: targetUrl,
                    certAlias = selectedAlias,
                    sensitiveReturnUrl = targetUrl.takeIf { sensitiveUrl != null }
                )

                // Check if this job was cancelled while fetching
                ensureActive()

                when (result) {
                    is FetchResult.Success -> {
                        discardPendingForwardSnapshot(tabId, requestGeneration)
                        handleSuccess(
                            result, currentTab, targetUrl, addToHistory,
                            sensitive = sensitiveUrl != null, historyVisit = historyVisit,
                            requestGeneration = requestGeneration
                        )
                        deleteTempMediaFiles(replacedContentMediaPaths)
                    }

                    is FetchResult.InputRequired -> {
                        promotePendingForwardSnapshot(
                            tabId, requestGeneration, historyVisit?.visitId
                        )
                        pendingInputRequests[currentTab.id] = PendingInputRequest(
                            generation = requestGeneration,
                            identity = result.identity
                        )
                        dialogManager.showInputPrompt(
                            result.promptText, result.targetUrl, result.isSensitive,
                            originTabId = currentTab.id,
                            requestGeneration = requestGeneration,
                            historyVisitId = historyVisit?.visitId ?: currentTab.currentHistoryVisitId(),
                            historyCreatedNewEntry = historyVisit?.createdNewEntry ?: false,
                            resumeAddToHistory = addToHistory
                        )
                    }

                    is FetchResult.CertificateWarning -> {
                        discardPendingForwardSnapshot(tabId, requestGeneration)
                        val warning = result.interstitial
                        val pendingUrl = warning.pendingUrl
                        // sensitiveUrl guard: pendingUrl is already masked to the
                        // public target for sensitive loads (so this is normally
                        // a no-op there), and retargetHistoryAfterRedirect
                        // refuses sensitive retargets outright as a backstop.
                        if (sensitiveUrl == null && currentTab.url != pendingUrl) {
                            // Same single-visit coalescing as a successful redirect:
                            // the pending (final) hop replaces the requested URL.
                            retargetHistoryAfterRedirect(
                                currentTab, pendingUrl, addToHistory, historyVisit,
                                sensitive = false
                            )
                        }
                        handleLoadError(currentTab, pendingUrl, GeminiError(
                            statusCode = 0,
                            message = "Certificate warning",
                            isTemporary = false,
                            canRetry = true,
                            certificateInterstitial = warning
                        ))
                        deleteTempMediaFiles(replacedContentMediaPaths)
                    }
                    is FetchResult.CertificateRequired -> {
                        promotePendingForwardSnapshot(
                            tabId, requestGeneration, historyVisit?.visitId
                        )
                        certificateManager.showCertificateRequired(
                            result.statusCode, result.meta, result.url,
                            originTabId = currentTab.id,
                            requestGeneration = requestGeneration,
                            historyVisitId = historyVisit?.visitId ?: currentTab.currentHistoryVisitId(),
                            historyCreatedNewEntry = historyVisit?.createdNewEntry ?: false,
                            resumeAddToHistory = addToHistory
                        )
                    }

                    is FetchResult.SlowDown -> {
                        // The backoff dialog owns the snapshot until the retry
                        // resumes it (or the user cancels the backoff).
                        promotePendingForwardSnapshot(
                            tabId, requestGeneration, historyVisit?.visitId
                        )
                        dialogManager.showBackoff(
                            result.url, result.meta,
                            originTabId = currentTab.id,
                            requestGeneration = requestGeneration,
                            historyVisitId = historyVisit?.visitId ?: currentTab.currentHistoryVisitId(),
                            historyCreatedNewEntry = historyVisit?.createdNewEntry ?: false,
                            resumeAddToHistory = addToHistory
                        )
                    }
                    is FetchResult.Error -> {
                        // Status 51 (Not Found) is a plain error page, even when
                        // identities exist: the user can assign an identity
                        // explicitly via the identity button and refresh. Only
                        // genuine 60/61/62 responses open the certificate picker
                        // (FetchResult.CertificateRequired above).
                        discardPendingForwardSnapshot(tabId, requestGeneration)
                        handleLoadError(currentTab, targetUrl, result.error)
                        deleteTempMediaFiles(replacedContentMediaPaths)
                    }
                }
            } catch (e: CancellationException) {
                // Don't treat cancellation as an error - just let it propagate
                throw e
            } catch (e: Exception) {
                // A failure racing supersession must not clobber the newer
                // load's page with this load's error state.
                currentCoroutineContext().ensureActive()
                if (loadingJobs[tabId] != currentCoroutineContext()[Job]) {
                    throw CancellationException("Page load superseded")
                }
                discardPendingForwardSnapshot(tabId, requestGeneration)
                val mappedError = mappedLoadError(
                    e,
                    urlForHost = targetUrl,
                    sensitive = sensitiveUrl != null
                )
                handleLoadError(
                    currentTab, targetUrl, GeminiError(
                        statusCode = 0,
                        message = mappedError.message,
                        isTemporary = mappedError.isTemporary,
                        canRetry = mappedError.canRetry
                    )
                )
                deleteTempMediaFiles(replacedContentMediaPaths)
                if (sensitiveUrl == null) Log.e("BrowserViewModel", "Failed to load page: ${currentTab.url}", e)
            } finally {
                // Only update state if this is still the active job for this tab
                if (loadingJobs[tabId] == coroutineContext[Job]) {
                    currentTab.isLoading = false
                    loadingJobs.remove(tabId)
                }
            }
        }
        loadingJobs[tabId] = job
        job.start()
    }

    fun onLinkClick(linkUrl: String) {
        try {
            val currentTab = activeTab ?: return
            val resolvedUrl = resolveUrl(linkUrl, currentTab.url)
            val resolvedUri = URI(resolvedUrl)
            // Trailing-'?' links are fetched first (below) so the server's
            // own 10/11 response supplies the real prompt text, Lagrange
            // style. '%s' template links cannot be fetched without input to
            // substitute, so they keep the local generic prompt (limitation:
            // no server prompt text for templates).
            val isTemplateInput = linkUrl.contains("%s")
            val isTrailingInput = linkUrl.endsWith("?") && !isTemplateInput

            val scheme = resolvedUri.scheme?.lowercase()
            if (scheme == "http" || scheme == "https") {
                openExternalUrl(resolvedUri.toString())
                return
            }

            val isGemini = scheme == null || scheme == "gemini"
            if (isTrailingInput && isGemini) {
                // Fetch-first: load the stripped base URL as a fresh history
                // visit. The server's 10/11 response then drives the normal
                // FetchResult.InputRequired producer (real prompt text,
                // historyVisit/historyCreated/resumeAddToHistory carried);
                // submit resumes that visit (retargeted to the submitted
                // URL), cancel removes the phantom fresh visit and restores
                // the truncated forward stack, cert-required chains resume
                // the same visit, and a direct 20 just loads the page. URI
                // resolution may already have dropped the trailing '?', in
                // which case removeSuffix is a no-op.
                val baseUrl = resolvedUrl.removeSuffix("?")
                currentTab.updateUrl(baseUrl)
                loadPage(addToHistory = true)
                return
            }
            if (isTemplateInput && isGemini) {
                val generation = currentLoadGeneration(currentTab.id)
                pendingInputRequests[currentTab.id] = PendingInputRequest(
                    generation = generation,
                    identity = null
                )
                dialogManager.showInputPrompt(
                    promptText = "Input required",
                    targetUrl = resolvedUrl,
                    isSensitive = false,
                    originTabId = currentTab.id,
                    requestGeneration = generation
                )
                return
            }

            currentTab.updateUrl(resolvedUrl)
            loadPage(addToHistory = true)
        } catch (e: Exception) {
            // Parser detail stays in the log; the error page shows only the
            // short message (this failure is deterministic: no Try Again).
            Log.e("BrowserViewModel", "Invalid link clicked", e)
            activeTab?.let { tab ->
                dismissSearchForPageReplacement(tab)
                tab.error = GeminiError(
                    statusCode = 0,
                    message = "Invalid address",
                    isTemporary = false,
                    canRetry = false
                )
            }
        }
    }

    private fun openExternalUrl(url: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, url.toUri()).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            getApplication<Application>().startActivity(intent)
        } catch (e: Exception) {
            Log.e("BrowserViewModel", "Failed to open external URL: $url", e)
        }
    }

    fun goBack() {
        if (activeTab?.goBack() != null) {
            schedulePersistTabSession()
            loadPage(addToHistory = false)
        }
    }

    fun goForward() {
        if (activeTab?.goForward() != null) {
            schedulePersistTabSession()
            loadPage(addToHistory = false)
        }
    }

    fun reload() = loadPage(addToHistory = false, forceReload = true)

    fun goHome() {
        val homePage = settingsManager.getHomePage()
        // A blank/whitespace configured home page must not become a search
        // with an empty query; fall back to the built-in home page.
        activeTab?.updateUrl(homePage.ifBlank { HOME_URL })
        loadPage(addToHistory = true)
    }

    fun setCurrentPageAsHome() {
        activeTab?.url?.let { url: String -> settingsManager.setCurrentPageAsHome(url) }
    }

    // Settings delegation
    fun showSettingsScreen() = settingsManager.showScreen()
    fun dismissSettingsScreen() = settingsManager.dismissScreen()
    fun updateThemeMode(mode: ThemeMode) = settingsManager.updateThemeMode(mode)
    fun updateFontSize(size: FontSize) = settingsManager.updateFontSize(size)
    fun updateSearchEngine(engine: SearchEngine) = settingsManager.updateSearchEngine(engine)
    fun setHomePage(url: String) = settingsManager.setHomePage(url)
    fun updateDeveloperMode(enabled: Boolean) {
        settingsManager.updateDeveloperMode(enabled)
        if (!enabled) {
            consoleManager.dismissConsole()
            logcatReader.stop()
        }
    }

    // Image handling
    fun openImageInNewTab(imageUrl: String) {
        dismissTabTransientState()
        tabManager.openImageInNewTab(imageUrl)
        activeTab?.id?.let { dialogManager.promotePendingPromptForTab(it) }
        loadPage(addToHistory = true)
    }

    // Bookmark delegation
    fun toggleBookmark(view: View? = null, density: Density? = null) {
        val currentTab = activeTab ?: return
        // While a load is in flight, url/title still describe different
        // pages (requested vs displayed); ignore the toggle instead of
        // bookmarking that mismatched pair.
        if (currentTab.isLoading) return
        // Bookmark the DISPLAYED page pair consistently: displayed URL and
        // the title belonging to it, not the requested tab.url with the
        // previous page's title during a pending navigation.
        val displayedUrl = currentTab.displayedUrl.ifBlank { currentTab.url }
        val displayedTitle = currentTab.getPageTitle(displayedUrl) ?: currentTab.title
        bookmarkManager.toggle(displayedUrl, displayedTitle, view, density)
    }

    fun removeBookmark(url: String) = bookmarkManager.remove(url)
    fun navigateToBookmark(bookmark: Bookmark) {
        activeTab?.updateUrl(bookmark.url)
        loadPage(addToHistory = true)
        bookmarkManager.dismissScreen()
    }

    fun showBookmarksScreen() = bookmarkManager.showScreen()
    fun dismissBookmarksScreen() = bookmarkManager.dismissScreen()

    // History delegation
    fun navigateToHistoryEntry(entry: HistoryEntry) {
        activeTab?.updateUrl(entry.url)
        loadPage(addToHistory = true)
        historyManager.dismissScreen()
    }

    fun clearHistory() = historyManager.clear()
    fun showHistoryScreen() = historyManager.showScreen()
    fun dismissHistoryScreen() = historyManager.dismissScreen()

    // Menu
    fun showMenuDropdown() {
        panelState = panelState.copy(showMenu = true)
    }

    fun dismissMenu() {
        panelState = panelState.copy(showMenu = false)
    }

    // Tab switcher visibility is ViewModel-owned like the other panels:
    // retained across rotation, reset on process death, so it cannot
    // reopen over blank previews of freshly restored tabs.
    fun showTabSwitcher() {
        panelState = panelState.copy(showTabSwitcher = true, showMenu = false)
    }

    fun dismissTabSwitcher() {
        panelState = panelState.copy(showTabSwitcher = false)
    }

    // Certificate insanity (delegation)
    fun showCertificatesScreen() = certificateManager.showScreen()
    fun dismissCertificatesScreen() = certificateManager.dismissScreen()

    fun selectCertificate(certificate: ClientCertificate) {
        val state = dialogManager.getState().certificateRequired ?: return
        certificateManager.selectCertificate(
            certificate, state.url, state.originTabId, state.requestGeneration,
            state.historyVisitId, state.historyCreatedNewEntry, state.resumeAddToHistory
        )
    }

    fun showCertificateGenerationDialog() = certificateManager.showGenerationDialog()
    fun dismissCertificateGenerationDialog() = certificateManager.dismissGenerationDialog()
    fun generateIdentity(params: IdentityParams) {
        // Bind the (asynchronous) generation to the tab active now; if a
        // certificate-required request is pending, CertificateManager
        // prefers that request's originating tab/generation.
        val tab = activeTab
        certificateManager.generateIdentity(
            params,
            originTabId = tab?.id,
            requestGeneration = tab?.let { currentLoadGeneration(it.id) } ?: 0L
        )
    }

    fun showIdentityMenuSheet() = certificateManager.showIdentityMenu()
    fun dismissIdentityMenu() = certificateManager.dismissIdentityMenu()
    fun showNewIdentityForDomain() = certificateManager.showNewIdentityForDomain()

    fun showIdentityUsageDialog(certificate: ClientCertificate) {
        activeTab?.url?.let { url: String -> certificateManager.showUsageDialog(certificate, url) }
    }

    fun dismissIdentityUsageDialog() = certificateManager.dismissUsageDialog()
    fun setIdentityUsage(alias: String, usage: IdentityUsage?) =
        certificateManager.setUsage(alias, usage)

    fun getCurrentHost(): String =
        activeTab?.url?.let { url: String -> certificateManager.getCurrentHost(url) } ?: ""

    fun getCurrentPath(): String =
        activeTab?.url?.let { url: String -> certificateManager.getCurrentPath(url) } ?: "/"

    fun dismissCertificateRequired() {
        val state = dialogState.certificateRequired
        certificateManager.dismissCertificateRequired()
        // User-cancel equivalent of dismissInputPrompt: same restore (see
        // restoreDisplayedPageAfterPromptCancel). Certificate selection does
        // NOT come through here (CertificateManager.selectCertificate dismisses
        // via the manager, then resumes the load), so resumes are unaffected.
        if (state != null) {
            resolveOriginTab(state.originTabId, state.requestGeneration)?.let { tab ->
                restoreDisplayedPageAfterPromptCancel(
                    tab, state.historyVisitId, state.historyCreatedNewEntry, state.url,
                    state.requestGeneration,
                    fromBackForwardResume = !state.resumeAddToHistory
                )
            }
        }
    }
    fun toggleCertificateActive(alias: String, isActive: Boolean) =
        certificateManager.toggleActive(alias, isActive)

    fun deleteCertificate(alias: String) = certificateManager.delete(alias)
    fun showCertificateDetails(certificate: ClientCertificate) =
        certificateManager.showDetails(certificate)

    fun dismissCertificateDetails() = certificateManager.dismissDetails()

    fun showConnectionInfo() = certificateManager.showConnectionInfo(activeTab?.currentServerCertInfo)

    // Identity Import/Export
    fun showIdentityImportDialog() {
        dialogManager.updateState(dialogManager.getState().copy(showIdentityImport = true))
    }

    fun dismissIdentityImportDialog() {
        dialogManager.updateState(dialogManager.getState().copy(showIdentityImport = false))
    }

    fun parseIdentityPem(pemData: String, passphrase: String?, onResult: (ImportResult) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = certificateManager.parseIdentityPem(pemData, passphrase)
            withContext(Dispatchers.Main) {
                onResult(result)
            }
        }
    }

    fun importIdentity(
        pemData: String,
        passphrase: String?,
        onResult: (success: Boolean, errorMessage: String?) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = certificateManager.importIdentity(pemData, passphrase)
            withContext(Dispatchers.Main) {
                when (result) {
                    is IdentityImportStoreResult.Success -> onResult(true, null)
                    is IdentityImportStoreResult.NeedsPassphrase -> {
                        onResult(false, getApplication<Application>().getString(R.string.identity_import_error_incorrect_passphrase))
                    }

                    is IdentityImportStoreResult.Error -> onResult(false, result.message)
                }
            }
        }
    }

    fun checkDuplicateIdentity(fingerprint: String): ClientCertificate? {
        return certificateManager.checkDuplicateIdentity(fingerprint)
    }

    fun replaceIdentity(
        existingAlias: String,
        newPemData: String,
        passphrase: String?,
        onResult: (success: Boolean, errorMessage: String?) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = certificateManager.importIdentity(
                pemData = newPemData,
                passphrase = passphrase,
                replaceAlias = existingAlias
            )
            withContext(Dispatchers.Main) {
                when (result) {
                    is IdentityImportStoreResult.Success -> onResult(true, null)
                    is IdentityImportStoreResult.NeedsPassphrase -> {
                        onResult(false, getApplication<Application>().getString(R.string.identity_import_error_incorrect_passphrase))
                    }

                    is IdentityImportStoreResult.Error -> onResult(false, result.message)
                }
            }
        }
    }

    fun exportIdentity(certificate: ClientCertificate, targetUri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val exportResult = runCatching {
                val pem = certificateManager.exportIdentity(certificate.alias)
                    ?: throw IllegalStateException("No identity data available for export")
                val output = getApplication<Application>()
                    .contentResolver
                    .openOutputStream(targetUri, "wt")
                    ?: throw IllegalStateException("Failed to open export destination")
                output.bufferedWriter(Charsets.UTF_8).use { writer ->
                    writer.write(pem)
                }
            }
            withContext(Dispatchers.Main) {
                val message = if (exportResult.isSuccess) {
                    getApplication<Application>().getString(R.string.identity_export_success)
                } else {
                    getApplication<Application>().getString(R.string.identity_export_failed)
                }
                snackbarHostState.showSnackbar(
                    message,
                    duration = if (exportResult.isFailure) SnackbarDuration.Long else SnackbarDuration.Short
                )
            }
        }
    }

    // Link context
    fun openLinkInNewTab(url: String) {
        tabManager.openInNewTab(resolveUrl(url))
    }

    fun copyLinkToClipboard(url: String) {
        val clip = ClipData.newPlainText("Gemini Link", url)
        clipboardManager.setPrimaryClip(clip)
        viewModelScope.launch {
            snackbarHostState.showSnackbar(getApplication<Application>().getString(R.string.link_copied_to_clipboard))
        }
    }

    // Backoff
    fun cancelBackoff() {
        // Cancelling the retry abandons the snapshot the backoff dialog was
        // owning; the next navigation in that tab would discard it anyway.
        dialogState.backoff?.originTabId?.let { discardForwardSnapshots(it) }
        dialogManager.cancelBackoff()
    }

    // Embedded media loading (Lagrange-style!)
    fun loadEmbeddedMedia(itemId: Int) {
        val tab = activeTab ?: return
        val tabId = tab.id
        val baseDisplayedUrl = tab.displayedUrl.ifBlank { tab.url }
        val media = tab.content.firstOrNull {
            it is GeminiContent.EmbeddedMedia && it.id == itemId
        } as? GeminiContent.EmbeddedMedia ?: return
        // Newer user load intent supersedes any in-flight download's pending
        // auto-play; the completion below captures this generation.
        playGeneration++
        val enqueuePlayGeneration = playGeneration
        val loadingJobKey = embeddedMediaJobKey(tabId, itemId)
        cancelEmbeddedMediaLoadingJob(loadingJobKey)
        val resolvedUrl = resolveUrl(media.url, baseDisplayedUrl)
        val certAlias = try {
            val resolvedUri = URI(resolvedUrl)
            certificateManager.findBestMatch(
                resolvedUri.host ?: "",
                if (resolvedUri.port == -1) 1965 else resolvedUri.port,
                resolvedUri.path ?: "/"
            )
        } catch (_: URISyntaxException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
        val cacheKey = buildEmbeddedMediaCacheKey(resolvedUrl, certAlias)
        embeddedMediaCache.get(cacheKey)?.let { cached ->
            updateEmbeddedMedia(
                tab = tab,
                itemId = itemId,
                expectedDisplayedUrl = baseDisplayedUrl,
                expectedStates = setOf(
                    GeminiContent.EmbeddedMediaState.COLLAPSED,
                    GeminiContent.EmbeddedMediaState.ERROR,
                    GeminiContent.EmbeddedMediaState.LOADING
                )
            ) { item ->
                item.copy(
                    state = GeminiContent.EmbeddedMediaState.LOADED,
                    mimeType = cached.mimeType,
                    data = cached.data,
                    errorMessage = null
                )
            }
            return
        }
 
        val job = viewModelScope.launch {
            try {
                val markedLoading = updateEmbeddedMedia(
                    tab = tab,
                    itemId = itemId,
                    expectedDisplayedUrl = baseDisplayedUrl,
                    expectedStates = setOf(
                        GeminiContent.EmbeddedMediaState.COLLAPSED,
                        GeminiContent.EmbeddedMediaState.ERROR,
                        GeminiContent.EmbeddedMediaState.LOADING
                    )
                ) { item ->
                    item.copy(
                        state = GeminiContent.EmbeddedMediaState.LOADING,
                        errorMessage = null,
                        downloadProgress = null
                    )
                }
                if (!markedLoading) {
                    return@launch
                }

                loadEmbeddedMediaToFile(
                    tab, itemId, baseDisplayedUrl, resolvedUrl, certAlias, cacheKey, media,
                    enqueuePlayGeneration
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateEmbeddedMedia(
                    tab = tab,
                    itemId = itemId,
                    expectedDisplayedUrl = baseDisplayedUrl,
                    expectedStates = setOf(GeminiContent.EmbeddedMediaState.LOADING)
                ) { item ->
                    item.copy(
                        state = GeminiContent.EmbeddedMediaState.ERROR,
                        errorMessage = mappedLoadError(e, urlForHost = resolvedUrl, sensitive = false).message,
                        downloadProgress = null
                    )
                }
            } finally {
                if (embeddedMediaLoadingJobs[loadingJobKey] == coroutineContext[Job]) {
                    embeddedMediaLoadingJobs.remove(loadingJobKey)
                }
            }
        }
        embeddedMediaLoadingJobs[loadingJobKey] = job
    }

    @Suppress("TooGenericExceptionCaught", "LongParameterList")
    private suspend fun loadEmbeddedMediaToFile(
        tab: TabState,
        itemId: Int,
        expectedDisplayedUrl: String,
        resolvedUrl: String,
        certAlias: String?,
        cacheKey: String,
        media: GeminiContent.EmbeddedMedia,
        enqueuePlayGeneration: Long
    ) {
        var fileToDelete: File? = null
        try {
            val tempFile = withContext(Dispatchers.IO) {
                val appCacheDir = getApplication<Application>().cacheDir
                val mediaCacheDir = File(appCacheDir, "media")
                val cacheDir = if (mediaCacheDir.mkdirs() || mediaCacheDir.isDirectory) {
                    mediaCacheDir
                } else {
                    Log.w("BrowserViewModel", "Failed to create media cache dir, falling back to app cacheDir")
                    appCacheDir
                }
                File.createTempFile("media_", ".tmp", cacheDir).also { fileToDelete = it }
            }
            var lastReportedBytes = 0L
            var lastReportedAtMs: Long? = null
            when (val result = fetchEmbeddedMediaWithRedirects(
                initialUrl = resolvedUrl,
                certAlias = certAlias,
                outputFile = tempFile,
                onProgress = { bytesRead ->
                    // At most one progress-driven recomposition per 250ms (and per 16KiB);
                    // dropped ticks are superseded by a later tick or the terminal
                    // LOADED/ERROR update below, which clears downloadProgress.
                    val nowMs = SystemClock.uptimeMillis()
                    val lastAtMs = lastReportedAtMs
                    if (bytesRead - lastReportedBytes >= 16384L &&
                        (lastAtMs == null || nowMs - lastAtMs >= 250L)
                    ) {
                        lastReportedBytes = bytesRead
                        lastReportedAtMs = nowMs
                        viewModelScope.launch(Dispatchers.Main.immediate) {
                            updateEmbeddedMedia(
                                tab = tab,
                                itemId = itemId,
                                expectedDisplayedUrl = expectedDisplayedUrl,
                                expectedStates = setOf(GeminiContent.EmbeddedMediaState.LOADING)
                            ) { item ->
                                item.copy(
                                    downloadProgress = GeminiContent.DownloadProgress(
                                        fraction = (kotlin.math.ln(1f + bytesRead.toFloat()) / kotlin.math.ln(1f + DEFAULT_MAX_RESPONSE_BODY_BYTES.toFloat())).coerceAtMost(0.95f),
                                        bytesRead = bytesRead
                                    )
                                )
                            }
                        }
                    }
                }
            )) {
                is EmbeddedMediaFetchResult.Success -> {
                    val mimeType = result.response.meta.lowercase().split(";").first().trim()
                    val resolvedMimeType = mimeType.ifBlank { media.mimeType }
                    val mediaType = resolvedMimeType.substringBefore("/")

                    val imageBytes = if (mediaType == "image") {
                        withContext(Dispatchers.IO) {
                            if (tempFile.length() <= IMAGE_IN_MEMORY_MAX_BYTES) tempFile.readBytes() else null
                        }
                    } else {
                        null
                    }

                    if (imageBytes != null) {
                        val stableData = StableByteArray(imageBytes)
                        embeddedMediaCache.put(cacheKey, stableData, resolvedMimeType)
                        updateEmbeddedMedia(
                            tab = tab,
                            itemId = itemId,
                            expectedDisplayedUrl = expectedDisplayedUrl,
                            expectedStates = setOf(GeminiContent.EmbeddedMediaState.LOADING)
                        ) { item ->
                            item.copy(
                                state = GeminiContent.EmbeddedMediaState.LOADED,
                                mimeType = resolvedMimeType,
                                data = stableData,
                                dataFilePath = null,
                                errorMessage = null,
                                downloadProgress = null
                            )
                        }
                    } else {
                        val updated = updateEmbeddedMedia(
                            tab = tab,
                            itemId = itemId,
                            expectedDisplayedUrl = expectedDisplayedUrl,
                            expectedStates = setOf(GeminiContent.EmbeddedMediaState.LOADING)
                        ) { item ->
                            item.copy(
                                state = GeminiContent.EmbeddedMediaState.LOADED,
                                mimeType = resolvedMimeType,
                                dataFilePath = tempFile.absolutePath,
                                data = null,
                                errorMessage = null,
                                downloadProgress = null
                            )
                        }
                        if (updated) {
                            fileToDelete = null
                            // Auto-play only when the originating tab is still
                            // active AND no newer user play/load action has
                            // happened since enqueue; otherwise the item stays
                            // simply marked loaded (above) without playing.
                            val mayAutoPlay = tab.id == activeTabId &&
                                enqueuePlayGeneration == playGeneration
                            if (mayAutoPlay && (mediaType == "audio" || mediaType == "video")) {
                                val started = playerManager.playFromFile(
                                    tempFile, resolvedMimeType, "${tab.id}:${itemId}"
                                )
                                currentPlaybackIsVideo = started && mediaType == "video"
                            }
                        }
                    }
                }

                is EmbeddedMediaFetchResult.Error -> {
                    updateEmbeddedMedia(
                        tab = tab,
                        itemId = itemId,
                        expectedDisplayedUrl = expectedDisplayedUrl,
                        expectedStates = setOf(GeminiContent.EmbeddedMediaState.LOADING)
                    ) { item ->
                        item.copy(
                            state = GeminiContent.EmbeddedMediaState.ERROR,
                            errorMessage = result.message,
                            downloadProgress = null
                        )
                    }
                }
            }
        } finally {
            fileToDelete?.let { file ->
                withContext(NonCancellable + Dispatchers.IO) {
                    file.delete()
                }
            }
        }
    }

    fun playEmbeddedMedia(itemId: Int) {
        val tab = activeTab ?: return
        val media = tab.content.firstOrNull {
            it is GeminiContent.EmbeddedMedia && it.id == itemId
        } as? GeminiContent.EmbeddedMedia ?: return
        if (media.state != GeminiContent.EmbeddedMediaState.LOADED) return

        // A user play action supersedes any in-flight download's auto-play.
        playGeneration++
        val filePath = media.dataFilePath
        if (filePath != null) {
            val started = playerManager.playFromFile(File(filePath), media.mimeType, "${tab.id}:${itemId}")
            currentPlaybackIsVideo = started && media.mimeType.startsWith("video/")
        } else {
            val data = media.data?.bytes ?: return
            playerManager.play(data, media.mimeType, "${tab.id}:${itemId}")
            currentPlaybackIsVideo = media.mimeType.startsWith("video/")
        }
    }

    fun collapseEmbeddedMedia(itemId: Int) {
        val tab = activeTab ?: return
        // Delete temp file if media was loaded from disk
        val media = tab.content.firstOrNull {
            it is GeminiContent.EmbeddedMedia && it.id == itemId
        } as? GeminiContent.EmbeddedMedia
        if (media != null && playerManager.currentMediaKey == "${tab.id}:${media.id}") {
            releasePlayer()
        }
        media?.dataFilePath?.let { path ->
            File(path).delete()
        }
        cancelEmbeddedMediaLoadingJob(tab.id, itemId)
        updateEmbeddedMedia(tab, itemId) { item ->
            item.copy(
                state = GeminiContent.EmbeddedMediaState.COLLAPSED,
                data = null,
                dataFilePath = null,
                errorMessage = null
            )
        }
    }

    fun downloadEmbeddedMedia(url: String, data: StableByteArray?, dataFilePath: String?, mimeType: String) {
        val fileName = DownloadUtils.suggestFileName(url, mimeType)
        viewModelScope.launch(Dispatchers.IO) {
            val sourceFile = dataFilePath?.let { File(it).takeIf { f -> f.exists() } }
            val result = if (sourceFile != null) {
                DownloadUtils.saveToDownloads(
                    context = getApplication(),
                    sourceFile = sourceFile,
                    fileName = fileName,
                    mimeType = mimeType
                )
            } else {
                val bytes = data?.bytes
                if (bytes == null) {
                    withContext(Dispatchers.Main) {
                        snackbarHostState.showSnackbar(
                            getApplication<Application>().getString(R.string.embedded_media_download_unavailable, fileName),
                            duration = SnackbarDuration.Long
                        )
                    }
                    return@launch
                }
                DownloadUtils.saveToDownloads(
                    context = getApplication(),
                    data = bytes,
                    fileName = fileName,
                    mimeType = mimeType
                )
            }
            withContext(Dispatchers.Main) {
                snackbarHostState.showSnackbar(
                    result.fold(
                        onSuccess = { "Saved to $it" },
                        onFailure = { "Download failed: ${it.message}" }
                    ),
                    duration = if (result.isFailure) SnackbarDuration.Long else SnackbarDuration.Short
                )
            }
        }
    }

    private fun resolveUrl(
        url: String,
        baseUrl: String? = null
    ): String {
        val effectiveBaseUrl = baseUrl ?: run {
            val current = activeTab
            current?.displayedUrl?.ifBlank { current.url } ?: url
        }
        return try {
            if (effectiveBaseUrl.isBlank()) {
                return url
            }
            GeminiUri.resolveReference(effectiveBaseUrl, url) ?: url
        } catch (_: Exception) {
            url
        }
    }

    private fun embeddedMediaJobKey(tabId: String, itemId: Int): String {
        return "$tabId:$itemId"
    }

    private fun cancelEmbeddedMediaLoadingJob(tabId: String, itemId: Int) {
        cancelEmbeddedMediaLoadingJob(embeddedMediaJobKey(tabId, itemId))
    }

    private fun cancelEmbeddedMediaLoadingJob(jobKey: String) {
        embeddedMediaLoadingJobs.remove(jobKey)?.cancel()
    }

    private fun cancelEmbeddedMediaJobsForTab(tabId: String) {
        val tabPrefix = "$tabId:"
        val iterator = embeddedMediaLoadingJobs.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key.startsWith(tabPrefix)) {
                entry.value.cancel()
                iterator.remove()
            }
        }
    }

    private fun buildEmbeddedMediaCacheKey(resolvedUrl: String, certAlias: String?): String {
        return if (certAlias.isNullOrBlank()) {
            resolvedUrl
        } else {
            "$resolvedUrl|$certAlias"
        }
    }

    private fun updateEmbeddedMedia(
        tab: TabState,
        itemId: Int,
        expectedDisplayedUrl: String? = null,
        expectedStates: Set<GeminiContent.EmbeddedMediaState>? = null,
        transform: (GeminiContent.EmbeddedMedia) -> GeminiContent.EmbeddedMedia
    ): Boolean {
        if (tabManager.tabs.none { it.id == tab.id }) {
            return false
        }
        val effectiveDisplayedUrl = tab.displayedUrl.ifBlank { tab.url }
        if (expectedDisplayedUrl != null && effectiveDisplayedUrl != expectedDisplayedUrl) {
            return false
        }
        var replaced = false
        tab.content = tab.content.map { item ->
            if (!replaced && item is GeminiContent.EmbeddedMedia && item.id == itemId) {
                if (expectedStates != null && item.state !in expectedStates) {
                    item
                } else {
                    replaced = true
                    transform(item)
                }
            } else {
                item
            }
        }.toImmutableList()
        return replaced
    }
 
    private suspend fun fetchEmbeddedMediaWithRedirects(
        initialUrl: String,
        certAlias: String?,
        maxRedirects: Int = 5,
        onProgress: ((bytesRead: Long) -> Unit)? = null,
        outputFile: File? = null
    ): EmbeddedMediaFetchResult {
        val app = getApplication<Application>()
        return followRedirects(
            initialUrl = initialUrl,
            certAlias = certAlias,
            maxRedirects = maxRedirects,
            onProgress = onProgress,
            outputFile = outputFile,
            mapResult = { result, _, _ ->
                when (result) {
                    is GeminiFetchResult.Success -> {
                        val response = result.response
                        when (response.status) {
                            in 20..29 -> {
                                RedirectLoopResult.Complete(
                                    EmbeddedMediaFetchResult.Success(response)
                                )
                            }

                            in 30..39 -> {
                                RedirectLoopResult.Redirect(
                                    statusCode = response.status,
                                    targetUrl = response.meta
                                )
                            }

                            in 10..19 -> {
                                val prompt = response.meta.ifBlank {
                                    app.getString(R.string.embedded_media_error_no_prompt)
                                }
                                RedirectLoopResult.Complete(
                                    EmbeddedMediaFetchResult.Error(
                                        app.getString(R.string.embedded_media_error_input_required, prompt)
                                    )
                                )
                            }

                            44 -> {
                                val meta = response.meta.ifBlank {
                                    app.getString(R.string.embedded_media_error_no_retry_hint)
                                }
                                RedirectLoopResult.Complete(
                                    EmbeddedMediaFetchResult.Error(
                                        app.getString(R.string.embedded_media_error_slow_down, meta)
                                    )
                                )
                            }

                            in 40..49 -> {
                                RedirectLoopResult.Complete(
                                    EmbeddedMediaFetchResult.Error(
                                        app.getString(
                                            R.string.embedded_media_error_temporary_failure,
                                            response.status,
                                            response.meta
                                        )
                                    )
                                )
                            }

                            in 50..59 -> {
                                RedirectLoopResult.Complete(
                                    EmbeddedMediaFetchResult.Error(
                                        app.getString(
                                            R.string.embedded_media_error_permanent_failure,
                                            response.status,
                                            response.meta
                                        )
                                    )
                                )
                            }

                            else -> {
                                val meta = response.meta.ifBlank {
                                    app.getString(R.string.embedded_media_error_unknown_status)
                                }
                                RedirectLoopResult.Complete(
                                    EmbeddedMediaFetchResult.Error(
                                        app.getString(
                                            R.string.embedded_media_error_unexpected_status,
                                            response.status,
                                            meta
                                        )
                                    )
                                )
                            }
                        }
                    }

                    else -> {
                        RedirectLoopResult.Complete(
                            EmbeddedMediaFetchResult.Error(formatEmbeddedMediaFetchError(result))
                        )
                    }
                }
            },
            onInvalidRedirect = { _, message ->
                EmbeddedMediaFetchResult.Error(message)
            },
            onTooManyRedirects = { redirectLimit ->
                EmbeddedMediaFetchResult.Error(
                    app.getString(R.string.embedded_media_error_too_many_redirects, redirectLimit)
                )
            }
        )
    }

    private suspend fun <T> followRedirects(
        initialUrl: String,
        certAlias: String?,
        maxRedirects: Int,
        onProgress: ((bytesRead: Long) -> Unit)? = null,
        outputFile: File? = null,
        sensitive: Boolean = false,
        mapResult: (result: GeminiFetchResult, currentUrl: String, currentAlias: String?) -> RedirectLoopResult<T>,
        onInvalidRedirect: (statusCode: Int, message: String) -> T,
        onTooManyRedirects: (redirectLimit: Int) -> T
    ): T {
        var currentUrl = initialUrl
        var currentAlias = certAlias
        var crossedOrigin = false
        // Counts redirect RESPONSES, independently of fetches: the initial
        // fetch plus one fetch per redirect followed. The loop only fails
        // when a (maxRedirects + 1)-th redirect response arrives, so exactly
        // maxRedirects redirects still get their terminal fetch.
        var redirectCount = 0

        while (true) {
            val fetchResult = if (outputFile != null) {
                client.fetchToFile(currentUrl, outputFile, currentAlias, onProgress)
            } else {
                client.fetch(currentUrl, currentAlias, onProgress, sensitive = sensitive)
            }
            currentCoroutineContext().ensureActive()

            when (val mapped = mapResult(fetchResult, currentUrl, currentAlias)) {
                is RedirectLoopResult.Complete -> return mapped.value
                is RedirectLoopResult.Redirect -> {
                    val targetUrl = mapped.targetUrl
                    if (targetUrl.isBlank()) {
                        return onInvalidRedirect(mapped.statusCode, "Empty redirect target")
                    }
                    val currentUri = URI(currentUrl)
                    val destinationString = GeminiUri.resolveReference(currentUrl, targetUrl)
                    if (destinationString == null) {
                        // Parser detail stays out of the user message.
                        if (!sensitive) Log.w("BrowserViewModel", "Invalid redirect target")
                        return onInvalidRedirect(mapped.statusCode, "Invalid redirect target")
                    }
                    val destination = try {
                        URI(destinationString)
                    } catch (e: URISyntaxException) {
                        // Parser detail stays out of the user message.
                        if (!sensitive) Log.w("BrowserViewModel", "Invalid redirect target", e)
                        return onInvalidRedirect(mapped.statusCode, "Invalid redirect target")
                    }
                    if (!destination.scheme.equals("gemini", ignoreCase = true) || destination.host == null) {
                        return onInvalidRedirect(mapped.statusCode, "Redirect destination must be a Gemini URL")
                    }
                    crossedOrigin = crossedOrigin || !GeminiUri.sameOrigin(currentUri, destination)
                    if (sensitive && crossedOrigin) {
                        return onInvalidRedirect(mapped.statusCode, "Sensitive requests cannot redirect to another origin")
                    }
                    // Count this redirect response before following it. The
                    // (maxRedirects + 1)-th redirect response is the only one
                    // that fails with too-many-redirects, and it is detected
                    // here, on its arrival, without fetching its target.
                    redirectCount++
                    if (redirectCount > maxRedirects) {
                        return onTooManyRedirects(maxRedirects)
                    }
                    // A cross-origin redirect proceeds anonymously. The destination can ask
                    // the user to select an identity through the normal certificate picker.
                    currentAlias = currentAlias?.takeUnless { crossedOrigin }?.let {
                        if (currentUri.rawPath.ifEmpty { "/" } == destination.rawPath.ifEmpty { "/" }) it
                        else certificateManager.findBestMatch(
                            destination.host,
                            if (destination.port == -1) 1965 else destination.port,
                            destination.path.ifEmpty { "/" }
                        )
                    }
                    currentUrl = destination.toString()
                }
            }
        }
    }

    private fun formatEmbeddedMediaFetchError(result: GeminiFetchResult): String {
        val app = getApplication<Application>()
        return when (result) {
            is GeminiFetchResult.CertificateWarning ->
                "Certificate warning for ${result.interstitial.warning.origin}"

            is GeminiFetchResult.CertificateRequired -> {
                if (result.meta.isNotBlank()) {
                    app.getString(
                        R.string.embedded_media_error_client_cert_required_with_meta,
                        result.statusCode,
                        result.meta
                    )
                } else {
                    app.getString(R.string.embedded_media_error_client_cert_required, result.statusCode)
                }
            }

            is GeminiFetchResult.Error ->
                mappedLoadError(result.exception, urlForHost = null, sensitive = false).message

            is GeminiFetchResult.Success -> app.getString(R.string.embedded_media_error_failed_to_load_media)
        }
    }

}
