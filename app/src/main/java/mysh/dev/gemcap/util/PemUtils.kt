package mysh.dev.gemcap.util

import android.util.Log
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo
import org.bouncycastle.cert.X509CertificateHolder
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.openssl.PEMEncryptedKeyPair
import org.bouncycastle.openssl.PEMKeyPair
import org.bouncycastle.openssl.PEMParser
import org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter
import org.bouncycastle.openssl.jcajce.JcaPEMWriter
import org.bouncycastle.openssl.jcajce.JceOpenSSLPKCS8DecryptorProviderBuilder
import org.bouncycastle.openssl.jcajce.JcePEMDecryptorProviderBuilder
import org.bouncycastle.pkcs.PKCS8EncryptedPrivateKeyInfo
import java.io.StringReader
import java.io.StringWriter
import java.security.PrivateKey
import java.security.Provider
import java.security.PublicKey
import java.security.Signature
import java.security.cert.X509Certificate

private const val TAG = "PemUtils"

object PemUtils {

    private val provider: Provider by lazy { BouncyCastleProvider() }

    private fun keyConverter(): JcaPEMKeyConverter {
        return JcaPEMKeyConverter().setProvider(provider)
    }

    private fun certConverter(): JcaX509CertificateConverter {
        return JcaX509CertificateConverter().setProvider(provider)
    }

    fun parseIdentity(
        pemData: String,
        passphrase: String? = null
    ): PemParseResult {
        val normalizedPassphrase = passphrase?.takeIf { it.isNotEmpty() }
        return try {
            var certificate: X509Certificate? = null
            var privateKey: PrivateKey? = null
            var hasEncryptedPrivateKey = false

            PEMParser(StringReader(pemData)).use { parser ->
                while (true) {
                    val parsed = parser.readObject() ?: break
                    when (parsed) {
                        is X509CertificateHolder -> {
                            certificate = certConverter().getCertificate(parsed)
                        }

                        is PEMKeyPair -> {
                            privateKey = keyConverter().getKeyPair(parsed).private
                        }

                        is PrivateKeyInfo -> {
                            privateKey = keyConverter().getPrivateKey(parsed)
                        }

                        is PEMEncryptedKeyPair -> {
                            hasEncryptedPrivateKey = true
                            if (normalizedPassphrase != null) {
                                privateKey = decryptPemKeyPair(parsed, normalizedPassphrase)
                            }
                        }

                        is PKCS8EncryptedPrivateKeyInfo -> {
                            hasEncryptedPrivateKey = true
                            if (normalizedPassphrase != null) {
                                privateKey = decryptPkcs8Key(parsed, normalizedPassphrase)
                            }
                        }
                    }
                }
            }

            when {
                certificate == null -> PemParseResult.Error("No certificate found in PEM data")
                privateKey == null && hasEncryptedPrivateKey -> PemParseResult.NeedsPassphrase
                privateKey == null -> PemParseResult.Error("No private key found in PEM data")
                // A cert paired with an unrelated key parses fine but can never
                // complete a TLS handshake; accepting it would destroy a
                // working identity on replace-import. Reject mismatches here,
                // the single gate every import path funnels through.
                !keyMatchesPublicKey(certificate.publicKey, privateKey) ->
                    PemParseResult.Error("Certificate and private key do not match")

                else -> PemParseResult.Success(certificate = certificate, privateKey = privateKey)
            }
        } catch (e: Throwable) {
            // Throwable, not just Exception: a provider missing a native
            // key-parse routine surfaces as LinkageError (e.g. Conscrypt
            // EVP_parse_private_key on runtimes without it) and must fail
            // this import, not crash the app.
            Log.w(
                TAG,
                "PEM parse failed (hasPassphrase=${normalizedPassphrase != null})",
                e
            )
            if (normalizedPassphrase != null) {
                PemParseResult.Error("Incorrect passphrase or invalid PEM data")
            } else {
                PemParseResult.Error("Failed to parse PEM data")
            }
        }
    }

