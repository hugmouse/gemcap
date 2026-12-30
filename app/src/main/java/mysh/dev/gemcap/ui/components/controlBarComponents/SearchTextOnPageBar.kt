package mysh.dev.gemcap.ui.components.controlBarComponents

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun SearchTextOnPageBar(
    modifier: Modifier = Modifier,
    query: String,
    onSearch: (String) -> Unit,
    onClose: () -> Unit,
    resultCount: Int = 0,
    currentIndex: Int = -1,
    onPrevious: () -> Unit = {},
    onNext: () -> Unit = {},
) {
    val focusRequester = remember { FocusRequester() }

    // Saveable holder so the query text and caret/selection survive
    // rotation (the String overload of BasicTextField resets selection on
    // recreation). The parent still owns the query via onSearch; typing
    // updates this holder and forwards the text, and genuine external
    // changes to `query` are adopted below with the selection clamped.
    // After a restore, `query` (held by the ViewModel) matches the
    // restored text, so the adoption effect is a no-op and the restored
    // selection stands.
    var textFieldValue by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(
            TextFieldValue(text = query, selection = TextRange(query.length))
        )
    }

    LaunchedEffect(query) {
        if (query != textFieldValue.text) {
            val selection = textFieldValue.selection
            textFieldValue = textFieldValue.copy(
                text = query,
                selection = TextRange(
                    start = selection.start.coerceIn(0, query.length),
                    end = selection.end.coerceIn(0, query.length)
                )
            )
        }
    }

    // Autofocus once per composition (unchanged); no refocus-on-restore
    // loop is tied to the saveable holder.
    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close Search")
        }
        BasicTextField(
            value = textFieldValue,
            onValueChange = { newValue ->
                textFieldValue = newValue
                onSearch(newValue.text)
            },
            singleLine = true,
            textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 16.sp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSearch(textFieldValue.text) }),
            modifier = Modifier
                .weight(1f)
                .focusRequester(focusRequester)
                .semantics { contentDescription = "Find in page" }
        )
        if (textFieldValue.text.isNotBlank()) {
            // Non-blank query with no matches shows 0/0 instead of blank
            // space; blank query (freshly opened bar) shows nothing.
            val positionLabel = if (resultCount > 0) {
                "${(currentIndex + 1).coerceIn(1, resultCount)}/$resultCount"
            } else {
                "0/0"
            }
            Text(
                text = positionLabel,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(horizontal = 8.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
        IconButton(
            onClick = onPrevious,
            enabled = resultCount > 0,
            modifier = Modifier.size(48.dp)
        ) {
            Icon(
                Icons.Default.KeyboardArrowUp,
                contentDescription = "Previous result",
                tint = if (resultCount > 0) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
            )
        }
        IconButton(
            onClick = onNext,
            enabled = resultCount > 0,
            modifier = Modifier.size(48.dp)
        ) {
            Icon(
                Icons.Default.KeyboardArrowDown,
                contentDescription = "Next result",
                tint = if (resultCount > 0) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
            )
        }
    }
}
