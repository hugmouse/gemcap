package mysh.dev.gemcap.ui.console

import androidx.compose.ui.graphics.Color

object ConsoleColors {
    val background = Color(0xFF1E1E2E)
    val accent = Color(0xFF82AAFF)
    val divider = Color(0xFF333333)
    val error = Color(0xFFFF5252)
    val warning = Color(0xFFFFB74D)
    val info = Color(0xFF4CAF50)
    val muted = Color(0xFF888888)
    val surface = Color(0xFF2A2A3A)
    val text = Color(0xFFCCCCCC)
    val textSecondary = Color(0xFF999999)
    val textBright = Color(0xFFE0E0E0)
    // Lightened from #666666 (2.86:1 on background) to pass WCAG AA 4.5:1 for
    // bodySmall text: #9BA3B4 on #1E1E2E measures ~6.48:1.
    val subtle = Color(0xFF9BA3B4)
}
