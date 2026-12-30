package mysh.dev.gemcap.ui.components.dialogs

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import mysh.dev.gemcap.domain.InputPromptState
import mysh.dev.gemcap.util.GeminiUri

@Composable
fun InputPromptDialog(
    promptState: InputPromptState,
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit
) {
    // Keyed by the prompt's origin: this dialog state is single-instance, so a
    // background tab's prompt can replace the visible one in the same slot.
    // Without the key, typed text (including a masked sensitive password)
    // would carry over into the replacing prompt and be sent to its tab.
    // The key() group also scopes the saveable slot below per prompt:
    // rememberSaveable restoration does not validate its inputs, so without
    // it a stale saved text (e.g. after process death) could be restored
    // into a different prompt that reuses this slot.
    key(promptState.originTabId, promptState.requestGeneration, promptState.targetUrl) {
        var inputText by rememberSaveable(
            promptState.originTabId,
            promptState.requestGeneration,
            promptState.targetUrl
        ) {
            mutableStateOf("")
        }

        val focusRequester = remember { FocusRequester() }
        val keyboardController = LocalSoftwareKeyboardController.current

        // Length of the URL exactly as submitInput will build it (same
        // GeminiUri.buildInputUrl), so percent-encoding inflation counts.
        val submittedByteLength = remember(promptState.targetUrl, inputText) {
            runCatching {
                GeminiUri.buildInputUrl(promptState.targetUrl, inputText)
                    .toByteArray(Charsets.UTF_8).size
            }.getOrNull()
        }
        val isOverLimit = submittedByteLength != null &&
            submittedByteLength > GeminiUri.MAX_URI_BYTES
        val canSubmit = inputText.isNotBlank() && !isOverLimit
        val submitInput: () -> Unit = { if (canSubmit) onSubmit(inputText) }

        // Autofocus on appearing (and again after recreation/rotation).
        LaunchedEffect(Unit) {
            withFrameNanos {}
            focusRequester.requestFocus()
            keyboardController?.show()
        }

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
                    OutlinedTextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester),
                        singleLine = true,
                        isError = isOverLimit,
                        visualTransformation = if (promptState.isSensitive) {
                            PasswordVisualTransformation()
                        } else {
                            VisualTransformation.None
                        },
                        label = { Text(if (promptState.isSensitive) "Password" else "Input") },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = if (promptState.isSensitive) {
                                KeyboardType.Password
                            } else {
                                KeyboardType.Text
                            },
                            imeAction = ImeAction.Done
                        ),
                        // Done/Enter submits instead of merely hiding the keyboard.
                        keyboardActions = KeyboardActions(onDone = { submitInput() }),
                        supportingText = submittedByteLength?.let { byteLength ->
                            {
                                Text(
                                    text = if (isOverLimit) {
                                        "URL too long: $byteLength / ${GeminiUri.MAX_URI_BYTES} bytes"
                                    } else {
                                        "${GeminiUri.MAX_URI_BYTES - byteLength} bytes remaining" +
                                            " · $byteLength / ${GeminiUri.MAX_URI_BYTES}"
                                    },
                                    color = if (isOverLimit) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                        }
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = submitInput,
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
}
