package mysh.dev.gemcap.ui.managers

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import mysh.dev.gemcap.domain.BackoffState
import mysh.dev.gemcap.domain.DownloadPromptState
import mysh.dev.gemcap.domain.InputPromptState
import mysh.dev.gemcap.network.BackoffManager
import mysh.dev.gemcap.ui.model.DialogState
import java.util.UUID

class DialogManager(
    private val backoffManager: BackoffManager,
    private val scope: CoroutineScope,
    // (url, originTabId, requestGeneration, historyVisitId,
    // historyCreatedNewEntry, resumeAddToHistory) captured when the backoff
    // began, so the automatic retry targets the originating tab/visit, not
    // the active one.
    private val onBackoffExpired: (
        String, String?, Long, String?, Boolean, Boolean
    ) -> Unit
) {
    var dialogState by mutableStateOf(DialogState())
        private set

    private var backoffCountdownJob: Job? = null

    // Per-tab prompt ownership: at most one pending input prompt per tab
    // (the latest one shown for that tab), kept alongside the single visible
    // slot. A prompt completing in a background tab is stored here without
    // replacing a foreground tab's visible prompt or its typed draft;
    // [promotePendingPromptForTab] surfaces it when its tab becomes active.
    // The stored object (and thus its promptId) is reused verbatim on
    // promotion, so the dialog's promptId-keyed draft state survives a tab
    // switch away and back.
    private val pendingInputPrompts = mutableMapOf<String?, InputPromptState>()

    /** Supplies the currently active tab id for prompt visibility decisions. */
    var activeTabIdProvider: () -> String? = { null }

    fun getState(): DialogState = dialogState

    fun updateState(newState: DialogState) {
        dialogState = newState
    }

    // Input prompts
    fun showInputPrompt(
        promptText: String,
        targetUrl: String,
        isSensitive: Boolean,
        // Required (no defaults): an unbound prompt must be a compile error,
        // not a silent fall back to the active tab at submit time.
        originTabId: String?,
        requestGeneration: Long,
        historyVisitId: String? = null,
        historyCreatedNewEntry: Boolean = false,
        resumeAddToHistory: Boolean = true
    ) {
        val state = InputPromptState(
            promptText = promptText,
            targetUrl = targetUrl,
            isSensitive = isSensitive,
            originTabId = originTabId,
            requestGeneration = requestGeneration,
            historyVisitId = historyVisitId,
            historyCreatedNewEntry = historyCreatedNewEntry,
            resumeAddToHistory = resumeAddToHistory,
            // Fresh id per call: scopes the dialog's text state to this
            // prompt instance only (see InputPromptState.promptId).
            promptId = UUID.randomUUID().toString()
        )
        // Always remember this as the originating tab's pending prompt; only
        // surface it immediately when it belongs to the active tab (or is
        // unbound), so a background tab's prompt never replaces the visible
        // foreground prompt (and its in-progress draft).
        pendingInputPrompts[originTabId] = state
        if (originTabId == null || originTabId == activeTabIdProvider()) {
            dialogState = dialogState.copy(inputPrompt = state)
        }
    }

    fun getInputPrompt(): InputPromptState? = dialogState.inputPrompt

    /**
     * Surface [tabId]'s pending prompt (if any) in the visible slot, reusing
     * the same [InputPromptState] object/promptId created by [showInputPrompt]
     * so the dialog's draft state survives the switch. If the tab has no
     * pending prompt, a visible prompt belonging to another tab is hidden
     * (it stays pending for its own tab and reappears on return).
     */
    fun promotePendingPromptForTab(tabId: String) {
        val pending = pendingInputPrompts[tabId]
        if (pending != null) {
            dialogState = dialogState.copy(inputPrompt = pending)
            return
        }
        val visible = dialogState.inputPrompt
        if (visible != null && visible.originTabId != null && visible.originTabId != tabId) {
            dialogState = dialogState.copy(inputPrompt = null)
        }
    }

    /**
     * Drop [tabId]'s pending prompt without touching another tab's prompt;
     * also clears the visible slot if it is showing that tab's prompt. Used
     * when a tab closes or a newer load in the tab supersedes its prompt.
     */
    fun clearPendingInputPromptForTab(tabId: String) {
        pendingInputPrompts.remove(tabId)
        if (dialogState.inputPrompt?.originTabId == tabId) {
            dialogState = dialogState.copy(inputPrompt = null)
        }
    }

    fun dismissInputPrompt() {
        val current = dialogState.inputPrompt
        if (current != null) {
            // Clear this prompt's tab pending entry; the visible slot shows
            // this prompt, so it is cleared too. A different tab's pending
            // prompt is left intact for its own tab's activation.
            pendingInputPrompts.remove(current.originTabId)
        }
        dialogState = dialogState.copy(inputPrompt = null)
    }

    // Download prompts
    fun showDownloadPrompt(state: DownloadPromptState) {
        dialogState = dialogState.copy(downloadPrompt = state)
    }

    fun getDownloadPrompt(): DownloadPromptState? = dialogState.downloadPrompt

    fun dismissDownloadPrompt() {
        dialogState = dialogState.copy(downloadPrompt = null)
    }

    fun setDownloadMessage(message: String?) {
        dialogState = dialogState.copy(downloadMessage = message)
    }

    fun clearDownloadMessage() {
        dialogState = dialogState.copy(downloadMessage = null)
    }

    // Backoff handling
    fun showBackoff(
        url: String,
        meta: String,
        originTabId: String?,
        requestGeneration: Long,
        historyVisitId: String? = null,
        historyCreatedNewEntry: Boolean = false,
        resumeAddToHistory: Boolean = true
    ) {
        // BackoffManager state is keyed by URL only; bind the originating
        // tab/generation/history visit onto the copy shown (and retried) from
        // here. The manager's stored state keeps the defaults, so the binding
        // must be re-applied to every copy taken from it (countdown loop).
        val newBackoffState = backoffManager.recordBackoff(url, meta).copy(
            originTabId = originTabId,
            requestGeneration = requestGeneration,
            historyVisitId = historyVisitId,
            historyCreatedNewEntry = historyCreatedNewEntry,
            resumeAddToHistory = resumeAddToHistory
        )
        dialogState = dialogState.copy(backoff = newBackoffState)
        startBackoffCountdown(url, newBackoffState)
    }

    private fun startBackoffCountdown(url: String, boundState: BackoffState) {
        backoffCountdownJob?.cancel()
        backoffCountdownJob = scope.launch {
            while (backoffManager.getBackoffState(url) != null) {
                dialogState = dialogState.copy(
                    backoff = backoffManager.getBackoffState(url)?.copy(
                        originTabId = boundState.originTabId,
                        requestGeneration = boundState.requestGeneration,
                        historyVisitId = boundState.historyVisitId,
                        historyCreatedNewEntry = boundState.historyCreatedNewEntry,
                        resumeAddToHistory = boundState.resumeAddToHistory
                    )
                )
                delay(1000)
            }
            dialogState = dialogState.copy(backoff = null)
            onBackoffExpired(
                url,
                boundState.originTabId,
                boundState.requestGeneration,
                boundState.historyVisitId,
                boundState.historyCreatedNewEntry,
                boundState.resumeAddToHistory
            )
        }
    }

    fun cancelBackoff() {
        backoffCountdownJob?.cancel()
        backoffCountdownJob = null
        dialogState = dialogState.copy(backoff = null)
        backoffManager.clearAll()
    }

    fun clearBackoff(url: String) {
        backoffManager.clearBackoff(url)
    }
}
