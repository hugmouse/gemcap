package mysh.dev.gemcap.ui.managers

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import mysh.dev.gemcap.domain.GeminiContent
import mysh.dev.gemcap.ui.model.SearchState

/**
 * One find-in-page match: a single occurrence of the query inside the
 * block at [blockIndex], spanning [startOffset]..[endOffset] in that
 * block's text (end exclusive, offsets in chars).
 */
data class SearchOccurrence(
    val blockIndex: Int,
    val startOffset: Int,
    val endOffset: Int
)

class SearchManager {
    var searchState by mutableStateOf(SearchState())
        private set

    /**
     * Every occurrence of the current query, in document order.
     *
     * This is the occurrence-level model behind [searchState]: for UI
     * compatibility `searchState.results` holds one block index per
     * occurrence (so `results.size` is the occurrence count the search
     * bar displays as its denominator, `results[currentResultIndex]` is
     * the block to scroll to, and `currentResultIndex` is the 0-based
     * ordinal of the selected occurrence). This list additionally
     * carries the per-occurrence offsets.
     */
    var occurrences: ImmutableList<SearchOccurrence> by mutableStateOf(persistentListOf())
        private set

    /** The selected occurrence, or null when there is no current result. */
    val currentOccurrence: SearchOccurrence?
        get() = occurrences.getOrNull(searchState.currentResultIndex)

    fun toggleSearch() {
        if (searchState.isActive) {
            searchState = SearchState()
            occurrences = persistentListOf()
        } else {
            searchState = searchState.copy(isActive = true)
        }
    }

    fun dismissSearch() {
        if (searchState.isActive) {
            searchState = SearchState()
            occurrences = persistentListOf()
        }
    }

    fun search(query: String, content: List<GeminiContent>?) {
        // Null content (no active tab) must not leave query/results stale:
        // the bar is a controlled field bound to this state, so treat it as
        // an empty page (query recorded, zero results) like any no-match.
        val safeContent = content.orEmpty()

        if (query.isBlank()) {
            occurrences = persistentListOf()
            searchState = searchState.copy(
                query = query,
                results = persistentListOf(),
                currentResultIndex = -1
            )
            return
        }

        // Every occurrence, in document order. Advancing by the query
        // length (non-overlapping) matches HighlightUtils, which
        // highlights/counts the same occurrences at render time.
        // The searchable string per block covers everything visibly
        // rendered for that block: a Preformatted block's alt caption
        // (shown above its text, hence alt + "\n" + text, with offsets
        // into that concatenated string) in addition to its text, and
        // an EmbeddedMedia block's linkText (its visible media-card
        // label). Highlighting inside those cards is not rendered --
        // occurrences there still count and scroll to the block.
        val occurrenceList = mutableListOf<SearchOccurrence>()
        safeContent.forEachIndexed { index, item ->
            val text = when (item) {
                is GeminiContent.Text -> item.text
                is GeminiContent.Heading -> item.text
                is GeminiContent.Link -> item.text
                is GeminiContent.ListItem -> item.text
                is GeminiContent.Quote -> item.text
                is GeminiContent.Preformatted ->
                    if (item.alt.isNotEmpty()) item.alt + "\n" + item.text
                    else item.text
                is GeminiContent.EmbeddedMedia -> item.linkText
                else -> null
            } ?: return@forEachIndexed
            var fromIndex = 0
            while (true) {
                val start = text.indexOf(query, fromIndex, ignoreCase = true)
                if (start == -1) break
                val end = start + query.length
                occurrenceList += SearchOccurrence(
                    blockIndex = index,
                    startOffset = start,
                    endOffset = end
                )
                fromIndex = end
            }
        }

        occurrences = occurrenceList.toImmutableList()
        searchState = searchState.copy(
            query = query,
            // One block index per occurrence (see `occurrences`): the
            // existing UI derives its count from results.size, its
            // "current/total" label from currentResultIndex, and its
            // scroll/highlight target from
            // results[currentResultIndex], all of which now operate
            // at occurrence granularity without any UI change.
            results = occurrenceList.map { it.blockIndex }.toImmutableList(),
            currentResultIndex = if (occurrenceList.isNotEmpty()) 0 else -1,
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
