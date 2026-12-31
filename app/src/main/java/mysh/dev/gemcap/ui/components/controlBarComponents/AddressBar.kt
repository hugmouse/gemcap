package mysh.dev.gemcap.ui.components.controlBarComponents

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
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
import androidx.compose.material.icons.filled.Close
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
    // Chrome omnibox: 40dp pill; 48dp touch via lock/clear overlays.
    val VisualHeight = 40.dp
    val CornerRadius = 20.dp
    val BorderThickness = 1.dp
    // M3 search-bar spec: focused border is 2dp in primary.
    val FocusedBorderThickness = 2.dp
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
    focusRequest: Int = 0,
    // Trailing with a default so existing callers compile unchanged.
    // Invoked from the field's onFocusChanged handler below; ControlBar
    // uses it to hide the compact-mode nav buttons while editing so
    // the field gets their width.
    onFocusChanged: (Boolean) -> Unit = {}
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
    // flag would restore as false whether or not the field was genuinely
    // being edited at save time -- the two cases are indistinguishable after
    // recreation. Nothing may depend on its restored value (the live value
    // in this composition drives the BackHandler below); draft survival is
    // keyed only on (url, lastSyncedUrl).
    var isFocused by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }

    // Last url adopted into the field. Saveable alongside the field text so
    // after recreation we can tell "url changed externally" apart from
    // "focus was lost during teardown" (see sync effect below).
    var lastSyncedUrl by rememberSaveable { mutableStateOf(url) }

    // No auto-refocus on recreation: a restored draft diverging from
    // lastSyncedUrl may be a blur-kept draft (user had already left the
    // field before rotation), not a live edit, and teardown focus-clearing
    // (see isFocused above) makes the two indistinguishable. Prefer no
    // spontaneous keyboard/focus steal: the draft text and selection are
    // restored by TextFieldState.Saver, and the user taps to resume editing.

    // One-shot consumption of external edit requests. The counter lives in
    // BrowserScaffold (saveable) and is passed through ControlBar's
    // key(tabId, navigationGeneration), so this field remounts on every
    // navigation/tab switch with whatever stale value the counter holds.
    // lastHandled initializes to the first value this slot ever sees (or
    // the restored value after recreation), so initial composition with a
    // stale non-zero counter does NOT fire; only a later increment --
    // including while already focused -- fires exactly once, then is
    // recorded handled before any remount can replay it.
    var lastHandledFocusRequest by rememberSaveable {
        mutableIntStateOf(focusRequest)
    }

    // External edit request: focus the field with the current text selected.
    // (The focus-gain effect below also selects all; doing it here too covers
    // the already-focused case, where no focus transition happens.)
    LaunchedEffect(focusRequest) {
        if (focusRequest == lastHandledFocusRequest) return@LaunchedEffect
        lastHandledFocusRequest = focusRequest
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

    // Select all on genuine focus gain (runs after internal focus handling).
    LaunchedEffect(isFocused) {
        if (!isFocused) return@LaunchedEffect
        textFieldState.edit { selectAll() }
    }

    // Back while editing cancels the edit instead of navigating history.
    // A visible IME consumes the first Back itself (hiding the keyboard,
    // field still focused); this fires on the next Back with the IME hidden:
    // clear focus, restore the displayed URL text, dismiss suggestions.
    // Precedence: registered here, after BrowserScreen's history/search
    // BackHandler in composition order, so it wins while focused; surfaces
    // composed later (tab switcher, panel screens, dialogs/popups, which
    // dispatch Back to their own window first) still close ahead of it.
    // While in-page search is active this field is not composed at all, so
    // search-back behavior is untouched.
    BackHandler(enabled = isFocused) {
        // Clear focus first: blur dismisses suggestions, and the restore
        // below then happens while unfocused so the text snapshot flow does
        // not forward the restored URL as a fresh edit. The sync effect
        // above converges on the same text on blur; setting lastSyncedUrl
        // keeps the restored text as the kept draft.
        focusManager.clearFocus()
        keyboardController?.hide()
        textFieldState.edit {
            replace(0, length, url)
            selection = TextRange(url.length)
        }
        lastSyncedUrl = url
        onSuggestionsDismiss()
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
                .align(Alignment.Center)
                .fillMaxWidth()
                // 40dp baseline (min: grows with font scale); overlays below drive 48dp touch height.
                .heightIn(min = AddressBarDefaults.VisualHeight)
                .focusRequester(focusRequester)
                .onFocusChanged { focusState ->
                    isFocused = focusState.isFocused
                    onFocusChanged(focusState.isFocused)
                    if (!focusState.isFocused) {
                        onSuggestionsDismiss()
                    }
                }
                .semantics { contentDescription = "Address" },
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
                    // Padding reserves the overlay buttons' 48dp areas.
                    colors = colors,
                    contentPadding = PaddingValues(
                        start = 56.dp,
                        top = 0.dp,
                        end = if (isFocused && textFieldState.text.isNotEmpty()) 56.dp else 8.dp,
                        bottom = 0.dp
                    ),
                    container = {
                        // Pill surface; Container measures to zero when wrapped here, draw directly.
                        val isFocused by interactionSource.collectIsFocusedAsState()
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    shape = shape
                                )
                                .border(
                                    width = if (isFocused) {
                                        AddressBarDefaults.FocusedBorderThickness
                                    } else {
                                        AddressBarDefaults.BorderThickness
                                    },
                                    color = if (isFocused) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        Color.Transparent
                                    },
                                    shape = shape
                                )
                        )
                    }
                )
            }
        )

        // 48dp touch overlays: lock leading, clear trailing while editing.
        CertificateValidityIcon(
            hasSecureConnection = hasSecureConnection,
            hasCertificateException = hasCertificateException,
            onConnectionInfoClick = onConnectionInfoClick,
            modifier = Modifier.align(Alignment.CenterStart)
        )
        if (isFocused && textFieldState.text.isNotEmpty()) {
            IconButton(
                onClick = {
                    textFieldState.edit {
                        replace(0, length, "")
                        selection = TextRange(0)
                    }
                    focusRequester.requestFocus()
                },
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Clear address",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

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
    modifier: Modifier = Modifier,
) {
    // The two booleans encode currentServerCertInfo?.isTrusted:
    // true/false = trusted cert, false/true = cert present but excepted,
    // false/false = no certificate info at all (local about: pages, loading
    // and error pages). Only the excepted state is "insecure"; the
    // no-info state stays neutral and must not announce an insecure
    // connection.
    IconButton(
        onClick = onConnectionInfoClick,
        enabled = hasSecureConnection || hasCertificateException,
        modifier = modifier.size(48.dp)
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
                // Full-strength (was alpha 0.5, ~2.3:1); the distinct
                // contentDescription above carries the state.
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
    }
}
