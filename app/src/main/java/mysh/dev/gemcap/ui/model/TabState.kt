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
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Cached page data for instant back/forward navigation.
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
data class PersistedHistoryWindow(
    val entries: List<String>,
    val currentIndex: Int,
    val scrollPositions: Map<String, ScrollPosition>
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
    private val history = Collections.synchronizedList(mutableListOf<String>())
    private var historyIndex by mutableIntStateOf(-1)

    // Page cache for back/forward navigation
    private val pageCache = ConcurrentHashMap<String, PageCache>()

    // Titles survive session restore independently from full page content.
    private val pageTitles = ConcurrentHashMap<String, String>()

    internal fun getPageTitle(pageUrl: String): String? = pageTitles[pageUrl]

    internal fun rememberPageTitle(pageUrl: String, pageTitle: String) {
        if (pageTitle.isNotBlank()) pageTitles[pageUrl] = pageTitle
    }

    // Scroll position cache for back/forward navigation
    private val scrollPositions = ConcurrentHashMap<String, ScrollPosition>()

    /**
     * Get cached content for a URL, if available.
     */
    fun getCachedPage(pageUrl: String): PageCache? = pageCache[pageUrl]

    /**
     * Store page content in cache.
     */
    fun cachePage(
        pageUrl: String,
        pageContent: ImmutableList<GeminiContent>,
        pageRawBody: String?,
        pageTitle: String,
        pageCapsuleIdentity: CapsuleIdentity?,
        serverCertInfo: ServerCertInfo? = null
    ) {
        pageCache[pageUrl] = PageCache(
            pageContent, pageRawBody, pageTitle, pageCapsuleIdentity, serverCertInfo
        )
        rememberPageTitle(pageUrl, pageTitle)
    }

    /**
     * Apply cached page data to current state.
     */
    fun applyCachedPage(pageUrl: String, cached: PageCache) {
        content = cached.content
        rawBody = cached.rawBody
        title = cached.title
        capsuleIdentity = cached.capsuleIdentity
        error = null
        updateDisplayedUrl(pageUrl, cached.serverCertInfo)
    }

    fun getScrollPosition(pageUrl: String): ScrollPosition =
        scrollPositions[pageUrl] ?: ScrollPosition()

    fun saveScrollPosition(
        pageUrl: String,
        firstVisibleItemIndex: Int,
        firstVisibleItemScrollOffset: Int
    ) {
        scrollPositions[pageUrl] = ScrollPosition(
            firstVisibleItemIndex = firstVisibleItemIndex,
            firstVisibleItemScrollOffset = firstVisibleItemScrollOffset
        )
    }

    fun updateUrl(newUrl: String) {
        url = newUrl
    }

    fun updateDisplayedUrl(newUrl: String, serverCertInfo: ServerCertInfo? = null) {
        displayedUrl = newUrl
        pageServerCertInfo = serverCertInfo
    }

    fun addToHistory(newUrl: String) {
        synchronized(history) {
            // Reopening the current URL keeps both back and forward history intact.
            if (history.getOrNull(historyIndex) != newUrl) {
                if (historyIndex < history.size - 1) {
                    history.subList(historyIndex + 1, history.size).clear()
                }
                history.add(newUrl)
                historyIndex = history.size - 1
            }
        }
        url = newUrl
    }

    fun canGoBack(): Boolean = synchronized(history) { historyIndex > 0 }
    fun canGoForward(): Boolean = synchronized(history) { historyIndex < history.size - 1 }

    fun goBack(): String? {
        synchronized(history) {
            if (canGoBack()) {
                historyIndex--
                url = history[historyIndex]
                return url
            }
        }
        return null
    }

    fun goForward(): String? {
        synchronized(history) {
            if (canGoForward()) {
                historyIndex++
                url = history[historyIndex]
                return url
            }
        }
        return null
    }
    fun restoreHistory(historyUrls: List<String>, index: Int) {
        synchronized(history) {
            history.clear()
            history.addAll(historyUrls.filter { it.isNotBlank() })
            if (history.isEmpty()) {
                historyIndex = -1
                return
            }
            historyIndex = index.coerceIn(0, history.lastIndex)
            url = history[historyIndex]
        }
    }
    fun restoreScrollPositions(positions: Map<String, ScrollPosition>) {
        scrollPositions.clear()
        scrollPositions.putAll(positions)
    }
    fun buildPersistedHistoryWindow(maxEntries: Int): PersistedHistoryWindow {
        synchronized(history) {
            if (history.isEmpty()) {
                return PersistedHistoryWindow(emptyList(), 0, emptyMap())
            }
            val boundedMax = maxEntries.coerceAtLeast(1)
            val current = historyIndex.coerceIn(0, history.lastIndex)
            val entries: List<String>
            val adjustedIndex: Int
            if (history.size <= boundedMax) {
                entries = history.toList()
                adjustedIndex = current
            } else {
                val halfWindow = boundedMax / 2
                val start = (current - halfWindow).coerceIn(0, history.size - boundedMax)
                val end = start + boundedMax
                entries = history.subList(start, end).toList()
                adjustedIndex = current - start
            }
            // Use last occurrence's scroll position for duplicate URLs
            val persistedScroll = mutableMapOf<String, ScrollPosition>()
            for (entry in entries) {
                persistedScroll.putIfAbsent(entry, scrollPositions[entry] ?: ScrollPosition())
            }
            return PersistedHistoryWindow(entries, adjustedIndex, persistedScroll)
        }
    }
}
