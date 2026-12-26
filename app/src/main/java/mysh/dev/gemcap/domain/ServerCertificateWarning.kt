package mysh.dev.gemcap.domain

enum class ServerCertificateProblem {
    DOMAIN_MISMATCH, EXPIRED, NOT_YET_VALID, PUBLIC_KEY_CHANGED
}

/** Certificate observed on the failed connection. The fingerprint covers the whole DER certificate. */
data class ServerCertificateWarning(
    val host: String,
    val port: Int,
    val fingerprint: String,
    val problems: Set<ServerCertificateProblem>,
    val certDomains: List<String>,
    val validFrom: Long,
    val validUntil: Long,
    val previousPublicKeyFingerprint: String?,
    val publicKeyFingerprint: String
) {
    val origin: String get() = if (port == 1965) host else "$host:$port"
}

data class ServerCertificateInterstitial(
    val warning: ServerCertificateWarning,
    val pendingUrl: String,
    internal val clientIdentityAlias: String? = null
)
