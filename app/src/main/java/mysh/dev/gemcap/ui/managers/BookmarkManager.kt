package mysh.dev.gemcap.ui.managers

import android.app.Application
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Density
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import mysh.dev.gemcap.data.BrowserRepository
import mysh.dev.gemcap.domain.Bookmark
import mysh.dev.gemcap.ui.model.PanelState
import java.security.MessageDigest
import mysh.dev.gemcap.util.ScreenshotUtils

class BookmarkManager(
    private val application: Application,
    private val repository: BrowserRepository,
    private val getPanelState: () -> PanelState,
    private val updatePanelState: (PanelState) -> Unit
) {
    var bookmarks by mutableStateOf<ImmutableList<Bookmark>>(persistentListOf())
        private set

    fun refresh() {
        bookmarks = repository.getBookmarks().toImmutableList()
    }

    fun isBookmarked(url: String): Boolean = bookmarks.any { it.url == url }

    fun toggle(url: String, title: String, view: View?, density: Density?) {
        if (repository.isBookmarked(url)) {
            repository.removeBookmark(url)
        } else {
            val previewPath = if (view != null && density != null) {
                val bookmarkId = MessageDigest.getInstance("SHA-256")
                    .digest(url.toByteArray())
                    .joinToString("") { "%02x".format(it) }
                    .take(16)
                ScreenshotUtils.saveBookmarkPreview(application, view, density, bookmarkId)
            } else null

            repository.addBookmark(
                Bookmark(
                    url = url,
                    title = title.ifEmpty { url },
                    previewPath = previewPath
                )
            )
        }
        refresh()
    }

    fun remove(url: String) {
        repository.removeBookmark(url)
        refresh()
    }

    fun showScreen() {
        refresh()
        updatePanelState(getPanelState().copy(showBookmarks = true, showMenu = false))
    }

    fun dismissScreen() {
        updatePanelState(getPanelState().copy(showBookmarks = false))
    }
}
