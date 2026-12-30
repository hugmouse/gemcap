package mysh.dev.gemcap.util

import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec

class PemKeyMatchTest {

    @Before
    fun registerBcProvider() {
        // Append (never insert at 1): default-provider resolution for
        // other tests in this JVM must stay untouched. The matcher under
        // test passes an explicit BC provider, so it must not depend on
        // registration order — this only enables BC-named lookups below.
        if (java.security.Security.getProvider("BC") == null) {
            java.security.Security.addProvider(BouncyCastleProvider())
        }
    }

    private fun rsaKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    private fun ecKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC")
            .apply { initialize(ECGenParameterSpec("secp256r1")) }
            .generateKeyPair()

    @Test
    fun rsaMatchedPairMatches() {
        val keyPair = rsaKeyPair()
        assertTrue(PemUtils.keyMatchesPublicKey(keyPair.public, keyPair.private))
    }

    @Test
    fun rsaCrossPairDoesNotMatch() {
        val first = rsaKeyPair()
        val second = rsaKeyPair()
        assertFalse(PemUtils.keyMatchesPublicKey(second.public, first.private))
        assertFalse(PemUtils.keyMatchesPublicKey(first.public, second.private))
    }

    @Test
    fun ecMatchedPairMatches() {
        val keyPair = ecKeyPair()
        assertTrue(PemUtils.keyMatchesPublicKey(keyPair.public, keyPair.private))
    }

    @Test
    fun ecPrivateKeyDecodedAsEcdsaByBcMatches() {
        // Regression: BouncyCastle decodes EC private keys with algorithm
        // name "ECDSA" (not "EC"); the matcher must accept that naming.
        // No global provider insertion: the matcher must work against the
        // default provider set too (it tries BC explicitly), so this test
        // passes in a clean JVM regardless of test execution order.
        val keyPair = ecKeyPair()
        val bcPrivate = KeyFactory.getInstance("ECDSA", "BC")
            .generatePrivate(PKCS8EncodedKeySpec(keyPair.private.encoded))
        assertEquals("ECDSA", bcPrivate.algorithm)
        assertTrue(PemUtils.keyMatchesPublicKey(keyPair.public, bcPrivate))
        assertFalse(PemUtils.keyMatchesPublicKey(ecKeyPair().public, bcPrivate))
    }

    @Test
    fun ecPemParsesAndMismatchedEcPemRejected() {
        // End-to-end at the parse gate, in a clean JVM: a valid EC
        // cert+key PEM parses; the same cert with an unrelated EC key
        // is rejected as mismatched. (No global BC insertion here.)
        val keyPair = ecKeyPair()
        val other = ecKeyPair()
        val certificate = selfSignedEcCert(keyPair)
        val goodPem = PemUtils.combinePem(PemUtils.encodeIdentity(certificate, keyPair.private))
        val good = PemUtils.parseIdentity(goodPem)
        assertTrue("expected Success, got $good", good is PemUtils.PemParseResult.Success)

        val badPem = PemUtils.combinePem(PemUtils.encodeIdentity(certificate, other.private))
        val bad = PemUtils.parseIdentity(badPem)
        assertTrue("expected mismatch Error, got $bad", bad is PemUtils.PemParseResult.Error)
        assertEquals(
            "Certificate and private key do not match",
            (bad as PemUtils.PemParseResult.Error).message
        )
    }

    private fun selfSignedEcCert(keyPair: KeyPair): java.security.cert.X509Certificate {
        val now = java.util.Date()
        val builder = org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder(
            org.bouncycastle.asn1.x500.X500Name("CN=Clean JVM EC Test"),
            java.math.BigInteger.valueOf(1),
            java.util.Date(now.time - 86400000L),
            java.util.Date(now.time + 365L * 86400000L),
            org.bouncycastle.asn1.x500.X500Name("CN=Clean JVM EC Test"),
            keyPair.public
        ).addExtension(
            org.bouncycastle.asn1.x509.Extension.basicConstraints, true,
            org.bouncycastle.asn1.x509.BasicConstraints(true)
        )
        val signer = org.bouncycastle.operator.jcajce.JcaContentSignerBuilder("SHA256withECDSA")
            .setProvider("BC")
            .build(keyPair.private)
        val holder = builder.build(signer)
        return org.bouncycastle.cert.jcajce.JcaX509CertificateConverter()
            .setProvider("BC")
            .getCertificate(holder)
    }

    @Test
    fun ecCrossPairDoesNotMatch() {
        val first = ecKeyPair()
        val second = ecKeyPair()
        assertFalse(PemUtils.keyMatchesPublicKey(second.public, first.private))
        assertFalse(PemUtils.keyMatchesPublicKey(first.public, second.private))
    }
}
