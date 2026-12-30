package mysh.dev.gemcap.ui.components.controlBarComponents

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.delete
import androidx.compose.foundation.text.input.selectAll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import mysh.dev.gemcap.domain.HistoryEntry

// Thanks to this lad the search is now scrollable!
// https://stackoverflow.com/a/69634146
// https://stackoverflow.com/users/916826/sergei-s

private object AddressBarDefaults {
    val Height = 40.dp
    val CornerRadius = 20.dp
    val BorderThickness = 1.dp
    const val GeminiSchemePrefix = "gemini://"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddressBar(
    url: String,
    onUrlChange: (String) -> Unit,
    onGo: (String) -> Unit,
    hasSecureConnection: Boolean,
    hasCertificateException: Boolean,
    onConnectionInfoClick: () -> Unit,
    suggestions: ImmutableList<HistoryEntry>,
    showSuggestions: Boolean,
    onSuggestionClick: (HistoryEntry) -> Unit,
    onSuggestionsDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    // External "edit address" requests (e.g. from the error page): each
    // increment requests focus and selects the current text for editing.
    focusRequest: Int = 0
) {
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val interactionSource = remember { MutableInteractionSource() }
    // rememberScrollState is saveable in this Compose version.
    val scrollState = rememberScrollState()
    // Explicit saver (same one rememberTextFieldState uses internally in 1.10.4)
    // so the draft survives activity recreation. ControlBar's
    // key(tabId, navigationGeneration) gives each tab/navigation its own
    // saveable slot, so an explicit navigation still resets the draft.
    val textFieldState = rememberSaveable(saver = TextFieldState.Saver) {
        TextFieldState(
            initialText = url,
            initialSelection = TextRange(url.length)
        )
    }
    // Deliberately NOT saveable: on rotation the focus system clears focus
    // during teardown before the saved-state snapshot, so a saveable focus
    // flag restores as false. Nothing may depend on its restored value;
    // draft survival below is keyed only on (url, lastSyncedUrl).
    var isFocused by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }

    // Last url adopted into the field. Saveable alongside the field text so
    // after recreation we can tell "url changed externally" apart from
    // "focus was lost during teardown" (see sync effect below).
    var lastSyncedUrl by rememberSaveable { mutableStateOf(url) }

    // A restored draft (text diverging from the last synced url) can only
    // come from typing while focused — the sync below is the only other
    // writer. Computed once, from restored saveables that focus teardown
    // cannot mutate, so it reliably detects "was editing" across rotation.
    val shouldRestoreFocus = remember {
        textFieldState.text.toString() != lastSyncedUrl
    }
    // Focus regained via the restore request below must not select-all:
    // keep the restored cursor (at the end, as typed).
    var suppressSelectAllOnRestore by remember { mutableStateOf(shouldRestoreFocus) }

    // Focus itself is not restored across activity recreation; re-request
    // it when a draft was being edited.
    LaunchedEffect(Unit) {
        if (shouldRestoreFocus) {
            withFrameNanos {}
            focusRequester.requestFocus()
        }
    }

    // External edit request: focus the field with the current text selected.
    // (The focus-gain effect below also selects all; doing it here too covers
    // the already-focused case, where no focus transition happens.)
    LaunchedEffect(focusRequest) {
        if (focusRequest == 0) return@LaunchedEffect
        withFrameNanos {}
        focusRequester.requestFocus()
        textFieldState.edit { selectAll() }
    }

    // Adopt a new url into the field only on a genuine external change
    // (url != lastSyncedUrl: navigation/redirect/tab change without a
    // generation bump). Focus transitions never trigger adoption by
    // themselves, so neither teardown focus-loss (which flips isFocused
    // in the dying composition, and restores it as false in the new one)
    // nor a genuine blur can clobber a draft whose url has not changed.
    // Consequence: blur now KEEPS a draft until the url actually changes
    // (or ControlBar's navigationGeneration key resets the slot).
    LaunchedEffect(url, isFocused) {
        if (url == lastSyncedUrl) return@LaunchedEffect
        // Url changed while the user is editing: defer adoption until
        // blur, so typing in progress is not clobbered mid-edit.
        if (isFocused) return@LaunchedEffect
        textFieldState.edit {
            replace(0, length, url)
            selection = TextRange(url.length)
        }
        lastSyncedUrl = url
    }

    // Select all on genuine focus gain (runs after internal focus
    // handling). The restore-driven regain after recreation is exempt
    // (flag above): there, keep the restored cursor position.
    LaunchedEffect(isFocused) {
        if (!isFocused) return@LaunchedEffect
        if (suppressSelectAllOnRestore) {
            suppressSelectAllOnRestore = false
        } else {
            textFieldState.edit { selectAll() }
        }
    }

    LaunchedEffect(textFieldState) {
        snapshotFlow { textFieldState.text.toString() }
            .drop(1)
            .distinctUntilChanged()
            .collectLatest { newText ->
                if (isFocused) {
                    onUrlChange(newText)
                }
            }
    }

