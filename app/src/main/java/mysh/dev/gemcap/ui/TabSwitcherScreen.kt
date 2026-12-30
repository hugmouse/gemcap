package mysh.dev.gemcap.ui

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.distinctUntilChanged
import mysh.dev.gemcap.ui.components.cards.TabCard
import mysh.dev.gemcap.ui.model.TabState

/**
 * Chrome-like fullscreen tab switcher with adaptive grid layout.
 * Shows 2 columns on phones, 4+ on tablets depending on screen width.
 */
@Composable
fun TabSwitcherScreen(
    tabs: ImmutableList<TabState>,
    activeTabId: String?,
    onTabSelected: (String) -> Unit,
    onTabClosed: (String) -> Unit,
    onNewTab: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    // Predictive back: collect the gesture (no visual progress response)
    // and dismiss on completion; a cancelled gesture does nothing. This
    // handler is composed by the switcher, after BrowserScreen's root
    // history handler, so it wins while the switcher is up.
    PredictiveBackHandler { progress ->
        try {
            progress.collect { }
            onDismiss()
        } catch (e: CancellationException) {
            throw e
        }
    }

    // Anchor to the active tab on every open: keyed by activeTabId so a
    // fresh state starts there. (A saveable LazyGridState.Saver restored
    // the previous session's scroll index instead, leaving middle tabs
    // off-screen on reopen.) Rotation re-anchors to the active tab too.
    val activeIndex = tabs.indexOfFirst { it.id == activeTabId }.coerceAtLeast(0)
    val gridState = remember(activeTabId, activeIndex) {
        LazyGridState(firstVisibleItemIndex = activeIndex)
    }

    // Tab-id anchor for column-count changes: the saver restores a numeric
    // first-visible index, which points at a different tab if the list
    // mutated while the switcher was open, and in-place resizes
    // (multi-window/fold, no recreation) get no saver restore at all.
    // Track the first visible tab's id plus the actual laid-out column
    // count (items sharing the first visible row's top offset, only when
    // a second row is visible so a partial last row can't fake a count),
    // and re-scroll to the anchor tab when the count changes.
    var anchorTabId by rememberSaveable { mutableStateOf<String?>(null) }
    var columnCount by remember { mutableIntStateOf(0) }
    var previousColumnCount by remember { mutableIntStateOf(0) }

    LaunchedEffect(gridState, tabs) {
        snapshotFlow {
            val visible = gridState.layoutInfo.visibleItemsInfo
            val first = visible.firstOrNull()
            val columns = if (first == null) {
                0
            } else {
                val firstRowTop = first.offset.y
                if (visible.none { it.offset.y > firstRowTop }) {
                    0
                } else {
                    visible.count { it.offset.y == firstRowTop }
                }
            }
            columns to first?.index
        }
            .distinctUntilChanged()
            .collect { (columns, firstIndex) ->
                if (columns > 0) columnCount = columns
                anchorTabId = firstIndex?.let { tabs.getOrNull(it)?.id }
            }
    }

    LaunchedEffect(columnCount) {
        if (columnCount <= 0) return@LaunchedEffect
        val previous = previousColumnCount
        previousColumnCount = columnCount
        val anchorIndex = anchorTabId?.let { id ->
            tabs.indexOfFirst { it.id == id }
        } ?: -1
        // First layout in this composition: the saver already placed the
        // grid at the anchor index and its offset must not be stomped;
        // only correct it if the list mutated after that index was saved
        // so it now points at a different tab.
        if (previous <= 0) {
            if (anchorIndex >= 0 &&
                anchorIndex != gridState.firstVisibleItemIndex
            ) {
                gridState.scrollToItem(anchorIndex)
            }
            return@LaunchedEffect
        }
        if (anchorIndex >= 0) {
            gridState.scrollToItem(anchorIndex)
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        // Classify by the shortest side (sw600-style), not width alone: a
        // landscape phone is >600dp wide but is not a tablet, and giving it
        // 280dp cells at a wide 1.6 aspect left oversized cards bunched in
        // the top-left with the rest of the grid scrolled off / empty.
        val isTablet = isExpandedWidth(minOf(this.maxWidth, this.maxHeight))
        val gridMinSize = if (isTablet) 280.dp else 160.dp
        val cardAspectRatio = if (isTablet) 1.6f else 0.75f

        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(
                        WindowInsetsSides.Top + WindowInsetsSides.Horizontal
                    )
                )
        ) {
            // Header
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 2.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${tabs.size} tabs",
                        style = MaterialTheme.typography.titleMedium
                    )
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Close")
                    }
                }
            }

            // Tab grid
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Adaptive(minSize = gridMinSize),
                flingBehavior = rememberSnapFlingBehavior(gridState, SnapPosition.Start),
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)
                    ),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(tabs, key = { it.id }) { tab ->
                    TabCard(
                        tab = tab,
                        isActive = tab.id == activeTabId,
                        onSelected = {
                            onTabSelected(tab.id)
                            onDismiss()
                        },
                        onClosed = { onTabClosed(tab.id) },
                        aspectRatio = cardAspectRatio
                    )
                }
            }
        }

        // FAB for new tab
        FloatingActionButton(
            onClick = {
                onNewTab()
                onDismiss()
            },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(
                        WindowInsetsSides.Bottom + WindowInsetsSides.End
                    )
                )
        ) {
            Icon(Icons.Default.Add, contentDescription = "New Tab")
        }
    }
}
