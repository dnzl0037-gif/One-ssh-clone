package com.example.ui.screens

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.TunnelProfile
import com.example.ui.components.TunnelCard
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.StatusReconnecting

@Composable
fun EdgeSshEditorFields(
    draft: TunnelProfile,
    edgePortText: String,
    hideCredentials: Boolean = false,
    readOnly: Boolean = false,
    onEdgePortTextChange: (String) -> Unit,
    onDraftChange: (TunnelProfile) -> Unit,
    onOpenPayloadGenerator: () -> Unit
) {
    var passwordVisible by remember { mutableStateOf(false) }
    val supportsFakeSni = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

    // Edge / CDN Endpoint Card
    TunnelCard {
        Text(
            text = "EDGE / CDN ENDPOINT",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(modifier = Modifier.height(10.dp))
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            val transportOptions = listOf("TLS (443)" to true, "HTTP (80)" to false)
            transportOptions.forEachIndexed { idx, (label, tls) ->
                SegmentedButton(
                    selected = draft.edgeUseTls == tls,
                    enabled = !readOnly,
                    onClick = {
                        val nextPort = if (tls) {
                            if (edgePortText == "80" || edgePortText.isBlank()) "443" else edgePortText
                        } else {
                            if (edgePortText == "443" || edgePortText.isBlank()) "80" else edgePortText
                        }
                        onEdgePortTextChange(nextPort)
                        onDraftChange(draft.copy(edgeUseTls = tls, edgePort = nextPort.toIntOrNull() ?: if (tls) 443 else 80))
                    },
                    shape = SegmentedButtonDefaults.itemShape(
                        index = idx,
                        count = transportOptions.size
                    ),
                    modifier = Modifier.testTag(if (tls) "edge_tls_option" else "edge_http_option")
                ) {
                    Text(label, maxLines = 1)
                }
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = draft.edgeAddress,
                onValueChange = { onDraftChange(draft.copy(edgeAddress = it)) },
                enabled = !readOnly,
                label = { Text("Edge / CDN address") },
                placeholder = { Text("cdn.example.com or IP") },
                singleLine = true,
                modifier = Modifier
                    .weight(1f)
                    .testTag("edge_address_input")
            )
            OutlinedTextField(
                value = edgePortText,
                onValueChange = { raw -> onEdgePortTextChange(raw.filter(Char::isDigit).take(5)) },
                enabled = !readOnly,
                label = { Text("Port") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier
                    .width(96.dp)
                    .testTag("edge_port_input")
            )
        }
        Spacer(modifier = Modifier.height(12.dp))
        OutlinedTextField(
            value = draft.edgeHost,
            onValueChange = { onDraftChange(draft.copy(edgeHost = it)) },
            enabled = !readOnly,
            label = { Text("Host header (real backend)") },
            placeholder = { Text("ssh.yourdomain.com") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("edge_host_input")
        )
        Spacer(modifier = Modifier.height(12.dp))
        OutlinedTextField(
            value = draft.edgePath,
            onValueChange = { onDraftChange(draft.copy(edgePath = it)) },
            enabled = !readOnly,
            label = { Text("Path") },
            placeholder = { Text("/") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("edge_path_input")
        )
    }

    // SNI, Bypass & Fake SNI Card
    if (draft.edgeUseTls) {
        TunnelCard {
            Text(
                text = "SNI & BYPASS",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(10.dp))
            OutlinedTextField(
                value = draft.edgeSni,
                onValueChange = { onDraftChange(draft.copy(edgeSni = it)) },
                enabled = !readOnly,
                label = { Text("SNI (separate from Host)") },
                placeholder = { Text("safe-domain.example") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("edge_sni_input")
            )
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Bypass (CDN tunnel · Bypass)", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Skip strict TLS/SNI matching so SNI and Host can diverge freely",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = draft.edgeBypass,
                    enabled = !readOnly,
                    onCheckedChange = { onDraftChange(draft.copy(edgeBypass = it)) },
                    modifier = Modifier.testTag("edge_bypass_switch")
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Fake SNI (Android 9+)", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        if (supportsFakeSni) {
                            "Send a decoy SNI during handshake, then route via Host header"
                        } else {
                            "Requires Android 9+ (API 28) — unavailable on this device"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (supportsFakeSni) MaterialTheme.colorScheme.onSurfaceVariant else StatusReconnecting
                    )
                }
                Switch(
                    checked = draft.edgeFakeSniEnabled && supportsFakeSni,
                    enabled = supportsFakeSni && !readOnly,
                    onCheckedChange = { onDraftChange(draft.copy(edgeFakeSniEnabled = it)) },
                    modifier = Modifier.testTag("edge_fake_sni_switch")
                )
            }
            if (draft.edgeFakeSniEnabled && supportsFakeSni) {
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedTextField(
                    value = draft.edgeFakeSniHost,
                    onValueChange = { onDraftChange(draft.copy(edgeFakeSniHost = it)) },
                    enabled = !readOnly,
                    label = { Text("Decoy / Fake SNI domain") },
                    placeholder = { Text("decoy.example.com") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("edge_fake_sni_input")
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Allow insecure certificate", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Verify certificate chain by default (recommended)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = draft.allowInsecureCert,
                    enabled = !readOnly,
                    onCheckedChange = { onDraftChange(draft.copy(allowInsecureCert = it)) }
                )
            }
        }
    }

    // SSH Account Card
    TunnelCard {
        Text(
            text = "SSH ACCOUNT",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(modifier = Modifier.height(10.dp))
        if (hideCredentials) {
            Text(
                text = "Credentials are hidden in this locked profile.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            OutlinedTextField(
                value = draft.username,
                onValueChange = { onDraftChange(draft.copy(username = it)) },
                enabled = !readOnly,
                label = { Text("SSH username") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("edge_ssh_user_input")
            )
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedTextField(
                value = draft.password,
                onValueChange = { onDraftChange(draft.copy(password = it)) },
                enabled = !readOnly,
                label = { Text("SSH password") },
                singleLine = true,
                visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { passwordVisible = !passwordVisible }) {
                        Icon(
                            painter = painterResource(
                                if (passwordVisible) R.drawable.ic_visibility_off else R.drawable.ic_visibility
                            ),
                            contentDescription = stringResource(R.string.cd_toggle_password)
                        )
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("edge_ssh_password_input")
            )
        }
    }

    // Optional Custom Payload Card
    TunnelCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "CUSTOM PAYLOAD (OPTIONAL)",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
            FilledTonalButton(
                onClick = onOpenPayloadGenerator,
                enabled = !readOnly,
                modifier = Modifier.testTag("edge_open_payload_generator")
            ) {
                Icon(
                    imageVector = Icons.Filled.Build,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Generator")
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedTextField(
            value = draft.edgePayload,
            onValueChange = { onDraftChange(draft.copy(edgePayload = it)) },
            enabled = !readOnly,
            label = { Text("Leave blank for auto WebSocket Upgrade") },
            placeholder = { Text("GET [path] [protocol][crlf]Host: [edge_host][crlf]Upgrade: websocket[crlf]Connection: Upgrade[crlf][crlf]") },
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
            minLines = 3,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("edge_payload_input")
        )
    }
}
