package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.cloud.CloudDiagnosticReport
import com.example.ui.components.ProfileMetaRow
import com.example.ui.components.TunnelCard
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CloudDiagnosticsScreen(
    report: CloudDiagnosticReport,
    isBusy: Boolean,
    onRunDiagnostics: () -> Unit,
    onCopyReport: () -> Unit,
    onShareReport: () -> Unit,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Cloud Diagnostics") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 600.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                TunnelCard {
                    Text(
                        text = "API & NETWORK TELEMETRY",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    ProfileMetaRow("Server domain", report.serverDomain)
                    ProfileMetaRow("DNS resolution", report.dnsResult)
                    ProfileMetaRow("TLS connection", report.tlsResult)
                    ProfileMetaRow("HTTP status", report.httpStatusCode?.toString() ?: "—")
                    ProfileMetaRow("API endpoint", report.endpointContacted)
                    ProfileMetaRow("Duration", report.durationMs?.let { "$it ms" } ?: "—")
                    ProfileMetaRow("Content-Type", report.responseContentType)
                    ProfileMetaRow("Schema check", report.schemaValidationResult)
                    ProfileMetaRow("Auth result", report.authResult)
                    ProfileMetaRow("Last success", formatDiagTs(report.lastSuccessfulRequestMillis))
                    if (report.errorSummary.isNotBlank()) {
                        ProfileMetaRow("Error summary", report.errorSummary)
                    }
                }

                TunnelCard {
                    Text(
                        text = "REDACTION GUARANTEE",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Passwords, SSH credentials, private keys, bearer tokens, and encrypted payloads are automatically redacted from all diagnostic reports.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(
                        onClick = onRunDiagnostics,
                        enabled = !isBusy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = null)
                        Text("  Run connection test")
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            onClick = onCopyReport,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(painter = painterResource(R.drawable.ic_content_copy), contentDescription = null)
                            Text(" Copy")
                        }
                        OutlinedButton(
                            onClick = onShareReport,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.Share, contentDescription = null)
                            Text(" Export report")
                        }
                    }
                }
            }
        }
    }
}

private fun formatDiagTs(ts: Long?): String {
    if (ts == null || ts <= 0L) return "Never"
    return SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(ts))
}
