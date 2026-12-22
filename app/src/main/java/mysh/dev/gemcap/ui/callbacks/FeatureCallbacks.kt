package mysh.dev.gemcap.ui.callbacks

import android.net.Uri
import mysh.dev.gemcap.data.ImportResult
import mysh.dev.gemcap.data.FontSize
import mysh.dev.gemcap.data.SearchEngine
import mysh.dev.gemcap.data.ThemeMode
import mysh.dev.gemcap.domain.Bookmark
import mysh.dev.gemcap.domain.ClientCertificate
import mysh.dev.gemcap.domain.HistoryEntry
import mysh.dev.gemcap.domain.IdentityUsage
import mysh.dev.gemcap.domain.StableByteArray
import mysh.dev.gemcap.network.IdentityParams

interface NavigationCallbacks {
    fun onLinkClick(url: String)
    fun onUrlChange(url: String)
    fun onGo(url: String)
    fun onBack()
    fun onForward()
    fun onRefresh()
    fun onHome()
    fun onProceedCertificateWarning(tabId: String, warning: mysh.dev.gemcap.domain.ServerCertificateInterstitial)
    fun onLeaveCertificateWarning(tabId: String, warning: mysh.dev.gemcap.domain.ServerCertificateInterstitial)
}

interface TabCallbacks {
    fun onNewTab()
    fun onSelectTab(id: String)
    fun onCloseTab(id: String)
    fun onOpenInNewTab(url: String)
    fun onOpenImageInNewTab(url: String)
}

interface BookmarkCallbacks {
    fun onToggleBookmark()
    fun onShowBookmarks()
    fun onDismissBookmarks()
    fun onBookmarkClick(bookmark: Bookmark)
    fun onBookmarkDelete(url: String)
}

interface HistoryCallbacks {
    fun onShowHistory()
    fun onDismissHistory()
    fun onHistoryClick(entry: HistoryEntry)
    fun onClearHistory()
}

interface CertificateCallbacks {
    // Certificate management
    fun onShowCertificates()
    fun onDismissCertificates()
    fun onSelectCertificate(certificate: ClientCertificate)
    fun onShowCertificateGenerationDialog()
    fun onDismissCertificateRequired()
    fun onDismissCertificateGeneration()
    fun onToggleCertificateActive(alias: String, active: Boolean)
    fun onDeleteCertificate(alias: String)
    fun onShowCertificateDetails(certificate: ClientCertificate)
    fun onDismissCertificateDetails()

    fun onIdentityClick()
    fun onDismissIdentityMenu()
    fun onNewIdentityForDomain()
    fun onGenerateIdentity(params: IdentityParams)
    fun onShowIdentityUsageDialog(certificate: ClientCertificate)
    fun onDismissIdentityUsageDialog()
    fun onSetIdentityUsage(alias: String, usage: IdentityUsage?)

    fun onConnectionInfoClick()
    // Import/Export
    fun onShowIdentityImport()
    fun onDismissIdentityImport()
    fun onParseIdentity(pemData: String, passphrase: String?, onResult: (ImportResult) -> Unit)
    fun onImportIdentity(
        pemData: String,
        passphrase: String?,
        onResult: (success: Boolean, errorMessage: String?) -> Unit
    )

    fun onCheckDuplicateIdentity(fingerprint: String): ClientCertificate?
    fun onReplaceIdentity(
        existingAlias: String,
        newPemData: String,
        passphrase: String?,
        onResult: (success: Boolean, errorMessage: String?) -> Unit
    )

    fun onExportIdentity(certificate: ClientCertificate, targetUri: Uri)
}

interface DialogCallbacks {
    fun onSubmitInput(input: String)
    fun onDismissInput()
    fun onConfirmDownload()
    fun onDismissDownload()
    fun onCancelBackoff()
}

interface SearchCallbacks {
    fun onToggleSearch()
    fun onSearch(query: String)
    fun onGoToNextResult()
    fun onGoToPreviousResult()
}

interface SettingsCallbacks {
    fun onShowSettings()
    fun onDismissSettings()
    fun onThemeModeChange(mode: ThemeMode)
    fun onFontSizeChange(size: FontSize)
    fun onSearchEngineChange(engine: SearchEngine)
    fun onHomePageChange(url: String)
    fun onSetAsHomePage()
    fun onDeveloperModeChange(enabled: Boolean)
}

interface MenuCallbacks {
    fun onShowMenu()
    fun onDismissMenu()
}

interface AutocompleteCallbacks {
    fun onSuggestionClick(entry: HistoryEntry)
    fun onSuggestionsDismiss()
}
interface SessionCallbacks {
    fun onTabSessionStateChanged()
}

interface LinkContextCallbacks {
    fun onCopyLink(url: String)
    fun onLoadEmbeddedMedia(itemId: Int)
    fun onPlayEmbeddedMedia(itemId: Int)
    fun onCollapseEmbeddedMedia(itemId: Int)
    fun onDownloadEmbeddedMedia(url: String, data: StableByteArray?, dataFilePath: String?, mimeType: String)
}

interface ConsoleCallbacks {
    fun onToggleConsole()
    fun onDismissConsole()
    fun onClearConsole()
    fun onStartLogcat()
    fun onStopLogcat()
}

interface BrowserCallbacks :
    NavigationCallbacks,
    TabCallbacks,
    BookmarkCallbacks,
    HistoryCallbacks,
    CertificateCallbacks,
    DialogCallbacks,
    SearchCallbacks,
    SettingsCallbacks,
    MenuCallbacks,
    AutocompleteCallbacks,
    SessionCallbacks,
    LinkContextCallbacks,
    ConsoleCallbacks
