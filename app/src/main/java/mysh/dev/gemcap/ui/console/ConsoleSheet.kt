package mysh.dev.gemcap.ui.console

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.collections.immutable.ImmutableList
import mysh.dev.gemcap.domain.ConsoleCategory
import mysh.dev.gemcap.domain.ConsoleEntry

@Composable
fun ConsolePanel(
    entries: ImmutableList<ConsoleEntry>,
    errorCount: Int,
    developerMode: Boolean,
    onClose: () -> Unit,
    onClear: () -> Unit,
    onLogcatTabSelected: () -> Unit,
    onLogcatTabDeselected: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler { onClose() }

    val density = LocalDensity.current
    val context = LocalContext.current
    val reduceMotion = remember(context) {
        android.provider.Settings.Global.getFloat(
            context.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) == 0f
    }

    // Saveable tab name so rotation restores the selected tab (incl. Logcat)
    // instead of resetting to ALL; the name maps back to the enum below.
    var selectedTabName by rememberSaveable { mutableStateOf(ConsoleTab.ALL.name) }
    val selectedTab = ConsoleTab.entries.firstOrNull { it.name == selectedTabName }
        ?: ConsoleTab.ALL
    var logcatLevels by remember { mutableStateOf(LogLevel.entries.toSet()) }

    // Stop logcat when the panel leaves composition (close, rotation, ...)
    // while the Logcat tab is selected, so the reader is never orphaned.
    val latestSelectedTab = rememberUpdatedState(selectedTab)
    val latestOnLogcatTabDeselected = rememberUpdatedState(onLogcatTabDeselected)
    val latestOnLogcatTabSelected = rememberUpdatedState(onLogcatTabSelected)

    // (Re)start logcat whenever the Logcat tab becomes selected, including on
    // the fresh composition after rotation restored it (the DisposableEffect
    // below stopped the reader on dispose). LogcatReader.start() is
    // idempotent while active, so this is the single start path.
    LaunchedEffect(selectedTab) {
        if (selectedTab == ConsoleTab.LOGCAT) {
            latestOnLogcatTabSelected.value()
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            if (latestSelectedTab.value == ConsoleTab.LOGCAT) {
                latestOnLogcatTabDeselected.value()
            }
        }
    }

    val filteredEntries = remember(entries, selectedTab, logcatLevels) {
        when (selectedTab) {
            ConsoleTab.ALL -> entries.filter { it.category != ConsoleCategory.LOGCAT }
            ConsoleTab.NETWORK -> entries.filter { it.category == ConsoleCategory.NETWORK }
            ConsoleTab.ERRORS -> entries.filter { it.category == ConsoleCategory.ERROR }
            ConsoleTab.SECURITY -> entries.filter { it.category == ConsoleCategory.SECURITY }
            ConsoleTab.LOGCAT -> entries.filter { entry ->
                entry.category == ConsoleCategory.LOGCAT && logcatLevels.any { level ->
                    entry.title.startsWith("[${level.label}/")
                }
            }
        }
    }

    val listState = rememberLazyListState()

    LaunchedEffect(filteredEntries.size) {
        if (filteredEntries.isNotEmpty()) {
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            val totalItems = listState.layoutInfo.totalItemsCount
            if (totalItems == 0 || lastVisible >= totalItems - 3) {
                if (reduceMotion) {
                    listState.scrollToItem(filteredEntries.size - 1)
                } else {
                    listState.animateScrollToItem(filteredEntries.size - 1)
                }
            }
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        // Clamp to 60% of the available height so the fixed-size panel cannot
        // overflow landscape (or otherwise short) viewports. The drag-resize
        // range is capped by the same limit; the default height is
        // min(250.dp, cap), preserving the previous portrait behaviour.
        val maxPanelHeight = (maxHeight * 0.6f).coerceAtLeast(100.dp)
        val defaultPanelHeight = minOf(250.dp, maxPanelHeight)
        val panelHeight = remember { mutableStateOf(250.dp) }
        val latestMaxPanelHeight = rememberUpdatedState(maxPanelHeight)
        val effectivePanelHeight = panelHeight.value.coerceIn(100.dp, maxPanelHeight)

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(effectivePanelHeight)
                .background(ConsoleColors.background)
        ) {
            // Drag handle to resize. The touch/AT target is a 48dp-tall area
            // containing the original 8dp visual strip, and it exposes a
            // "Resize console" button action for switch/D-pad users.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .semantics {
                        role = Role.Button
                        contentDescription = "Resize console"
                        onClick {
                            // Compare against the currently displayed
                            // (coerced) height, not the stored value: after
                            // rotating to a shorter viewport the stored height
                            // can exceed the cap, and toggling from it would
                            // set min(250, cap) == cap, which displays the
                            // same height (dead toggle).
                            val displayedHeight = panelHeight.value
                                .coerceIn(100.dp, latestMaxPanelHeight.value)
                            panelHeight.value =
                                if (displayedHeight >= latestMaxPanelHeight.value - 1.dp) {
                                    defaultPanelHeight
                                } else {
                                    latestMaxPanelHeight.value
                                }
                            true
                        }
                    }
                    .draggable(
                        orientation = Orientation.Vertical,
                        state = rememberDraggableState { delta ->
                            with(density) {
                                // Start from the displayed (coerced) height so
                                // an over-cap stored value (after rotation)
                                // does not create a dead zone / snap.
                                val baseHeight = panelHeight.value
                                    .coerceIn(100.dp, latestMaxPanelHeight.value)
                                panelHeight.value = (baseHeight - delta.toDp())
                                    .coerceIn(100.dp, latestMaxPanelHeight.value)
                            }
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .background(ConsoleColors.divider),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .width(32.dp)
                            .height(3.dp)
                            .background(ConsoleColors.subtle, RoundedCornerShape(1.5.dp))
                    )
                }
            }

            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Console",
                    color = ConsoleColors.textBright,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClear, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = "Clear console",
                            tint = ConsoleColors.muted
                        )
                    }
                    IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close console",
                            tint = ConsoleColors.muted
                        )
                    }
                }
            }

            // Tab bar
            ConsoleTabBar(
                selectedTab = selectedTab,
                errorCount = errorCount,
                developerMode = developerMode,
                onTabSelected = { tab ->
                    val wasLogcat = selectedTab == ConsoleTab.LOGCAT
                    val isLogcat = tab == ConsoleTab.LOGCAT
                    selectedTabName = tab.name
                    // Starting logcat is handled by LaunchedEffect(selectedTab)
                    // above (also covers rotation restore); stopping on
                    // switching away stays here.
                    if (!isLogcat && wasLogcat) onLogcatTabDeselected()
                }
            )

            // Logcat level filter
            if (selectedTab == ConsoleTab.LOGCAT) {
                LogcatFilterBar(
                    enabledLevels = logcatLevels,
                    onToggleLevel = { level ->
                        logcatLevels = if (level in logcatLevels) {
                            logcatLevels - level
                        } else {
                            logcatLevels + level
                        }
                    }
                )
            }

            // Entry list
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                items(
                    items = filteredEntries,
                    key = { it.id }
                ) { entry ->
                    ConsoleEntryItem(entry = entry)
                }

                if (filteredEntries.isEmpty()) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(120.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "No entries",
                                color = ConsoleColors.subtle,
                                fontSize = 13.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }
            }
        }
    }
}
