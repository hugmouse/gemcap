package mysh.dev.gemcap.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.collections.immutable.ImmutableList
import mysh.dev.gemcap.domain.Bookmark
import mysh.dev.gemcap.ui.components.EmptyStateBox
import mysh.dev.gemcap.ui.components.ScreenHeader
import mysh.dev.gemcap.ui.components.cards.BookmarkCard

@Composable
fun BookmarksScreen(
    bookmarks: ImmutableList<Bookmark>,
    onBookmarkClick: (Bookmark) -> Unit,
    onBookmarkDelete: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val snackbarHostState = remember { SnackbarHostState() }
    // Deferred deletion: there is no restore callback reachable from this screen
    // (BookmarkCallbacks only exposes delete-by-url), so the bookmark is hidden
    // locally and only committed to the manager once the Undo snackbar times out
    // or is dismissed. Undo therefore restores the exact bookmark at its
    // original position, since it was never removed from storage. Only the URL
    // is kept (rememberSaveable) so a pending deletion survives rotation: the
    // effect below re-offers Undo instead of committing on dispose. If the
    // composition leaves without an explicit close (rotation handled above;
    // any other leave), storage is untouched and the bookmark reappears.
    var pendingUrl by rememberSaveable { mutableStateOf<String?>(null) }

    fun commitPending() {
        val url = pendingUrl ?: return
        // Clear first so the commit happens exactly once.
        pendingUrl = null
        onBookmarkDelete(url)
    }

    // Explicit panel closes commit any pending deletion (exactly once).
    BackHandler { commitPending(); onDismiss() }

    val displayedBookmarks = remember(bookmarks, pendingUrl) {
        bookmarks.filter { it.url != pendingUrl }
    }

    // (Re-)show Undo whenever a deletion becomes pending, including after
    // rotation restores pendingUrl.
    LaunchedEffect(pendingUrl) {
        val url = pendingUrl ?: return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = "Bookmark deleted",
            actionLabel = "Undo",
            duration = SnackbarDuration.Long
        )
        if (pendingUrl == url) {
            pendingUrl = null
            if (result != SnackbarResult.ActionPerformed) {
                onBookmarkDelete(url)
            }
        }
    }

    fun handleDelete(bookmark: Bookmark) {
        // Commit any previous pending deletion before replacing it.
        commitPending()
        pendingUrl = bookmark.url
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        val isTablet = this.maxWidth > 600.dp
        val gridMinSize = if (isTablet) 180.dp else 140.dp

        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(
                        WindowInsetsSides.Top + WindowInsetsSides.Horizontal
                    )
                )
        ) {
            ScreenHeader(
                title = "Bookmarks",
                onDismiss = { commitPending(); onDismiss() }
            )

            if (displayedBookmarks.isEmpty()) {
                EmptyStateBox(message = "No bookmarks yet", icon = Icons.Default.Bookmark)
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = gridMinSize),
                    modifier = Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(
                            WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)
                        ),
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(displayedBookmarks, key = { it.url }) { bookmark ->
                        BookmarkCard(
                            bookmark = bookmark,
                            // Navigating via a bookmark also dismisses this
                            // panel, so commit any pending deletion first.
                            onSelected = { commitPending(); onBookmarkClick(bookmark) },
                            onDelete = { handleDelete(bookmark) }
                        )
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)
                )
                .padding(16.dp)
        )
    }
}
