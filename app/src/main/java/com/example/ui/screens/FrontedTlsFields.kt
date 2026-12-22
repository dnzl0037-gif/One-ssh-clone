package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.FrontedTlsUnderlying
import com.example.model.TunnelProfile
import com.example.ui.components.TunnelCard

@Composable
fun FrontedTlsEditorFields(
    draft: TunnelProfile,
    frontedPortText: String,
    hideCredentials: Boolean,
    readOnly: Boolean,
    onFrontedPortTextChange: (String) -> Unit,
    onDraftChange: (TunnelProfile) -> Unit
) {
    var passwordVisible by remember { mutableStateOf(false) }

    TunnelCard {
        Text(
            text = "DOMAIN-FRONTED TLS",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "Connects to the Edge IP/CDN host with a verified Decoy SNI, then upgrades to WebSocket with your real backend Host header.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(10.dp))

        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            FrontedTlsUnderlying.entries.forEachIndexed { idx, mode ->
                SegmentedButton(
                    selected = draft.frontedUnderlying == mode,
                    enabled = !readOnly,
                    onClick = { onDraftChange(draft.copy(frontedUnderlying = mode)) },
                    shape = SegmentedButtonDefaults.itemShape(
                        index = idx,
                        count = FrontedTlsUnderlying.entries.size
                    )
                ) {
                    Text(mode.label)
                }
            }
        }
        Spacer(modifier = Modifier.height(12.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = draft.frontedEdgeHost,
                onValueChange = { onDraftChange(draft.copy(frontedEdgeHost = it)) },
                enabled = !readOnly,
                label = { Text("Edge IP / CDN host") },
                placeholder = { Text("104.16.x.x or edge.cdn.net") },
                singleLine = true,
                modifier = Modifier
                    .weight(1f)
                    .testTag("fronted_edge_input")
            )
            OutlinedTextField(
                value = frontedPortText,
                onValueChange = { onFrontedPortTextChange(it.filter(Char::isDigit).take(5)) },
                enabled = !readOnly,
                label = { Text("Port") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.width(96.dp)
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        OutlinedTextField(
            value = draft.frontedDecoySni,
            onValueChange = { onDraftChange(draft.copy(frontedDecoySni = it)) },
            enabled = !readOnly,
            label = { Text("Decoy SNI (verified TLS cert)") },
            placeholder = { Text("cdn.allowed.example") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("fronted_decoy_sni_input")
        )
        Spacer(modifier = Modifier.height(10.dp))
        OutlinedTextField(
            value = draft.frontedBackendHost,
            onValueChange = { onDraftChange(draft.copy(frontedBackendHost = it)) },
            enabled = !readOnly,
            label = { Text("Backend Host header") },
            placeholder = { Text("origin-ws.example.com") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("fronted_backend_host_input")
        )
        Spacer(modifier = Modifier.height(10.dp))
        OutlinedTextField(
            value = draft.frontedPath,
            onValueChange = { onDraftChange(draft.copy(frontedPath = it)) },
            enabled = !readOnly,
            label = { Text("WebSocket path") },
            placeholder = { Text("/ws") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
    }

    TunnelCard {
        Text(
            text = if (draft.frontedUnderlying == FrontedTlsUnderlying.SSH_WS) {
                "SSH CREDENTIALS (OVER WS)"
            } else {
                "V2RAY CREDENTIALS (OVER WS)"
            },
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
        } else if (draft.frontedUnderlying == FrontedTlsUnderlying.SSH_WS) {
            OutlinedTextField(
                value = draft.username,
                onValueChange = { onDraftChange(draft.copy(username = it)) },
                enabled = !readOnly,
                label = { Text("SSH username") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("fronted_ssh_user_input")
            )
            Spacer(modifier = Modifier.height(10.dp))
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
                            imageVector = if (passwordVisible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                            contentDescription = stringResource(R.string.cd_toggle_password)
                        )
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("fronted_ssh_password_input")
            )
        } else {
            val v2 = draft.v2rayConfig
            OutlinedTextField(
                value = v2.idOrPassword,
                onValueChange = {
                    onDraftChange(draft.copy(v2rayConfig = v2.copy(idOrPassword = it)))
                },
                enabled = !readOnly,
                label = { Text("UUID / Password (VLESS/VMess/Trojan)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }

    TunnelCard {
        Text(
            text = "SERVER-SIDE REVERSE PROXY SETUP",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "Point your CDN/reverse proxy (e.g. Cloudflare + Nginx) to match the backend Host header and proxy WebSocket upgrades to your local SSH-WS or V2Ray-WS listener.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
