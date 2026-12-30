package mysh.dev.gemcap.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import mysh.dev.gemcap.domain.CapsuleIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

class CapsuleContrastTest {

    private fun ratio(first: Color, second: Color): Float {
        val lighter = max(first.luminance(), second.luminance())
        val darker = min(first.luminance(), second.luminance())
        return (lighter + 0.05f) / (darker + 0.05f)
    }

    @Test
    fun alreadyPassingColorsAreUnchanged() {
        assertEquals(Color.Black, CapsuleStyleGenerator.ensureContrast(Color.Black, Color.White))
        assertEquals(Color.White, CapsuleStyleGenerator.ensureContrast(Color.White, Color.Black))
    }

    @Test
    fun saturatedOrangeOnPaleLavenderIsDarkenedToPass() {
        val orange = Color(1f, 0.67f, 0.12f)
        val lavender = Color(0.87f, 0.86f, 0.96f)
        assertTrue(ratio(orange, lavender) < 4.5f)

        val guarded = CapsuleStyleGenerator.ensureContrast(orange, lavender)

        assertTrue(ratio(guarded, lavender) >= 4.5f)
        // Lightness-only adjustment: the color gets darker, not replaced.
        assertTrue(guarded.red < orange.red)
        assertTrue(guarded.green < orange.green)
    }

    @Test
    fun dimColorOnNearBlackIsLightenedToPass() {
        val dim = Color(0.35f, 0.35f, 0.40f)
        val nearBlack = Color(0.05f, 0.05f, 0.08f)
        assertTrue(ratio(dim, nearBlack) < 4.5f)

        val guarded = CapsuleStyleGenerator.ensureContrast(dim, nearBlack)

        assertTrue(ratio(guarded, nearBlack) >= 4.5f)
        assertTrue(guarded.red > dim.red)
    }

    @Test
    fun generatedStylesPassContrastForTextPairingsAcrossSeeds() {
        for (seed in 1u..32u) {
            for (dark in listOf(false, true)) {
                val style = CapsuleStyleGenerator.fromIdentity(
                    capsuleIdentity(seed),
                    dark
                )
                assertNotNull("seed=$seed dark=$dark", style)
                style!!
                val bg = style.backgroundColor
                assertTrue("body seed=$seed dark=$dark", ratio(style.bodyColor, bg) >= 4.5f)
                assertTrue("h1 seed=$seed dark=$dark", ratio(style.heading1Color, bg) >= 4.5f)
                assertTrue("h2 seed=$seed dark=$dark", ratio(style.heading2Color, bg) >= 4.5f)
                assertTrue("h3 seed=$seed dark=$dark", ratio(style.heading3Color, bg) >= 4.5f)
                assertTrue("quote seed=$seed dark=$dark", ratio(style.quoteTextColor, bg) >= 4.5f)
                assertTrue("link seed=$seed dark=$dark", ratio(style.linkTextColor, bg) >= 4.5f)
                assertTrue(
                    "preformat seed=$seed dark=$dark",
                    ratio(style.preformattedTextColor, style.preformattedBackgroundColor) >= 4.5f
                )
            }
        }
    }

    private fun capsuleIdentity(paletteSeed: UInt) = CapsuleIdentity(
        icon = null,
        themeSeed = paletteSeed,
        paletteSeed = paletteSeed,
        themeSeedSource = "test",
        paletteSeedSource = "test"
    )
}
