package mysh.dev.gemcap.ui.model

import androidx.compose.runtime.Stable
import androidx.core.net.toUri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import mysh.dev.gemcap.domain.CapsuleIdentity
import mysh.dev.gemcap.domain.GeminiContent
import mysh.dev.gemcap.domain.GeminiConstants.GEMTEXT_URL
import mysh.dev.gemcap.domain.GeminiConstants.HOME_URL
import mysh.dev.gemcap.domain.GeminiError
import mysh.dev.gemcap.domain.ServerCertInfo
import java.io.File
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Cached page data for instant back/forward navigation. Bodies are held by
 * the shared [GlobalPageBodyCache]; the title also survives body eviction in
 * [TabState]'s separate title store.
 */
data class PageCache(
    val content: ImmutableList<GeminiContent>,
    val rawBody: String?,
    val title: String,
    val capsuleIdentity: CapsuleIdentity?,
    val serverCertInfo: ServerCertInfo? = null
)

data class ScrollPosition(
    val firstVisibleItemIndex: Int = 0,
    val firstVisibleItemScrollOffset: Int = 0
)
/**
 * One visit in a tab's back/forward history. Visits are distinguished by identity,
 * not URL, so repeat visits to the same URL each keep their own scroll and title.
 * [url] is mutable because a redirect chain retargets its single visit to the
 * final URL instead of adding an entry per hop.
 */
data class HistoryVisit(
    val id: String = UUID.randomUUID().toString(),
    var url: String,
    var scrollPosition: ScrollPosition = ScrollPosition(),
    var title: String? = null,
    // True once this visit's first successful display has been recorded in
    // the global (cross-tab) history, so later displays of the same visit
    // (refresh, Try Again reloads, cache re-applies) do not record again.
    var recordedGlobally: Boolean = false
)

/** Result of [TabState.addToHistory]: the visit for the request, and whether it was newly appended. */
data class HistoryAddition(
    val visitId: String,
    val createdNewEntry: Boolean
)

data class PersistedHistoryEntry(
    val url: String,
    val scrollPosition: ScrollPosition,
    val title: String? = null,
    val recordedGlobally: Boolean = false
)

data class PersistedHistoryWindow(
    val entries: List<PersistedHistoryEntry>,
    val currentIndex: Int
)

internal fun pageTitleFromUrl(url: String): String = when (url) {
    HOME_URL -> "Home"
    GEMTEXT_URL -> "Gemtext"
    else -> {
        val uri = url.toUri()
        uri.lastPathSegment?.takeIf { it.isNotBlank() }
            ?: uri.host?.takeIf { it.isNotBlank() }
            ?: "New Tab"
    }
}

