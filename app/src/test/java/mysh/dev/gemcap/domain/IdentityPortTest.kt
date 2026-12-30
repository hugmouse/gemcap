package mysh.dev.gemcap.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IdentityPortTest {

    // --- legacy default port --------------------------------------------------

    @Test
    fun usageConstructedWithoutPortDefaultsTo1965() {
        assertEquals(1965, IdentityUsage("example.com", UsageType.DOMAIN).port)
        assertEquals(1965, IdentityUsage("example.com", UsageType.PAGE, "/a.gmi").port)
    }

    @Test
    fun legacyUsageMatchesDefaultPortOnly() {
        // A usage persisted before port scoping deserializes as port 1965:
        // it must keep matching the default-port origin and stop matching
        // any other port (fail-closed migration).
        val legacy = IdentityUsage("example.com", UsageType.DOMAIN)
        assertTrue(legacy.matches("example.com", 1965, "/anything"))
        assertFalse(legacy.matches("example.com", 1966, "/anything"))
    }

    // --- port scoping ---------------------------------------------------------

    @Test
    fun domainUsageMatchesOnlySamePort() {
        val on1966 = IdentityUsage("example.com", UsageType.DOMAIN, "/", port = 1966)
        assertTrue(on1966.matches("example.com", 1966, "/"))
        assertTrue(on1966.matches("example.com", 1966, "/deep/page.gmi"))
        assertFalse(on1966.matches("example.com", 1965, "/deep/page.gmi"))
        assertFalse(on1966.matches("example.com", 1967, "/"))
        assertFalse(on1966.matches("other.example.com", 1966, "/"))
    }

    @Test
    fun pageUsageMatchesOnlySamePortAndPath() {
        val usage = IdentityUsage("example.com", UsageType.PAGE, "/docs/faq.gmi", port = 1966)
        assertTrue(usage.matches("example.com", 1966, "/docs/faq.gmi"))
        assertFalse(usage.matches("example.com", 1965, "/docs/faq.gmi"))
        assertFalse(usage.matches("example.com", 1966, "/docs/other.gmi"))
    }

    @Test
    fun directoryUsageMatchesOnlySamePort() {
        val usage = IdentityUsage("example.com", UsageType.DIRECTORY, "/docs/", port = 1965)
        assertTrue(usage.matches("example.com", 1965, "/docs/page.gmi"))
        assertTrue(usage.matches("example.com", 1965, "/docs"))
        assertFalse(usage.matches("example.com", 1966, "/docs/page.gmi"))
    }

    // --- display strings --------------------------------------------------------

    @Test
    fun displayStringsOmitDefaultPort() {
        assertEquals(
            "example.com",
            IdentityUsage("example.com", UsageType.DOMAIN).toDisplayString()
        )
        assertEquals(
            "example.com/docs/",
            IdentityUsage("example.com", UsageType.DIRECTORY, "/docs/").toDisplayString()
        )
        assertEquals(
            "example.com/docs/faq.gmi",
            IdentityUsage("example.com", UsageType.PAGE, "/docs/faq.gmi").toDisplayString()
        )
    }

    @Test
    fun displayStringsIncludeNonDefaultPort() {
        assertEquals(
            "example.com:1966",
            IdentityUsage("example.com", UsageType.DOMAIN, "/", port = 1966).toDisplayString()
        )
        assertEquals(
            "example.com:1966/docs/",
            IdentityUsage("example.com", UsageType.DIRECTORY, "/docs/", port = 1966)
                .toDisplayString()
        )
        assertEquals(
            "example.com:1966/docs/faq.gmi",
            IdentityUsage("example.com", UsageType.PAGE, "/docs/faq.gmi", port = 1966)
                .toDisplayString()
        )
    }

    // --- specificity (unchanged by port scoping) --------------------------------

    @Test
    fun specificityIsUnchangedByPort() {
        assertEquals(1, IdentityUsage("example.com", UsageType.DOMAIN).specificity)
        assertEquals(
            500 + "/docs/".length,
            IdentityUsage("example.com", UsageType.DIRECTORY, "/docs/", port = 1966).specificity
        )
        assertEquals(
            1000 + "/docs/faq.gmi".length,
            IdentityUsage("example.com", UsageType.PAGE, "/docs/faq.gmi", port = 1966).specificity
        )
    }

    // --- ClientCertificate matching ---------------------------------------------

    private fun certificate(usages: List<IdentityUsage>) = ClientCertificate(
        alias = "gemini_client_cert_test",
        commonName = "Test Identity",
        usages = usages,
        fingerprint = "00",
        createdAt = 0L,
        expiresAt = Long.MAX_VALUE
    )

    @Test
    fun certificateMatchesUrlRequiresSamePort() {
        val cert = certificate(
            listOf(
                IdentityUsage("example.com", UsageType.PAGE, "/docs/faq.gmi", port = 1965),
                IdentityUsage("example.com", UsageType.DOMAIN, "/", port = 1966)
            )
        )
        assertTrue(cert.matchesUrl("example.com", 1965, "/docs/faq.gmi"))
        assertFalse(cert.matchesUrl("example.com", 1965, "/other.gmi"))
        assertTrue(cert.matchesUrl("example.com", 1966, "/other.gmi"))
        assertFalse(cert.matchesUrl("example.com", 1967, "/docs/faq.gmi"))
        assertFalse(cert.matchesUrl("other.example.com", 1966, "/docs/faq.gmi"))
    }

    @Test
    fun bestMatchingUsageIsPortScopedAndMostSpecific() {
        val page1966 = IdentityUsage("example.com", UsageType.PAGE, "/docs/faq.gmi", port = 1966)
        val domain1966 = IdentityUsage("example.com", UsageType.DOMAIN, "/", port = 1966)
        val page1965 = IdentityUsage("example.com", UsageType.PAGE, "/docs/faq.gmi", port = 1965)
        val cert = certificate(listOf(domain1966, page1965, page1966))

        assertEquals(page1966, cert.getBestMatchingUsage("example.com", 1966, "/docs/faq.gmi"))
        assertEquals(domain1966, cert.getBestMatchingUsage("example.com", 1966, "/other.gmi"))
        assertEquals(page1965, cert.getBestMatchingUsage("example.com", 1965, "/docs/faq.gmi"))
        assertNull(cert.getBestMatchingUsage("example.com", 1965, "/other.gmi"))
        assertNull(cert.getBestMatchingUsage("example.com", 1967, "/docs/faq.gmi"))
    }
}
