package mysh.dev.gemcap.util

import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Security
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec

class PemKeyMatchTest {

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
        if (Security.getProvider("BC") == null) {
            Security.insertProviderAt(BouncyCastleProvider(), 1)
        }
        val keyPair = ecKeyPair()
        val bcPrivate = KeyFactory.getInstance("ECDSA", "BC")
            .generatePrivate(PKCS8EncodedKeySpec(keyPair.private.encoded))
        assertEquals("ECDSA", bcPrivate.algorithm)
        assertTrue(PemUtils.keyMatchesPublicKey(keyPair.public, bcPrivate))
        assertFalse(PemUtils.keyMatchesPublicKey(ecKeyPair().public, bcPrivate))
    }

    @Test
    fun ecCrossPairDoesNotMatch() {
        val first = ecKeyPair()
        val second = ecKeyPair()
        assertFalse(PemUtils.keyMatchesPublicKey(second.public, first.private))
        assertFalse(PemUtils.keyMatchesPublicKey(first.public, second.private))
    }
}
