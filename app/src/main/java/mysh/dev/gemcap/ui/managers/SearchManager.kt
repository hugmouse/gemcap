package mysh.dev.gemcap.ui.managers

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import mysh.dev.gemcap.domain.GeminiContent
import mysh.dev.gemcap.ui.model.SearchState

class SearchManager {
    var searchState by mutableStateOf(SearchState())
        private set

    fun toggleSearch() {
        searchState = if (searchState.isActive) {
            SearchState()
        } else {
            searchState.copy(isActive = true)
        }
    }

    fun dismissSearch() {
        if (searchState.isActive) searchState = SearchState()
    }

    fun search(query: String, content: List<GeminiContent>?) {
        // Null content (no active tab) must not leave query/results stale:
        // the bar is a controlled field bound to this state, so treat it as
        // an empty page (query recorded, zero results) like any no-match.
        val safeContent = content.orEmpty()

        if (query.isBlank()) {
            searchState = searchState.copy(
                query = query,
                results = persistentListOf(),
                currentResultIndex = -1
            )
            return
        }

        val results = safeContent.mapIndexedNotNull { index, item ->
            val text = when (item) {
                is GeminiContent.Text -> item.text
                is GeminiContent.Heading -> item.text
                is GeminiContent.Link -> item.text
                is GeminiContent.ListItem -> item.text
                is GeminiContent.Quote -> item.text
                is GeminiContent.Preformatted -> item.text
                else -> null
            }
            if (text?.contains(query, ignoreCase = true) == true) {
                index
            } else {
                null
            }
        }

        searchState = searchState.copy(
            query = query,
            results = results.toImmutableList(),
            currentResultIndex = if (results.isNotEmpty()) 0 else -1,
            selectionRequestId = searchState.selectionRequestId + 1
        )
    }

    fun goToNextResult() {
        if (searchState.results.isEmpty()) return
        val current = searchState.currentResultIndex
        searchState = searchState.copy(
            currentResultIndex = if (current < 0) 0 else (current + 1) % searchState.results.size,
            selectionRequestId = searchState.selectionRequestId + 1
        )
    }

    fun goToPreviousResult() {
        if (searchState.results.isEmpty()) return
        val current = searchState.currentResultIndex
        searchState = searchState.copy(
            // current < 0 (no selection yet) must wrap to the last result,
            // not size - 2 as (current - 1 + size) % size would give.
            currentResultIndex = if (current <= 0) {
                searchState.results.lastIndex
            } else {
                current - 1
            },
            selectionRequestId = searchState.selectionRequestId + 1
        )
    }
}