    /**
     * True only if [privateKey] can produce signatures verifiable with
     * [publicKey]: sign a fixed challenge with the private key and verify it
     * with the public key. Any failure (unknown key algorithm, no suitable
     * [Signature] algorithm, exception, non-true verify) is a mismatch.
     * Deliberately Log-free: it runs on the import hot path and the caller
     * already reports the mismatch without logging key material.
     */
    internal fun keyMatchesPublicKey(publicKey: PublicKey, privateKey: PrivateKey): Boolean {
        // Key algorithm names vary by provider (BouncyCastle reports EC
        // private keys as "ECDSA", JDK as "EC"); try every algorithm the
        // two keys hint at, and all standard ones if they hint at none.
        val hints = listOf(privateKey.algorithm, publicKey.algorithm)
            .map { it.uppercase() }
            .toSet()
        val candidates = mutableListOf<String>()
        if (hints.contains("RSA")) candidates += "SHA256withRSA"
        if (hints.any { it == "EC" || it == "ECDSA" }) candidates += "SHA256withECDSA"
        if (hints.any { it == "EDDSA" || it == "ED25519" }) candidates += "Ed25519"
        if (hints.contains("DSA")) candidates += "SHA256withDSA"
        if (candidates.isEmpty()) {
            candidates += listOf("SHA256withRSA", "SHA256withECDSA", "Ed25519", "SHA256withDSA")
        }
        val challenge = "gemcap-identity-key-match-v1".toByteArray(Charsets.UTF_8)
        for (algorithm in candidates) {
            try {
                val signer = Signature.getInstance(algorithm)
                signer.initSign(privateKey)
                signer.update(challenge)
                val signature = signer.sign()
                val verifier = Signature.getInstance(algorithm)
                verifier.initVerify(publicKey)
                verifier.update(challenge)
                if (verifier.verify(signature)) return true
            } catch (e: Exception) {
                // Wrong candidate for this key type; try the next.
            }
        }
        return false
    }

    fun encodeIdentity(
        certificate: X509Certificate,
        privateKey: PrivateKey
    ): PemEncoding {
        val certificatePem = StringWriter().use { writer ->
            JcaPEMWriter(writer).use { pemWriter ->
                pemWriter.writeObject(certificate)
            }
            writer.toString().trimEnd() + "\n"
        }

        val privateKeyPem = StringWriter().use { writer ->
            JcaPEMWriter(writer).use { pemWriter ->
                pemWriter.writeObject(privateKey)
            }
            writer.toString().trimEnd() + "\n"
        }

        return PemEncoding(
            certificatePem = certificatePem,
            privateKeyPem = privateKeyPem
        )
    }

    fun combinePem(encoding: PemEncoding): String {
        return buildString {
            append(encoding.certificatePem.trimEnd())
            append('\n')
            append(encoding.privateKeyPem.trimEnd())
            append('\n')
        }
    }

    private fun decryptPemKeyPair(
        encryptedKeyPair: PEMEncryptedKeyPair,
        passphrase: String
    ): PrivateKey {
        val decryptor = JcePEMDecryptorProviderBuilder()
            .setProvider(provider)
            .build(passphrase.toCharArray())
        val decrypted = encryptedKeyPair.decryptKeyPair(decryptor)
        return keyConverter().getKeyPair(decrypted).private
    }

    private fun decryptPkcs8Key(
        encryptedPrivateKeyInfo: PKCS8EncryptedPrivateKeyInfo,
        passphrase: String
    ): PrivateKey {
        val decryptor = JceOpenSSLPKCS8DecryptorProviderBuilder()
            .setProvider(provider)
            .build(passphrase.toCharArray())
        val privateKeyInfo = encryptedPrivateKeyInfo.decryptPrivateKeyInfo(decryptor)
        return keyConverter().getPrivateKey(privateKeyInfo)
    }

    data class PemEncoding(
        val certificatePem: String,
        val privateKeyPem: String
    )

    sealed class PemParseResult {
        data class Success(
            val certificate: X509Certificate,
            val privateKey: PrivateKey
        ) : PemParseResult()

        data class Error(val message: String) : PemParseResult()
        object NeedsPassphrase : PemParseResult()
    }
}
