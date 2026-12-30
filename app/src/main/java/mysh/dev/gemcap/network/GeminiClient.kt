package mysh.dev.gemcap.network

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import mysh.dev.gemcap.data.EncryptedIdentityStorage
import mysh.dev.gemcap.domain.ConsoleCategory
import mysh.dev.gemcap.domain.ConsoleLevel
import mysh.dev.gemcap.domain.ConsoleLogger
import mysh.dev.gemcap.domain.GeminiResponse
import mysh.dev.gemcap.domain.ServerCertInfo
import mysh.dev.gemcap.domain.ServerCertificateWarning
import mysh.dev.gemcap.domain.ServerCertificateInterstitial
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x500.style.BCStyle
import java.io.ByteArrayOutputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URISyntaxException
import java.net.UnknownHostException
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLProtocolException
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager

private const val TAG = "GeminiClient"
private const val MAX_URI_BYTES = 1024
private const val MAX_SSL_RETRIES = 3
// F5: pre-request timeouts/handshake drops get exactly one extra attempt
// (2 total), non-sensitive only; see fetchWithRetry for the attempt table.
private const val MAX_TIMEOUT_RETRIES = 1
// Phases in fetchInternal that complete before the Gemini request line is
// flushed. A timeout/EOF/reset in one of these phases means the request
// cannot have reached the server, so one automatic retry cannot
// double-execute a status-10 submit. "sending Gemini request" is excluded
// (write/flush may partially deliver) as is "reading Gemini response".
private val PRE_REQUEST_PHASES = setOf(
    "opening socket",
    "DNS resolution",
    "TCP connection",
    "TLS handshake",
    "server certificate verification"
)
private const val TIMEOUT_RETRY_DELAY_MS = 300L
private const val CONNECT_TIMEOUT_MS = 10_000
private const val READ_TIMEOUT_MS = 30_000
private const val MAX_HEADER_BYTES = 1024
internal const val DEFAULT_MAX_RESPONSE_BODY_BYTES = 16 * 1024 * 1024
private const val MAX_FILE_RESPONSE_BODY_BYTES = 500 * 1024 * 1024

class UriTooLongException(length: Int) :
    Exception("URI exceeds maximum length of $MAX_URI_BYTES bytes (was $length)")

/** Deterministic failure: re-fetching the same URL will exceed the limit again. */
class ResponseTooLargeException : Exception("Response too large")

sealed class GeminiFetchResult {
    data class Success(
        val response: GeminiResponse,
        val tofuResult: TofuResult,
        val serverCertInfo: ServerCertInfo? = null
    ) : GeminiFetchResult()

    data class CertificateWarning(val interstitial: ServerCertificateInterstitial) : GeminiFetchResult()

    data class CertificateRequired(
        val statusCode: Int,
        val meta: String,
        val url: String
    ) : GeminiFetchResult()

    /**
     * @property isPreRequestFailure true only when [exception] is a timeout
     * or handshake EOF/reset that occurred in a [PRE_REQUEST_PHASES] phase,
     * before the request line was flushed, so re-sending cannot duplicate a
     * status-10 submit. Set by fetchInternal from the phase at failure time;
     * read only by fetchWithRetry's retry decision.
     */
    data class Error(
        val exception: Exception,
        val isPreRequestFailure: Boolean = false
    ) : GeminiFetchResult()
}

