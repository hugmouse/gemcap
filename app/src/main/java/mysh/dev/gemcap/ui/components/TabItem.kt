package mysh.dev.gemcap.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import mysh.dev.gemcap.ui.theme.rememberTabChrome
import mysh.dev.gemcap.ui.model.TabState

@Composable
fun TabItem(
    tab: TabState,
    isActive: Boolean,
    width: Dp,
    onSelected: () -> Unit,
    onClosed: () -> Unit
) {
    val shape = SimpleChromeTabShape()
    val chrome = rememberTabChrome(tab.capsuleIdentity)
    val capsuleStyle = chrome.capsuleStyle
    val titleColor = chrome.titleColor
    val activeColor = capsuleStyle?.chromeAccentColor?.copy(alpha = 0.12f) ?: MaterialTheme.colorScheme.surface
    val closeTabLabel = "Close " + tab.title.ifBlank {
        tab.url.removePrefix("gemini://").ifBlank { "New Tab" }
    }

    Box(
        modifier = Modifier
            .width(width)
            .heightIn(min = 48.dp)
    ) {
        Surface(
            color = if (isActive) activeColor else Color.Transparent,
            shape = shape,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(onClick = onSelected)
                // Tab semantics AFTER clickable, so role/selected land on the
                // clickable node TalkBack focuses: active state must not be
                // color-only. The clickable merges its title-text descendant
                // into this node (the close IconButton keeps its own node via
                // its onClick), so the title stays readable while
                // role/selected announce.
                .semantics {
                    role = Role.Tab
                    selected = isActive
                }
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 32.dp)
            ) {
                CapsuleTabIcon(
                    icon = tab.capsuleIdentity?.icon,
                    color = capsuleStyle?.chromeAccentColor ?: titleColor
                )
                Text(
                    text = tab.title.ifEmpty { "New Tab" },
                    style = MaterialTheme.typography.labelLarge,
                    color = titleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (isActive) {
                    IconButton(
                        onClick = onClosed,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = closeTabLabel,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }
}
