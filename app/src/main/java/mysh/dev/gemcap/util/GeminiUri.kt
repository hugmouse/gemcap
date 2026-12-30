package mysh.dev.gemcap.util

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

    // The URL exactly as GeminiClient puts it on the wire: mirrors the
    // private GeminiClient.normalizeUrl step for step (gemini scheme +
    // hostname required, raw authority kept, empty path becomes "/",
    // fragment dropped, URI.toASCIIString() expansion applied). KEEP IN
    // SYNC with GeminiClient.normalizeUrl -- it is duplicated here because
    // GeminiClient owns the throwing/length-checking version; this one
    // returns null instead of throwing so UI code can fail closed.
    fun normalizedWireUrl(url: String): String? {
        return try {
            val uri = URI(url)
            if (!"gemini".equals(uri.scheme, ignoreCase = true) || uri.host == null) {
                return null
            }
            // Keep escaped query and path bytes intact on the wire.
            URI(buildString {
                append("gemini://").append(uri.rawAuthority)
                append(uri.rawPath?.ifEmpty { "/" } ?: "/")
                uri.rawQuery?.let { append('?').append(it) }
            }).toASCIIString()
        } catch (e: Exception) {
            null
        }
    }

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
