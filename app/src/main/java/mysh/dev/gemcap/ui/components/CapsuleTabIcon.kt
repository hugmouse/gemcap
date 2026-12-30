package mysh.dev.gemcap.ui.components

import android.graphics.Paint
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

@Composable
internal fun CapsuleTabIcon(icon: String?, color: Color) {
    if (icon.isNullOrBlank()) return

    val glyph = remember(icon) { icon.takeIf { Paint().hasGlyph(it) } }
    Box(modifier = Modifier.padding(end = 6.dp)) {
        if (glyph != null) {
            Text(
                text = glyph,
                style = MaterialTheme.typography.labelLarge.copy(fontFamily = FontFamily.Default),
                color = color,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.clearAndSetSemantics { }
            )
        } else {
            Icon(
                imageVector = Icons.Outlined.Language,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}
