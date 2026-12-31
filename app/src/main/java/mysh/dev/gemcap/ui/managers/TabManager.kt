package mysh.dev.gemcap.ui.managers

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import mysh.dev.gemcap.data.TabSessionState
import mysh.dev.gemcap.domain.CapsuleIdentityGenerator
import mysh.dev.gemcap.ui.model.HistoryVisit
import mysh.dev.gemcap.ui.model.ScrollPosition
import mysh.dev.gemcap.ui.model.TabState
import mysh.dev.gemcap.ui.model.pageTitleFromUrl

class TabManager(
    private val getHomePage: () -> String,
    private val onTabChanged: () -> Unit
) {
    val tabs = mutableStateListOf<TabState>()

    private var _activeTabId by mutableStateOf<String?>(null)

    // The setter refreshes cache retention centrally: forgetting this at a
    // future assignment site would leave the active tab unpinned (its visible
    // page evictable) or the previous tab pinned forever.
    var activeTabId: String?
        get() = _activeTabId
        private set(value) {
            _activeTabId = value
            refreshActiveTabRetention()
        }

    val activeTab: TabState?
        get() = tabs.find { it.id == activeTabId }

    // Keeps the shared page-body cache's pin on the visible tab's page only.
    private fun refreshActiveTabRetention() {
        tabs.forEach { it.setActiveTab(it.id == activeTabId) }
    }

    fun initialize(
        initialTabs: List<TabSessionState> = emptyList(),
        activeIndex: Int = 0,
        historyTitles: Map<String, String> = emptyMap()
    ) {
        tabs.forEach { it.disposePageCache() }
        tabs.clear()
        val restoredTabs = if (initialTabs.isNotEmpty()) {
            initialTabs.mapNotNull { sessionTab ->
                if (sessionTab.entries.isEmpty()) {
                    return@mapNotNull null
                }
                val safeIndex = sessionTab.currentIndex.coerceIn(0, sessionTab.entries.lastIndex)
                val currentEntry = sessionTab.entries[safeIndex]
                val tab = TabState(initialUrl = currentEntry.url)
                sessionTab.entries.forEach { entry ->
                    val title = entry.title ?: historyTitles[entry.url]
                    title?.let { tab.rememberPageTitle(entry.url, it) }
                }
                tab.title = currentEntry.title ?: historyTitles[currentEntry.url]
                    ?: pageTitleFromUrl(currentEntry.url)
                tab.capsuleIdentity = CapsuleIdentityGenerator.fromUrl(currentEntry.url)
                // Each persisted entry restores as its own visit, so duplicate URLs
                // keep separate scroll positions and titles instead of collapsing.
                tab.restoreHistory(
                    visits = sessionTab.entries.map { entry ->
                        HistoryVisit(
                            url = entry.url,
                            scrollPosition = ScrollPosition(
                                firstVisibleItemIndex = entry.scrollIndex,
                                firstVisibleItemScrollOffset = entry.scrollOffset
                            ),
                            title = entry.title ?: historyTitles[entry.url],
                            recordedGlobally = entry.recordedGlobally
                        )
                    },
                    index = safeIndex
                )
                tab
            }
        } else {
            listOf(TabState(initialUrl = getHomePage()))
        }
        if (restoredTabs.isEmpty()) {
            tabs.add(TabState(initialUrl = getHomePage()))
        } else {
            tabs.addAll(restoredTabs)
        }
        activeTabId = tabs[activeIndex.coerceIn(0, tabs.lastIndex)].id
        onTabChanged()
    }

    fun addNewTab(): TabState {
        val newTab = TabState(initialUrl = getHomePage())
        tabs.add(newTab)
        activeTabId = newTab.id
        onTabChanged()
        return newTab
    }

    fun closeTab(tabId: String) {
        val tab = tabs.find { it.id == tabId } ?: return
        val index = tabs.indexOf(tab)
        tabs.remove(tab)
        tab.disposePageCache()

        if (activeTabId == tabId) {
            if (tabs.isNotEmpty()) {
                val newIndex = if (index > 0) index - 1 else 0
                activeTabId = tabs[newIndex].id
            } else {
                addNewTab()
            }
        }
        onTabChanged()
    }

    fun selectTab(tabId: String) {
        activeTabId = tabId
        onTabChanged()
    }

    fun openInNewTab(url: String): TabState {
        val newTab = TabState(initialUrl = url).apply {
            addToHistory(url)
            title = pageTitleFromUrl(url)
            capsuleIdentity = CapsuleIdentityGenerator.fromUrl(url)
        }
        tabs.add(newTab)
        onTabChanged()
        return newTab
    }

    fun openImageInNewTab(imageUrl: String): TabState {
        val newTab = TabState(initialUrl = imageUrl)
        tabs.add(newTab)
        activeTabId = newTab.id
        onTabChanged()
        return newTab
    }
}
