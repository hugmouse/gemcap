package mysh.dev.gemcap.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.collections.immutable.ImmutableList
import mysh.dev.gemcap.domain.Bookmark
import mysh.dev.gemcap.domain.HistoryEntry
import mysh.dev.gemcap.ui.BookmarksScreen
import mysh.dev.gemcap.ui.CertificateManagementScreen
import mysh.dev.gemcap.ui.HistoryScreen
import mysh.dev.gemcap.ui.SettingsScreen
import mysh.dev.gemcap.ui.callbacks.BrowserCallbacks
import mysh.dev.gemcap.ui.components.dialogs.BackoffCountdownDialog
import mysh.dev.gemcap.ui.components.dialogs.CertificateDetailsDialog
import mysh.dev.gemcap.ui.components.dialogs.CertificateSelectionDialog
import mysh.dev.gemcap.ui.components.dialogs.DownloadPromptDialog
import mysh.dev.gemcap.ui.components.dialogs.IdentityGenerationDialog
import mysh.dev.gemcap.ui.components.dialogs.IdentityImportDialog
import mysh.dev.gemcap.ui.components.dialogs.IdentityUsageDialog
import mysh.dev.gemcap.ui.components.dialogs.InputPromptDialog
import mysh.dev.gemcap.ui.components.sheets.IdentityMenuSheet
import mysh.dev.gemcap.ui.model.CertificateState
import mysh.dev.gemcap.ui.model.DialogState
import mysh.dev.gemcap.ui.model.PanelState
import mysh.dev.gemcap.ui.model.SettingsState

/**
 * Orchestrates all dialogs and overlays in the browser.
 * Centralizes dialog rendering logic to keep BrowserScreen clean.
 */