class GeminiClient(
    context: Context,
    private val identityStorage: EncryptedIdentityStorage,
    private val maxResponseBodyBytes: Int = DEFAULT_MAX_RESPONSE_BODY_BYTES,
    private val consoleLogger: ConsoleLogger = ConsoleLogger.NoOp
) {

    private val tofuTrustManager = TofuTrustManager(context, consoleLogger)

    init {
        require(maxResponseBodyBytes > 0) { "maxResponseBodyBytes must be > 0" }
    }

    private fun createSslContext(certAlias: String?, trustManager: TrustManager): SSLContext {
        val keyManager = SelectiveKeyManager(identityStorage, certAlias)
        return SSLContext.getInstance("TLS").apply {
            init(
                arrayOf<KeyManager>(keyManager),
                arrayOf(trustManager),
                SecureRandom()
            )
        }
    }

    /**
     * Fetches a Gemini URL.
     *
     * @param url The URL to fetch
     * @param certAlias Optional client certificate alias to use for this request
     */
    suspend fun fetch(
        url: String,
        certAlias: String? = null,
        onProgress: ((bytesRead: Long) -> Unit)? = null,
        sensitive: Boolean = false
    ): GeminiFetchResult =
        withContext(Dispatchers.IO) {
            fetchWithRetry(url, certAlias, onProgress, sensitive = sensitive)
        }

    /**
     * Fetches a Gemini URL and streams the response body to a file on disk.
     *
     * Unlike [fetch], this method does not enforce [maxResponseBodyBytes] and can handle
     * arbitrarily large responses (up to 500MB safety limit). The returned [GeminiResponse]
     * will have `body = null`; the data is written to [outputFile].
     *
     * @param url The URL to fetch
     * @param outputFile The file to write the response body to
     * @param certAlias Optional client certificate alias to use for this request
     * @param onProgress Callback invoked with total bytes read so far
     */
    suspend fun fetchToFile(
        url: String,
        outputFile: File,
        certAlias: String? = null,
        onProgress: ((bytesRead: Long) -> Unit)? = null
    ): GeminiFetchResult = withContext(Dispatchers.IO) {
        fetchWithRetry(url, certAlias, onProgress, outputFile)
    }

    /**
     * Retries the fetch on transient SSL errors (BAD_DECRYPT / BAD_RECORD_MAC).
     *
     * Some Android TLS 1.3 implementations (BoringSSL/Conscrypt) can intermittently
     * fail with DECRYPTION_FAILED_OR_BAD_RECORD_MAC when processing post-handshake
     * messages (e.g. NewSessionTicket). A fresh connection usually succeeds.
     *
     * Phase-aware timeout/EOF retry (F5): a SocketTimeoutException, or an
     * SSLProtocolException handshake drop ("Unexpected EOF"/connection reset),
     * is re-sent only when fetchInternal tagged the failure
     * [GeminiFetchResult.Error.isPreRequestFailure], i.e. it happened during
     * DNS resolution, TCP connect or TLS handshake (see PRE_REQUEST_PHASES),
     * before the request line was flushed. A failure while sending or reading
     * ("reading Gemini response") means the request may already have reached
     * the server -- retrying a status-10 form submit (sent as a GET query)
     * would double-execute it -- so it returns at once and the user can Try
     * Again manually from the error page. The returned exception is unchanged
     * (SocketTimeoutException "Connection timed out during <phase>" with the
     * original as cause), so BrowserViewModel's cause-chain timeout mapping
     * is unaffected; the phase lives only on the Error marker.
     *
     * Attempt table (non-sensitive; sensitive requests never auto-retry any
     * failure kind and stop after attempt 1):
     *
     * | Failure sequence | Attempts | Last attempt caused by |
     * | --- | --- | --- |
     * | pre-request timeout/EOF, then same | 2 | the single timeout retry |
     * | send/read-phase timeout or mid-response EOF/reset | 1 | -- (returned at once) |
     * | transient SSL repeatedly | up to 3 | transient-SSL retries |
     * | pre-request timeout/EOF, then transient SSL | 3 | attempt 2: timeout; attempt 3: SSL |
     * | transient SSL, then pre-request timeout/EOF | 2 | attempt 2: SSL; timeout blocked |
     * | pre-request timeout/EOF, then pre-request timeout/EOF | 2 | budget (MAX_TIMEOUT_RETRIES = 1) exhausted |
     *
     * So a timeout/EOF retry only ever causes attempt 2, never attempt 3;
     * a third attempt, when reached, is always caused by the pre-existing
     * transient-SSL retry within the MAX_SSL_RETRIES loop bound.
     * Success/CertificateWarning/CertificateRequired results and
     * non-retryable errors return at once, and CancellationException
     * propagates (ensureActive before each attempt and delay between attempts).
     * The retry re-runs fetchInternal per request, so caller redirects are
     * unchanged; for fetchToFile it restarts the transfer (temp file truncated).
     *
     * The pre-existing transient-SSL retry is left unchanged and remains
     * phase-blind: BAD_DECRYPT / BAD_RECORD_MAC typically surface on
     * post-handshake records while reading, i.e. after the request was sent,
     * so it carries the same theoretical duplicate-submission risk. It is
     * out of scope for this phase-aware timeout/EOF fix (documented residual
     * risk); sensitive requests remain excluded from it for exactly that
     * reason, and a sensitive BAD_DECRYPT returns after attempt 1 (logs
     * still suppressed) for the user to retry explicitly.
     *
     * This is a stupid hack and should be removed if I ever understand the issue.
     */
    private suspend fun fetchWithRetry(
        url: String,
        certAlias: String?,
        onProgress: ((bytesRead: Long) -> Unit)? = null,
        outputFile: File? = null,
        sensitive: Boolean = false
    ): GeminiFetchResult {
        var lastError: GeminiFetchResult.Error? = null
        var timeoutRetriesUsed = 0
        for (attempt in 1..MAX_SSL_RETRIES) {
            currentCoroutineContext().ensureActive()
            val result = fetchInternal(url, certAlias, onProgress, outputFile, sensitive)
            val error = result as? GeminiFetchResult.Error ?: return result
            val exception = error.exception
            if (exception is CancellationException) throw exception

            val sslException = exception as? SSLException
            // Pre-existing transient-SSL retry (takes precedence if both match),
            // but never for sensitive requests (see KDoc): their request may
            // already have reached the server.
            val useSslRetry = !sensitive && sslException != null && isTransientSslException(sslException)
            // Phase-aware timeout/EOF retry: the marker proves the failure
            // preceded the request flush; attempt == 1 ensures it only ever
            // causes attempt 2 (never a timeout-caused attempt 3), and the
            // counter caps timeout-caused retries at MAX_TIMEOUT_RETRIES.
            val useTimeoutRetry = !useSslRetry && !sensitive && attempt == 1 &&
                timeoutRetriesUsed < MAX_TIMEOUT_RETRIES && error.isPreRequestFailure &&
                isOneTimeRetryableFailure(exception)
            if (!useSslRetry && !useTimeoutRetry) {
                return result
            }
            lastError = error
            if (!sensitive) {
                if (useTimeoutRetry) {
                    if (attempt < MAX_SSL_RETRIES) {
                        Log.w(
                            TAG,
                            "Retryable timeout/handshake-drop on attempt $attempt/$MAX_SSL_RETRIES " +
                                "for $url, retrying once on a fresh connection: ${exception.message}"
                        )
                    }
                } else {
                    Log.w(
                        TAG,
                        "Transient SSL error on attempt $attempt/$MAX_SSL_RETRIES " +
                            "for $url: ${sslException?.message}"
                    )
                }
            }
            if (useTimeoutRetry) {
                timeoutRetriesUsed++
            }
            if (attempt < MAX_SSL_RETRIES) {
                currentCoroutineContext().ensureActive()
                delay(if (useTimeoutRetry) TIMEOUT_RETRY_DELAY_MS else 100L * attempt)
            }
        }
        return requireNotNull(lastError) {
            "Retry exhausted without capturing an error result"
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun fetchInternal(
        url: String,
        certAlias: String?,
        onProgress: ((bytesRead: Long) -> Unit)? = null,
        outputFile: File? = null,
        sensitive: Boolean = false
    ): GeminiFetchResult {
        // Normalize and validate URL per Gemini spec. URI-parser detail
        // (indexes, offending characters) stays in the log; the returned
        // exception carries only the short user-facing message. UriTooLong
        // keeps its type so callers can mark the failure non-retryable.
        val normalizedUrl = try {
            normalizeUrl(url)
        } catch (e: UriTooLongException) {
            if (!sensitive) Log.w(TAG, "URI too long for fetch: ${e.message}")
            return GeminiFetchResult.Error(e)
        } catch (e: Exception) {
            if (!sensitive) Log.w(TAG, "Invalid URL for fetch", e)
            return GeminiFetchResult.Error(IllegalArgumentException("Invalid address"))
        }

        val uri = URI(normalizedUrl)
        val host = uri.host ?: return GeminiFetchResult.Error(
            IllegalArgumentException("Invalid address")
        )
        val port = if (uri.port != -1) uri.port else 1965
        if (!sensitive) {
            Log.d(
                TAG,
                "Fetch start url=$normalizedUrl"
            )
            consoleLogger.log(
                ConsoleCategory.NETWORK,
                ConsoleLevel.INFO,
                "\u2192 $normalizedUrl"
            )
        }

        // Each attempt owns a fresh socket and TLS context. Cancellation must
        // close pending I/O immediately, including when a server is restarting.
        var phase = "opening socket"
        var handshakeWarning: ServerCertificateWarning? = null
        return try {
            val trustManager = tofuTrustManager.forOrigin(host, port) { handshakeWarning = it }
            val socketFactory = createSslContext(certAlias, trustManager).socketFactory
            withCancellableSocket { rawSocket ->
                Log.d(TAG, "Connecting to $host:$port...")
                phase = "DNS resolution"
                val address = InetSocketAddress(host, port)
                phase = "TCP connection"
                rawSocket.connect(address, CONNECT_TIMEOUT_MS)

                // Wrap with SSL using the hostname - this properly binds the hostname
                // to the native SSL object for correct SNI, session management, and
                // TLS record processing. Using createSocket(socket, host, port, autoClose)
                // avoids BAD_DECRYPT errors that occur when hostname is only set via
                // sslParameters after socket creation.
                val sslSocket = socketFactory.createSocket(
                    rawSocket, host, port, true  // autoClose = true
                ) as SSLSocket

                // use{} (inline) closes sslSocket on every exit below, including
                // the return@withCancellableSocket early returns and exceptions,
                // and withCancellableSocket's finally also closes rawSocket. So a
                // 10/11 Input Success never retains this socket for the next request.
                sslSocket.use {
                    sslSocket.soTimeout = READ_TIMEOUT_MS

                    phase = "TLS handshake"
                    Log.d(TAG, "Starting TLS handshake for $host...")
                    sslSocket.startHandshake()
                    Log.d(TAG, "TLS handshake completed for $host")
                    try {
                        Log.d(
                            TAG,
                            "TLS session protocol=${sslSocket.session.protocol} cipher=${sslSocket.session.cipherSuite} peerHost=${sslSocket.session.peerHost} address=${sslSocket.inetAddress.hostAddress}"
                        )
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to read TLS session details", e)
                    }

                    val session = sslSocket.session
                    val peerCerts = session.peerCertificates
                    if (peerCerts.isEmpty()) {
                        return@withCancellableSocket GeminiFetchResult.Error(
                            SSLException("Secure connection failed")
                        )
                    }
                    val serverCert = peerCerts[0] as? X509Certificate
                        ?: return@withCancellableSocket GeminiFetchResult.Error(
                            SSLException("Secure connection failed")
                        )

                    // Build full certificate chain
                    val certChain = peerCerts.filterIsInstance<X509Certificate>().toTypedArray()

                    phase = "server certificate verification"
                    // Verify before sending the Gemini request URL or reading any response.
                    val tofuResult = tofuTrustManager.verify(host, port, serverCert, certChain)
                    if (tofuResult is TofuResult.Warning) {
                        return@withCancellableSocket GeminiFetchResult.CertificateWarning(
                            ServerCertificateInterstitial(tofuResult.warning, normalizedUrl, certAlias)
                        )
                    }

                    phase = "sending Gemini request"
                    // Send Request
                    val writer = sslSocket.outputStream.bufferedWriter()
                    writer.write("$normalizedUrl\r\n")
                    writer.flush()

                    phase = "reading Gemini response"
                    // Read response
                    val inputStream = sslSocket.inputStream
                    val response = if (outputFile != null) {
                        parseResponseToFile(inputStream, outputFile, onProgress)
                    } else {
                        parseResponse(inputStream, onProgress)
                    }
                    if (!sensitive) {
                        Log.d(TAG, "Fetch response status=${response.status} meta='${response.meta}'")
                        consoleLogger.log(
                            ConsoleCategory.NETWORK,
                            ConsoleLevel.INFO,
                            "\u2190 ${response.status} ${response.meta}",
                            detail = "URL: $normalizedUrl\nSize: ${response.body?.size ?: 0} bytes"
                        )
                    }

                    // Handle client certificate required responses
                    if (response.status in 60..62) {
                        if (!sensitive) Log.d(TAG, "Client cert required status=${response.status} url=$normalizedUrl")
                        return@withCancellableSocket GeminiFetchResult.CertificateRequired(
                            statusCode = response.status,
                            meta = response.meta,
                            url = normalizedUrl
                        )
                    }

                    // Build server cert info for the padlock icon
                    val certInfo = ServerCertInfo(
                        host = host,
                        commonName = extractCommonName(serverCert.subjectX500Principal.name),
                        issuer = serverCert.issuerX500Principal.name,
                        fingerprint = Fingerprints.certSha256Hex(serverCert),
                        validFrom = serverCert.notBefore.time,
                        validUntil = serverCert.notAfter.time,
                        isTrusted = tofuResult != TofuResult.UserException
                    )

                    GeminiFetchResult.Success(
                        response,
                        tofuResult,
                        certInfo
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SocketTimeoutException) {
            currentCoroutineContext().ensureActive()
            val timeout = SocketTimeoutException("Connection timed out during $phase").apply { initCause(e) }
            val preRequestFailure = isPreRequestPhase(phase)
            if (sensitive) {
                return GeminiFetchResult.Error(
                    SocketTimeoutException(timeout.message),
                    isPreRequestFailure = preRequestFailure
                )
            }
            Log.e(TAG, "Timeout during $phase for $host:$port", e)
            consoleLogger.log(
                ConsoleCategory.ERROR,
                ConsoleLevel.ERROR,
                timeout.message ?: "Connection timed out",
                detail = "Server: $host:$port"
            )
            GeminiFetchResult.Error(timeout, isPreRequestFailure = preRequestFailure)
        } catch (e: Exception) {
            // Cancellation can close a blocking socket with SocketException or SSLException.
            currentCoroutineContext().ensureActive()
            handshakeWarning?.let { warning ->
                return GeminiFetchResult.CertificateWarning(
                    ServerCertificateInterstitial(warning, normalizedUrl, certAlias)
                )
            }
            // Raw detail (BoringSSL alerts, parser messages, ...) goes to the
            // log/console only; the returned exception carries a short
            // user-facing message (see userFacingException). The marker is
            // computed from the original chain + phase before mapping, so a
            // handshake-wrapped timeout/EOF stays distinguishable from a
            // mid-response one after mapping to a plain SSLException.
            val userError = userFacingException(e, host, sensitive, phase)
            val preRequestFailure = isPreRequestPhase(phase) && isOneTimeRetryableFailure(e)
            if (sensitive) {
                return GeminiFetchResult.Error(userError, isPreRequestFailure = preRequestFailure)
            }
            Log.e(TAG, "Failed during $phase for $host:$port", e)
            consoleLogger.log(
                ConsoleCategory.ERROR,
                ConsoleLevel.ERROR,
                "✕ ${e.javaClass.simpleName}: ${e.message ?: "Unknown error"}",
                detail = "Server: $host:$port; phase: $phase"
            )
            GeminiFetchResult.Error(userError, isPreRequestFailure = preRequestFailure)
        }
    }

    /**
     * Maps a fetch failure to an exception whose message is safe/short for
     * display (no BoringSSL dumps, parser indexes or socket detail). The
     * original exception is kept as the cause for non-sensitive requests so
     * [fetchWithRetry]'s cause-chain checks (transient-SSL markers, timeout
     * wrapping) still work; the cause is dropped for sensitive requests,
     * whose messages must not leak host/query detail at all. Deterministic
     * types ([UriTooLongException], [ResponseTooLargeException]) pass through
     * unchanged so callers can disable retry for them.
     */
    private fun userFacingException(
        exception: Exception,
        host: String,
        sensitive: Boolean,
        phase: String
    ): Exception {
        if (exception is UriTooLongException || exception is ResponseTooLargeException) {
            return exception
        }
        var sawUriSyntax = false
        var sawTimeout = false
        var sawUnknownHost = false
        var sawSsl = false
        var sawConnect = false
        var cause: Throwable? = exception
        while (cause != null) {
            when (cause) {
                is URISyntaxException -> sawUriSyntax = true
                is SocketTimeoutException -> sawTimeout = true
                is UnknownHostException -> sawUnknownHost = true
                is SSLException, is CertificateException -> sawSsl = true
                is ConnectException -> sawConnect = true
            }
            cause = cause.cause
        }
        val mapped: Exception = when {
            sawUriSyntax -> IllegalArgumentException("Invalid address")
            sawTimeout -> SocketTimeoutException("Connection timed out during $phase")
            sawUnknownHost -> if (sensitive) {
                Exception("Connection failed")
            } else {
                UnknownHostException(host)
            }
            sawSsl -> SSLException("Secure connection failed")
            sawConnect -> ConnectException(if (sensitive) "Connection failed" else "Could not connect")
            else -> Exception("Connection failed")
        }
        if (!sensitive) mapped.initCause(exception)
        return mapped
    }

    private fun isTransientSslException(exception: SSLException): Boolean {
        val message = buildString {
            exception.message?.let { append(it) }
            exception.cause?.message?.let { causeMessage ->
                if (isNotEmpty()) {
                    append(' ')
                }
                append(causeMessage)
            }
        }
        if (message.isBlank()) {
            return false
        }
        val upper = message.uppercase()
        return upper.contains("BAD_RECORD_MAC") ||
            upper.contains("BAD_DECRYPT") ||
            upper.contains("DECRYPTION_FAILED")
    }

    private fun isPreRequestPhase(phase: String): Boolean = phase in PRE_REQUEST_PHASES

    /**
     * Type/message detection for the F5 one-retry budget: a timeout, whether
     * thrown directly as SocketTimeoutException (connect/read) or wrapped by
     * TLS during handshake, or an SSLProtocolException drop ("Unexpected EOF" /
     * connection reset). Runs on either the original exception (to set
     * [GeminiFetchResult.Error.isPreRequestFailure] in fetchInternal) or the
     * mapped user-facing one (fetchWithRetry's re-check); phase eligibility
     * itself is the marker, so a mid-response EOF/reset detected here is
     * still not retried. Caller gates on !sensitive + marker + budget.
     */
    private fun isOneTimeRetryableFailure(exception: Exception): Boolean {
        if (exception is CancellationException) {
            return false
        }
        var sawProtocolException = false
        val messages = StringBuilder()
        var cause: Throwable? = exception
        while (cause != null) {
            if (cause is SocketTimeoutException) {
                return true
            }
            if (cause is SSLProtocolException) {
                sawProtocolException = true
            }
            cause.message?.let { messages.append(it).append(' ') }
            cause = cause.cause
        }
        if (!sawProtocolException) {
            return false
        }
        val upper = messages.toString().uppercase()
        return upper.contains("UNEXPECTED EOF") || upper.contains("CONNECTION RESET")
    }

    fun allowCertificateException(warning: ServerCertificateWarning) =
        tofuTrustManager.allowCertificateException(warning)

    private data class ParsedHeader(val status: Int, val meta: String)

    private fun parseHeader(inputStream: InputStream): ParsedHeader {
        val headerBuffer = ByteArrayOutputStream()
        var previous = -1
        var current: Int
        var headerEndIndex = -1

        while (true) {
            current = inputStream.read()
            if (current == -1) {
                break
            }
            headerBuffer.write(current)
            if (headerBuffer.size() > MAX_HEADER_BYTES) {
                throw Exception("Invalid response: header exceeds $MAX_HEADER_BYTES bytes")
            }
            if (previous == '\r'.code && current == '\n'.code) {
                headerEndIndex = headerBuffer.size() - 2
                break
            }
            previous = current
        }

        if (headerEndIndex == -1) throw Exception("Invalid response: no header terminator found")

        val headerBytes = headerBuffer.toByteArray()
        val headerLine = String(headerBytes, 0, headerEndIndex, Charsets.UTF_8)
        val spaceIndex = headerLine.indexOf(' ')
        val statusString = if (spaceIndex != -1) headerLine.substring(0, spaceIndex) else headerLine
        val meta = if (spaceIndex != -1) headerLine.substring(spaceIndex + 1) else ""

        val status = statusString.toIntOrNull() ?: throw Exception("Non-numeric status code")

        return ParsedHeader(status, meta)
    }

    private fun parseResponse(
        inputStream: InputStream,
        onProgress: ((bytesRead: Long) -> Unit)? = null
    ): GeminiResponse {
        val header = parseHeader(inputStream)
        var body: ByteArray? = null
        if (header.status in 20..29) {
            body = readResponseBodyWithLimit(inputStream, onProgress)
        }
        return GeminiResponse(header.status, header.meta, body)
    }

    private suspend fun parseResponseToFile(
        inputStream: InputStream,
        outputFile: File,
        onProgress: ((bytesRead: Long) -> Unit)? = null
    ): GeminiResponse {
        val header = parseHeader(inputStream)
        if (header.status in 20..29) {
            val parentDir = outputFile.absoluteFile.parentFile ?: File(".")
            parentDir.mkdirs()
            val tempFile = File(parentDir, outputFile.name + ".tmp")
            try {
                readResponseBodyToFile(inputStream, tempFile, onProgress)
                if (!tempFile.renameTo(outputFile)) {
                    try {
                        tempFile.inputStream().use { input ->
                            outputFile.outputStream().use { output -> input.copyTo(output) }
                        }
                    } catch (e: Exception) {
                        outputFile.delete()
                        throw e
                    } finally {
                        tempFile.delete()
                    }
                }
            } catch (e: Exception) {
                tempFile.delete()
                throw e
            }
        }
        return GeminiResponse(header.status, header.meta, body = null)
    }

    private fun readResponseBodyWithLimit(
        inputStream: InputStream,
        onProgress: ((bytesRead: Long) -> Unit)? = null
    ): ByteArray {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        val output = ByteArrayOutputStream()
        var totalBytes = 0L

        while (true) {
            val read = inputStream.read(buffer)
            if (read == -1) {
                break
            }
            totalBytes += read
            if (totalBytes > maxResponseBodyBytes) {
                throw ResponseTooLargeException()
            }
            output.write(buffer, 0, read)
            onProgress?.invoke(totalBytes)
        }
        return output.toByteArray()
    }

    private suspend fun readResponseBodyToFile(
        inputStream: InputStream,
        outputFile: File,
        onProgress: ((bytesRead: Long) -> Unit)? = null
    ) {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var totalBytes = 0L
        BufferedOutputStream(FileOutputStream(outputFile)).use { bos ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = inputStream.read(buffer)
                if (read == -1) break
                totalBytes += read
                if (totalBytes > MAX_FILE_RESPONSE_BODY_BYTES) {
                    throw ResponseTooLargeException()
                }
                bos.write(buffer, 0, read)
                onProgress?.invoke(totalBytes)
            }
        }
    }

    private fun normalizeUrl(url: String): String {
        val uri = URI(url)

        require(uri.scheme.equals("gemini", ignoreCase = true) && uri.host != null) {
            "Expected a Gemini URL with a hostname"
        }
        // Keep escaped query and path bytes intact on the wire.
        val normalized = URI(buildString {
            append("gemini://").append(uri.rawAuthority)
            append(uri.rawPath.ifEmpty { "/" })
            uri.rawQuery?.let { append('?').append(it) }
        }).toASCIIString()

        // Validate length
        val bytes = normalized.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_URI_BYTES) {
            throw UriTooLongException(bytes.size)
        }

        return normalized
    }

    private fun extractCommonName(dn: String): String {
        return try {
            val x500Name = X500Name(dn)
            x500Name.getRDNs(BCStyle.CN).firstOrNull()
                ?.first?.value?.toString()
                ?: dn
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse DN: $dn", e)
            dn
        }
    }
}
