package mysh.dev.gemcap.ui.components.dialogs

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import mysh.dev.gemcap.domain.InputPromptState
import mysh.dev.gemcap.util.GeminiUri

@Composable
fun InputPromptDialog(
    promptState: InputPromptState,
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit
) {
    // Prompt identity: promptId is a fresh UUID per showInputPrompt call,
    // plus sensitivity/origin/generation/target. This dialog is
    // single-instance, so a background tab's prompt can replace the visible
    // one in the same slot without the dialog leaving composition. Identity
    // is passed as remember/rememberSaveable inputs below (NOT a key()
    // group): a key()-scoped rememberSaveable leaves one orphaned registry
    // entry per promptId until activity death, whereas inputs reset the
    // single slot in place -- a new prompt starts with a fresh, empty
    // TextFieldState (caret at 0, i.e. at the end of the empty text) and
    // can never inherit a previous prompt's typed text (e.g. a cancelled
    // password resurrected as plaintext).
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    // Autofocus on appearing, after recreation/rotation, and when a new
    // prompt replaces the visible one in this same slot (identity keys).
    LaunchedEffect(
        promptState.promptId,
        promptState.isSensitive,
        promptState.originTabId,
        promptState.requestGeneration,
        promptState.targetUrl
    ) {
        withFrameNanos {}
        focusRequester.requestFocus()
        keyboardController?.show()
    }

    if (promptState.isSensitive) {
        // Plain remember, deliberately NOT saveable: a typed password
        // must never enter the saved-state Bundle, and must never be
        // restored into any later prompt. Accepted trade-off: rotation
        // or process death discards a typed password; the user retypes.
        // Keyed by prompt identity (plain remember inputs) so a prompt
        // replacing this one in the same slot also starts empty.
        var inputText by remember(
            promptState.promptId,
            promptState.isSensitive,
            promptState.originTabId,
            promptState.requestGeneration,
            promptState.targetUrl
        ) { mutableStateOf("") }
        val submittedByteLength =
            rememberSubmittedByteLength(promptState.targetUrl, inputText)
        val isOverLimit = submittedByteLength != null &&
            submittedByteLength > GeminiUri.MAX_URI_BYTES
        // Fail closed: unnormalizable URLs cannot be submitted.
        val canSubmit = inputText.isNotBlank() &&
            submittedByteLength != null && !isOverLimit
        val supportingText: @Composable () -> Unit = {
            SubmittedByteLengthText(submittedByteLength, isOverLimit)
        }

        InputPromptDialogChrome(
            promptState = promptState,
            canSubmit = canSubmit,
            onSubmit = { if (canSubmit) onSubmit(inputText) },
            onDismiss = onDismiss,
            submittedByteLength = submittedByteLength,
            isOverLimit = isOverLimit,
            textField = { compactField ->
                OutlinedTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                        .then(if (compactField) Modifier.height(40.dp) else Modifier),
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
                    // Tiny landscape heights render the counter as a pinned
                    // row under the height-capped field instead (see Chrome).
                    supportingText = if (compactField) null else supportingText
                )
            }
        )
    } else {
        // Saveable TextFieldState (not String state) so cursor/selection
        // survive rotation instead of resetting to the start. ONE saveable
        // slot for every prompt (positional, no key() group): the inputs
        // reset it to a fresh TextFieldState() when identity changes. The
        // saver additionally tags the saved value with the prompt identity
        // because rememberSaveable restoration does NOT validate inputs
        // across recreation: without the tag, text saved by a previous
        // prompt (e.g. before process death, when the dialog-id saveable
        // namespace is also restored) could resurrect into a different
        // prompt. Same-prompt rotation keeps the tag, so text+caret restore.
        val textFieldState = rememberSaveable(
            promptState.promptId,
            promptState.isSensitive,
            promptState.originTabId,
            promptState.requestGeneration,
            promptState.targetUrl,
            saver = promptIdentityTextFieldStateSaver(
                promptId = promptState.promptId,
                isSensitive = promptState.isSensitive,
                originTabId = promptState.originTabId,
                requestGeneration = promptState.requestGeneration,
                targetUrl = promptState.targetUrl
            )
        ) { TextFieldState() }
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
        val supportingText: @Composable () -> Unit = {
            SubmittedByteLengthText(submittedByteLength, isOverLimit)
        }

        InputPromptDialogChrome(
            promptState = promptState,
            canSubmit = canSubmit,
            onSubmit = submitInput,
            onDismiss = onDismiss,
            submittedByteLength = submittedByteLength,
            isOverLimit = isOverLimit,
            textField = { compactField ->
                OutlinedTextField(
                    state = textFieldState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                        .then(if (compactField) Modifier.height(40.dp) else Modifier),
                    label = { Text("Input") },
                    isError = isOverLimit || submittedByteLength == null,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Text,
                        imeAction = ImeAction.Done
                    ),
                    // Done/Enter submits instead of merely hiding the keyboard.
                    onKeyboardAction = { submitInput() },
                    lineLimits = TextFieldLineLimits.SingleLine,
                    // Tiny landscape heights render the counter as a pinned
                    // row under the height-capped field instead (see Chrome).
                    supportingText = if (compactField) null else supportingText
                )
            }
        )
    }
}

