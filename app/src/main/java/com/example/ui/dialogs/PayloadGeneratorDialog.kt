package com.example.ui.dialogs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.ui.components.TunnelDropdownSelector
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.LocalTunnelColors
import com.example.util.PayloadUtils

@Composable
fun PayloadGeneratorDialog(
    initialHost: String,
    onDismiss: () -> Unit,
    onSavePayload: (String) -> Unit
) {
    var options by remember {
        mutableStateOf(
            PayloadUtils.GeneratorOptions(
                host = initialHost,
                webSocket = true
            )
        )
    }
    val preview = remember(options) { PayloadUtils.generatePayload(options) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Payload Generator") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = options.host,
                    onValueChange = { options = options.copy(host = it) },
                    label = { Text("Host") },
                    placeholder = { Text("example.com") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                TunnelDropdownSelector(
                    label = "Request method",
                    selectedLabel = options.method,
                    options = PayloadUtils.METHODS,
                    optionLabel = { it },
                    onSelect = { options = options.copy(method = it) }
                )
                TunnelDropdownSelector(
                    label = "Injection mode",
                    selectedLabel = options.injection.label,
                    options = PayloadUtils.InjectionMode.entries,
                    optionLabel = { it.label },
                    onSelect = { options = options.copy(injection = it) }
                )
                TunnelDropdownSelector(
                    label = "Split mode",
                    selectedLabel = options.split.label,
                    options = PayloadUtils.SplitMode.entries,
                    optionLabel = { it.label },
                    onSelect = { options = options.copy(split = it) }
                )

                Text(
                    text = "OPTIONS",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                PayloadCheckRow("Front query", options.frontQuery) {
                    options = options.copy(frontQuery = it)
                }
                PayloadCheckRow("Back query", options.backQuery) {
                    options = options.copy(backQuery = it)
                }
                PayloadCheckRow("Online host", options.onlineHost) {
                    options = options.copy(onlineHost = it)
                }
                PayloadCheckRow("Reverse proxy", options.reverseProxy) {
                    options = options.copy(reverseProxy = it)
                }
                PayloadCheckRow("User agent", options.userAgent) {
                    options = options.copy(userAgent = it)
                }
                PayloadCheckRow("WebSocket", options.webSocket) {
                    options = options.copy(webSocket = it)
                }
                PayloadCheckRow("Keep-alive", options.keepAlive) {
                    options = options.copy(keepAlive = it)
                }

                Text(
                    text = "PREVIEW",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    border = BorderStroke(1.dp, LocalTunnelColors.current.border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = preview,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = JetBrainsMonoFontFamily
                        ),
                        modifier = Modifier.padding(10.dp)
                    )
                }
                Spacer(modifier = Modifier.height(2.dp))
            }
        },
        confirmButton = {
            Button(
                onClick = { onSavePayload(preview) },
                modifier = Modifier.testTag("save_payload_button")
            ) {
                Text("Save payload")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun PayloadCheckRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        Spacer(modifier = Modifier.width(6.dp))
        Text(text = label, style = MaterialTheme.typography.bodyMedium)
    }
}
