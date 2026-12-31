package mysh.dev.gemcap.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiParserTest {

    private val base = "gemini://example.com/dir/index.gmi"

    @Test
    fun plainLineIsTextWithSequentialIds() {
        val content = GeminiParser.parse("hello\nworld", base)
        assertEquals(2, content.size)
        assertEquals(GeminiContent.Text(0, "hello"), content[0])
        assertEquals(GeminiContent.Text(1, "world"), content[1])
    }

    @Test
    fun headingsParseAllThreeLevels() {
        val content = GeminiParser.parse(
            listOf("# Title", "## Sub title", "### Deep", "#NoSpace").joinToString("\n"),
            base
        )
        assertEquals(4, content.size)

        val h1 = content[0] as GeminiContent.Heading
        assertEquals(1, h1.level)
        assertEquals("Title", h1.text)

        val h2 = content[1] as GeminiContent.Heading
        assertEquals(2, h2.level)
        assertEquals("Sub title", h2.text)

        val h3 = content[2] as GeminiContent.Heading
        assertEquals(3, h3.level)
        assertEquals("Deep", h3.text)

        val h1NoSpace = content[3] as GeminiContent.Heading
        assertEquals(1, h1NoSpace.level)
        assertEquals("NoSpace", h1NoSpace.text)
    }

    @Test
    fun listItemsParseWithSpaceOrTab() {
        val content = GeminiParser.parse("* one\n*\ttwo", base)
        assertEquals(GeminiContent.ListItem(0, "one"), content[0])
        assertEquals(GeminiContent.ListItem(1, "two"), content[1])
    }

    @Test
    fun quoteLinesParse() {
        val content = GeminiParser.parse("> quoted\n>nospace", base)
        assertEquals(GeminiContent.Quote(0, "quoted"), content[0])
        assertEquals(GeminiContent.Quote(1, "nospace"), content[1])
    }

    @Test
    fun linkWithLabelOnSameHost() {
        val content = GeminiParser.parse(
            "=> gemini://example.com/page Click here",
            "gemini://example.com/"
        )
        assertEquals(1, content.size)
        val link = content[0] as GeminiContent.Link
        assertEquals("gemini://example.com/page", link.url)
        assertEquals("gemini://example.com/page", link.resolvedUrl)
        assertEquals("Click here", link.text)
        assertEquals(LinkScheme.GEMINI, link.scheme)
        assertTrue(LinkFlag.HUMAN_READABLE in link.flags)
        assertFalse(LinkFlag.REMOTE in link.flags)
        assertNull(link.labelIcon)
    }

    @Test
    fun linkWithoutLabelFallsBackToUrlAsText() {
        val content = GeminiParser.parse("=> gemini://example.com/page", base)
        val link = content[0] as GeminiContent.Link
        assertEquals("gemini://example.com/page", link.text)
        assertFalse(LinkFlag.HUMAN_READABLE in link.flags)
    }

    @Test
    fun relativeLinkResolvesAgainstBase() {
        val content = GeminiParser.parse("=> other.gmi Over there", base)
        val link = content[0] as GeminiContent.Link
        assertEquals("other.gmi", link.url)
        assertEquals("gemini://example.com/dir/other.gmi", link.resolvedUrl)
        assertEquals("Over there", link.text)
        assertEquals(LinkScheme.GEMINI, link.scheme)
    }

    @Test
    fun remoteLinkIsFlagged() {
        val content = GeminiParser.parse(
            "=> gemini://other.example.net/page Label",
            "gemini://example.com/"
        )
        val link = content[0] as GeminiContent.Link
        assertTrue(LinkFlag.REMOTE in link.flags)
    }

    @Test
    fun queryTemplateAndTrailingQuestionMarkLinksAreFlagged() {
        val templated = GeminiParser.parse(
            "=> gemini://example.com/search?q=%s Search",
            "gemini://example.com/"
        )[0] as GeminiContent.Link
        assertTrue(LinkFlag.QUERY in templated.flags)

        val trailing = GeminiParser.parse(
            "=> gemini://example.com/find? Find",
            "gemini://example.com/"
        )[0] as GeminiContent.Link
        assertTrue(LinkFlag.QUERY in trailing.flags)
    }

    @Test
    fun mediaLinkBecomesCollapsedEmbeddedMedia() {
        val content = GeminiParser.parse(
            "=> gemini://example.com/pic.png Picture",
            "gemini://example.com/"
        )
        assertEquals(1, content.size)
        val media = content[0] as GeminiContent.EmbeddedMedia
        assertEquals("gemini://example.com/pic.png", media.url)
        assertEquals("image/png", media.mimeType)
        assertEquals("Picture", media.linkText)
        assertEquals(GeminiContent.EmbeddedMediaState.COLLAPSED, media.state)
    }

    @Test
    fun blankLinkLineFallsBackToText() {
        val content = GeminiParser.parse("=>", base)
        assertEquals(listOf(GeminiContent.Text(0, "=>")), content)
    }

    @Test
    fun emojiIconIsExtractedFromLinkLabel() {
        val content = GeminiParser.parse(
            "=> gemini://example.com/page 🚀 Launch",
            "gemini://example.com/"
        )
        val link = content[0] as GeminiContent.Link
        assertEquals("Launch", link.text)
        assertEquals("🚀", link.labelIcon)
        assertTrue(LinkFlag.ICON_FROM_LABEL in link.flags)
    }

    @Test
    fun preformattedBlockCollectsLinesAndAltText() {
        val content = GeminiParser.parse(
            listOf("```alt text", "line1", "line2", "```", "after").joinToString("\n"),
            base
        )
        assertEquals(2, content.size)
        assertEquals(
            GeminiContent.Preformatted(0, "line1\nline2", "alt text"),
            content[0]
        )
        assertEquals(GeminiContent.Text(1, "after"), content[1])
    }

    @Test
    fun unterminatedPreformattedBlockIsFlushedAtEnd() {
        val content = GeminiParser.parse("```\ncode line", base)
        assertEquals(
            listOf(GeminiContent.Preformatted(0, "code line", "")),
            content
        )
    }

    @Test
    fun detectMediaMimeTypeIsCaseInsensitiveAndGeminiOnly() {
        assertEquals(
            "image/jpeg",
            GeminiParser.detectMediaMimeType("gemini://example.com/photo.JPG?size=1")
        )
        assertEquals(
            "audio/mpeg",
            GeminiParser.detectMediaMimeType("gemini://example.com/song.mp3")
        )
        assertNull(GeminiParser.detectMediaMimeType("https://example.com/pic.png"))
        assertNull(GeminiParser.detectMediaMimeType("gemini://example.com/movie.txt"))
    }

    @Test
    fun hostnameEndingInMediaExtensionIsNotMedia() {
        assertNull(GeminiParser.detectMediaMimeType("gemini://example.mov"))
        assertNull(GeminiParser.detectMediaMimeType("gemini://example.mov/"))
        assertNull(GeminiParser.detectMediaMimeType("gemini://example.png"))

        val mov = GeminiParser.parse("=> gemini://example.mov Watch", base)[0]
        assertTrue(mov is GeminiContent.Link)

        val pngLink = GeminiParser.parse(
            "=> gemini://example.png Host root", base
        )[0] as GeminiContent.Link
        assertFalse(LinkFlag.IMAGE_EXT in pngLink.flags)
    }

    @Test
    fun pathMediaExtensionIsMedia() {
        assertEquals(
            "image/png",
            GeminiParser.detectMediaMimeType("gemini://example.com/pic.png")
        )
        assertEquals(
            "image/png",
            GeminiParser.detectMediaMimeType("photo.png")
        )
        assertEquals(
            "image/png",
            GeminiParser.detectMediaMimeType("../media/photo.png")
        )
        assertEquals(
            "video/quicktime",
            GeminiParser.detectMediaMimeType("gemini://example.com/clip.mov?x=1")
        )
    }

    @Test
    fun relativeMediaEmbeddedUrlIsResolvedAbsolute() {
        val content = GeminiParser.parse("=> ../media/photo.png Picture", base)
        val media = content[0] as GeminiContent.EmbeddedMedia
        assertEquals("gemini://example.com/media/photo.png", media.url)
        assertEquals("image/png", media.mimeType)
    }

    @Test
    fun plainRelativeMediaEmbeddedUrlIsResolvedAbsolute() {
        val content = GeminiParser.parse("=> photo.png Picture", base)
        val media = content[0] as GeminiContent.EmbeddedMedia
        assertEquals("gemini://example.com/dir/photo.png", media.url)
        assertEquals("image/png", media.mimeType)
    }

    @Test
    fun queryOnlyLinkResolvesRetainingBasePath() {
        val content = GeminiParser.parse(
            "=> ?page=2 Page 2",
            "gemini://example.com/news/index.gmi?page=1"
        )
        val link = content[0] as GeminiContent.Link
        assertEquals("?page=2", link.url)
        assertEquals(
            "gemini://example.com/news/index.gmi?page=2",
            link.resolvedUrl
        )
    }
}
