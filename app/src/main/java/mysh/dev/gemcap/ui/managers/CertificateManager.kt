package mysh.dev.gemcap.ui.managers

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mysh.dev.gemcap.data.ClientCertRepository
import mysh.dev.gemcap.data.IdentityImportStoreResult
import mysh.dev.gemcap.data.ImportResult
import mysh.dev.gemcap.domain.CertificateDetailsState
import mysh.dev.gemcap.domain.CertificateRequiredState
import mysh.dev.gemcap.domain.ClientCertificate
import mysh.dev.gemcap.domain.GeminiError
import mysh.dev.gemcap.domain.IdentityUsage
import mysh.dev.gemcap.domain.ServerCertInfo
import mysh.dev.gemcap.domain.UsageType
import mysh.dev.gemcap.network.CertificateGenerator
import mysh.dev.gemcap.network.IdentityParams
import mysh.dev.gemcap.ui.model.CertificateState
import mysh.dev.gemcap.ui.model.DialogState
import mysh.dev.gemcap.ui.model.IdentityUsageState
import mysh.dev.gemcap.ui.model.PanelState
import mysh.dev.gemcap.util.GeminiUri

class CertificateManager(
    private val certRepository: ClientCertRepository,
    private val certGenerator: CertificateGenerator,
    private val scope: CoroutineScope,
    private val getDialogState: () -> DialogState,
    private val updateDialogState: (DialogState) -> Unit,
    private val getPanelState: () -> PanelState,
    private val updatePanelState: (PanelState) -> Unit,
    // onError reports failures to the tab that originated the request
    // (originTabId + requestGeneration), not whichever tab is active later.
    private val onError: (GeminiError, String?, Long) -> Unit,
    private val onCertificateSelected: ((
        url: String,
        alias: String,
        originTabId: String?,
        requestGeneration: Long,
        historyVisitId: String?,
        historyCreatedNewEntry: Boolean,
        resumeAddToHistory: Boolean
    ) -> Unit)? = null
) {
    var certificateState by mutableStateOf(CertificateState())
        private set

    fun refresh() {
        certificateState = certificateState.copy(
            clientCertificates = certRepository.getCertificates().toImmutableList()
        )
    }

    fun findBestMatch(host: String, port: Int, path: String): String? {
        return certRepository.findBestMatch(host, port, path)?.alias
    }

    fun hasActiveCertificates(): Boolean {
        return certRepository.getCertificates()
            .any { it.isActive && !it.isExpired }
    }

    fun hasActiveIdentityForUrl(url: String): Boolean {
        val host = GeminiUri.host(url)
        if (host.isEmpty()) return false
        return certRepository.findBestMatch(host, GeminiUri.port(url), GeminiUri.path(url)) != null
    }

    // Screen management
    fun showScreen() {
        refresh()
        updatePanelState(getPanelState().copy(showCertificateManagement = true, showMenu = false))
    }

    fun dismissScreen() {
        updatePanelState(getPanelState().copy(showCertificateManagement = false))
    }

    // Certificate selection for auth
    fun selectCertificate(
        certificate: ClientCertificate,
        url: String,
        originTabId: String?,
        requestGeneration: Long,
        historyVisitId: String? = null,
        historyCreatedNewEntry: Boolean = false,
        resumeAddToHistory: Boolean = true
    ) {
        dismissCertificateRequired()
        onCertificateSelected?.invoke(
            url, certificate.alias, originTabId, requestGeneration,
            historyVisitId, historyCreatedNewEntry, resumeAddToHistory
        )
    }

    fun showCertificateRequired(
        statusCode: Int,
        meta: String,
        url: String,
        originTabId: String?,
        requestGeneration: Long,
        historyVisitId: String? = null,
        historyCreatedNewEntry: Boolean = false,
        resumeAddToHistory: Boolean = true
    ) {
        val host = GeminiUri.host(url)
        val path = GeminiUri.path(url)
        // Show all active, non-expired certs so user can pick any identity
        val allActiveCerts = certRepository.getCertificates()
            .filter { it.isActive && !it.isExpired }

        updateDialogState(
            getDialogState().copy(
                certificateRequired = CertificateRequiredState(
                    statusCode = statusCode,
                    message = meta,
                    url = url,
                    host = host,
                    path = path,
                    port = GeminiUri.port(url),
                    matchingCertificates = allActiveCerts,
                    originTabId = originTabId,
                    requestGeneration = requestGeneration,
                    historyVisitId = historyVisitId,
                    historyCreatedNewEntry = historyCreatedNewEntry,
                    resumeAddToHistory = resumeAddToHistory
                )
            )
        )
    }

    fun dismissCertificateRequired() {
        updateDialogState(getDialogState().copy(certificateRequired = null))
    }

    // Generation dialog
    fun showGenerationDialog() {
        updatePanelState(getPanelState().copy(showCertificateGeneration = true))
    }

    fun dismissGenerationDialog() {
        updatePanelState(getPanelState().copy(showCertificateGeneration = false))
    }

    fun generateIdentity(
        params: IdentityParams,
        originTabId: String?,
        requestGeneration: Long
    ) {
        // Capture the pending certificate request, with its originating tab,
        // now. Generation is asynchronous: re-reading the global dialog state
        // (or the active tab) on completion could apply the new identity to a
        // different tab's request.
        if (getDialogState().isGeneratingIdentity) return
        val pendingAtStart = getDialogState().certificateRequired
        val effectiveTabId = pendingAtStart?.originTabId ?: originTabId
        val effectiveGeneration = pendingAtStart?.requestGeneration ?: requestGeneration

        // Keep the generation dialog open (busy) until generation finishes;
        // only the identity menu sheet closes now.
        updatePanelState(getPanelState().copy(showIdentityMenu = false))
        updateDialogState(getDialogState().copy(isGeneratingIdentity = true))

        scope.launch {
            try {
                // RSA keypair generation, certificate creation and the
                // encrypted-file store in generateCertificate are blocking
                // CPU/IO work; the injected scope is the Main/viewModel
                // scope, so run them on Default and resume on Main after.
                val newCert = withContext(Dispatchers.Default) {
                    certGenerator.generateCertificate(params)
                }
                refresh()
                updateDialogState(getDialogState().copy(isGeneratingIdentity = false))
                dismissGenerationDialog()

                // If we were in a cert-required flow, auto-select the new cert,
                // but only if that same request is still pending.
                if (pendingAtStart != null) {
                    val stillPending = getDialogState().certificateRequired
                    if (stillPending != null &&
                        stillPending.originTabId == effectiveTabId &&
                        stillPending.requestGeneration == effectiveGeneration
                    ) {
                        // Record the new identity for the requesting origin
                        // so repeat visits auto-present instead of reopening
                        // the picker for the cert just generated for it.
                        certRepository.addUsage(
                            newCert.alias,
                            IdentityUsage(
                                host = pendingAtStart.host,
                                type = UsageType.DOMAIN,
                                path = "/",
                                port = pendingAtStart.port
                            )
                        )
                        refresh()
                        selectCertificate(
                            newCert, pendingAtStart.url, effectiveTabId, effectiveGeneration,
                            pendingAtStart.historyVisitId,
                            pendingAtStart.historyCreatedNewEntry,
                            pendingAtStart.resumeAddToHistory
                        )
                    }
                }
            } catch (e: CancellationException) {
                updateDialogState(getDialogState().copy(isGeneratingIdentity = false))
                throw e
            } catch (e: Exception) {
                updateDialogState(getDialogState().copy(isGeneratingIdentity = false))
                dismissGenerationDialog()
                Log.e("CertificateManager", "Failed to generate identity", e)
                onError(
                    GeminiError(
                        statusCode = 0,
                        // Constant generic message only: never interpolate
                        // the exception's message or a stack string here, so
                        // raw exception text cannot reach the UI (details stay in the log
                        // above, mirroring the load-error sanitization in
                        // BrowserViewModel).
                        message = "Failed to generate identity",
                        isTemporary = false,
                        canRetry = false
                    ),
                    effectiveTabId,
                    effectiveGeneration
                )
            }
        }
    }

    // Identity menu
    fun showIdentityMenu() {
        updatePanelState(getPanelState().copy(showIdentityMenu = true))
    }

    fun dismissIdentityMenu() {
        updatePanelState(getPanelState().copy(showIdentityMenu = false))
    }

    fun showNewIdentityForDomain() {
        updatePanelState(
            getPanelState().copy(
                showIdentityMenu = false,
                showCertificateGeneration = true
            )
        )
    }

    // Identity usage dialog
    fun showUsageDialog(certificate: ClientCertificate, url: String) {
        val host = GeminiUri.host(url)
        if (host.isEmpty()) return

        updateDialogState(
            getDialogState().copy(
                identityUsage = IdentityUsageState(
                    certificate = certificate,
                    currentHost = host,
                    currentPath = GeminiUri.path(url),
                    currentPort = GeminiUri.port(url)
                )
            )
        )
    }

    fun dismissUsageDialog() {
        updateDialogState(getDialogState().copy(identityUsage = null))
    }

    fun setUsage(alias: String, usage: IdentityUsage?) {
        val state = getDialogState().identityUsage ?: return

        // Only usages for this exact origin (host + effective port) are
        // replaced/removed: assigning on one port must not delete the same
        // identity's assignment on another port of the same host.
        if (usage != null) {
            val currentUsagesForHost =
                state.certificate.usages.filter {
                    it.host == state.currentHost && it.port == state.currentPort
                }
            currentUsagesForHost.forEach { existingUsage ->
                certRepository.removeUsage(alias, existingUsage)
            }
            certRepository.addUsage(alias, usage)
        } else {
            state.certificate.usages.filter {
                it.host == state.currentHost && it.port == state.currentPort
            }
                .forEach { existingUsage ->
                    certRepository.removeUsage(alias, existingUsage)
                }
        }

        refresh()
        updateDialogState(getDialogState().copy(identityUsage = null))
    }

    // Certificate management
    fun toggleActive(alias: String, isActive: Boolean) {
        certRepository.setActive(alias, isActive)
        refresh()
    }

    fun delete(alias: String) {
        certRepository.removeCertificate(alias)
        refresh()
    }

    fun parseIdentityPem(pemData: String, passphrase: String?): ImportResult {
        return certRepository.parseIdentityPem(pemData, passphrase)
    }

    fun importIdentity(
        pemData: String,
        passphrase: String?,
        replaceAlias: String? = null
    ): IdentityImportStoreResult {
        val result = certRepository.importIdentity(
            pemData = pemData,
            passphrase = passphrase,
            replaceAlias = replaceAlias
        )
        if (result is IdentityImportStoreResult.Success) {
            refresh()
        }
        return result
    }

    fun checkDuplicateIdentity(fingerprint: String): ClientCertificate? {
        return certRepository.findByFingerprint(fingerprint)
    }

    fun exportIdentity(alias: String): String? {
        return certRepository.exportIdentity(alias)
    }

    // Certificate details
    fun showDetails(certificate: ClientCertificate) {
        scope.launch {
            val x509Cert = try {
                withContext(Dispatchers.IO) {
                    certRepository.getIdentityStorage().getIdentity(certificate.alias)?.second
                }
            } catch (e: Exception) {
                Log.e("CertificateManager", "Failed to load identity details for ${certificate.alias}", e)
                null
            }

            withContext(Dispatchers.Main) {
                updateDialogState(
                    getDialogState().copy(
                        certificateDetails = CertificateDetailsState(
                            commonName = certificate.commonName,
                            fingerprint = certificate.fingerprint,
                            issuer = x509Cert?.issuerX500Principal?.name ?: "Unknown",
                            validFrom = x509Cert?.notBefore?.time ?: certificate.createdAt,
                            validUntil = x509Cert?.notAfter?.time ?: certificate.expiresAt,
                            isServerCert = false
                        )
                    )
                )
            }
        }
    }

    fun showConnectionInfo(info: ServerCertInfo?) {
        val certInfo = info ?: return
        updateDialogState(
            getDialogState().copy(
                certificateDetails = CertificateDetailsState(
                    commonName = certInfo.commonName,
                    fingerprint = certInfo.fingerprint,
                    issuer = certInfo.issuer,
                    validFrom = certInfo.validFrom,
                    validUntil = certInfo.validUntil,
                    isServerCert = true,
                    hasCertificateException = !certInfo.isTrusted
                )
            )
        )
    }

    fun dismissDetails() {
        updateDialogState(getDialogState().copy(certificateDetails = null))
    }

    fun getCurrentHost(url: String): String = GeminiUri.host(url)

    fun getCurrentPath(url: String): String = GeminiUri.path(url)
}
