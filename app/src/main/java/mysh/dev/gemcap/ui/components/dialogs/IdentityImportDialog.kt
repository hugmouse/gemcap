package mysh.dev.gemcap.ui.components.dialogs

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import mysh.dev.gemcap.R
import mysh.dev.gemcap.data.ImportResult
import mysh.dev.gemcap.domain.ClientCertificate
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val MAX_PEM_FILE_BYTES = 1024 * 1024L // 1 MB

private class PemFileTooLargeException : Exception()

private sealed class IdentityImportDialogState {
    object SelectingFile : IdentityImportDialogState()
    object Parsing : IdentityImportDialogState()
    data class RequiresPassphrase(val pemData: String) : IdentityImportDialogState()
    data class Preview(val parsed: ParsedIdentity) : IdentityImportDialogState()
    data class Conflict(
        val existing: ClientCertificate,
        val parsed: ParsedIdentity
    ) : IdentityImportDialogState()

    object Importing : IdentityImportDialogState()
    data class Error(val message: String) : IdentityImportDialogState()
    object Success : IdentityImportDialogState()
}

private data class ParsedIdentity(
    val pemData: String,
    val passphrase: String?,
    val certificate: X509Certificate,
    val fingerprint: String,
    val commonName: String,
    val email: String?,
    val organization: String?
)

@Throws(PemFileTooLargeException::class)
private fun readPemDataWithLimit(context: Context, uri: Uri): String? {
    return context.contentResolver.openInputStream(uri)?.use { stream ->
        BufferedInputStream(stream).use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            var totalBytes = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) {
                    break
                }
                totalBytes += read
                if (totalBytes > MAX_PEM_FILE_BYTES) {
                    throw PemFileTooLargeException()
                }
                output.write(buffer, 0, read)
            }
            output.toByteArray().toString(Charsets.UTF_8)
        }
    }
}

// Best-effort persistable read permission so a saveable-selected URI can
// be re-read after process death, not just rotation. Providers that do
// not offer a persistable grant throw SecurityException here; the plain
// transient grant from the picker result still covers rotation.
private fun takePersistableReadPermissionQuietly(context: Context, uri: Uri) {
    try {
        context.contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
    } catch (_: SecurityException) {
    }
}

private fun releasePersistableReadPermissionQuietly(context: Context, uri: Uri) {
    try {
        context.contentResolver.releasePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
    } catch (_: SecurityException) {
    }
}

private fun mapParsedIdentity(
    pemData: String,
    passphrase: String?,
    result: ImportResult.Success
): ParsedIdentity {
    val subject = result.certificate.subjectX500Principal.name
    return ParsedIdentity(
        pemData = pemData,
        passphrase = passphrase,
        certificate = result.certificate,
        fingerprint = result.fingerprint,
        commonName = Regex("CN=([^,]+)").find(subject)?.groupValues?.get(1) ?: subject,
        email = Regex("EMAILADDRESS=([^,]+)").find(subject)?.groupValues?.get(1),
        organization = Regex("O=([^,]+)").find(subject)?.groupValues?.get(1)
    )
}

private fun resolveParseResultState(
    pemData: String,
    passphrase: String?,
    result: ImportResult,
    onCheckDuplicate: (fingerprint: String) -> ClientCertificate?
): IdentityImportDialogState {
    return when (result) {
        is ImportResult.NeedsPassphrase -> IdentityImportDialogState.RequiresPassphrase(pemData)
        is ImportResult.Error -> IdentityImportDialogState.Error(result.message)
        is ImportResult.Success -> {
            val parsedIdentity = mapParsedIdentity(pemData, passphrase, result)
            val duplicate = onCheckDuplicate(result.fingerprint)
            if (duplicate != null) {
                IdentityImportDialogState.Conflict(
                    existing = duplicate,
                    parsed = parsedIdentity
                )
            } else {
                IdentityImportDialogState.Preview(parsedIdentity)
            }
        }
    }
}

/**
 * Dialog for importing a client identity from a PEM file.
 *
 * Flow:
 * 1) User picks file.
 * 2) PEM is parsed (and passphrase requested if required).
 * 3) Duplicate fingerprint check runs.
 * 4) User confirms import (or replace on conflict).
 */
