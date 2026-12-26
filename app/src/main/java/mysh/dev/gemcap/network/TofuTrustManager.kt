package mysh.dev.gemcap.network

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import mysh.dev.gemcap.domain.ConsoleCategory
import mysh.dev.gemcap.domain.ConsoleLevel
import mysh.dev.gemcap.domain.ConsoleLogger
import mysh.dev.gemcap.domain.ServerCertificateProblem
import mysh.dev.gemcap.domain.ServerCertificateWarning
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x500.style.BCStyle
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Date
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

private const val TAG = "TofuTrustManager"
private const val DEFAULT_GEMINI_PORT = 1965

sealed class TofuResult {
    data object Trusted : TofuResult()
    data object FirstUse : TofuResult()
    data class Warning(val warning: ServerCertificateWarning) : TofuResult()
    data object UserException : TofuResult()
}

/*
    Implementing a custom X509TrustManager is error-prone and likely to be insecure.
    It is likely to disable certificate validation altogether, and is non-trivial
    to implement correctly without calling Android's default implementation.
 */
class TofuTrustManager(
    private val context: Context,
    private val consoleLogger: ConsoleLogger = ConsoleLogger.NoOp
) {

    private val sharedPreferences = context.getSharedPreferences("tofu_certs", Context.MODE_PRIVATE)

    private val exceptions = SessionCertificateExceptions()

    private val systemTrustManager: X509TrustManager? by lazy {
        try {
            val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            factory.init(null as java.security.KeyStore?)
            factory.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to get system trust manager", e)
            null
        }
    }

    fun forOrigin(
        host: String,
        port: Int,
        onWarning: (ServerCertificateWarning) -> Unit
    ): X509TrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            throw CertificateException("Client certificate validation is not supported")
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            if (chain.isNullOrEmpty()) throw CertificateException("Certificate chain is empty")
            // Persist first-use pins only after the handshake proves possession of the key.
            val result = verify(host, port, chain.first(), chain, savePin = false)
            if (result is TofuResult.Warning) {
                onWarning(result.warning)
                throw CertificateException("Gemini server certificate warning")
            }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    /**
     * Computes SHA-256 fingerprint of the certificate's public key.
     * Using public key fingerprint (like Lagrange) allows continuity across cert renewals
     * that reuse the same key pair.
     */
    private fun getPublicKeyFingerprint(cert: X509Certificate): String {
        return Fingerprints.publicKeySha256Hex(cert)
    }

    /**
     * Checks if the certificate is trusted by a system CA.
     */
    private fun isCATrusted(chain: Array<out X509Certificate>): Boolean {
        val manager = systemTrustManager ?: return false
        return try {
            manager.checkServerTrusted(chain, "RSA")
            true
        } catch (e: CertificateException) {
            false
        }
    }

    /**
     * Verifies that the certificate is valid for the given domain.
     * Checks both CN and Subject Alternative Names (SANs).
     */
    private fun verifyDomain(cert: X509Certificate, domain: String): Boolean {
        val normalized = domain.removePrefix("[").removeSuffix("]").lowercase(java.util.Locale.ROOT)
        val isIp = android.net.InetAddresses.isNumericAddress(normalized)
        val expectedType = if (isIp) 7 else 2
        val names = try {
            cert.subjectAlternativeNames.orEmpty().filter { it.firstOrNull() == expectedType }
        } catch (e: Exception) {
            return false
        }
        // IP addresses require an IP SAN; DNS SANs take precedence over the common name.
        if (names.isNotEmpty() || isIp) {
            return names.any { san ->
                val value = san.getOrNull(1) as? String ?: return@any false
                if (isIp) {
                    android.net.InetAddresses.isNumericAddress(value) &&
                        android.net.InetAddresses.parseNumericAddress(value) ==
                        android.net.InetAddresses.parseNumericAddress(normalized)
                } else matchesDomain(value.lowercase(java.util.Locale.ROOT), normalized)
            }
        }
        val cn = extractCommonName(cert.subjectX500Principal.name)
        return cn != null && matchesDomain(cn.lowercase(java.util.Locale.ROOT), normalized)
    }

    private fun matchesDomain(pattern: String, domain: String): Boolean {
        if (pattern == domain) return true
        if (!pattern.startsWith("*.")) return false
        val suffix = pattern.substring(1)
        return domain.endsWith(suffix) && domain.count { it == '.' } == suffix.count { it == '.' }
    }

    /**
     * Gets all domains from a certificate (CN + SANs).
     */
    private fun getCertDomains(cert: X509Certificate): List<String> {
        val domains = mutableListOf<String>()

        // Add CN
        extractCommonName(cert.subjectX500Principal.name)?.let { domains.add(it) }

        // Add SANs
        try {
            cert.subjectAlternativeNames?.forEach { san ->
                val type = san[0] as? Int ?: return@forEach
                val value = san[1] as? String ?: return@forEach
                if (type == 2 || type == 7) { // DNS name or IP address
                    domains.add(value)
                }
            }
        } catch (e: Exception) {
            // Ignore
        }

        return domains.distinct()
    }

    /**
     * Extracts Common Name from a Distinguished Name string using BouncyCastle.
     * Properly handles escaped commas, quoted strings, and multi-valued RDNs.
     */
    private fun extractCommonName(dn: String): String? {
        return try {
            val x500Name = X500Name(dn)
            x500Name.getRDNs(BCStyle.CN).firstOrNull()
                ?.first?.value?.toString()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse DN: $dn", e)
            null
        }
    }

    fun allowCertificateException(warning: ServerCertificateWarning) = exceptions.allow(warning)

    /**
     * Creates a trust key from domain and port.
     * Format: "domain;port" (port defaults to 1965)
     */
    private fun makeTrustKey(domain: String, port: Int): String {
        val effectivePort = if (port <= 0) DEFAULT_GEMINI_PORT else port
        return "${domain.lowercase(java.util.Locale.ROOT)};$effectivePort"
    }

    /**
     * Evaluate all problems before writing a pin. Exceptions preserve the existing pin,
     * are scoped to the exact certificate and origin, and expire with this client.
     */
    @Synchronized
    fun verify(
        host: String,
        port: Int = DEFAULT_GEMINI_PORT,
        cert: X509Certificate,
        chain: Array<out X509Certificate> = arrayOf(cert),
        savePin: Boolean = true
    ): TofuResult {
        val effectivePort = if (port <= 0) DEFAULT_GEMINI_PORT else port
        val trustKey = makeTrustKey(host, effectivePort)
        val fingerprint = getPublicKeyFingerprint(cert)
        val savedFingerprint = sharedPreferences.getString("${trustKey}_fp", null)
        val savedExpiry = sharedPreferences.getLong("${trustKey}_expiry", 0L)
        val now = Date()
        val isCATrusted = isCATrusted(chain)
        val storedCertStillValid = savedExpiry > now.time
        val problems = buildSet {
            if (!verifyDomain(cert, host)) add(ServerCertificateProblem.DOMAIN_MISMATCH)
            if (cert.notBefore.after(now)) add(ServerCertificateProblem.NOT_YET_VALID)
            if (cert.notAfter.before(now)) add(ServerCertificateProblem.EXPIRED)
            if (savedFingerprint != null && storedCertStillValid &&
                savedFingerprint != fingerprint && !isCATrusted
            ) add(ServerCertificateProblem.PUBLIC_KEY_CHANGED)
        }
        if (problems.isNotEmpty()) {
            val warning = ServerCertificateWarning(
                host = host,
                port = effectivePort,
                fingerprint = Fingerprints.certSha256Hex(cert),
                problems = problems,
                certDomains = getCertDomains(cert),
                validFrom = cert.notBefore.time,
                validUntil = cert.notAfter.time,
                previousPublicKeyFingerprint = savedFingerprint,
                publicKeyFingerprint = fingerprint
            )
            val allowed = exceptions.permits(warning)
            consoleLogger.log(
                ConsoleCategory.SECURITY,
                ConsoleLevel.WARNING,
                "Certificate problems for $host:$effectivePort",
                detail = "${problems.joinToString()} (session exception: $allowed)"
            )
            return if (allowed) TofuResult.UserException else TofuResult.Warning(warning)
        }

        // Preserve the established TOFU renewal rules for certificates with no problems.
        if (savePin && (savedFingerprint == null || !storedCertStillValid ||
                savedFingerprint != fingerprint || cert.notAfter.time > savedExpiry)
        ) {
            // A valid renewal using the same public key extends its pin lifetime.
            // Keep the longer stored lifetime if an older certificate is served again.
            saveCertificate(trustKey, fingerprint, cert.notAfter.time)
        }
        return if (savedFingerprint == null) TofuResult.FirstUse else TofuResult.Trusted
    }

    private fun saveCertificate(trustKey: String, fingerprint: String, expiry: Long) {
        sharedPreferences.edit {
            putString("${trustKey}_fp", fingerprint)
            putLong("${trustKey}_expiry", expiry)
        }
    }
}
