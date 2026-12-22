package mysh.dev.gemcap.network

import mysh.dev.gemcap.domain.ServerCertificateWarning
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** In-memory approvals for one origin, one exact certificate and the disclosed errors. */
internal class SessionCertificateExceptions {
    private data class Key(val host: String, val port: Int, val fingerprint: String)
    private fun key(warning: ServerCertificateWarning) =
        Key(warning.host.lowercase(Locale.ROOT), warning.port, warning.fingerprint)

    private val approvals = ConcurrentHashMap<Key, Set<mysh.dev.gemcap.domain.ServerCertificateProblem>>()

    fun allow(warning: ServerCertificateWarning) {
        require(warning.problems.isNotEmpty())
        approvals[key(warning)] = warning.problems.toSet()
    }

    fun permits(warning: ServerCertificateWarning): Boolean =
        warning.problems.isNotEmpty() &&
            approvals[key(warning)]?.containsAll(warning.problems) == true
}