@Composable
fun IdentityImportDialog(
    onDismiss: () -> Unit,
    onParseIdentity: (pemData: String, passphrase: String?, onResult: (ImportResult) -> Unit) -> Unit,
    onImportIdentity: (
        pemData: String,
        passphrase: String?,
        onResult: (success: Boolean, errorMessage: String?) -> Unit
    ) -> Unit,
    onCheckDuplicate: (fingerprint: String) -> ClientCertificate?,
    onReplaceIdentity: (
        existingAlias: String,
        newPemData: String,
        passphrase: String?,
        onResult: (success: Boolean, errorMessage: String?) -> Unit
    ) -> Unit,
    modifier: Modifier = Modifier
) {
    var state by remember {
        mutableStateOf<IdentityImportDialogState>(IdentityImportDialogState.SelectingFile)
    }
    // Only the selected source URI string is saveable — never the parsed
    // PEM/key material (up to 1 MB, and a private key). The PEM is
    // re-derived from this URI by the effect below, in plain state.
    var selectedUriString by rememberSaveable { mutableStateOf<String?>(null) }
    // Saveable import sub-stage ("select"/"preview"/"importing"/"success"),
    // alongside the URI. Without it, rotation after a successful import
    // re-derives Conflict for the just-imported fingerprint, and rotation
    // mid-import resurrects Preview while the first import is in flight.
    // Conflict itself remains derived from the re-parse when appropriate.
    var importStage by rememberSaveable { mutableStateOf("select") }

    val context = LocalContext.current
    val resources = LocalResources.current
    val fileTooLargeError = stringResource(R.string.identity_import_error_file_too_large)
    val emptyFileError = stringResource(R.string.identity_import_error_file_read, "empty file")
    val fileReadError =
        resources.getString(R.string.identity_import_error_file_read_generic)
    val permissionDeniedError =
        resources.getString(R.string.identity_import_error_permission_denied)

    // Drops the saved URI (and its persistable grant). Used on every
    // dismiss path and on Try Again, so a stale URI can never resurrect
    // an old file when the dialog is reopened.
    val clearSelectedUri: () -> Unit = {
        selectedUriString?.let { uriString ->
            releasePersistableReadPermissionQuietly(context, Uri.parse(uriString))
        }
        selectedUriString = null
        importStage = "select"
    }
    val dismissAndClear: () -> Unit = {
        clearSelectedUri()
        state = IdentityImportDialogState.SelectingFile
        onDismiss()
    }
    // Single funnel for child-dialog state changes so the saveable stage
    // tracks Importing/Success (and resets on Error) without each child
    // knowing about it: import clicks set Importing before invoking the
    // import/replace action, success callbacks land here as Success.
    val handleStateChange: (IdentityImportDialogState) -> Unit = { nextState ->
        when (nextState) {
            IdentityImportDialogState.Importing -> importStage = "importing"
            IdentityImportDialogState.Success -> importStage = "success"
            is IdentityImportDialogState.Preview -> importStage = "preview"
            is IdentityImportDialogState.Error -> importStage = "select"
            else -> Unit
        }
        state = nextState
    }

    // (Re-)derive the parsed content from the selected URI. Keyed only on
    // the URI string: runs when the picker returns a file, and once more
    // after recreation (rotation/process death) with the restored URI —
    // re-reading and re-parsing instead of staying blank at SelectingFile.
    // The size query + file read run on Dispatchers.IO; this effect (and
    // the parse callback, which the caller posts to Main) applies results
    // back on Main. A passphrase-protected file re-derives to
    // RequiresPassphrase (the passphrase itself is never saved).
    LaunchedEffect(selectedUriString) {
        val uriString = selectedUriString ?: return@LaunchedEffect
        val uri = Uri.parse(uriString)
        state = IdentityImportDialogState.Parsing
        try {
            val pemData = withContext(Dispatchers.IO) {
                val fileSize = context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                            cursor.getLong(sizeIndex)
                        } else {
                            null
                        }
                    } else {
                        null
                    }
                }
                if (fileSize != null && fileSize > MAX_PEM_FILE_BYTES) {
                    throw PemFileTooLargeException()
                }
                readPemDataWithLimit(context, uri)
            }
            if (pemData.isNullOrBlank()) {
                state = IdentityImportDialogState.Error(emptyFileError)
            } else {
                onParseIdentity(pemData, null) { result ->
                    state = when {
                        // Rotation after our own import succeeded: the
                        // fingerprint now exists because WE imported it, so
                        // go straight to Success without deriving Conflict.
                        importStage == "success" -> IdentityImportDialogState.Success
                        // Rotation mid-import: if the in-flight import has
                        // landed (same existence check the conflict path
                        // uses), recover to Success; otherwise back to
                        // Preview so the user taps Import again (the import
                        // action re-checks duplicates itself).
                        importStage == "importing" && result is ImportResult.Success -> {
                            if (onCheckDuplicate(result.fingerprint) != null) {
                                importStage = "success"
                                IdentityImportDialogState.Success
                            } else {
                                importStage = "preview"
                                IdentityImportDialogState.Preview(
                                    mapParsedIdentity(pemData, null, result)
                                )
                            }
                        }
                        else -> {
                            val resolved = resolveParseResultState(
                                pemData = pemData,
                                passphrase = null,
                                result = result,
                                onCheckDuplicate = onCheckDuplicate
                            )
                            if (resolved is IdentityImportDialogState.Preview) {
                                importStage = "preview"
                            }
                            resolved
                        }
                    }
                }
            }
        } catch (_: PemFileTooLargeException) {
            state = IdentityImportDialogState.Error(fileTooLargeError)
        } catch (_: IOException) {
            state = IdentityImportDialogState.Error(fileReadError)
        } catch (_: SecurityException) {
            state = IdentityImportDialogState.Error(permissionDeniedError)
        }
    }

    when (val dialogState = state) {
        IdentityImportDialogState.SelectingFile -> {
            // With a URI already selected (picker just returned, or state
            // restored after recreation) the effect above is (re-)parsing:
            // show Parsing, not the picker button, for that frame.
            if (selectedUriString == null) {
                SelectingFilePicker(
                    onDismiss = dismissAndClear,
                    onUriSelected = { uri ->
                        takePersistableReadPermissionQuietly(context, uri)
                        importStage = "select"
                        selectedUriString = uri.toString()
                    }
                )
            } else {
                ParsingIndicator(modifier = modifier, onDismiss = dismissAndClear)
            }
        }

        IdentityImportDialogState.Parsing -> {
            ParsingIndicator(modifier = modifier, onDismiss = dismissAndClear)
        }

        is IdentityImportDialogState.RequiresPassphrase -> {
            RequiresPassphraseHandler(
                state = dialogState,
                onDismiss = dismissAndClear,
                onParseIdentity = onParseIdentity,
                onCheckDuplicate = onCheckDuplicate,
                onStateChange = handleStateChange
            )
        }

        is IdentityImportDialogState.Preview -> {
            PreviewDialog(
                modifier = modifier,
                parsed = dialogState.parsed,
                onDismiss = dismissAndClear,
                onImportIdentity = onImportIdentity,
                onStateChange = handleStateChange
            )
        }

        is IdentityImportDialogState.Conflict -> {
            ConflictDialog(
                state = dialogState,
                onDismiss = dismissAndClear,
                onReplaceIdentity = onReplaceIdentity,
                onStateChange = handleStateChange
            )
        }

        IdentityImportDialogState.Importing -> {
            ImportingDialog(modifier = modifier)
        }

        is IdentityImportDialogState.Error -> {
            ErrorDialog(
                modifier = modifier,
                message = dialogState.message,
                onDismiss = dismissAndClear,
                onTryAgain = {
                    clearSelectedUri()
                    state = IdentityImportDialogState.SelectingFile
                }
            )
        }

        IdentityImportDialogState.Success -> {
            SuccessDialog(modifier = modifier, onDismiss = dismissAndClear)
        }
    }
}

