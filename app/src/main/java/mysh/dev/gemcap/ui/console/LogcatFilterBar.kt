package mysh.dev.gemcap.ui.console

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

enum class LogLevel(val label: String, val color: Color, val fullName: String) {
    VERBOSE("V", ConsoleColors.muted, "Verbose"),
    DEBUG("D", ConsoleColors.accent, "Debug"),
    INFO("I", ConsoleColors.info, "Info"),
    WARN("W", ConsoleColors.warning, "Warning"),
    ERROR("E", ConsoleColors.error, "Error")
}

@Composable
fun LogcatFilterBar(
    enabledLevels: Set<LogLevel>,
    onToggleLevel: (LogLevel) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        LogLevel.entries.forEach { level ->
            FilterChip(
                modifier = Modifier.semantics(mergeDescendants = true) {
                    contentDescription = level.fullName
                },
                selected = level in enabledLevels,
                onClick = { onToggleLevel(level) },
                label = { Text(level.label) },
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = ConsoleColors.surface,
                    selectedContainerColor = level.color.copy(alpha = 0.2f),
                    labelColor = ConsoleColors.muted,
                    selectedLabelColor = level.color
                ),
                border = FilterChipDefaults.filterChipBorder(
                    borderColor = ConsoleColors.divider,
                    selectedBorderColor = level.color.copy(alpha = 0.5f),
                    enabled = true,
                    selected = level in enabledLevels
                )
            )
        }
    }
}
