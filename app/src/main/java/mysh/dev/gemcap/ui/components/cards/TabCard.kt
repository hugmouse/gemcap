package mysh.dev.gemcap.ui.components.cards

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import mysh.dev.gemcap.ui.components.CapsuleTabIcon
import mysh.dev.gemcap.ui.theme.rememberTabChrome
import mysh.dev.gemcap.ui.model.TabState

// Shared preview-capture crop constants: the chrome heights (dp) cropped
// from the top of the full-window capture before the bitmap is stored as a
// tab preview (capture side in BrowserScreen.kt; this card only renders
// the already-cropped bitmap, center-cropped into the preview box).
internal const val CHROME_PREVIEW_CROP_CONTROL_BAR_DP = 56
internal const val CHROME_PREVIEW_CROP_TAB_STRIP_DP = 48

@Composable
fun TabCard(
    tab: TabState,
    isActive: Boolean,
    onSelected: () -> Unit,
    onClosed: () -> Unit,
    aspectRatio: Float
) {
    val chrome = rememberTabChrome(tab.capsuleIdentity)
    val capsuleStyle = chrome.capsuleStyle
    val titleColor = chrome.titleColor
    val cardColor = if (isActive && capsuleStyle != null) {
        capsuleStyle.chromeAccentColor.copy(alpha = 0.15f)
    } else if (isActive) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }

    val closeTabLabel = "Close " + tab.title.ifBlank {
        tab.url.removePrefix("gemini://").ifBlank { "New Tab" }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(aspectRatio)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onSelected)
            // After clickable so stateDescription lands on the clickable node.
            .semantics {
                if (isActive) stateDescription = "Current tab"
            },
        colors = CardDefaults.cardColors(containerColor = cardColor),
        shape = RoundedCornerShape(12.dp)
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(12.dp)
            ) {
                // Title area
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CapsuleTabIcon(
                        icon = tab.capsuleIdentity?.icon,
                        color = capsuleStyle?.chromeAccentColor ?: titleColor
                    )
                    // End padding reserves the close button's 48dp
                    // top-end area: ellipsized text never underlaps
                    // the icon (its touch target stays 48dp).
                    Text(
                        text = tab.title.ifEmpty { "New Tab" },
                        style = MaterialTheme.typography.labelLarge,
                        color = titleColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                            .padding(end = 48.dp)
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))

                // URL preview (same reserved end area as the title)
                Text(
                    text = tab.url.removePrefix("gemini://"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(end = 48.dp)
                )

                Spacer(modifier = Modifier.height(8.dp))

                // Screenshot preview
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .background(
                            MaterialTheme.colorScheme.surface,
                            RoundedCornerShape(8.dp)
                        )
                        .clip(RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    tab.previewBitmap?.let { bitmap ->
                        // Decorative: the bitmap duplicates the page itself;
                        // null so TalkBack does not announce it a second time
                        // (the card title/URL already identify the tab).
                        Image(
                            bitmap = bitmap,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    } ?: run {
                        // Placeholder when no preview is available
                        Text(
                            text = "No preview",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Close button
            IconButton(
                onClick = onClosed,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(48.dp)
            ) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = closeTabLabel,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}