@Composable
private fun SelectingFilePicker(
    onDismiss: () -> Unit,
    onUriSelected: (Uri) -> Unit
) {
    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) {
            onDismiss()
            return@rememberLauncherForActivityResult
        }
        // Hand the URI up to the saveable selectedUriString in the caller;
        // reading/parsing happens in the caller's URI-keyed effect.
        onUriSelected(uri)
    }

    // The picker is launched ONLY from this button's click (explicit user
    // action) — never from an effect, so recreation/rotation can never
    // relaunch it unprompted. A picker result that is mid-flight during
    // recreation is still delivered by the activity-result registry to
    // this launcher, and lands in the caller's saveable URI state.
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(text = stringResource(R.string.identity_management_import))
        },
        text = { Text("Choose a PEM identity file to import.") },
        confirmButton = {
            Button(
                onClick = {
                    filePickerLauncher.launch(
                        arrayOf("text/plain", "application/x-pem-file", "*/*")
                    )
                }
            ) {
                Text("Choose file")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel_button))
            }
        }
    )
}

@Composable
private fun ParsingIndicator(
    modifier: Modifier = Modifier,
    onDismiss: () -> Unit
) {
    AlertDialog(
        modifier = modifier,
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.identity_management_import)) },
        text = { CircularProgressIndicator() },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel_button))
            }
        }
    )
}

@Composable
private fun RequiresPassphraseHandler(
    state: IdentityImportDialogState.RequiresPassphrase,
    onDismiss: () -> Unit,
    onParseIdentity: (pemData: String, passphrase: String?, onResult: (ImportResult) -> Unit) -> Unit,
    onCheckDuplicate: (fingerprint: String) -> ClientCertificate?,
    onStateChange: (IdentityImportDialogState) -> Unit
) {
    PassphraseDialog(
        onDismiss = onDismiss,
        onSubmit = { passphrase ->
            onStateChange(IdentityImportDialogState.Parsing)
            onParseIdentity(state.pemData, passphrase) { result ->
                onStateChange(
                    resolveParseResultState(
                        pemData = state.pemData,
                        passphrase = passphrase,
                        result = result,
                        onCheckDuplicate = onCheckDuplicate
                    )
                )
            }
        }
    )
}