@Stable
class TabState(
    initialUrl: String = HOME_URL
) {
    val id: String = UUID.randomUUID().toString()

    var url by mutableStateOf(initialUrl)
    var displayedUrl by mutableStateOf(initialUrl)
        private set
    var title by mutableStateOf("New Tab")
    var isLoading by mutableStateOf(false)
    var error by mutableStateOf<GeminiError?>(null)
    var content by mutableStateOf<ImmutableList<GeminiContent>>(persistentListOf())
    var rawBody by mutableStateOf<String?>(null)
    var capsuleIdentity by mutableStateOf<CapsuleIdentity?>(null)

    private var pageServerCertInfo by mutableStateOf<ServerCertInfo?>(null)

    // The certificate describes the received page, including its cached representation.
    val currentServerCertInfo: ServerCertInfo?
        get() = pageServerCertInfo.takeIf {
            !isLoading && error == null && url == displayedUrl
        }

    fun clearServerCertInfo() {
        pageServerCertInfo = null
    }

    // Screenshot preview for tab switcher
    var previewBitmap by mutableStateOf<ImageBitmap?>(null)

    // History management - historyIndex is observable for BackHandler to work properly
    // and history is accessed from multiple coroutine contexts
    private val history = Collections.synchronizedList(mutableListOf<HistoryVisit>())
    private var historyIndex by mutableIntStateOf(-1)

    /**
     * Visit whose page is currently displayed. Set when a page is applied
     * ([updateDisplayedUrl]), not when the index moves, so a back/forward load
     * still in flight keeps attributing scroll to the page on screen.
     */
    var displayedHistoryVisitId by mutableStateOf<String?>(null)
        private set

    // Page bodies live in the single global cache shared across tabs
    // (bounded LRU); see GlobalPageBodyCache. This tab stays registered so
    // eviction can drop its live body when it is not the active tab.
    @Volatile
    internal var isActiveTab: Boolean = false
        private set

    init {
        GlobalPageBodyCache.shared.registerTab(this)
    }

    // Titles survive session restore independently from full page content.
    private val pageTitles = ConcurrentHashMap<String, String>()

    internal fun getPageTitle(pageUrl: String): String? {
        synchronized(history) {
            val current = history.getOrNull(historyIndex)
            if (current != null && current.url == pageUrl) current.title?.let { return it }
        }
        return pageTitles[pageUrl]
    }

    internal fun rememberPageTitle(pageUrl: String, pageTitle: String) {
        if (pageTitle.isBlank()) return
        pageTitles[pageUrl] = pageTitle
        synchronized(history) {
            val current = history.getOrNull(historyIndex)
            if (current != null && current.url == pageUrl) current.title = pageTitle
        }
    }

    // Fallback scroll positions for pages shown before any history visit exists.
    // Visits themselves store their scroll on the HistoryVisit, keyed by visit.
    private val scrollPositions = ConcurrentHashMap<String, ScrollPosition>()

    /**
     * Get cached content for a URL, if its body is still retained. A null
     * result means the body is absent or was evicted under the global bound;
     * metadata (title, history, scroll position) is retained separately, so
     * callers must refetch the page instead of applying an empty body.
     */
    fun getCachedPage(pageUrl: String): PageCache? =
        GlobalPageBodyCache.shared.get(id, pageUrl)

    /**
     * Store page content in the shared cache. Eviction enforced there may
     * make this entry (or another tab's) a cache miss on later lookup.
     */
    fun cachePage(
        pageUrl: String,
        pageContent: ImmutableList<GeminiContent>,
        pageRawBody: String?,
        pageTitle: String,
        pageCapsuleIdentity: CapsuleIdentity?,
        serverCertInfo: ServerCertInfo? = null
    ) {
        GlobalPageBodyCache.shared.put(
            id,
            pageUrl,
            PageCache(pageContent, pageRawBody, pageTitle, pageCapsuleIdentity, serverCertInfo)
        )
        rememberPageTitle(pageUrl, pageTitle)
    }

    /**
     * Marks whether this is the visible tab. The active tab's displayed page
     * is pinned in the global cache; becoming inactive unpins it so its body
     * (cache entry and live fields) can be evicted and refetched on return.
     */
    internal fun setActiveTab(active: Boolean) {
        isActiveTab = active
        if (active) {
            GlobalPageBodyCache.shared.pin(id, displayedUrl)
        } else {
            GlobalPageBodyCache.shared.unpinTab(id)
        }
    }

    /** Releases this tab's cached bodies; called when the tab is closed. */
    internal fun disposePageCache() {
        GlobalPageBodyCache.shared.removeTab(id)
    }

    /**
     * Drops only the live body for an evicted page. Title, URLs, history and
     * scroll positions are untouched, and the empty body marks this tab for
     * reload when it next becomes active (see loadActiveTabIfNeeded). The
     * active tab's visible page is pinned and never reaches here; the guards
     * also keep an in-flight load or another page's content untouched.
     */
    internal fun onPageBodyEvicted(pageUrl: String) {
        if (isActiveTab || isLoading || error != null || pageUrl != displayedUrl) return
        content.filterIsInstance<GeminiContent.EmbeddedMedia>()
            .mapNotNull { it.dataFilePath }
            .forEach { path -> runCatching { File(path).delete() } }
        content = persistentListOf()
        rawBody = null
    }

    /**
     * Apply cached page data to current state.
     */
    fun applyCachedPage(pageUrl: String, cached: PageCache) {
        content = cached.content
        rawBody = cached.rawBody
        // Prefer this visit's own title over the URL-keyed cache title.
        title = getPageTitle(pageUrl) ?: cached.title
        capsuleIdentity = cached.capsuleIdentity
        error = null
        updateDisplayedUrl(pageUrl, cached.serverCertInfo)
    }

    // NOTE: there is deliberately no URL-keyed get/saveScrollPosition pair.
    // It keyed off historyIndex (the TARGET during an in-flight back load),
    // which reintroduces misattributing one page's scroll to another visit.
    // Per-visit accessors are the only scroll API.
    fun getScrollPositionForVisit(visitId: String?, pageUrl: String): ScrollPosition {
        if (visitId != null) {
            synchronized(history) {
                // A missing visit (truncated/removed) starts at the top rather
                // than inheriting another visit's URL-keyed position.
                return history.firstOrNull { it.id == visitId }?.scrollPosition ?: ScrollPosition()
            }
        }
        // Only pages shown before any visit exists use the URL fallback.
        return scrollPositions[pageUrl] ?: ScrollPosition()
    }

    fun saveScrollPositionForVisit(
        visitId: String?,
        pageUrl: String,
        firstVisibleItemIndex: Int,
        firstVisibleItemScrollOffset: Int
    ) {
        val position = ScrollPosition(
            firstVisibleItemIndex = firstVisibleItemIndex,
            firstVisibleItemScrollOffset = firstVisibleItemScrollOffset
        )
        if (visitId != null) {
            synchronized(history) {
                val visit = history.firstOrNull { it.id == visitId } ?: return
                visit.scrollPosition = position
            }
            return
        }
        scrollPositions[pageUrl] = position
    }

    /** Id of the visit currently pointed at by [historyIndex], if any. */
    fun currentHistoryVisitId(): String? = synchronized(history) {
        history.getOrNull(historyIndex)?.id
    }

    /** Live visit by id, or null if it was dropped/coalesced away. */
    internal fun historyVisitById(visitId: String): HistoryVisit? = synchronized(history) {
        history.firstOrNull { it.id == visitId }
    }

    fun updateUrl(newUrl: String) {
        url = newUrl
    }

    fun updateDisplayedUrl(newUrl: String, serverCertInfo: ServerCertInfo? = null) {
        // Every caller is a fresh page display completing a load (network
        // success, local page, cache apply, or load error in
        // BrowserViewModel, each once per completion, with content already
        // replaced) — so any captured preview is stale even when the URL is
        // unchanged (same-URL reload / cache reapply replaced the content).
        // Clear unconditionally rather than only on URL change. A preview
        // captured after this call (switcher-open or capture-on-switch-away
        // in BrowserScreen, both while this page is displayed) is unaffected
        // and survives until the next fresh display clears it; a background
        // tab finishing a load shows "No preview" until recaptured while
        // active.
        previewBitmap = null
        displayedUrl = newUrl
        pageServerCertInfo = serverCertInfo
        // The displayed page belongs to the current visit; remembering which one
        // lets the UI restore/save scroll per visit even for repeated URLs.
        displayedHistoryVisitId = synchronized(history) {
            history.getOrNull(historyIndex)?.id
        }
        if (isActiveTab) GlobalPageBodyCache.shared.pin(id, newUrl)
    }

    fun addToHistory(newUrl: String): HistoryAddition {
        val addition = synchronized(history) {
            val current = history.getOrNull(historyIndex)
            // Reopening the current URL keeps both back and forward history intact.
            if (current != null && current.url == newUrl) {
                HistoryAddition(current.id, createdNewEntry = false)
            } else {
                if (historyIndex < history.size - 1) {
                    history.subList(historyIndex + 1, history.size).clear()
                }
                val visit = HistoryVisit(url = newUrl)
                history.add(visit)
                historyIndex = history.size - 1
                HistoryAddition(visit.id, createdNewEntry = true)
            }
        }
        url = newUrl
        return addition
    }

    /**
     * Retarget one visit to its post-redirect/submitted URL. A redirect chain
     * is a single visit, so the entry created for the requested URL adopts the
     * final URL instead of a second entry being appended for the destination.
     *
     * Duplicate coalescing (mirroring [replaceCurrentHistoryUrl]): if an
     * adjacent visit already carries [newUrl], drop the retargeted visit
     * instead of leaving the same URL twice in a row; the surviving neighbour
     * keeps its own scroll/title (the dropped visit's were being reset by the
     * retarget anyway). The forward neighbour wins when both neighbours match
     * (same priority as [replaceCurrentHistoryUrl]); the predecessor is handled
     * only when there is no forward duplicate. [historyIndex] follows the
     * removal: before the current visit it shifts left, at the current visit it
     * lands on the surviving neighbour, after the current visit it is unchanged.
     */
    fun replaceHistoryVisitUrl(visitId: String, newUrl: String) {
        synchronized(history) {
            val index = history.indexOfFirst { it.id == visitId }
            if (index < 0) return
            val visit = history[index]
            if (visit.url == newUrl) {
                if (history.getOrNull(historyIndex)?.id == visitId) url = newUrl
                return
            }
            val wasCurrent = historyIndex == index
            val wasDisplayed = displayedHistoryVisitId == visitId
            val forward = history.getOrNull(index + 1)
            if (forward != null && forward.url == newUrl) {
                history.removeAt(index)
                if (index < historyIndex) historyIndex--
                // wasCurrent: historyIndex now points at the forward survivor.
                if (wasDisplayed) displayedHistoryVisitId = forward.id
                if (wasCurrent) url = newUrl
                return
            }
            val predecessor = if (index > 0) history.getOrNull(index - 1) else null
            if (predecessor != null && predecessor.url == newUrl) {
                history.removeAt(index)
                when {
                    index < historyIndex -> historyIndex--
                    wasCurrent -> historyIndex = index - 1
                }
                if (wasDisplayed) displayedHistoryVisitId = predecessor.id
                if (wasCurrent) url = newUrl
                return
            }
            visit.url = newUrl
            visit.scrollPosition = ScrollPosition()
            visit.title = null
            if (history.getOrNull(historyIndex)?.id == visitId) url = newUrl
        }
    }

    /** Retarget the current visit after a back/forward/reload load redirected. */
    fun replaceCurrentHistoryUrl(newUrl: String) {
        synchronized(history) {
            val current = history.getOrNull(historyIndex)
            if (current == null) {
                url = newUrl
                return
            }
            if (current.url != newUrl) {
                val forward = history.getOrNull(historyIndex + 1)
                val predecessor = if (historyIndex > 0) {
                    history.getOrNull(historyIndex - 1)
                } else {
                    null
                }
                when {
                    forward != null && forward.url == newUrl -> {
                        // The redirect landed on the forward entry's page: drop the
                        // current entry so the same URL doesn't appear twice in a
                        // row. The forward entry shifts into historyIndex and
                        // becomes current (keeping its own scroll/title).
                        history.removeAt(historyIndex)
                    }
                    predecessor != null && predecessor.url == newUrl -> {
                        // Symmetric predecessor case: drop the current entry and
                        // make the previous entry (same URL) current again.
                        history.removeAt(historyIndex)
                        historyIndex--
                    }
                    else -> {
                        current.url = newUrl
                        current.scrollPosition = ScrollPosition()
                        current.title = null
                    }
                }
            }
            url = newUrl
        }
    }

    /**
     * Remove a visit that was eagerly created for a prompt/certificate
     * navigation the user cancelled before anything was displayed for it.
     * If it was current, the previous visit becomes current. Never removes
     * the displayed visit; callers restore `url` to the displayed URL after.
     */
    fun removeHistoryVisit(visitId: String): Boolean {
        synchronized(history) {
            val index = history.indexOfFirst { it.id == visitId }
            if (index < 0 || visitId == displayedHistoryVisitId) return false
            history.removeAt(index)
            if (index < historyIndex) {
                historyIndex--
            } else if (index == historyIndex) {
                historyIndex = (index - 1).coerceAtLeast(-1)
            }
            return true
        }
    }

    /**
     * Make an existing visit current without loading it (cancelled
     * back/forward prompt: current entry returns to the displayed page).
     * No entries are added, removed, or retargeted.
     */
    fun restoreCurrentHistoryVisit(visitId: String): Boolean {
        synchronized(history) {
            val index = history.indexOfFirst { it.id == visitId }
            if (index < 0) return false
            historyIndex = index
            url = history[index].url
            return true
        }
    }

    /**
     * Copies of the forward visits after the current visit, in order. Capture
     * BEFORE [addToHistory] truncates them: a fresh navigation that ends in a
     * prompt/certificate dialog cannot be un-truncated on cancel, so the
     * caller keeps this snapshot and restores it via
     * [restoreForwardStackAfterVisit] if the user cancels. Copies share URLs
     * (already-public history entries; sensitive loads only ever store their
     * masked public target in a visit) and keep ids/scroll/title so restored
     * visits behave exactly as the truncated ones did.
     */
    fun snapshotForwardStack(): List<HistoryVisit> = synchronized(history) {
        if (historyIndex < 0 || historyIndex >= history.lastIndex) {
            emptyList()
        } else {
            history.subList(historyIndex + 1, history.size).map { visit ->
                HistoryVisit(
                    id = visit.id,
                    url = visit.url,
                    scrollPosition = visit.scrollPosition,
                    title = visit.title,
                    recordedGlobally = visit.recordedGlobally
                )
            }
        }
    }

    /**
     * Restore [visits] (from [snapshotForwardStack]) as the forward entries
     * after [afterVisitId]: entries after that visit are dropped, restored
     * copies are appended after it, and the index points at that visit. The
     * caller (prompt-cancel restore) only invokes this when no intervening
     * navigation in this tab can have created legitimate entries after the
     * displayed visit, so dropping whatever followed it here is the cancelled
     * phantom's removal, already done by the caller.
     */
    fun restoreForwardStackAfterVisit(
        afterVisitId: String?,
        visits: List<HistoryVisit>
    ): Boolean {
        if (afterVisitId == null || visits.isEmpty()) return false
        synchronized(history) {
            val index = history.indexOfFirst { it.id == afterVisitId }
            if (index < 0) return false
            history.subList(index + 1, history.size).clear()
            history.addAll(
                visits.filter { it.url.isNotBlank() }.map { visit ->
                    HistoryVisit(
                        id = visit.id,
                        url = visit.url,
                        scrollPosition = visit.scrollPosition,
                        title = visit.title,
                        recordedGlobally = visit.recordedGlobally
                    )
                }
            )
            historyIndex = index
            url = history[index].url
            return true
        }
    }

    fun canGoBack(): Boolean = synchronized(history) { historyIndex > 0 }
    fun canGoForward(): Boolean = synchronized(history) { historyIndex < history.size - 1 }

    fun goBack(): String? {
        synchronized(history) {
            if (canGoBack()) {
                historyIndex--
                url = history[historyIndex].url
                return url
            }
        }
        return null
    }

    fun goForward(): String? {
        synchronized(history) {
            if (canGoForward()) {
                historyIndex++
                url = history[historyIndex].url
                return url
            }
        }
        return null
    }
    fun restoreHistory(visits: List<HistoryVisit>, index: Int) {
        synchronized(history) {
            history.clear()
            history.addAll(visits.filter { it.url.isNotBlank() })
            if (history.isEmpty()) {
                historyIndex = -1
                displayedHistoryVisitId = null
                return
            }
            historyIndex = index.coerceIn(0, history.lastIndex)
            val current = history[historyIndex]
            url = current.url
            displayedHistoryVisitId = current.id
        }
        // Seed the URL-keyed title fallback; visits themselves keep their titles.
        visits.filter { it.url.isNotBlank() && !it.title.isNullOrBlank() }
            .forEach { pageTitles[it.url] = it.title.orEmpty() }
    }
    fun buildPersistedHistoryWindow(maxEntries: Int): PersistedHistoryWindow {
        synchronized(history) {
            if (history.isEmpty()) {
                return PersistedHistoryWindow(emptyList(), 0)
            }
            val boundedMax = maxEntries.coerceAtLeast(1)
            val current = historyIndex.coerceIn(0, history.lastIndex)
            val window: List<HistoryVisit>
            val adjustedIndex: Int
            if (history.size <= boundedMax) {
                window = history.toList()
                adjustedIndex = current
            } else {
                val halfWindow = boundedMax / 2
                val start = (current - halfWindow).coerceIn(0, history.size - boundedMax)
                val end = start + boundedMax
                window = history.subList(start, end).toList()
                adjustedIndex = current - start
            }
            // Snapshot each visit with its own scroll/title; duplicate URLs stay
            // separate entries instead of collapsing into one URL-keyed value.
            return PersistedHistoryWindow(
                entries = window.map { visit ->
                    PersistedHistoryEntry(
                        url = visit.url,
                        scrollPosition = visit.scrollPosition,
                        title = visit.title ?: pageTitles[visit.url],
                        recordedGlobally = visit.recordedGlobally
                    )
                },
                currentIndex = adjustedIndex
            )
        }
    }
}
