package mysh.dev.gemcap.ui.components.controlBarComponents

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun NavigationButtons(
    canGoBack: Boolean,
    onBack: () -> Unit,
    canGoForward: Boolean,
    onForward: () -> Unit,
    onRefresh: () -> Unit,
    onHome: () -> Unit,
    isCompactMode: Boolean,
    // Trailing with a default so existing callers compile unchanged.
    // Compact mode only: while the address field is focused, ControlBar
    // hides these buttons (Home / conditional Forward) so the field
    // gets the width -- at 320-360dp focused editing otherwise has
    // ~0dp of text width. Forward stays reachable via the overflow
    // menu, which already has a Forward item. Non-compact widths are
    // unaffected either way.
    hideAffordances: Boolean = false
) {
    if (hideAffordances && isCompactMode) return

    IconButton(onClick = onHome, modifier = Modifier.size(48.dp)) {
        Icon(Icons.Default.Home, contentDescription = "Home")
    }

    if (!isCompactMode) {
        IconButton(onClick = onBack, enabled = canGoBack, modifier = Modifier.size(48.dp)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
        }

        IconButton(onClick = onForward, enabled = canGoForward, modifier = Modifier.size(48.dp)) {
            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Forward")
        }

        IconButton(onClick = onRefresh, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Default.Refresh, contentDescription = "Refresh")
        }
    } else if (canGoForward) {
        // Compact/portrait: no room for an always-on Forward. At 360dp the
        // fixed buttons (Home, +, tab counter, overflow = 4x48dp) plus row
        // padding already leave the address bar ~160dp, most of which its
        // leading lock button eats; a permanent Forward would cut that to
        // ~112dp. Show it only when actionable (the state where it is
        // needed, right after going Back), and omit it otherwise. The
        // overflow menu's Forward item is the always-present path.
        IconButton(onClick = onForward, enabled = canGoForward, modifier = Modifier.size(48.dp)) {
            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Forward")
        }
    }
}
