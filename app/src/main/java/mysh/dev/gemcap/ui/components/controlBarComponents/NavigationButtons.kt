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
    isCompactMode: Boolean
) {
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
    }
}
