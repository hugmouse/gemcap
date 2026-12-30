package mysh.dev.gemcap.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.collections.immutable.ImmutableList
import mysh.dev.gemcap.ui.model.TabState

private val TAB_STRIP_ITEM_WIDTH = 250.dp

@Composable
fun TopTabStrip(
    tabs: ImmutableList<TabState>,
    activeTabId: String?,
    onTabSelected: (String) -> Unit,
    onTabClosed: (String) -> Unit,
    onNewTab: () -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    val density = LocalDensity.current

    // Keep the active tab visible when switching/adding tabs with a strip
    // too narrow to show them all, centered-ish in the viewport.
    LaunchedEffect(activeTabId) {
        val activeIndex = tabs.indexOfFirst { it.id == activeTabId }
        if (activeIndex !in tabs.indices) return@LaunchedEffect
        // Already visible: don't fight manual scrolling of the strip.
        if (listState.layoutInfo.visibleItemsInfo.any { it.index == activeIndex }) {
            return@LaunchedEffect
        }
        val viewportWidthPx = listState.layoutInfo.viewportSize.width
        val itemWidthPx = with(density) { TAB_STRIP_ITEM_WIDTH.toPx() }.toInt()
        // Negative offset places the item's start edge toward the center:
        // item start should land at (viewport/2 - item/2) from the start.
        val centeredScrollOffset =
            if (viewportWidthPx > 0) (itemWidthPx - viewportWidthPx) / 2 else 0
        listState.animateScrollToItem(activeIndex, centeredScrollOffset)
    }

    LazyRow(
        state = listState,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(start = 4.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        items(tabs, key = { it.id }) { tab ->
            TabItem(
                tab = tab,
                isActive = tab.id == activeTabId,
                width = TAB_STRIP_ITEM_WIDTH,
                onSelected = { onTabSelected(tab.id) },
                onClosed = { onTabClosed(tab.id) }
            )
        }

        item(key = "new-tab") {
            IconButton(
                onClick = onNewTab,
                modifier = Modifier
                    .size(48.dp)
                    .offset(x = (-16).dp)
            ) {
                Icon(Icons.Default.Add, contentDescription = "New tab")
            }
        }
    }
}