    val shape = remember { RoundedCornerShape(AddressBarDefaults.CornerRadius) }
    val colors = OutlinedTextFieldDefaults.colors(
        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
        focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
        unfocusedBorderColor = Color.Transparent,
        focusedBorderColor = MaterialTheme.colorScheme.primary
    )

    val density = LocalDensity.current
    var barWidth by remember { mutableStateOf(0.dp) }

    // Unfocused display only: hide a leading "gemini://" (saves ~10 chars).
    // Purely presentational — TextFieldState, selection mapping via
    // OutputTransformation, navigation and copy all keep the full URL.
    // Stable instance so BasicTextField does not rebuild its transformed
    // state on every recomposition.
    val hideGeminiSchemeTransformation = remember {
        object : OutputTransformation {
            override fun TextFieldBuffer.transformOutput() {
                val prefix = AddressBarDefaults.GeminiSchemePrefix
                if (length > prefix.length &&
                    prefix.indices.all { charAt(it).equals(prefix[it], ignoreCase = true) }
                ) {
                    delete(0, prefix.length)
                }
            }
        }
    }

    Box(
        modifier = modifier.onGloballyPositioned { coordinates ->
            barWidth = with(density) { coordinates.size.width.toDp() }
        }
    ) {
        BasicTextField(
            state = textFieldState,
            modifier = Modifier
                .fillMaxWidth()
                .height(AddressBarDefaults.Height)
                .focusRequester(focusRequester)
                .onFocusChanged { focusState ->
                    isFocused = focusState.isFocused
                    if (!focusState.isFocused) {
                        onSuggestionsDismiss()
                    }
                },
            enabled = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(
                color = MaterialTheme.colorScheme.onSurface
            ),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            interactionSource = interactionSource,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Go
            ),
            onKeyboardAction = {
                keyboardController?.hide()
                focusManager.clearFocus()
                onSuggestionsDismiss()
                onGo(textFieldState.text.toString())
            },
            lineLimits = TextFieldLineLimits.SingleLine,
            scrollState = scrollState,
            outputTransformation = if (isFocused) null else hideGeminiSchemeTransformation,
            decorator = { innerTextField ->
                OutlinedTextFieldDefaults.DecorationBox(
                    value = textFieldState.text.toString(),
                    innerTextField = innerTextField,
                    enabled = true,
                    singleLine = true,
                    visualTransformation = VisualTransformation.None,
                    interactionSource = interactionSource,
                    isError = false,
                    leadingIcon = {
                        CertificateValidityIcon(
                            hasSecureConnection = hasSecureConnection,
                            hasCertificateException = hasCertificateException,
                            onConnectionInfoClick = onConnectionInfoClick
                        )
                    },
                    colors = colors,
                    contentPadding = PaddingValues(
                        start = 8.dp,
                        top = 0.dp,
                        end = 8.dp,
                        bottom = 0.dp
                    ),
                    container = {
                        OutlinedTextFieldDefaults.Container(
                            enabled = true,
                            isError = false,
                            interactionSource = interactionSource,
                            colors = colors,
                            shape = shape,
                            focusedBorderThickness = AddressBarDefaults.BorderThickness,
                            unfocusedBorderThickness = AddressBarDefaults.BorderThickness
                        )
                    }
                )
            }
        )

        if (showSuggestions && suggestions.isNotEmpty()) {
            AddressBarSuggestions(
                suggestions = suggestions,
                onSuggestionClick = { entry ->
                    onSuggestionClick(entry)
                    focusManager.clearFocus()
                    onSuggestionsDismiss()
                },
                onDismiss = onSuggestionsDismiss,
                modifier = Modifier.width(barWidth)
            )
        }
    }
}

@Composable
private fun CertificateValidityIcon(
    hasSecureConnection: Boolean,
    hasCertificateException: Boolean,
    onConnectionInfoClick: () -> Unit,
) {
    // The two booleans encode currentServerCertInfo?.isTrusted:
    // true/false = trusted cert, false/true = cert present but excepted,
    // false/false = no certificate info at all (local about: pages, loading
    // and error pages). Only the excepted state is "insecure"; the
    // no-info state stays neutral and must not announce an insecure
    // connection.
    IconButton(
        onClick = onConnectionInfoClick,
        enabled = hasSecureConnection || hasCertificateException
    ) {
        Icon(
            imageVector = when {
                hasSecureConnection -> Icons.Default.Lock
                hasCertificateException -> Icons.Default.LockOpen
                else -> Icons.Default.Info
            },
            contentDescription = when {
                hasSecureConnection -> "Secure connection"
                hasCertificateException -> "Insecure connection"
                else -> "No certificate information"
            },
            tint = when {
                hasSecureConnection -> MaterialTheme.colorScheme.primary
                hasCertificateException -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
            }
        )
    }
}
