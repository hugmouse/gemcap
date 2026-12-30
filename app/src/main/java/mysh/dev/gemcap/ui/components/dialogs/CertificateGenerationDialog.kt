package mysh.dev.gemcap.ui.components.dialogs

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import mysh.dev.gemcap.network.IdentityParams

/**
 * Lagrange-style identity generation dialog.
 * Only Common Name is required; all other fields are optional.
 */
@Composable
fun IdentityGenerationDialog(
    onGenerate: (IdentityParams) -> Unit,
    onCancel: () -> Unit,
    isGenerating: Boolean = false
) {
    // Saveable so rotation preserves everything typed/selected here.
    // None of these fields are secrets, so the saved-state Bundle is safe.
    var commonName by rememberSaveable { mutableStateOf("") }
    var showAdvanced by rememberSaveable { mutableStateOf(false) }

    // Advanced fields
    var email by rememberSaveable { mutableStateOf("") }
    var organization by rememberSaveable { mutableStateOf("") }
    var country by rememberSaveable { mutableStateOf("") }
    var validityYears by rememberSaveable { mutableStateOf(1f) }

    val isValid = commonName.isNotBlank()

    AlertDialog(
        onDismissRequest = { if (!isGenerating) onCancel() },
        title = {
            Text("New Identity")
        },
        text = {
            Column(
                // Cap content height so the dialog card stays on-screen in
                // landscape (measured clipped at the bottom edge there).
                modifier = Modifier
                    .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.75).dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = "Create a new identity for Gemini authentication.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(16.dp))

                OutlinedTextField(
                    value = commonName,
                    // RFC 5280 ub-common-name is 64 characters.
                    onValueChange = { commonName = it.take(64) },
                    label = { Text("Common Name *") },
                    placeholder = { Text("e.g., My Identity") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(16.dp))

                // Advanced settings toggle
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable { showAdvanced = !showAdvanced }
                        .semantics {
                            stateDescription =
                                if (showAdvanced) "Expanded" else "Collapsed"
                        }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (showAdvanced) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Advanced Settings",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                AnimatedVisibility(visible = showAdvanced) {
                    Column {
                        Spacer(modifier = Modifier.height(8.dp))

                        OutlinedTextField(
                            value = email,
                            onValueChange = { email = it },
                            label = { Text("Email (optional)") },
                            placeholder = { Text("user@example.com") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(8.dp))

                        OutlinedTextField(
                            value = organization,
                            onValueChange = { organization = it },
                            label = { Text("Organization (optional)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(8.dp))

                        OutlinedTextField(
                            value = country,
                            onValueChange = { country = it.take(2).uppercase() },
                            label = { Text("Country Code (optional)") },
                            placeholder = { Text("US") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(16.dp))

                        Text(
                            text = "Validity: ${validityYears.toInt()} year${if (validityYears.toInt() != 1) "s" else ""}",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Slider(
                            value = validityYears,
                            onValueChange = { validityYears = it },
                            valueRange = 1f..10f,
                            steps = 8,
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics {
                                    contentDescription = "Validity period"
                                    val years = validityYears.toInt()
                                    stateDescription =
                                        if (years == 1) "1 year" else "$years years"
                                }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "You can assign this identity to domains later using \"Use on\".",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onGenerate(
                        IdentityParams(
                            commonName = commonName.trim(),
                            email = email.trim().takeIf { it.isNotEmpty() },
                            organization = organization.trim().takeIf { it.isNotEmpty() },
                            country = country.trim().takeIf { it.isNotEmpty() },
                            validityYears = validityYears.toInt()
                        )
                    )
                },
                enabled = isValid && !isGenerating
            ) {
                Text(if (isGenerating) "Generating..." else "Create")
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel, enabled = !isGenerating) {
                Text("Cancel")
            }
        }
    )
}

