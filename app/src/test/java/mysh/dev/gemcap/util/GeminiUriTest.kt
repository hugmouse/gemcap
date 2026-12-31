package mysh.dev.gemcap.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.URI

class GeminiUriTest {

    // --- host / path / port -------------------------------------------------

    @Test
    fun hostExtractsHostname() {
        assertEquals("example.com", GeminiUri.host("gemini://example.com/a/b?x=1"))
        assertEquals("example.com", GeminiUri.host("gemini://example.com:1965/"))
    }

    @Test
    fun hostIsEmptyForHostlessOrMalformed() {
        assertEquals("", GeminiUri.host("just-a-path"))
        assertEquals("", GeminiUri.host("gemini://exa mple.com/"))
    }

    @Test
    fun pathDefaultsToSlash() {
        assertEquals("/", GeminiUri.path("gemini://example.com"))
        assertEquals("/", GeminiUri.path("gemini://example.com?query=1"))
        assertEquals("/", GeminiUri.path("not a uri at all"))
    }

    @Test
    fun pathExtractsPathOnly() {
        assertEquals("/a/b", GeminiUri.path("gemini://example.com/a/b?x=1#frag"))
    }

    @Test
    fun portDefaultsTo1965() {
        assertEquals(1965, GeminiUri.DEFAULT_PORT)
        assertEquals(1965, GeminiUri.port("gemini://example.com/"))
        assertEquals(1234, GeminiUri.port("gemini://example.com:1234/"))
    }

    // --- normalizeGeminiUrl -------------------------------------------------

    @Test
    fun normalizeAddsSlashToEmptyPath() {
        assertEquals(
            "gemini://example.com/",
            GeminiUri.normalizeGeminiUrl("gemini://example.com")
        )
    }

    @Test
    fun normalizeDropsFragmentAndLowercasesSchemeOnly() {
        assertEquals(
            "gemini://Example.COM/Path?Query=1",
            GeminiUri.normalizeGeminiUrl("GEMINI://Example.COM/Path?Query=1#frag")
        )
    }

    @Test
    fun normalizePreservesEscapesAndExplicitPort() {
        assertEquals(
            "gemini://example.com:1965/a%20b/%C3%A9?x=%20",
            GeminiUri.normalizeGeminiUrl("gemini://example.com:1965/a%20b/%C3%A9?x=%20")
        )
    }

    @Test
    fun normalizeRejectsNonGeminiScheme() {
        assertNormalizeThrows("https://example.com/")
    }

    @Test
    fun normalizeRejectsHostlessGeminiUrl() {
        assertNormalizeThrows("gemini:///path")
    }

    @Test
    fun normalizedWireUrlIsNullForInvalidUrls() {
        assertNull(GeminiUri.normalizedWireUrl("https://example.com/"))
        assertNull(GeminiUri.normalizedWireUrl("gemini://exa mple.com/"))
        assertEquals(
            "gemini://example.com/a",
            GeminiUri.normalizedWireUrl("gemini://example.com/a#frag")
        )
    }

    @Test
    fun normalizedWireUrlStillReturnsOverlongUrls() {
        // Length enforcement lives in GeminiClient; normalization itself
        // must return the overlong wire URL so callers can report its size.
        val url = "gemini://example.com/" + "a".repeat(2048)
        assertEquals(url, GeminiUri.normalizedWireUrl(url))
        assertTrue(url.toByteArray(Charsets.UTF_8).size > GeminiUri.MAX_URI_BYTES)
    }

    // --- buildInputUrl ------------------------------------------------------

    @Test
    fun buildInputUrlAppendsEncodedQuery() {
        assertEquals(
            "gemini://example.com/search?hello%20world",
            GeminiUri.buildInputUrl("gemini://example.com/search", "hello world")
        )
    }

