package mysh.dev.gemcap.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiParserRegressionTest {

    private val base = "gemini://example.com/dir/index.gmi"
    private val sameHost = "gemini://example.com/"

    // Defect C: a leading UTF-8 BOM must not demote "# Title" to plain text.
    @Test
    fun bomBeforeFirstHeadingKeepsHeadingAndTitle() {
        val content = GeminiParser.parse("\uFEFF# Title\nBody text", base)

        val heading = content[0] as GeminiContent.Heading
        assertEquals(1, heading.level)
        assertEquals("Title", heading.text)

        // Same title extraction BrowserViewModel.buildPreparedGemtext uses:
        // first level-1 heading with non-blank text.
        val title = content.filterIsInstance<GeminiContent.Heading>()
            .firstOrNull { it.level == 1 && it.text.isNotBlank() }?.text
        assertEquals("Title", title)
    }

    @Test
    fun onlyOneLeadingBomIsStripped() {
        val content = GeminiParser.parse("\uFEFF\uFEFF# Title", base)
        assertEquals(GeminiContent.Text(0, "\uFEFF# Title"), content[0])
    }

    // Defect D: blank lines at the start (and end) of a fenced block are
    // literal lines and must be preserved.
    @Test
    fun preformattedBlockPreservesLeadingAndTrailingBlankLines() {
        val content = GeminiParser.parse(
            listOf("```alt text", "", "", "code", "", "```", "after").joinToString("\n"),
            base
        )
        assertEquals(2, content.size)
        assertEquals(
            GeminiContent.Preformatted(0, "\n\ncode\n", "alt text"),
            content[0]
        )
        assertEquals(GeminiContent.Text(1, "after"), content[1])
    }

    @Test
    fun unterminatedPreformattedBlockPreservesLeadingBlankLine() {
        val content = GeminiParser.parse("```\n\ncode line", base)
        assertEquals(
            listOf(GeminiContent.Preformatted(0, "\ncode line", "")),
            content
        )
    }

    // Defect E: a ZWJ emoji sequence is one icon, not a split glyph.
    // "man + ZWJ + laptop" written with escapes so the invisible ZWJ
    // cannot be lost in transit.
    @Test
    fun zwjEmojiIconIsTakenWholeFromLinkLabel() {
        val zwjIcon = "\uD83D\uDC68\u200D\uD83D\uDCBB"
        val content = GeminiParser.parse(
            "=> gemini://example.com/page $zwjIcon Dev Label",
            sameHost
        )
        val link = content[0] as GeminiContent.Link
        assertEquals(zwjIcon, link.labelIcon)
        assertEquals("Dev Label", link.text)
        assertTrue(LinkFlag.ICON_FROM_LABEL in link.flags)
    }

    @Test
    fun regionalIndicatorFlagIconIsTakenWhole() {
        val flag = "\uD83C\uDDFA\uD83C\uDDF8"
        val content = GeminiParser.parse(
            "=> gemini://example.com/page $flag Flag",
            sameHost
        )
        val link = content[0] as GeminiContent.Link
        assertEquals(flag, link.labelIcon)
        assertEquals("Flag", link.text)
    }

    @Test
    fun plainTextLabelHasNoIcon() {
        val content = GeminiParser.parse(
            "=> gemini://example.com/page Hello world",
            sameHost
        )
        val link = content[0] as GeminiContent.Link
        assertEquals("Hello world", link.text)
        assertNull(link.labelIcon)
    }
}
