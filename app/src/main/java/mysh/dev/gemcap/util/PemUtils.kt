package mysh.dev.gemcap.util

import android.util.Log
import org.bouncycastle.asn1.ASN1OctetString
import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.ASN1Sequence
import org.bouncycastle.asn1.ASN1TaggedObject
import org.bouncycastle.asn1.DERNull
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo
import org.bouncycastle.asn1.pkcs.RSAPrivateKeyStructure
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers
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
            var pendingSec1: PrivateKeyInfo? = null

            PEMParser(StringReader(pemData)).use { parser ->
                while (true) {
                    val parsed = parser.readObject() ?: break
                    when (parsed) {
                        is X509CertificateHolder -> {
                            certificate = certConverter().getCertificate(parsed)
                        }

                        is PEMKeyPair -> {
                            // Traditional SEC1/PKCS#1 keys parse as PEMKeyPair
                            // with no public-key info; getKeyPair() throws on
                            // those, so convert the private structure directly.
                            // A param-less SEC1 EC key (no [0] curve) can only
                            // be resolved via the certificate's curve — defer
                            // it until after the loop when the cert is known.
                            if (parsed.publicKeyInfo != null) {
                                privateKey = keyConverter().getKeyPair(parsed).private
                            } else if (privateKey == null) {
                                try {
                                    privateKey = privateKeyFromSec1(parsed.privateKeyInfo)
                                } catch (e: Exception) {
                                    pendingSec1 = parsed.privateKeyInfo
                                }
                            }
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

            if (privateKey == null && pendingSec1 != null && certificate != null) {
                val certCurveOid = org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
                    .getInstance(certificate.publicKey.encoded)
                    .algorithm
                    .parameters as? ASN1ObjectIdentifier
                runCatching { privateKey = privateKeyFromSec1(pendingSec1, certCurveOid) }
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
        // Try the default provider and explicit BouncyCastle: BC-decoded
        // keys (BCECPrivateKey & co.) are not always accepted by other
        // providers (e.g. SunEC on a desktop JVM), while BC accepts both
        // its own and standard keys; Android's default is BC-backed.
        val providers = listOf(null, provider)
        for (algorithm in candidates) {
            for (p in providers) {
                try {
                    val signer = if (p == null) Signature.getInstance(algorithm)
                    else Signature.getInstance(algorithm, p)
                    signer.initSign(privateKey)
                    signer.update(challenge)
                    val signature = signer.sign()
                    val verifier = if (p == null) Signature.getInstance(algorithm)
                    else Signature.getInstance(algorithm, p)
                    verifier.initVerify(publicKey)
                    verifier.update(challenge)
                    if (verifier.verify(signature)) return true
                } catch (e: Exception) {
                    // Wrong candidate/provider for this key type; try the next.
                }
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

        // Write PKCS#8 manually: JcaPEMWriter special-cases EC keys to
        // SEC1 and can drop the curve parameters entirely, producing
        // files whose curve is unrecoverable without the certificate.
        val privateKeyPem = buildString {
            append("-----BEGIN PRIVATE KEY-----\n")
            append(
                java.util.Base64.getMimeEncoder(64, byteArrayOf('\n'.code.toByte()))
                    .encodeToString(privateKey.encoded)
            )
            append("\n-----END PRIVATE KEY-----\n")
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

    /**
     * Convert a traditional-format key (SEC1 EC or PKCS#1 RSA, as found in
     * a PEMKeyPair without public info) to a PrivateKey. The parser hands
     * us a PrivateKeyInfo whose octet string wraps the SEC1/PKCS#1
     * structure; EC conversions done by BC's converter directly fail when
     * the SEC1 carries no [0] parameters, so rebuild a well-formed
     * PKCS#8 (curve OID from the SEC1 [0] element or the outer algId).
     * Throws on unrecognized structures (caught by parseIdentity).
     */
    private fun privateKeyFromSec1(
        info: PrivateKeyInfo,
        fallbackCurveOid: ASN1ObjectIdentifier? = null
    ): PrivateKey {
        val innerBytes = ASN1OctetString.getInstance(info.privateKey).octets
        val seq = ASN1Sequence.getInstance(innerBytes)
        if (seq.size() >= 2 && seq.getObjectAt(1) is ASN1OctetString) {
            // ECPrivateKey: version, privateKey OCTET STRING, [0] parameters, [1] public
            var curveOid: ASN1ObjectIdentifier? =
                info.privateKeyAlgorithm.parameters as? ASN1ObjectIdentifier ?: fallbackCurveOid
            for (i in 2 until seq.size()) {
                val el = seq.getObjectAt(i)
                if (el is ASN1TaggedObject && el.tagNo == 0) {
                    curveOid = ASN1ObjectIdentifier.getInstance(el.explicitBaseObject)
                }
            }
            require(curveOid != null) { "EC key without curve parameters" }
            val pkcs8 = PrivateKeyInfo(
                AlgorithmIdentifier(X9ObjectIdentifiers.id_ecPublicKey, curveOid),
                ASN1Sequence.getInstance(innerBytes)
            )
            return keyConverter().getPrivateKey(pkcs8)
        }
        val rsa = RSAPrivateKeyStructure.getInstance(innerBytes)
        val pkcs8 = PrivateKeyInfo(
            AlgorithmIdentifier(PKCSObjectIdentifiers.rsaEncryption, DERNull.INSTANCE),
            rsa.encoded
        )
        return keyConverter().getPrivateKey(pkcs8)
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