@Composable
private fun PreviewDialog(
    modifier: Modifier = Modifier,
    parsed: ParsedIdentity,
    onDismiss: () -> Unit,
    onImportIdentity: (
        pemData: String,
        passphrase: String?,
        onResult: (success: Boolean, errorMessage: String?) -> Unit
    ) -> Unit,
    onStateChange: (IdentityImportDialogState) -> Unit
) {
    val invalidPemFallback = stringResource(R.string.identity_import_error_invalid_pem, "")
    AlertDialog(
        modifier = modifier,
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.identity_management_import)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = stringResource(R.string.identity_import_review_details),
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(12.dp))
                IdentityDetailRow(
                    stringResource(R.string.identity_import_common_name_label),
                    parsed.commonName
                )
                parsed.email?.let {
                    IdentityDetailRow(
                        stringResource(R.string.identity_import_email_label),
                        it
                    )
                }
                parsed.organization?.let {
                    IdentityDetailRow(
                        stringResource(R.string.identity_import_organization_label),
                        it
                    )
                }
                IdentityDetailRow(
                    stringResource(R.string.identity_import_valid_until_label),
                    SimpleDateFormat("MMM dd, yyyy", Locale.getDefault())
                        .format(Date(parsed.certificate.notAfter.time))
                )
                IdentityDetailRow(
                    stringResource(R.string.identity_import_fingerprint_label),
                    parsed.fingerprint.take(23) + "..."
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onStateChange(IdentityImportDialogState.Importing)
                    onImportIdentity(parsed.pemData, parsed.passphrase) { success, error ->
                        onStateChange(
                            if (success) {
                                IdentityImportDialogState.Success
                            } else {
                                IdentityImportDialogState.Error(
                                    error ?: invalidPemFallback
                                )
                            }
                        )
                    }
                }
            ) {
                Text(stringResource(R.string.identity_import_button_import))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel_button))
            }
        }
    )
}

@Composable
private fun ConflictDialog(
    state: IdentityImportDialogState.Conflict,
    onDismiss: () -> Unit,
    onReplaceIdentity: (
        existingAlias: String,
        newPemData: String,
        passphrase: String?,
        onResult: (success: Boolean, errorMessage: String?) -> Unit
    ) -> Unit,
    onStateChange: (IdentityImportDialogState) -> Unit
) {
    val invalidPemFallback = stringResource(R.string.identity_import_error_invalid_pem, "")
    IdentityImportConflictDialog(
        existingCertificate = state.existing,
        importedCommonName = state.parsed.commonName,
        fingerprint = state.parsed.fingerprint,
        onSkip = onDismiss,
        onReplace = {
            onStateChange(IdentityImportDialogState.Importing)
            onReplaceIdentity(
                state.existing.alias,
                state.parsed.pemData,
                state.parsed.passphrase
            ) { success, error ->
                onStateChange(
                    if (success) {
                        IdentityImportDialogState.Success
                    } else {
                        IdentityImportDialogState.Error(
                            error ?: invalidPemFallback
                        )
                    }
                )
            }
        }
    )
}

@Composable
private fun ImportingDialog(modifier: Modifier = Modifier) {
    AlertDialog(
        modifier = modifier,
        onDismissRequest = {},
        title = { Text(stringResource(R.string.identity_importing)) },
        text = { CircularProgressIndicator() },
        confirmButton = {},
        dismissButton = {}
    )
}

@Composable
private fun ErrorDialog(
    modifier: Modifier = Modifier,
    message: String,
    onDismiss: () -> Unit,
    onTryAgain: () -> Unit
) {
    AlertDialog(
        modifier = modifier,
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.identity_import_error_title)) },
        text = { Text(message) },
        confirmButton = {
            Button(onClick = onTryAgain) {
                Text(stringResource(R.string.identity_import_try_again))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel_button))
            }
        }
    )
}

@Composable
private fun SuccessDialog(
    modifier: Modifier = Modifier,
    onDismiss: () -> Unit
) {
    AlertDialog(
        modifier = modifier,
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.identity_import_success_title)) },
        text = { Text(stringResource(R.string.identity_import_success)) },
        confirmButton = {
            Button(onClick = onDismiss) {
                Text(stringResource(R.string.identity_import_done))
            }
        },
        dismissButton = {}
    )
}

@Composable
private fun IdentityDetailRow(label: String, value: String) {
    Column(modifier = Modifier.padding(vertical = 2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(text = value, style = MaterialTheme.typography.bodyMedium)
    }
}
