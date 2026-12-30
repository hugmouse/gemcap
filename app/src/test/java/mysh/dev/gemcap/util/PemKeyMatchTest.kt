package mysh.dev.gemcap.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec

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
    fun ecCrossPairDoesNotMatch() {
        val first = ecKeyPair()
        val second = ecKeyPair()
        assertFalse(PemUtils.keyMatchesPublicKey(second.public, first.private))
        assertFalse(PemUtils.keyMatchesPublicKey(first.public, second.private))
    }
}
