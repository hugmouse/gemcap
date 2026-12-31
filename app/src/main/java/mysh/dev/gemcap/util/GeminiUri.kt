package mysh.dev.gemcap.util

import java.net.IDN
import java.net.URI
import java.nio.charset.StandardCharsets

object GeminiUri {
    const val DEFAULT_PORT = 1965

    // Protocol limit on the request URI; mirrors the check in GeminiClient.
    const val MAX_URI_BYTES = 1024

    fun host(url: String): String {
        return try {
            URI(url).host ?: ""
        } catch (e: Exception) {
            ""
        }
    }

    fun path(url: String): String {
        return try {
            URI(url).path.takeUnless { it.isNullOrEmpty() } ?: "/"
        } catch (e: Exception) {
            "/"
        }
    }

    fun port(url: String): Int {
        return try {
            val p = URI(url).port
            if (p == -1) DEFAULT_PORT else p
        } catch (e: Exception) {
            DEFAULT_PORT
        }
    }
    fun sameOrigin(first: URI, second: URI): Boolean =
        first.scheme.equals("gemini", ignoreCase = true) &&
            second.scheme.equals("gemini", ignoreCase = true) &&
            first.host != null && first.host.equals(second.host, ignoreCase = true) &&
            (if (first.port == -1) DEFAULT_PORT else first.port) ==
            (if (second.port == -1) DEFAULT_PORT else second.port)

    // TODO: building URIs this way feels fragile, needs testing before
    // pushing into google app store

    /**
     * Canonical Gemini wire normalization shared by GeminiClient and
     * [normalizedWireUrl]: rebuilds the URL as `gemini://` + raw authority
     * + raw path (empty becomes "/") + raw query, dropping any fragment,
     * then expands via `URI.toASCIIString()`. Raw parts are used so escaped
     * path/query bytes are kept intact on the wire.
     *
     * This is the throwing core formerly duplicated in
     * GeminiClient.normalizeUrl. It throws URISyntaxException for a
     * malformed [url] (or rebuilt URI) and IllegalArgumentException
     * ("Expected a Gemini URL with a hostname") when the scheme is not
     * `gemini` (case-insensitive) or the host is null. URI-length
     * enforcement deliberately stays in GeminiClient.normalizeUrl (which
     * layers UriTooLongException on this result): [normalizedWireUrl]
     * must still return an overlong wire URL so the input dialog can
     * report its byte length against the limit instead of treating it
     * as invalid.
     */
    fun normalizeGeminiUrl(url: String): String {
        var uri = URI(url)
        // URI.host is null for non-ASCII authorities; punycode the host and
        // rebuild so the existing validations below run on the ASCII URI.
        if (uri.host == null && uri.rawAuthority != null) {
            uri = withPunycodeHost(uri)
        }
        require("gemini".equals(uri.scheme, ignoreCase = true) && uri.host != null) {
            "Expected a Gemini URL with a hostname"
        }
        // Gemini has no userinfo; credentials would leak into the request
        // line, address bar and history if carried through rawAuthority.
        require(uri.userInfo == null) { "Expected a Gemini URL without userinfo" }
        // URI parses out-of-range ports without complaint (e.g. :99999);
        // reject here instead of failing as a retryable connection error.
        require(uri.port == -1 || uri.port in 1..65535) { "Expected a Gemini URL with a valid port" }
        // Keep escaped query and path bytes intact on the wire.
        return URI(buildString {
            append("gemini://").append(uri.rawAuthority)
            append(uri.rawPath?.ifEmpty { "/" } ?: "/")
            uri.rawQuery?.let { append('?').append(it) }
        }).toASCIIString()
    }

