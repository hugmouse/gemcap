package mysh.dev.gemcap.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import mysh.dev.gemcap.domain.ServerCertificateInterstitial
import mysh.dev.gemcap.domain.ServerCertificateProblem
import java.text.DateFormat
import java.util.Date

/**
 * Native security interstitial patterned after Chromium's mobile warning page:
 * https://chromium.googlesource.com/chromium/src/+/main/components/security_interstitials/
 * On a phone the safe action and disclosure controls stay at the bottom,
 * while the main text and advanced details use the scrollable content area.
 */
@Composable
fun CertificateWarningPage(
    interstitial: ServerCertificateInterstitial,
    onProceed: () -> Unit,
    onLeave: () -> Unit
) {
    val warning = interstitial.warning
    var advanced by remember(interstitial) { mutableStateOf(false) }
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.4f
    val background = if (dark) Color(0xFF202124) else Color.White
    val bodyColor = if (dark) Color(0xFFBDC1C6) else Color(0xFF5F6368)
    val headingColor = if (dark) Color(0xFFE8EAED) else Color(0xFF202124)
    val linkColor = if (dark) Color(0xFF8AB4F8) else Color(0xFF1A73E8)
    val buttonText = if (dark) Color(0xFF202124) else Color.White
    val dangerColor = if (dark) Color(0xFFF28B82) else Color(0xFFD93025)
    val dateFormat = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    val messages = warning.problems.map {
        when (it) {
            ServerCertificateProblem.DOMAIN_MISMATCH -> "The server certificate belongs to a different address."
            ServerCertificateProblem.EXPIRED -> "Server certificate expired on ${dateFormat.format(Date(warning.validUntil))}."
            ServerCertificateProblem.NOT_YET_VALID -> "Server certificate is not yet valid (valid from ${dateFormat.format(Date(warning.validFrom))})."
            ServerCertificateProblem.PUBLIC_KEY_CHANGED -> "The server's public key changed before the previously trusted certificate expired."
        }
    }
    val codes = warning.problems.map {
        when (it) {
            ServerCertificateProblem.DOMAIN_MISMATCH -> "ERR_CERT_COMMON_NAME_INVALID"
            ServerCertificateProblem.EXPIRED, ServerCertificateProblem.NOT_YET_VALID -> "ERR_CERT_DATE_INVALID"
            ServerCertificateProblem.PUBLIC_KEY_CHANGED -> "ERR_CERT_PUBLIC_KEY_CHANGED"
        }
    }.distinct().joinToString("\n")

    Surface(color = background, contentColor = bodyColor, modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            // Fixed controls need room even with large accessibility font settings.
            val fixedNav = ((maxWidth <= 420.dp && maxHeight >= 401.dp) ||
                (maxWidth > 420.dp && maxHeight in 240.dp..560.dp)) &&
                androidx.compose.ui.platform.LocalDensity.current.fontScale <= 1.3f
            val main: @Composable () -> Unit = {
                Icon(Icons.Default.Warning, null, tint = dangerColor, modifier = Modifier.size(72.dp))
                Text(
                    "Your connection is not private",
                    color = headingColor,
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Normal),
                    modifier = Modifier.semantics { heading() }
                )
                Text(
                    "Someone could be impersonating ${warning.origin}. Information you send may be exposed.",
                    fontSize = 14.sp, lineHeight = 22.sp
                )
                messages.forEach { Text(it, fontSize = 14.sp, lineHeight = 22.sp) }
                Text(codes, fontSize = 12.sp)
            }
            val details: @Composable () -> Unit = {
                Text("Certificate details for ${warning.origin}", color = headingColor,
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.semantics { heading() })
                messages.forEach { Text(it, fontSize = 14.sp, lineHeight = 22.sp) }
                Text(
                    "Continue only if you recognize this server and accept the risk. " +
                        "The exception lasts for this app session and applies only to this address and certificate.",
                    fontSize = 14.sp, lineHeight = 22.sp
                )
                Text("Certificate addresses: ${warning.certDomains.joinToString(", ").ifBlank { "Unknown" }}",
                    style = MaterialTheme.typography.bodySmall)
                Text("Certificate SHA-256", style = MaterialTheme.typography.labelMedium)
                Text(warning.fingerprint, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                if (ServerCertificateProblem.PUBLIC_KEY_CHANGED in warning.problems) {
                    Text("Previously trusted public key", style = MaterialTheme.typography.labelMedium)
                    Text(warning.previousPublicKeyFingerprint.orEmpty(), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    Text("Presented public key", style = MaterialTheme.typography.labelMedium)
                    Text(warning.publicKeyFingerprint, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                }
                TextButton(onClick = onProceed, colors = ButtonDefaults.textButtonColors(contentColor = linkColor)) {
                    Text("Proceed anyway (unsafe)", textDecoration = TextDecoration.Underline)
                }
            }
            val navigation: @Composable () -> Unit = {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onLeave, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = linkColor, contentColor = buttonText)
                    ) { Text("Back to safety") }
                    TextButton(
                        onClick = { advanced = !advanced },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = linkColor)
                    ) { Text(if (advanced) "Hide details" else "Advanced") }
                }
            }
            if (fixedNav) {
                Column(Modifier.widthIn(max = 736.dp).fillMaxSize()) {
                    // New scroll state for Advanced, bringing its heading into view.
                    androidx.compose.runtime.key(advanced, interstitial) {
                        Column(
                            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Spacer(Modifier.height(8.dp))
                            if (advanced) details() else main()
                        }
                    }
                    Column(Modifier.padding(horizontal = 24.dp, vertical = 12.dp)) { navigation() }
                }
            } else {
                Column(
                    Modifier.widthIn(max = 600.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Spacer(Modifier.height(8.dp))
                    main()
                    navigation()
                    if (advanced) details()
                }
            }
        }
    }
}
