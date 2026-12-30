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

class DialogManager(
    private val backoffManager: BackoffManager,
    private val scope: CoroutineScope,
    // (url, originTabId, requestGeneration) captured when the backoff began,
    // so the automatic retry targets the originating tab, not the active one.
    private val onBackoffExpired: (String, String?, Long) -> Unit
) {
    var dialogState by mutableStateOf(DialogState())
        private set

    private var backoffCountdownJob: Job? = null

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
        dialogState = dialogState.copy(
            inputPrompt = InputPromptState(
                promptText = promptText,
                targetUrl = targetUrl,
                isSensitive = isSensitive,
                originTabId = originTabId,
                requestGeneration = requestGeneration,
                historyVisitId = historyVisitId,
                historyCreatedNewEntry = historyCreatedNewEntry,
                resumeAddToHistory = resumeAddToHistory
            )
        )
    }

    fun getInputPrompt(): InputPromptState? = dialogState.inputPrompt

    fun dismissInputPrompt() {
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
        requestGeneration: Long
    ) {
        // BackoffManager state is keyed by URL only; bind the originating
        // tab/generation onto the copy shown (and retried) from here.
        val newBackoffState = backoffManager.recordBackoff(url, meta).copy(
            originTabId = originTabId,
            requestGeneration = requestGeneration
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
                        requestGeneration = boundState.requestGeneration
                    )
                )
                delay(1000)
            }
            dialogState = dialogState.copy(backoff = null)
            onBackoffExpired(url, boundState.originTabId, boundState.requestGeneration)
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