// TextFieldState saver that prepends the owning prompt's identity to the
// saved value. Restore only succeeds for the prompt captured at restore
// time (on recreation the saver is created by the first composition of the
// new prompt); a stale entry from a previous prompt restores as null, so
// rememberSaveable falls back to a fresh empty TextFieldState().
private fun promptIdentityTextFieldStateSaver(
    promptId: String,
    isSensitive: Boolean,
    originTabId: String?,
    requestGeneration: Long,
    targetUrl: String
): Saver<TextFieldState, Any> = object : Saver<TextFieldState, Any> {
    override fun SaverScope.save(value: TextFieldState): Any? {
        return listOf(
            promptId,
            isSensitive,
            originTabId,
            requestGeneration,
            targetUrl,
            with(TextFieldState.Saver) { save(value) }
        )
    }

    override fun restore(value: Any): TextFieldState? {
        val saved = value as? List<*> ?: return null
        if (saved.size < 6) return null
        if (saved[0] != promptId ||
            saved[1] != isSensitive ||
            saved[2] != originTabId ||
            saved[3] != requestGeneration ||
            saved[4] != targetUrl
        ) {
            return null
        }
        val savedState = saved[5] ?: return null
        return with(TextFieldState.Saver) { restore(savedState) }
    }
}

@Composable
private fun InputPromptDialogChrome(
    promptState: InputPromptState,
    canSubmit: Boolean,
    onSubmit: () -> Unit,
    onDismiss: () -> Unit,
    submittedByteLength: Int?,
    isOverLimit: Boolean,
    textField: @Composable (compactField: Boolean) -> Unit
) {
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.screenWidthDp > configuration.screenHeightDp
    if (isLandscape) {
        LandscapeInputPromptDialog(
            promptState = promptState,
            canSubmit = canSubmit,
            onSubmit = onSubmit,
            onDismiss = onDismiss,
            submittedByteLength = submittedByteLength,
            isOverLimit = isOverLimit,
            textField = textField
        )
    } else {
        // Portrait (unchanged): default floating AlertDialog centered on
        // screen with the keyboard below it; the scroll column only kicks
        // in for over-long prompt text.
        AlertDialog(
            onDismissRequest = onDismiss,
            title = {
                Text(text = if (promptState.isSensitive) "Sensitive Input Required" else "Input Required")
            },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    if (promptState.promptText.isNotBlank()) {
                        Text(text = promptState.promptText)
                        Spacer(modifier = Modifier.height(16.dp))
                    }
                    textField(false)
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
}

// Landscape dialog: full-window Dialog instead of AlertDialog.
//
// Mechanism (verified in ui-android 1.10.4 AndroidDialog.android.kt):
// decorFitsSystemWindows=false + usePlatformDefaultWidth=false makes
// DialogLayout set the window MATCH_PARENT wide (updateProperties) and
// MATCH_PARENT tall when content exceeds the offered height
// (internalOnMeasure). Its onApplyWindowInsets/insetValue only returns
// the insets UNCHANGED (full IME inset propagated into the composition)
// when the dialog root child fills the window (all edge margins 0); a
// wrap-content, centered root gets the IME inset reduced by the space
// below it, which is why imePadding() on a wrap AlertDialog failed to
// lift content above the keyboard. So here the root is
// Box(fillMaxSize().windowInsetsPadding(safeDrawing)) -- safeDrawing =
// systemBars + ime + cutout -- giving a content area exactly above the
// keyboard on every API level: adjust-nothing (>=31) relies on that
// inset padding, adjust-resize (<31) shrinks the MATCH_PARENT window
// above the IME instead and the IME inset then reports 0. The card is
// centered in that area; internally, title+prompt live in a weighted
// scroll column while field (+counter) and Cancel/Submit are pinned
// below it, with paddings/type/button/field heights tiered by the
// measured available height so everything fits without scrolling
// whenever the above-keyboard space allows it.
@Composable
private fun LandscapeInputPromptDialog(
    promptState: InputPromptState,
    canSubmit: Boolean,
    onSubmit: () -> Unit,
    onDismiss: () -> Unit,
    submittedByteLength: Int?,
    isOverLimit: Boolean,
    textField: @Composable (compactField: Boolean) -> Unit
) {
    val titleText = if (promptState.isSensitive) "Sensitive Input Required" else "Input Required"
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            decorFitsSystemWindows = false,
            usePlatformDefaultWidth = false
        )
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // Tap-outside scrim. With a full-window root, DialogWrapper's
            // isInsideContent() (root-child bounds) always reports taps as
            // inside, so its click-outside dismiss never fires; dismiss
            // from this layer instead. The card consumes its own taps via
            // a Main-pass pointerInput on the Surface (children process
            // their events first, this only stops taps reaching the scrim).
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { onDismiss() }
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    modifier = Modifier
                        .padding(horizontal = 16.dp)
                        .widthIn(max = 560.dp)
                        .fillMaxWidth()
                        .semantics { paneTitle = titleText }
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Main)
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        },
                    shape = AlertDialogDefaults.shape,
                    color = AlertDialogDefaults.containerColor,
                    tonalElevation = AlertDialogDefaults.TonalElevation
                ) {
                    BoxWithConstraints {
                        // Height tiers for the measured above-keyboard area.
                        // Normal fits everything at >=260dp; compact shrinks
                        // paddings/title/gaps (fits ~190dp); tiny additionally
                        // caps the field at 40dp with the counter inline in
                        // the pinned button row and 36dp buttons (pinned
                        // total ~84dp incl. container padding; everything
                        // incl. title+prompt ~128dp), below which title+prompt
                        // go to the weighted scroll column.
                        val tiny = maxHeight < 150.dp
                        val compact = maxHeight < 260.dp
                        val containerHorizontalPadding =
                            when { tiny -> 12.dp; compact -> 16.dp; else -> 24.dp }
                        val containerVerticalPadding =
                            when { tiny -> 4.dp; compact -> 8.dp; else -> 24.dp }
                        val sectionGap =
                            when { tiny -> 2.dp; compact -> 6.dp; else -> 16.dp }
                        val titleStyle = when {
                            tiny -> MaterialTheme.typography.titleSmall
                            compact -> MaterialTheme.typography.titleMedium
                            else -> MaterialTheme.typography.headlineSmall
                        }
                        Column(
                            modifier = Modifier.padding(
                                horizontal = containerHorizontalPadding,
                                vertical = containerVerticalPadding
                            )
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f, fill = false)
                                    .verticalScroll(rememberScrollState())
                            ) {
                                Text(
                                    text = titleText,
                                    style = titleStyle,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(sectionGap))
                                if (promptState.promptText.isNotBlank()) {
                                    Text(
                                        text = promptState.promptText,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Spacer(modifier = Modifier.height(sectionGap))
                                }
                            }
                            textField(tiny)
                            Row(
                                modifier = Modifier.align(Alignment.End),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (tiny) {
                                    // Counter inline at the row's start in the
                                    // tiny tier (the capped field above has no
                                    // supporting-text slot); same row height as
                                    // the buttons, so the pinned total stays
                                    // ~84dp including container padding.
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(start = 16.dp)
                                    ) {
                                        SubmittedByteLengthText(
                                            byteLength = submittedByteLength,
                                            isOverLimit = isOverLimit,
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                }
                                TextButton(
                                    onClick = onDismiss,
                                    modifier = if (tiny) Modifier.height(36.dp) else Modifier
                                ) {
                                    Text("Cancel")
                                }
                                TextButton(
                                    onClick = onSubmit,
                                    enabled = canSubmit,
                                    modifier = if (tiny) Modifier.height(36.dp) else Modifier
                                ) {
                                    Text("Submit")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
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
private fun SubmittedByteLengthText(
    byteLength: Int?,
    isOverLimit: Boolean,
    style: TextStyle = TextStyle.Default
) {
    if (byteLength == null) {
        Text(
            text = "Invalid URL",
            color = MaterialTheme.colorScheme.error,
            style = style
        )
    } else if (isOverLimit) {
        Text(
            text = "URL too long: $byteLength / ${GeminiUri.MAX_URI_BYTES} bytes",
            color = MaterialTheme.colorScheme.error,
            style = style
        )
    } else {
        Text(
            text = "${GeminiUri.MAX_URI_BYTES - byteLength} bytes remaining" +
                " · $byteLength / ${GeminiUri.MAX_URI_BYTES}",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = style
        )
    }
}
