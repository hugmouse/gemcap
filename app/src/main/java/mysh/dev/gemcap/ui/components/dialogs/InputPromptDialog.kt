package mysh.dev.gemcap.ui.components.dialogs

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import mysh.dev.gemcap.domain.InputPromptState
import mysh.dev.gemcap.util.GeminiUri

@Composable
fun InputPromptDialog(
    promptState: InputPromptState,
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit
) {
    // Keyed by the prompt's unique id (fresh UUID per showInputPrompt call)
    // plus sensitivity and origin: this dialog state is single-instance, so
    // a background tab's prompt can replace the visible one in the same
    // slot. promptId is unique per call, so even a re-prompt reusing the
    // same origin/generation/target -- and possibly a different sensitivity
    // -- can never inherit a previous prompt's typed text (e.g. a cancelled
    // password resurrected as plaintext). The key() group also scopes the
    // saveable slot below per prompt: rememberSaveable restoration does not
    // validate its inputs, so without it a stale saved text (e.g. after
    // process death) could be restored into a different prompt.
    key(
        promptState.promptId,
        promptState.isSensitive,
        promptState.originTabId,
        promptState.requestGeneration,
        promptState.targetUrl
    ) {
        val focusRequester = remember { FocusRequester() }
        val keyboardController = LocalSoftwareKeyboardController.current

        // Autofocus on appearing (and again after recreation/rotation).
        LaunchedEffect(Unit) {
            withFrameNanos {}
            focusRequester.requestFocus()
            keyboardController?.show()
        }

        if (promptState.isSensitive) {
            // Plain remember, deliberately NOT saveable: a typed password
            // must never enter the saved-state Bundle, and must never be
            // restored into any later prompt. Accepted trade-off: rotation
            // or process death discards a typed password; the user retypes.
            var inputText by remember { mutableStateOf("") }
            val submittedByteLength =
                rememberSubmittedByteLength(promptState.targetUrl, inputText)
            val isOverLimit = submittedByteLength != null &&
                submittedByteLength > GeminiUri.MAX_URI_BYTES
            // Fail closed: unnormalizable URLs cannot be submitted.
            val canSubmit = inputText.isNotBlank() &&
                submittedByteLength != null && !isOverLimit

            InputPromptDialogChrome(
                promptState = promptState,
                canSubmit = canSubmit,
                onSubmit = { if (canSubmit) onSubmit(inputText) },
                onDismiss = onDismiss
            ) {
                OutlinedTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester),
                    singleLine = true,
                    isError = isOverLimit || submittedByteLength == null,
                    visualTransformation = PasswordVisualTransformation(),
                    label = { Text("Password") },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done
                    ),
                    // Done/Enter submits instead of merely hiding the keyboard.
                    keyboardActions = KeyboardActions(
                        onDone = { if (canSubmit) onSubmit(inputText) }
                    ),
                    supportingText = {
                        SubmittedByteLengthText(submittedByteLength, isOverLimit)
                    }
                )
            }
        } else {
            // Saveable TextFieldState (not String state) so cursor/selection
            // survive rotation instead of resetting to the start.
            val textFieldState = rememberSaveable(saver = TextFieldState.Saver) {
                TextFieldState()
            }
            val inputText = textFieldState.text.toString()
            val submittedByteLength =
                rememberSubmittedByteLength(promptState.targetUrl, inputText)
            val isOverLimit = submittedByteLength != null &&
                submittedByteLength > GeminiUri.MAX_URI_BYTES
            // Fail closed: unnormalizable URLs cannot be submitted.
            val canSubmit = inputText.isNotBlank() &&
                submittedByteLength != null && !isOverLimit
            val submitInput: () -> Unit = {
                if (canSubmit) onSubmit(textFieldState.text.toString())
            }

            InputPromptDialogChrome(
                promptState = promptState,
                canSubmit = canSubmit,
                onSubmit = submitInput,
                onDismiss = onDismiss
            ) {
                OutlinedTextField(
                    state = textFieldState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester),
                    label = { Text("Input") },
                    isError = isOverLimit || submittedByteLength == null,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Text,
                        imeAction = ImeAction.Done
                    ),
                    // Done/Enter submits instead of merely hiding the keyboard.
                    onKeyboardAction = { submitInput() },
                    lineLimits = TextFieldLineLimits.SingleLine,
                    supportingText = {
                        SubmittedByteLengthText(submittedByteLength, isOverLimit)
                    }
                )
            }
        }
    }
}

@Composable
private fun InputPromptDialogChrome(
    promptState: InputPromptState,
    canSubmit: Boolean,
    onSubmit: () -> Unit,
    onDismiss: () -> Unit,
    textField: @Composable () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(text = if (promptState.isSensitive) "Sensitive Input Required" else "Input Required")
        },
        text = {
            Column {
                if (promptState.promptText.isNotBlank()) {
                    Text(text = promptState.promptText)
                    Spacer(modifier = Modifier.height(16.dp))
                }
                textField()
            }
        },
        confirmButton = {
            TextButton(
                onClick = onSubmit,
                enabled = canSubmit
            ) {
                Text("Submit")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

// Byte length of the URL exactly as submitted on the wire:
// buildInputUrl(target, input) normalized the way GeminiClient.normalizeUrl
// does (empty path -> "/", fragment dropped, toASCIIString() expansion), so
// percent-encoding inflation counts at its true wire size. Null when the
// URL cannot be normalized (malformed target, non-gemini scheme, no host);
// callers fail closed (submit disabled) in that case.
@Composable
private fun rememberSubmittedByteLength(targetUrl: String, inputText: String): Int? =
    remember(targetUrl, inputText) {
        runCatching { GeminiUri.buildInputUrl(targetUrl, inputText) }
            .getOrNull()
            ?.let { GeminiUri.normalizedWireUrl(it) }
            ?.toByteArray(Charsets.UTF_8)?.size
    }

@Composable
private fun SubmittedByteLengthText(byteLength: Int?, isOverLimit: Boolean) {
    if (byteLength == null) {
        Text(
            text = "Invalid URL",
            color = MaterialTheme.colorScheme.error
        )
    } else if (isOverLimit) {
        Text(
            text = "URL too long: $byteLength / ${GeminiUri.MAX_URI_BYTES} bytes",
            color = MaterialTheme.colorScheme.error
        )
    } else {
        Text(
            text = "${GeminiUri.MAX_URI_BYTES - byteLength} bytes remaining" +
                " · $byteLength / ${GeminiUri.MAX_URI_BYTES}",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
