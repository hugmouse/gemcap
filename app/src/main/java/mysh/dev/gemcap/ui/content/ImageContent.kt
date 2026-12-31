package mysh.dev.gemcap.ui.content

import android.provider.Settings
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import coil.request.ImageRequest
import mysh.dev.gemcap.domain.GeminiContent
import mysh.dev.gemcap.util.ImageUtils

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ImageContent(
    item: GeminiContent.Image,
    onOpenImageInNewTab: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showMenu by remember { mutableStateOf(false) }
    val reducedMotion = rememberReducedMotion()

    Box {
        AsyncImage(
            model = ImageRequest.Builder(context)
                .data(item.data.bytes)
                .crossfade(!reducedMotion)
                .build(),
            contentDescription = "Image from ${item.url}",
            modifier = Modifier
                .widthIn(max = 600.dp)
                // onClick is a required combinedClickable parameter in this
                // Compose version, so the no-op lambda stays; with no
                // onClickLabel it announces no click action. Only the real
                // long-click (context menu) is labelled.
                .combinedClickable(
                    onLongClickLabel = "More options",
                    onLongClick = { showMenu = true },
                    onClick = { }
                ),
            contentScale = ContentScale.Fit
        )

        DisableSelection {
            DropdownMenu(
                expanded = showMenu,
                onDismissRequest = { showMenu = false }
            ) {
                DropdownMenuItem(
                    text = { Text("Open image in new tab") },
                    onClick = {
                        showMenu = false
                        onOpenImageInNewTab(item.url)
                    }
                )
                DropdownMenuItem(
                    text = { Text("Copy image") },
                    onClick = {
                        showMenu = false
                        ImageUtils.copyImageToClipboard(context, item.data.bytes, item.mimeType)
                    }
                )
                DropdownMenuItem(
                    text = { Text("Download image") },
                    onClick = {
                        showMenu = false
                        val filename = item.url.substringAfterLast("/").ifEmpty { "image" }
                        val bytes = item.data.bytes
                        val mimeType = item.mimeType
                        scope.launch(Dispatchers.IO) {
                            ImageUtils.downloadImage(context, bytes, mimeType, filename)
                        }
                    }
                )
            }
        }
    }
}

/** True when the system animator duration scale is 0 (animations off / reduced motion). */
@Composable
private fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        try {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) == 0f
        } catch (_: Exception) {
            false
        }
    }
}