    /**
     * Rebuilds [uri] with a punycode (IDNA ASCII) host when its authority
     * could not be parsed into a host (non-ASCII authorities). Userinfo,
     * port, path, query and fragment are preserved raw; bracketed IP
     * literals are left alone (the caller then rejects them if still
     * hostless). [IDN.toASCII] throws IllegalArgumentException for invalid
     * labels, which propagates as an invalid-URL failure.
     */
    private fun withPunycodeHost(uri: URI): URI {
        val authority = uri.rawAuthority ?: return uri
        val atIndex = authority.lastIndexOf('@')
        val userInfoPrefix = if (atIndex >= 0) authority.substring(0, atIndex + 1) else ""
        val hostPort = if (atIndex >= 0) authority.substring(atIndex + 1) else authority
        if (hostPort.isEmpty() || hostPort.startsWith("[")) return uri
        val colonIndex = hostPort.indexOf(':')
        val hostPart = if (colonIndex >= 0) hostPort.substring(0, colonIndex) else hostPort
        val portSuffix = if (colonIndex >= 0) hostPort.substring(colonIndex) else ""
        if (hostPart.isEmpty()) return uri
        val asciiHost = IDN.toASCII(hostPart)
        if (asciiHost == hostPart) return uri
        return URI(buildString {
            append(uri.scheme ?: "gemini").append("://")
            append(userInfoPrefix).append(asciiHost).append(portSuffix)
            uri.rawPath?.let { append(it) }
            uri.rawQuery?.let { append('?').append(it) }
            uri.rawFragment?.let { append('#').append(it) }
        })
    }

    /**
     * Resolves [reference] against [baseUrl], returning null on any parse
     * failure. Unlike [URI.resolve], query-only references ("?page=2", a
     * bare "?", "?q#frag") retain the full base path per RFC 3986 §5.4.1
     * instead of dropping the last segment, and empty/fragment-only
     * references retain the base path and query (dropping only the base
     * fragment). Everything else delegates to [URI.resolve]. Raw base
     * components are reused so percent-escapes survive verbatim; wire
     * normalization drops fragments later.
     */
    fun resolveReference(baseUrl: String, reference: String): String? = try {
        val base = URI(baseUrl)
        when {
            reference.isEmpty() -> {
                val result = baseUrl.substringBefore('#')
                URI(result).toString()
            }

            reference.startsWith("#") -> {
                val result = baseUrl.substringBefore('#') + reference
                URI(result).toString()
            }

            reference.startsWith("?") -> {
                val result = if (base.scheme != null && base.rawAuthority != null) {
                    buildString {
                        append(base.scheme).append("://").append(base.rawAuthority)
                        append(base.rawPath?.ifEmpty { "/" } ?: "/")
                        append(reference)
                    }
                } else {
                    // No authority to reconstruct (e.g. opaque base): strip
                    // the base fragment first, then its query, verbatim.
                    baseUrl.substringBefore('#').substringBefore('?') + reference
                }
                URI(result).toString()
            }

            else -> base.resolve(reference).toString()
        }
    } catch (_: Exception) {
        null
    }

    /** [normalizeGeminiUrl] for UI code that must fail closed: null on any normalization failure. */
    fun normalizedWireUrl(url: String): String? =
        runCatching { normalizeGeminiUrl(url) }.getOrNull()

    fun buildInputUrl(targetUrl: String, userInput: String): String {
        val encodedInput = encodeQueryComponent(userInput)
        if (targetUrl.contains("%s")) {
            return targetUrl.replace("%s", encodedInput)
        }

        val uri = URI(targetUrl)
        val baseUrl = targetUrl.substringBefore('#').substringBefore('?')
        val fragment = uri.rawFragment?.let { "#$it" }.orEmpty()
        return "$baseUrl?$encodedInput$fragment"
    }

    /** Public wrapper around the query encoder used by [buildInputUrl]. */
    fun encodeUserInput(value: String): String = encodeQueryComponent(value)

    private fun encodeQueryComponent(value: String): String {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        val builder = StringBuilder(bytes.size)

        for (byte in bytes) {
            val codePoint = byte.toInt() and 0xFF
            if (isQueryChar(codePoint)) {
                builder.append(codePoint.toChar())
            } else {
                builder.append('%')
                builder.append(HEX_DIGITS[codePoint ushr 4])
                builder.append(HEX_DIGITS[codePoint and 0x0F])
            }
        }

        return builder.toString()
    }

    private fun isQueryChar(codePoint: Int): Boolean {
        return when (codePoint.toChar()) {
            in 'a'..'z',
            in 'A'..'Z',
            in '0'..'9',
            '-', '.', '_', '~',
            '!', '$', '&', '\'', '(', ')', '*', '+', ',', ';', '=',
            ':', '@', '/', '?' -> true
            else -> false
        }
    }

    private val HEX_DIGITS = "0123456789ABCDEF".toCharArray()
}