    @Test
    fun buildInputUrlReplacesTemplatePlaceholder() {
        assertEquals(
            "gemini://example.com/q?q=a/b%20c&page=1",
            GeminiUri.buildInputUrl("gemini://example.com/q?q=%s&page=1", "a/b c")
        )
    }

    @Test
    fun buildInputUrlReplacesExistingQueryWhenNoPlaceholder() {
        assertEquals(
            "gemini://example.com/p?new",
            GeminiUri.buildInputUrl("gemini://example.com/p?old=1", "new")
        )
    }

    @Test
    fun buildInputUrlKeepsFragmentAfterQuery() {
        assertEquals(
            "gemini://example.com/p?x%20y#section",
            GeminiUri.buildInputUrl("gemini://example.com/p#section", "x y")
        )
    }

    @Test
    fun buildInputUrlEncodesNonAsciiAsUtf8PercentEscapes() {
        assertEquals(
            "gemini://example.com/search?caf%C3%A9",
            GeminiUri.buildInputUrl("gemini://example.com/search", "café")
        )
    }

    // --- resolveReference ---------------------------------------------------

    @Test
    fun resolveReferenceQueryOnlyRetainsBasePath() {
        // RFC 3986 §5.4.1: URI.resolve would drop index.gmi here.
        assertEquals(
            "gemini://example.com/news/index.gmi?page=2",
            GeminiUri.resolveReference(
                "gemini://example.com/news/index.gmi?page=1", "?page=2"
            )
        )
    }

    @Test
    fun resolveReferenceBareQuestionMarkRetainsBasePath() {
        assertEquals(
            "gemini://example.com/news/index.gmi?",
            GeminiUri.resolveReference(
                "gemini://example.com/news/index.gmi?page=1", "?"
            )
        )
    }

    @Test
    fun resolveReferenceQueryWithFragmentRetainsBasePath() {
        assertEquals(
            "gemini://example.com/news/index.gmi?q=1#frag",
            GeminiUri.resolveReference(
                "gemini://example.com/news/index.gmi?page=1#old", "?q=1#frag"
            )
        )
    }

    @Test
    fun resolveReferenceFragmentOnlyRetainsPathAndQuery() {
        assertEquals(
            "gemini://example.com/news/index.gmi?page=1#section",
            GeminiUri.resolveReference(
                "gemini://example.com/news/index.gmi?page=1#old", "#section"
            )
        )
    }

    @Test
    fun resolveReferenceEmptyKeepsBaseWithoutFragment() {
        assertEquals(
            "gemini://example.com/news/index.gmi?page=1",
            GeminiUri.resolveReference(
                "gemini://example.com/news/index.gmi?page=1#old", ""
            )
        )
    }

    @Test
    fun resolveReferenceQueryOnlyWithEmptyBasePathUsesSlash() {
        assertEquals(
            "gemini://example.com/?page=2",
            GeminiUri.resolveReference("gemini://example.com", "?page=2")
        )
    }

    @Test
    fun resolveReferencePreservesPercentEscapes() {
        assertEquals(
            "gemini://example.com/a%20b/index.gmi?q=%C3%A9",
            GeminiUri.resolveReference(
                "gemini://example.com/a%20b/index.gmi", "?q=%C3%A9"
            )
        )
    }

    @Test
    fun resolveReferenceNormalRelativeAndAbsoluteUnchanged() {
        val base = "gemini://example.com/news/index.gmi?page=1"
        assertEquals(
            "gemini://example.com/news/other.gmi",
            GeminiUri.resolveReference(base, "other.gmi")
        )
        assertEquals(
            "gemini://example.com/up.gmi",
            GeminiUri.resolveReference(base, "../up.gmi")
        )
        assertEquals(
            "gemini://example.com/abs.gmi",
            GeminiUri.resolveReference(base, "/abs.gmi")
        )
        assertEquals(
            "gemini://other.example.net/x.gmi",
            GeminiUri.resolveReference(base, "gemini://other.example.net/x.gmi")
        )
        assertEquals(
            "https://example.com/x",
            GeminiUri.resolveReference(base, "https://example.com/x")
        )
    }