@Composable
fun DialogOrchestrator(
    dialogState: DialogState,
    panelState: PanelState,
    settingsState: SettingsState,
    certificateState: CertificateState,
    bookmarks: ImmutableList<Bookmark>,
    history: ImmutableList<HistoryEntry>,
    currentHost: String,
    currentPath: String,
    currentPageUrl: String,
    callbacks: BrowserCallbacks
) {
    // Bookmarks screen
    if (panelState.showBookmarks) {
        CappedPanel {
            BookmarksScreen(
                bookmarks = bookmarks,
                onBookmarkClick = { callbacks.onBookmarkClick(it) },
                onBookmarkDelete = { callbacks.onBookmarkDelete(it) },
                onDismiss = { callbacks.onDismissBookmarks() }
            )
        }
    }

    // History screen
    if (panelState.showHistory) {
        CappedPanel {
            HistoryScreen(
                history = history,
                onHistoryClick = { callbacks.onHistoryClick(it) },
                onClearHistory = { callbacks.onClearHistory() },
                onDismiss = { callbacks.onDismissHistory() }
            )
        }
    }

    // Input prompt dialog (for status 10/11 responses)
    dialogState.inputPrompt?.let { inputPrompt ->
        InputPromptDialog(
            promptState = inputPrompt,
            onSubmit = { callbacks.onSubmitInput(it) },
            onDismiss = { callbacks.onDismissInput() }
        )
    }

    // Download prompt dialog
    dialogState.downloadPrompt?.let { downloadPrompt ->
        DownloadPromptDialog(
            state = downloadPrompt,
            onDownload = { callbacks.onConfirmDownload() },
            onDismiss = { callbacks.onDismissDownload() }
        )
    }

    // Certificate management screen
    if (panelState.showCertificateManagement) {
        CappedPanel {
            CertificateManagementScreen(
                certificates = certificateState.clientCertificates,
                onCertificateClick = { callbacks.onShowCertificateDetails(it) },
                onGenerateClick = { callbacks.onShowCertificateGenerationDialog() },
                onImportClick = { callbacks.onShowIdentityImport() },
                onToggleActive = { alias, active ->
                    callbacks.onToggleCertificateActive(alias, active)
                },
                onDelete = { callbacks.onDeleteCertificate(it) },
                onExport = { certificate, targetUri ->
                    callbacks.onExportIdentity(certificate, targetUri)
                },
                onDismiss = { callbacks.onDismissCertificates() },
                currentHost = currentHost,
                currentPath = currentPath,
                onUseOnClick = { callbacks.onShowIdentityUsageDialog(it) }
            )
        }
    }

    // Identity import dialog
    if (dialogState.showIdentityImport) {
        IdentityImportDialog(
            onDismiss = { callbacks.onDismissIdentityImport() },
            onParseIdentity = { pemData, passphrase, onResult ->
                callbacks.onParseIdentity(pemData, passphrase, onResult)
            },
            onImportIdentity = { pemData, passphrase, onResult ->
                callbacks.onImportIdentity(pemData, passphrase, onResult)
            },
            onCheckDuplicate = { fingerprint ->
                callbacks.onCheckDuplicateIdentity(fingerprint)
            },
            onReplaceIdentity = { existingAlias, newPemData, passphrase, onResult ->
                callbacks.onReplaceIdentity(existingAlias, newPemData, passphrase, onResult)
            }
        )
    }

    // Certificate selection dialog (for status 60/61/62 responses)
    dialogState.certificateRequired?.let { certRequired ->
        CertificateSelectionDialog(
            state = certRequired,
            onSelectCertificate = { callbacks.onSelectCertificate(it) },
            onGenerateNew = { callbacks.onShowCertificateGenerationDialog() },
            onCancel = { callbacks.onDismissCertificateRequired() }
        )
    }

    // Identity generation dialog
    if (panelState.showCertificateGeneration) {
        IdentityGenerationDialog(
            onGenerate = { callbacks.onGenerateIdentity(it) },
            onCancel = { callbacks.onDismissCertificateGeneration() },
            isGenerating = dialogState.isGeneratingIdentity
        )
    }

    // Identity menu bottom sheet (Lagrange-style)
    if (panelState.showIdentityMenu) {
        IdentityMenuSheet(
            currentHost = currentHost,
            onNewIdentityForDomain = { callbacks.onNewIdentityForDomain() },
            onManageIdentities = { callbacks.onShowCertificates() },
            onDismiss = { callbacks.onDismissIdentityMenu() }
        )
    }

    // Identity usage dialog (Lagrange-style "Use on")
    dialogState.identityUsage?.let { identityUsage ->
        val currentUsage = identityUsage.certificate.usages.find {
            it.host == identityUsage.currentHost && it.port == identityUsage.currentPort
        }
        IdentityUsageDialog(
            currentHost = identityUsage.currentHost,
            currentPath = identityUsage.currentPath,
            currentPort = identityUsage.currentPort,
            currentUsage = currentUsage,
            onSelectUsage = { usage ->
                callbacks.onSetIdentityUsage(identityUsage.certificate.alias, usage)
            },
            onDismiss = { callbacks.onDismissIdentityUsageDialog() }
        )
    }

    // Certificate details dialog
    dialogState.certificateDetails?.let { certDetails ->
        CertificateDetailsDialog(
            state = certDetails,
            onDismiss = { callbacks.onDismissCertificateDetails() }
        )
    }

    // Backoff countdown dialog (for status 44 slow down responses)
    dialogState.backoff?.let { backoff ->
        BackoffCountdownDialog(
            state = backoff,
            onCancel = { callbacks.onCancelBackoff() }
        )
    }

    // Settings screen
    if (panelState.showSettings) {
        CappedPanel {
            SettingsScreen(
                themeMode = settingsState.themeMode,
                fontSize = settingsState.fontSize,
                searchEngine = settingsState.searchEngine,
                homePage = settingsState.homePage,
                currentPageUrl = currentPageUrl,
                onThemeModeChange = { callbacks.onThemeModeChange(it) },
                onFontSizeChange = { callbacks.onFontSizeChange(it) },
                onSearchEngineChange = { callbacks.onSearchEngineChange(it) },
                onHomePageChange = { callbacks.onHomePageChange(it) },
                developerMode = settingsState.developerMode,
                onDeveloperModeChange = { callbacks.onDeveloperModeChange(it) },
                onDismiss = { callbacks.onDismissSettings() }
            )
        }
    }
}

/**
 * Caps full-screen panels at 680dp wide (centered) so they do not stretch
 * edge-to-edge on tablets. Dialogs/bottom sheets are intentionally not
 * wrapped here: they manage their own window sizing.
 */
@Composable
private fun CappedPanel(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            // Full-bleed opaque page: background matches the panels' own roots
            // (no seam), and touch consumption so taps on the side gutters
            // (beyond the 680dp cap) do not fall through to the page behind;
            // children on top still receive their touches normally.
            .background(MaterialTheme.colorScheme.background)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { },
        contentAlignment = Alignment.TopCenter
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxWidth()
                .fillMaxHeight()
        ) {
            content()
        }
    }
}
