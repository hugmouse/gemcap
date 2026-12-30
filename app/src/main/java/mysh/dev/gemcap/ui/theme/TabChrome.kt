package mysh.dev.gemcap.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import mysh.dev.gemcap.domain.CapsuleIdentity

// "Chrome" refers to the browser's own UI frame (tabs, toolbar, address bar) as opposed
// to the page content area. These are the capsule-derived colors for rendering tab UI.
// And also because I've copied style of tabs from Google Chrome.
data class TabChrome(
    val capsuleStyle: CapsuleStyle?,
    val titleColor: Color
)

@Composable
fun rememberTabChrome(capsuleIdentity: CapsuleIdentity?): TabChrome {
    val isDarkMode = isDarkMode()
    val colorScheme = MaterialTheme.colorScheme
    val capsuleStyle = remember(capsuleIdentity, isDarkMode) {
        CapsuleStyleGenerator.fromIdentity(capsuleIdentity, isDarkMode)
    }
    // CapsuleStyleGenerator can only check its colors against its own
    // banner palette, but tab chrome text/icons are actually rendered on
    // the control bar's surfaceVariant (inactive tabs / tab cards) and on
    // the active-tab tint (chromeAccent at 0.12-0.15 alpha composited over
    // surfaceVariant/surface) -- e.g. saturated orange banner colors on a
    // pale lavender surfaceVariant were effectively unreadable. Re-check
    // the picked chrome colors against those real surfaces here (WCAG
    // >= 4.5:1, HSL lightness only) and hand callers the guarded copy.
    // The tint backgrounds are precomputed from the original accent; at
    // 12-15% alpha they are dominated by the surface underneath.
    val guardedStyle = remember(
        capsuleStyle,
        colorScheme.surfaceVariant,
        colorScheme.surface
    ) {
        capsuleStyle?.let { style ->
            val tintOnVariant = compositeOver(
                style.chromeAccentColor.copy(alpha = 0.12f),
                colorScheme.surfaceVariant
            )
            val tintOnSurface = compositeOver(
                style.chromeAccentColor.copy(alpha = 0.15f),
                colorScheme.surface
            )
            var textColor = style.chromeTextColor
            var accentColor = style.chromeAccentColor
            val backgrounds = listOf(colorScheme.surfaceVariant, tintOnVariant, tintOnSurface)
            // Repeated passes: adjusting for a later background can
            // re-break an earlier one, so re-apply until all pass
            // (ensureContrast is idempotent once a color passes).
            repeat(3) {
                for (background in backgrounds) {
                    textColor = CapsuleStyleGenerator.ensureContrast(textColor, background)
                    accentColor = CapsuleStyleGenerator.ensureContrast(accentColor, background)
                }
            }
            if (textColor == style.chromeTextColor && accentColor == style.chromeAccentColor) {
                style
            } else {
                style.copy(chromeTextColor = textColor, chromeAccentColor = accentColor)
            }
        }
    }
    val titleColor = guardedStyle?.chromeTextColor ?: colorScheme.onSurface
    return TabChrome(capsuleStyle = guardedStyle, titleColor = titleColor)
}

// Standard alpha-over compositing of a (translucent) foreground over an
// opaque background, for estimating the effective active-tab tint color.
private fun compositeOver(foreground: Color, background: Color): Color {
    val alpha = foreground.alpha.coerceIn(0f, 1f)
    return Color(
        red = foreground.red * alpha + background.red * (1f - alpha),
        green = foreground.green * alpha + background.green * (1f - alpha),
        blue = foreground.blue * alpha + background.blue * (1f - alpha),
        alpha = 1f
    )
}
