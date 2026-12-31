package mysh.dev.gemcap.ui.components.dialogs

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
        // Password visibility toggle: plain remember keyed by the same
        // prompt identity as inputText above — never saveable, and a new
        // prompt replacing this one starts masked again.
        var passwordVisible by remember(
            promptState.promptId,
            promptState.isSensitive,
            promptState.originTabId,
            promptState.requestGeneration,
            promptState.targetUrl
        ) { mutableStateOf(false) }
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
            inputIsBlank = inputText.isBlank(),
            submittedByteLength = submittedByteLength,
            isOverLimit = isOverLimit,
            textField = { compactField ->
                OutlinedTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics {
                            contentDescription =
                                promptState.promptText.ifBlank { "Password" }
                        }
                        .focusRequester(focusRequester)
                        .then(
                            if (compactField) Modifier.heightIn(min = 40.dp)
                            else Modifier
                        ),
                    singleLine = true,
                    isError = isOverLimit || submittedByteLength == null,
                    visualTransformation = if (passwordVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(
                            onClick = { passwordVisible = !passwordVisible },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = if (passwordVisible) {
                                    Icons.Default.VisibilityOff
                                } else {
                                    Icons.Default.Visibility
                                },
                                contentDescription = if (passwordVisible) {
                                    "Hide password"
                                } else {
                                    "Show password"
                                }
                            )
                        }
                    },
                    // Borderless like Lagrange's prompt sheet: the server
                    // prompt text above the field acts as its label (also
                    // exposed via the semantics contentDescription above).
                    // Focus affordance: unfocused stays transparent, focused
                    // gets the primary border (Material default focused
                    // thickness) and the container tones up slightly.
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = Color.Transparent,
                        errorBorderColor = MaterialTheme.colorScheme.error,
                        focusedContainerColor =
                            MaterialTheme.colorScheme.surfaceVariant,
                        unfocusedContainerColor =
                            MaterialTheme.colorScheme.surfaceVariant
                                .copy(alpha = 0.5f),
                        errorContainerColor =
                            MaterialTheme.colorScheme.surfaceVariant
                                .copy(alpha = 0.5f),
                        disabledContainerColor =
                            MaterialTheme.colorScheme.surfaceVariant
                                .copy(alpha = 0.5f)
                    ),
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
        // Fail closed: unnormalizable URLs cannot be submitted. Unlike
        // the sensitive branch above, a deliberate blank submission is
        // allowed here (some servers prompt for an empty response) --
        // only the URL-length/normalizability guards disable Submit.
        val canSubmit = submittedByteLength != null && !isOverLimit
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
            inputIsBlank = inputText.isBlank(),
            submittedByteLength = submittedByteLength,
            isOverLimit = isOverLimit,
            textField = { compactField ->
                OutlinedTextField(
                    state = textFieldState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics {
                            contentDescription =
                                promptState.promptText.ifBlank { "Input required" }
                        }
                        .focusRequester(focusRequester)
                        .then(
                            if (compactField) Modifier.heightIn(min = 40.dp)
                            else Modifier
                        ),
                    // Borderless like Lagrange's prompt sheet (see the
                    // sensitive branch): prompt text above is the label
                    // (also exposed via the semantics contentDescription
                    // above); focused border/container affordance matches
                    // the sensitive branch.
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = Color.Transparent,
                        errorBorderColor = MaterialTheme.colorScheme.error,
                        focusedContainerColor =
                            MaterialTheme.colorScheme.surfaceVariant,
                        unfocusedContainerColor =
                            MaterialTheme.colorScheme.surfaceVariant
                                .copy(alpha = 0.5f),
                        errorContainerColor =
                            MaterialTheme.colorScheme.surfaceVariant
                                .copy(alpha = 0.5f),
                        disabledContainerColor =
                            MaterialTheme.colorScheme.surfaceVariant
                                .copy(alpha = 0.5f)
                    ),
                    isError = isOverLimit || submittedByteLength == null,
                    // Multiline like Lagrange's prompt sheet: long text wraps
                    // and stays visible, and Enter inserts a newline instead
                    // of submitting (Submit button sends). Line breaks are
                    // optional — single-line prompts simply never press
                    // Enter. Newlines percent-encode to %0A on the wire via
                    // buildInputUrl, so servers that decode the query in
                    // full render them as paragraph breaks; the byte
                    // counter above counts that true wire size. Sensitive
                    // prompts above stay single-line (codes/passwords).
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Text,
                        imeAction = ImeAction.Default
                    ),
                    lineLimits = TextFieldLineLimits.MultiLine(
                        minHeightInLines = 1,
                        maxHeightInLines = 6
                    ),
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
    inputIsBlank: Boolean,
    submittedByteLength: Int?,
    isOverLimit: Boolean,
    textField: @Composable (compactField: Boolean) -> Unit
) {
    // In-content bottom sheet (Lagrange-style, incl. its iOS layout):
    // rendered inside the activity window instead of a separate
    // Dialog window, so IME insets lift it above the keyboard in
    // both orientations and there is no window-pan clipping in
    // landscape. The single ime-UNION-navigationBars bottom inset
    // (per-side max) is applied ONLY to the sheet Surface below —
    // never to the host Box or any inner container, so it cannot be
    // applied twice: keyboard hidden -> sheet sits the nav inset
    // above the bottom; keyboard shown -> the IME bottom (which spans
    // the nav-bar area) puts the sheet directly on the keyboard top.
    // The scrim is a sibling that fills the FULL window ignoring
    // insets, so the inset padding area beside/below the sheet is
    // dimmed like the rest of the window, never an undimmed band.
    // Layout mirrors Lagrange's prompt sheet: a header
    // row pinned at the sheet top (Cancel left, Submit right, tiny
    // tier counter centred between them), the server prompt text
    // below it, then the borderless field. Height tiers by the
    // measured above-keyboard height shrink paddings/type/field
    // height so everything fits without scrolling whenever the
    // space allows; below that, the prompt-text/field column scrolls
    // while the header row stays pinned. Back dismisses via
    // BackHandler (registered after the screen/address handlers,
    // so it wins while the sheet is up) and scrim tap dismisses ONLY
    // when the current input is blank (typed input is never silently
    // discarded either way; Cancel still works). With the IME up the
    // system consumes Back to hide the keyboard before this handler.
    BackHandler { if (inputIsBlank) onDismiss() }
    val sheetTitle = promptState.promptText.ifBlank {
        if (promptState.isSensitive) "Sensitive input required" else "Input required"
    }
    // Prompt-text scroll state keyed by the same prompt identity as the
    // secret-key remembers in InputPromptDialog, so a replacement prompt
    // in this slot never inherits the previous prompt's scroll offset.
    val promptScrollState = remember(
        promptState.promptId,
        promptState.isSensitive,
        promptState.originTabId,
        promptState.requestGeneration,
        promptState.targetUrl
    ) { ScrollState(0) }
    BoxWithConstraints(
        modifier = Modifier.fillMaxSize()
    ) {
        // Full-window scrim sibling: no inset padding, so it also dims
        // the area below/beside the sheet (incl. the Surface's inset pad).
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f)
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { if (inputIsBlank) onDismiss() }
        )
        // Height tiers are by above-inset available height; the matching
        // union bottom inset itself is applied once, on the Surface only.
        val density = LocalDensity.current
        val bottomInset = with(density) {
            maxOf(
                WindowInsets.ime.getBottom(density),
                WindowInsets.navigationBars.getBottom(density)
            ).toDp()
        }
        val availableHeight = maxHeight - bottomInset
        val tiny = availableHeight < 150.dp
        val compact = availableHeight < 260.dp
        val containerHorizontalPadding =
            when { tiny -> 12.dp; compact -> 16.dp; else -> 24.dp }
        val containerVerticalPadding =
            when { tiny -> 12.dp; compact -> 16.dp; else -> 24.dp }
        val sectionGap =
            when { tiny -> 6.dp; compact -> 10.dp; else -> 16.dp }
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(
                    WindowInsets.ime
                        .union(WindowInsets.navigationBars)
                        .only(WindowInsetsSides.Bottom)
                )
                .fillMaxWidth()
                .widthIn(max = 560.dp)
                .semantics { paneTitle = sheetTitle }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Main)
                            event.changes.forEach { it.consume() }
                        }
                    }
                },
            shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
            color = AlertDialogDefaults.containerColor,
            tonalElevation = AlertDialogDefaults.TonalElevation
        ) {
            Column(
                modifier = Modifier.padding(
                    horizontal = containerHorizontalPadding,
                    vertical = containerVerticalPadding
                )
            ) {
                // Header row (Lagrange: Cancel left, Send right).
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = if (tiny) Modifier.heightIn(min = 48.dp)
                        else Modifier
                    ) {
                        Text("Cancel")
                    }
                    if (tiny) {
                        // Counter centred in the header row in the tiny
                        // tier (the capped field below has no
                        // supporting-text slot).
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            SubmittedByteLengthText(
                                byteLength = submittedByteLength,
                                isOverLimit = isOverLimit,
                                style = MaterialTheme.typography.bodySmall,
                                singleLine = true
                            )
                        }
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                    TextButton(
                        onClick = onSubmit,
                        enabled = canSubmit,
                        modifier = if (tiny) Modifier.heightIn(min = 48.dp)
                        else Modifier
                    ) {
                        Text("Submit", fontWeight = FontWeight.SemiBold)
                    }
                }
                Spacer(modifier = Modifier.height(sectionGap))
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(promptScrollState)
                ) {
                    if (promptState.promptText.isNotBlank()) {
                        Text(
                            text = promptState.promptText,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(sectionGap))
                    }
                    // Inside the scrolling column so large system font
                    // scales (which grow the field past its tiny-tier
                    // minimum) scroll into view instead of clipping.
                    textField(tiny)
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
    style: TextStyle = TextStyle.Default,
    // Tiny-tier header slot: one ellipsized line so a large-font counter
    // can never blow up the header row height.
    singleLine: Boolean = false
) {
    val maxLines = if (singleLine) 1 else Int.MAX_VALUE
    val overflow = if (singleLine) TextOverflow.Ellipsis else TextOverflow.Clip
    if (byteLength == null) {
        Text(
            text = "Invalid URL",
            color = MaterialTheme.colorScheme.error,
            style = style,
            maxLines = maxLines,
            overflow = overflow
        )
    } else if (isOverLimit) {
        Text(
            text = "URL too long: $byteLength / ${GeminiUri.MAX_URI_BYTES} bytes",
            color = MaterialTheme.colorScheme.error,
            style = style,
            maxLines = maxLines,
            overflow = overflow
        )
    } else {
        Text(
            text = "${GeminiUri.MAX_URI_BYTES - byteLength} bytes remaining" +
                " · $byteLength / ${GeminiUri.MAX_URI_BYTES}",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = style,
            maxLines = maxLines,
            overflow = overflow
        )
    }
}
