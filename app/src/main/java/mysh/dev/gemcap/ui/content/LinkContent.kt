package mysh.dev.gemcap.ui.content

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import mysh.dev.gemcap.domain.GeminiContent
import mysh.dev.gemcap.domain.LinkIconResolver
import mysh.dev.gemcap.util.highlight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.ui.res.stringResource
import mysh.dev.gemcap.R

@Composable
fun LinkContent(
    item: GeminiContent.Link,
    styles: CachedTextStyles,
    searchQuery: String,
    onLinkClick: (String) -> Unit,
    onCopyLink: (String) -> Unit,
    onOpenInNewTab: (String) -> Unit
) {
    var showMenu by remember { mutableStateOf(false) }
    val iconGlyph = remember(item) { LinkIconResolver.iconFor(item) }
    val linkIconDescription = remember(item) { LinkIconResolver.descriptionFor(item) }
    val targetUrl = remember(item.url, item.resolvedUrl) { item.resolvedUrl ?: item.url }

    // DisableSelection keeps link texts out of the page-wide SelectionContainer:
    // unregistered Text gets no selection gesture/toolbar, so a long-press
    // shows only the link menu below. Non-link items stay selectable.
    // Full-width row so taps beside the glyphs also hit. Minimum height is
    // 36dp (not 48dp): a middle path between the WCAG 24dp floor — which
    // text-height rows (~24dp) only just met at fontScale 1.0 with zero gap —
    // and full 48dp rows, keeping link-dense pages (e.g. BBS) compact.
    DisableSelection {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 36.dp)
                .clip(RoundedCornerShape(8.dp))
                .combinedClickable(
                    // No Role.Link in this Compose version; click labels are
                    // how screen readers announce the link actions instead.
                    // Hardcoded like other a11y labels in this project
                    // (e.g. "Search in page"); strings.xml has no suitable
                    // entries (link_menu_* describe the long-press menu).
                    onClickLabel = "Open link",
                    onLongClickLabel = "More options",
                    onLongClick = { showMenu = true },
                    onClick = { onLinkClick(targetUrl) }
                )
                .semantics { stateDescription = linkIconDescription },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = iconGlyph,
                style = styles.bodyLarge,
                color = styles.linkIconColor,
                modifier = Modifier.clearAndSetSemantics { }
            )
            Text(
                text = highlight(
                    item.text,
                    searchQuery,
                    styles.highlightColor
                ),
                color = styles.linkTextColor,
                style = styles.linkStyle
            )
        }
    }

    DisableSelection {
        DropdownMenu(
            expanded = showMenu,
            onDismissRequest = { showMenu = false }
        ) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.link_menu_open_new_tab)) },
                onClick = {
                    onOpenInNewTab(targetUrl)
                    showMenu = false
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = null
                    )
                }
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.link_menu_copy_address)) },
                onClick = {
                    onCopyLink(targetUrl)
                    showMenu = false
                },
                leadingIcon = {
                    Icon(Icons.Default.ContentCopy, contentDescription = null)
                }
            )
        }
    }
}