    @Test
    fun resolveReferenceReturnsNullOnParseFailure() {
        assertNull(GeminiUri.resolveReference("gemini://exa mple.com/", "?x=1"))
        assertNull(
            GeminiUri.resolveReference("gemini://example.com/", "https://exa mple.com/")
        )
        assertNull(
            GeminiUri.resolveReference("gemini://example.com/p", "?bad query")
        )
    }

    @Test
    fun encodeUserInputMatchesBuildInputUrlEncoding() {
        assertEquals("hello%20world", GeminiUri.encodeUserInput("hello world"))
        assertEquals("caf%C3%A9", GeminiUri.encodeUserInput("café"))
        assertEquals("a+b%20c", GeminiUri.encodeUserInput("a+b c"))
    }

    // --- IDN hostnames ------------------------------------------------------

    @Test
    fun normalizePunycodesUnicodeHostname() {
        assertEquals(
            "gemini://xn--bcher-kva.example/",
            GeminiUri.normalizeGeminiUrl("gemini://bücher.example")
        )
    }

    @Test
    fun normalizeLeavesPunycodeHostnameUnchanged() {
        assertEquals(
            "gemini://xn--bcher-kva.example/",
            GeminiUri.normalizeGeminiUrl("gemini://xn--bcher-kva.example/")
        )
    }

    @Test
    fun normalizePreservesPortPathQueryWithUnicodeHostname() {
        assertEquals(
            "gemini://xn--bcher-kva.example:1965/path?x=1",
            GeminiUri.normalizeGeminiUrl("gemini://bücher.example:1965/path?x=1")
        )
        assertEquals(
            "gemini://xn--bcher-kva.example/p",
            GeminiUri.normalizedWireUrl("gemini://bücher.example/p#frag")
        )
    }

    @Test
    fun normalizeRejectsUnicodeHostnameWithUserinfo() {
        assertNormalizeThrows("gemini://user@bücher.example/")
    }

    @Test
    fun normalizeRejectsInvalidUnicodeHostname() {
        assertNormalizeThrows("gemini://bücher..example/")
    }

    // --- sameOrigin ---------------------------------------------------------

    @Test
    fun sameOriginIgnoresDefaultPortAndHostCase() {
        assertTrue(
            GeminiUri.sameOrigin(
                URI("gemini://example.com/a"),
                URI("gemini://EXAMPLE.com:1965/b")
            )
        )
    }

    @Test
    fun sameOriginRejectsDifferentPortHostOrScheme() {
        assertFalse(
            GeminiUri.sameOrigin(
                URI("gemini://example.com:1966/"),
                URI("gemini://example.com/")
            )
        )
        assertFalse(
            GeminiUri.sameOrigin(
                URI("gemini://example.com/"),
                URI("gemini://other.example.com/")
            )
        )
        assertFalse(
            GeminiUri.sameOrigin(
                URI("https://example.com/"),
                URI("gemini://example.com/")
            )
        )
    }

    @Test
    fun normalizeRejectsOutOfRangePorts() {
        assertNormalizeThrows("gemini://example.com:99999/p1")
        assertNormalizeThrows("gemini://example.com:65536/p1")
        assertNormalizeThrows("gemini://example.com:0/p1")
        assertEquals(
            "gemini://example.com:65535/p1",
            GeminiUri.normalizeGeminiUrl("gemini://example.com:65535/p1")
        )
    }

    @Test
    fun normalizeRejectsUserinfo() {
        assertNormalizeThrows("gemini://user:pass@example.com/p1")
        assertNormalizeThrows("gemini://user@example.com/p1")
    }

    private fun assertNormalizeThrows(url: String) {
        try {
            GeminiUri.normalizeGeminiUrl(url)
            fail("Expected IllegalArgumentException for $url")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }
}
