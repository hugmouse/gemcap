package mysh.dev.gemcap.ui.components.controlBarComponents

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun TabCounterButton(
    tabCount: Int,
    onClick: () -> Unit
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(48.dp)
            // Merged so TalkBack announces this label for the button as a
            // whole instead of only the bare count text inside it.
            .semantics(mergeDescendants = true) {
                contentDescription = if (tabCount == 1) "1 tab, switch to tab"
                else "$tabCount tabs, switch to tab"
            }
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                // Grow with font scale instead of a fixed 24dp box that
                // clips the count; the border is drawn on the growing box.
                .sizeIn(minWidth = 24.dp, minHeight = 24.dp)
                .border(2.dp, MaterialTheme.colorScheme.onSurface, RoundedCornerShape(4.dp))
                .padding(horizontal = 4.dp)
        ) {
            Text(
                text = tabCount.toString(),
                style = TextStyle(fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface)
            )
        }
    }
}
