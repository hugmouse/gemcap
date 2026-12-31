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
import mysh.dev.gemcap.util.GeminiUri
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
// Pre-request failures only (see PRE_REQUEST_PHASES below), non-sensitive
// only: transient SSL retries up to MAX_SSL_RETRIES attempts, while
// timeouts/handshake drops get exactly one extra attempt (2 total); see
// fetchWithRetry for the attempt table.
private const val MAX_TIMEOUT_RETRIES = 1
// Phases in fetchInternal that complete before the Gemini request line is
// flushed. A timeout/EOF/reset or a transient-SSL record failure in one of
// these phases means the request cannot have reached the server, so an
// automatic retry cannot double-execute a status-10 submit. "sending Gemini
// request" is excluded (write/flush may partially deliver) as is "reading
// Gemini response": TLS 1.3 post-handshake (e.g. NewSessionTicket) failures
// surface there even if no response byte has arrived yet, but the request
// line was already flushed, so they stay post-send by definition here.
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
     * @property isPreRequestFailure true only when [exception] is a timeout,
     * handshake EOF/reset, or transient-SSL record failure
     * (BAD_DECRYPT / BAD_RECORD_MAC / DECRYPTION_FAILED) that occurred in a
     * [PRE_REQUEST_PHASES] phase, before the request line was flushed, so
     * re-sending cannot duplicate a status-10 submit. Set by fetchInternal
     * from the phase at failure time plus the original exception chain;
     * read only by fetchWithRetry's retry decisions (both retry kinds
     * require it).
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

    private fun createSslContext(
        certAlias: String?,
        trustManager: TrustManager,
        useBcJsse: Boolean = false
    ): SSLContext {
        val keyManager = SelectiveKeyManager(identityStorage, certAlias)
        // Platform Conscrypt is primary. BCJSSE is only a fallback for
        // servers that abort the handshake because Android's default
        // signature_algorithms omit Ed25519 (e.g. Ed25519-only certs):
        // BC lets us add it explicitly. See isHelloRejectedFailure.
        val context = if (useBcJsse) {
            // Explicit bcprov crypto provider: the platform BC fork reports
            // Ed25519 keys as "EdDSA", which BCJSSE's verifier rejects;
            // bcprov 1.83 reports "Ed25519" as BCJSSE expects.
            SSLContext.getInstance(
                "TLS",
                org.bouncycastle.jsse.provider.BouncyCastleJsseProvider(
                    org.bouncycastle.jce.provider.BouncyCastleProvider()
                )
            )
        } else {
            SSLContext.getInstance("TLS")
        }
        return context.apply {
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
     * Retries the fetch on transient SSL errors (BAD_DECRYPT / BAD_RECORD_MAC /
     * DECRYPTION_FAILED) and on one pre-request timeout/EOF -- both kinds
     * phase-gated on [GeminiFetchResult.Error.isPreRequestFailure].
     *
     * Some Android TLS 1.3 implementations (BoringSSL/Conscrypt) can intermittently
     * fail with DECRYPTION_FAILED_OR_BAD_RECORD_MAC when processing post-handshake
     * messages (e.g. NewSessionTicket). A fresh connection usually succeeds.
     *
     * Phase rule (F5, extended to transient SSL): either retry kind -- a
     * transient-SSL record failure, a SocketTimeoutException, or an
     * SSLProtocolException handshake drop ("Unexpected EOF"/connection reset)
     * -- is re-sent only when fetchInternal tagged the failure pre-request,
     * i.e. it happened during DNS resolution, TCP connect, TLS handshake or
     * server certificate verification (see PRE_REQUEST_PHASES), before the
     * request line was flushed. A failure while sending or reading
     * ("reading Gemini response") means the request may already have reached
     * the server -- retrying a status-10 form submit (sent as a GET query)
     * would double-execute it -- so it returns at once and the user can Try
     * Again manually from the error page. This now applies to transient SSL
     * exactly as to timeout/EOF; the SSL retry was previously phase-blind
     * and would re-send after a post-send BAD_DECRYPT while reading. The
     * returned exception is unchanged for every non-retried failure
     * (SocketTimeoutException "Connection timed out during <phase>" with the
     * original as cause, or the mapped SSLException likewise caused), so
     * BrowserViewModel's cause-chain mapping is unaffected; the phase lives
     * only on the Error marker.
     *
     * Attempt table (non-sensitive; sensitive requests never auto-retry any
     * failure kind and stop after attempt 1, logs still suppressed):
     *
     * | Failure sequence | Attempts | Notes |
     * | --- | --- | --- |
     * | sensitive, any failure | 1 | returned at once |
     * | pre-request transient SSL repeatedly | 3 | SSL retries cause attempts 2 and 3 |
     * | post-send transient SSL | 1 | returned at once (manual retry only) |
     * | pre-request SSL, then post-send SSL | 2 | attempt 2 returned at once |
     * | pre-request timeout/EOF, then pre-request SSL | 3 | attempt 2: timeout; attempt 3: SSL |
     * | pre-request timeout/EOF, then post-send SSL | 2 | attempt 2 returned at once |
     * | pre-request SSL, then pre-request timeout/EOF | 2 | attempt 2 timeout blocked by attempt == 1 guard (SSL precedence left the timeout counter unused) |
     * | pre-request timeout/EOF, then pre-request timeout/EOF | 2 | attempt == 1 guard and MAX_TIMEOUT_RETRIES = 1 budget exhausted |
     * | send/read-phase timeout or mid-response EOF/reset | 1 | returned at once |
     *
     * So a timeout/EOF retry only ever causes attempt 2, never attempt 3; a
     * third attempt, when reached, is always caused by a pre-request
     * transient-SSL retry within the MAX_SSL_RETRIES loop bound.
     * Success/CertificateWarning/CertificateRequired results and
     * non-retryable errors return at once, and CancellationException
     * propagates (ensureActive before each attempt and delay between attempts).
     * The retry re-runs fetchInternal per request, so caller redirects are
     * unchanged; for fetchToFile it restarts the transfer (temp file truncated).
     *
     * Trade-off, kept deliberately: TLS 1.3 NewSessionTicket processing may
     * be lazy, so the BAD_DECRYPT/BAD_RECORD_MAC flake can surface on the
     * first read/write after startHandshake() returns rather than inside
     * the handshake. fetchInternal has no signal distinguishing that ticket
     * processing from a genuine corrupt response record: the phase is
     * already "reading Gemini response" (no response byte need have arrived
     * yet, and handshakeWarning only carries trust-manager certificate
     * warnings). The request line was flushed before reading starts, so any
     * read-phase failure is post-send by definition here and is not
     * auto-retried, even if the server may not yet have acted on it.
     * Handshake-phase BAD_DECRYPT (a record failure inside startHandshake()
     * or cert verification, before the flush) remains auto-retried above;
     * the post-send case relies on the user's manual Try Again.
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
        var useBcJsse = false
        for (attempt in 1..MAX_SSL_RETRIES) {
            currentCoroutineContext().ensureActive()
            val result = fetchInternal(url, certAlias, onProgress, outputFile, sensitive, useBcJsse)
            val error = result as? GeminiFetchResult.Error ?: return result
            val exception = error.exception
            if (exception is CancellationException) throw exception

            // Server aborted at the ClientHello (handshake_failure alert):
            // the request never reached it, so retrying once via BCJSSE
            // (whose signature_schemes can include Ed25519, which the
            // platform stack doesn't offer) is safe for every request kind.
            if (!useBcJsse && isHelloRejectedFailure(exception)) {
                useBcJsse = true
                lastError = error
                if (!sensitive) {
                    Log.w(
                        TAG,
                        "Server rejected ClientHello for $url; retrying via BouncyCastle JSSE: ${exception.message}"
                    )
                }
                currentCoroutineContext().ensureActive()
                delay(100L)
                continue
            }

            val sslException = exception as? SSLException
            // Transient-SSL retry (takes precedence if both match), but only
            // when the marker proves the failure preceded the request flush,
            // and never for sensitive requests (see KDoc): a post-send SSL
            // failure may already have reached the server.
            val useSslRetry = !sensitive && error.isPreRequestFailure &&
                sslException != null && isTransientSslException(sslException)
            // Phase-aware timeout/EOF retry: the marker proves the failure
            // preceded the request flush; attempt == 1 ensures it only ever
            // causes attempt 2 (never a timeout-caused attempt 3), and the
            // counter caps timeout-caused retries at MAX_TIMEOUT_RETRIES.
            // A queryless request cannot be a status-10 form submit (those
            // always carry a query), and a plain GET is idempotent, so a
            // read-phase timeout/EOF on one is also retried once despite
            // the marker: the request may be re-sent safely.
            val queryless = !url.substringBefore('#').contains('?')
            val useTimeoutRetry = !useSslRetry && !sensitive && attempt == 1 &&
                timeoutRetriesUsed < MAX_TIMEOUT_RETRIES &&
                (error.isPreRequestFailure || queryless) &&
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
        sensitive: Boolean = false,
        useBcJsse: Boolean = false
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
        var phase = "initializing TLS"
        var handshakeWarning: ServerCertificateWarning? = null
        return try {
            val trustManager = tofuTrustManager.forOrigin(host, port) { handshakeWarning = it }
            val socketFactory = createSslContext(certAlias, trustManager, useBcJsse).socketFactory
            phase = "opening socket"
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

                    // BCJSSE fallback only (see fetchWithRetry): make sure
                    // Ed25519 is offered (Ed25519-only servers abort the
                    // platform stack's ClientHello otherwise).
                    if (useBcJsse) {
                        (sslSocket as? org.bouncycastle.jsse.BCSSLSocket)?.let { bcSocket ->
                            val params = bcSocket.parameters
                            val existing = params.signatureSchemes?.toList().orEmpty()
                            if (existing.none { it.equals("Ed25519", ignoreCase = true) }) {
                                params.signatureSchemes =
                                    (existing + "Ed25519").toTypedArray()
                                bcSocket.setParameters(params)
                            }
                        }
                    }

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
            // handshake-wrapped timeout/EOF or transient-SSL record failure
            // stays distinguishable from a mid-response one after mapping to
            // a plain SSLException.
            val userError = userFacingException(e, host, sensitive, phase)
            val preRequestFailure = isPreRequestPhase(phase) &&
                (isOneTimeRetryableFailure(e) || isTransientSslFailure(e))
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

    /**
     * Chain-wide transient-SSL detection on the *original* exception, used
     * only to set [GeminiFetchResult.Error.isPreRequestFailure] in
     * fetchInternal (the phase still gates there). fetchWithRetry re-checks
     * the mapped exception with [isTransientSslException], so a true here is
     * necessary but not by itself sufficient for a retry; sensitive requests
     * drop the cause chain during mapping and are gated separately anyway.
     */
    private fun isTransientSslFailure(exception: Exception): Boolean {
        if (exception is CancellationException) {
            return false
        }
        var sawSslException = false
        val messages = StringBuilder()
        var cause: Throwable? = exception
        while (cause != null) {
            if (cause is SSLException) {
                sawSslException = true
            }
            cause.message?.let { messages.append(it).append(' ') }
            cause = cause.cause
        }
        if (!sawSslException) {
            return false
        }
        val upper = messages.toString().uppercase()
        return upper.contains("BAD_RECORD_MAC") ||
            upper.contains("BAD_DECRYPT") ||
            upper.contains("DECRYPTION_FAILED")
    }

    private fun isPreRequestPhase(phase: String): Boolean = phase in PRE_REQUEST_PHASES

    /**
     * True when the server aborted the handshake at ClientHello
     * (handshake_failure alert), e.g. an Ed25519-only certificate the
     * platform stack's default signature_algorithms don't cover. The
     * request never reached the server, so one BCJSSE retry is safe.
     */
    private fun isHelloRejectedFailure(exception: Exception): Boolean {
        var cause: Throwable? = exception
        while (cause != null) {
            val msg = cause.message?.uppercase() ?: ""
            if (msg.contains("HANDSHAKE_FAILURE_ON_CLIENT_HELLO") ||
                msg.contains("SSLV3_ALERT_HANDSHAKE_FAILURE")
            ) {
                return true
            }
            cause = cause.cause
        }
        return false
    }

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

        // Gemini status is exactly two ASCII decimal digits; "020" must not
        // be accepted as 20 (toIntOrNull would also accept a sign).
        if (statusString.length != 2 || statusString.any { it !in '0'..'9' }) {
            throw Exception("Invalid response: status code must be exactly two digits")
        }
        val status = statusString.toInt()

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
        // Canonical scheme/host/rawAuthority/rawPath/rawQuery/fragment/
        // toASCIIString steps live in GeminiUri.normalizeGeminiUrl; this
        // wrapper adds only GeminiClient's length enforcement, so the
        // exception types/messages callers map on are unchanged:
        // URISyntaxException/IllegalArgumentException from
        // normalizeGeminiUrl, UriTooLongException (same type/message,
        // thrown below) for an overlong wire URL.
        val normalized = GeminiUri.normalizeGeminiUrl(url)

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
