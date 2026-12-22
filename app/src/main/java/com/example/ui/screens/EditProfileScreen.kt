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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.ImportExportManager
import com.example.data.V2RayParser
import com.example.model.ProfileType
import com.example.model.SshMode
import com.example.model.TunnelProfile
import com.example.model.V2RayOptions
import com.example.model.V2RayProtocol
import com.example.model.V2RayTransport
import com.example.ui.components.TunnelCard
import com.example.ui.components.TunnelDropdownSelector
import com.example.ui.dialogs.PayloadGeneratorDialog
import com.example.ui.theme.JetBrainsMonoFontFamily

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditProfileScreen(
    initialProfile: TunnelProfile,
    onSave: (TunnelProfile) -> Unit,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current

    var draft by remember(initialProfile.id) { mutableStateOf(initialProfile) }
    var sshPortText by remember(initialProfile.id) { mutableStateOf(initialProfile.sshPort.toString()) }
    var proxyPortText by remember(initialProfile.id) { mutableStateOf(initialProfile.proxyPort.toString()) }
    var edgePortText by remember(initialProfile.id) { mutableStateOf(initialProfile.edgePort.toString()) }
    var v2PortText by remember(initialProfile.id) { mutableStateOf(initialProfile.v2rayConfig.port.toString()) }
    var alterIdText by remember(initialProfile.id) { mutableStateOf(initialProfile.v2rayConfig.alterId.toString()) }
    var passwordVisible by remember { mutableStateOf(false) }
    var validationError by remember { mutableStateOf<String?>(null) }
    var showPayloadDialog by remember { mutableStateOf(false) }

    val errSshHost = stringResource(R.string.msg_err_ssh_host)
    val errSshUser = stringResource(R.string.msg_err_ssh_user)
    val errEdgeAddr = stringResource(R.string.msg_err_edge_address)
    val errEdgeHost = stringResource(R.string.msg_err_edge_host)
    val errV2RayLink = stringResource(R.string.msg_err_v2ray_link)

    fun attemptSave() {
        validationError = null
        if (draft.type == ProfileType.SSH) {
            if (draft.sshHost.isBlank()) {
                validationError = errSshHost
                return
            }
            if (draft.username.isBlank()) {
                validationError = errSshUser
                return
            }
            val finalProfile = draft.copy(
                name = draft.name.trim().ifBlank { draft.sshHost.trim() },
                sshHost = draft.sshHost.trim(),
                sshPort = (sshPortText.toIntOrNull() ?: 22).coerceIn(1, 65535),
                proxyPort = (proxyPortText.toIntOrNull() ?: 80).coerceIn(1, 65535),
                useTls = draft.sshMode.usesTls
            )
            onSave(finalProfile)
        } else if (draft.type == ProfileType.EDGE_SSH) {
            if (draft.edgeAddress.isBlank()) {
                validationError = errEdgeAddr
                return
            }
            if (draft.edgeHost.isBlank()) {
                validationError = errEdgeHost
                return
            }
            if (draft.username.isBlank()) {
                validationError = errSshUser
                return
            }
            val defaultPort = if (draft.edgeUseTls) 443 else 80
            val finalProfile = draft.copy(
                name = draft.name.trim().ifBlank { "Edge ${draft.edgeHost.trim()}" },
                edgeAddress = draft.edgeAddress.trim(),
                edgePort = (edgePortText.toIntOrNull() ?: defaultPort).coerceIn(1, 65535),
                edgeSni = draft.edgeSni.trim(),
                edgeHost = draft.edgeHost.trim(),
                edgePath = draft.edgePath.trim().ifBlank { "/" }.let { if (it.startsWith("/")) it else "/$it" },
                edgeFakeSniHost = draft.edgeFakeSniHost.trim(),
                sshHost = draft.sshHost.trim().ifBlank { draft.edgeHost.trim() },
                username = draft.username.trim()
            )
            onSave(finalProfile)
        } else {
            val v2 = draft.v2rayConfig.copy(
                port = (v2PortText.toIntOrNull() ?: 443).coerceIn(1, 65535),
                alterId = (alterIdText.toIntOrNull() ?: 0).coerceAtLeast(0)
            )
            if (v2.protocol == V2RayProtocol.CUSTOM) {
                if (v2.customJson.isBlank() || V2RayParser.parseLink(v2.customJson) == null) {
                    validationError = errV2RayLink
                    return
                }
            } else if (v2.address.isBlank()) {
                val parsed = V2RayParser.parseLink(draft.v2rayLink)
                if (parsed == null) {
                    validationError = errV2RayLink
                    return
                }
                onSave(
                    draft.copy(
                        name = draft.name.trim().ifBlank { parsed.first },
                        v2rayConfig = parsed.second
                    )
                )
                return
            }
            val exported = V2RayParser.exportLink(draft.name.trim().ifBlank { v2.address }, v2)
            onSave(
                draft.copy(
                    name = draft.name.trim().ifBlank { v2.address.ifBlank { "V2Ray Profile" } },
                    v2rayConfig = v2,
                    v2rayLink = exported
                )
            )
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Edit profile") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("edit_back_button")) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
                        )
                    }
                },
                actions = {
                    Button(
                        onClick = { attemptSave() },
                        modifier = Modifier
                            .padding(end = 12.dp)
                            .testTag("save_profile_button")
                    ) {
                        Text("Save")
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
                if (validationError != null) {
                    Text(
                        text = validationError.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("edit_validation_error")
                    )
                }

                TunnelCard {
                    OutlinedTextField(
                        value = draft.name,
                        onValueChange = { draft = draft.copy(name = it) },
                        label = { Text("Profile name") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("profile_name_input")
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        ProfileType.entries.forEachIndexed { idx, type ->
                            SegmentedButton(
                                selected = draft.type == type,
                                onClick = { draft = draft.copy(type = type) },
                                shape = SegmentedButtonDefaults.itemShape(
                                    index = idx,
                                    count = ProfileType.entries.size
                                )
                            ) {
                                Text(type.label, maxLines = 1)
                            }
                        }
                    }
                }

                if (draft.type == ProfileType.SSH) {
                    TunnelCard {
                        TunnelDropdownSelector(
                            label = "Connection Mode",
                            selectedLabel = draft.sshMode.label,
                            options = SshMode.entries,
                            optionLabel = { it.label },
                            onSelect = { mode ->
                                draft = draft.copy(sshMode = mode, useTls = mode.usesTls)
                            },
                            testTag = "ssh_mode_selector"
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedTextField(
                                value = draft.sshHost,
                                onValueChange = { draft = draft.copy(sshHost = it) },
                                label = { Text("SSH host") },
                                singleLine = true,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("ssh_host_input")
                            )
                            OutlinedTextField(
                                value = sshPortText,
                                onValueChange = { sshPortText = it.filter(Char::isDigit).take(5) },
                                label = { Text("Port") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.width(96.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        OutlinedTextField(
                            value = draft.username,
                            onValueChange = { draft = draft.copy(username = it) },
                            label = { Text("SSH username") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("ssh_user_input")
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        OutlinedTextField(
                            value = draft.password,
                            onValueChange = { draft = draft.copy(password = it) },
                            label = { Text("SSH password") },
                            singleLine = true,
                            visualTransformation = if (passwordVisible) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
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
                                .testTag("ssh_password_input")
                        )
                    }

                    if (draft.sshMode.usesProxy) {
                        TunnelCard {
                            Text(
                                text = "HTTP PROXY",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedTextField(
                                    value = draft.proxyHost,
                                    onValueChange = { draft = draft.copy(proxyHost = it) },
                                    label = { Text("Proxy host") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = proxyPortText,
                                    onValueChange = { proxyPortText = it.filter(Char::isDigit).take(5) },
                                    label = { Text("Port") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.width(96.dp)
                                )
                            }
                        }
                    }

                    if (draft.sshMode.usesTls) {
                        TunnelCard {
                            Text(
                                text = "TLS / SNI",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            OutlinedTextField(
                                value = draft.sni,
                                onValueChange = { draft = draft.copy(sni = it) },
                                label = { Text("SNI (optional)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Allow insecure certificate", style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        "Verify certificates by default (recommended)",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = draft.allowInsecureCert,
                                    onCheckedChange = { draft = draft.copy(allowInsecureCert = it) }
                                )
                            }
                        }
                    }

                    if (draft.sshMode.usesPayload) {
                        TunnelCard {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "PAYLOAD",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                FilledTonalButton(
                                    onClick = { showPayloadDialog = true },
                                    modifier = Modifier.testTag("open_payload_generator")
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
                            Spacer(modifier = Modifier.height(10.dp))
                            OutlinedTextField(
                                value = draft.payload,
                                onValueChange = { draft = draft.copy(payload = it) },
                                label = { Text("HTTP payload") },
                                placeholder = { Text("GET / [protocol][crlf]Host: [host][crlf][crlf]") },
                                textStyle = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily
                                ),
                                minLines = 4,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("ssh_payload_input")
                            )
                        }
                    }
                } else if (draft.type == ProfileType.EDGE_SSH) {
                    EdgeSshEditorFields(
                        draft = draft,
                        edgePortText = edgePortText,
                        onEdgePortTextChange = { edgePortText = it },
                        onDraftChange = { draft = it },
                        onOpenPayloadGenerator = { showPayloadDialog = true }
                    )
                } else {
                    // V2Ray / Xray Editor
                    val v2 = draft.v2rayConfig
                    TunnelCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "SHARE LINK",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            FilledTonalButton(
                                onClick = {
                                    val clip = ImportExportManager.readClipboard(context)
                                    if (clip != null) {
                                        val parsed = V2RayParser.parseLink(clip)
                                        if (parsed != null) {
                                            draft = draft.copy(
                                                name = parsed.first,
                                                v2rayLink = clip,
                                                v2rayConfig = parsed.second
                                            )
                                            v2PortText = parsed.second.port.toString()
                                            alterIdText = parsed.second.alterId.toString()
                                            validationError = null
                                        } else {
                                            validationError = errV2RayLink
                                        }
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.ContentPaste,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Paste")
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = draft.v2rayLink,
                            onValueChange = { raw ->
                                draft = draft.copy(v2rayLink = raw)
                                V2RayParser.parseLink(raw)?.let { (name, cfg) ->
                                    draft = draft.copy(
                                        name = if (draft.name.isBlank() || draft.name.startsWith("V2Ray Profile")) name else draft.name,
                                        v2rayConfig = cfg
                                    )
                                    v2PortText = cfg.port.toString()
                                    alterIdText = cfg.alterId.toString()
                                    validationError = null
                                }
                            },
                            label = { Text("vless://, vmess://, trojan://, ss://, socks://, http://") },
                            minLines = 2,
                            textStyle = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = JetBrainsMonoFontFamily
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("v2ray_link_input")
                        )
                    }

                    TunnelCard {
                        TunnelDropdownSelector(
                            label = "Protocol",
                            selectedLabel = v2.protocol.label,
                            options = V2RayProtocol.entries,
                            optionLabel = { it.label },
                            onSelect = { proto ->
                                val nextCfg = v2.copy(
                                    protocol = proto,
                                    security = proto.defaultSecurity
                                )
                                draft = draft.copy(v2rayConfig = nextCfg)
                            }
                        )
                        Spacer(modifier = Modifier.height(12.dp))

                        if (v2.protocol == V2RayProtocol.CUSTOM) {
                            OutlinedTextField(
                                value = v2.customJson,
                                onValueChange = { draft = draft.copy(v2rayConfig = v2.copy(customJson = it)) },
                                label = { Text("Custom Xray JSON") },
                                minLines = 8,
                                textStyle = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedTextField(
                                    value = v2.address,
                                    onValueChange = { draft = draft.copy(v2rayConfig = v2.copy(address = it)) },
                                    label = { Text("Address") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = v2PortText,
                                    onValueChange = { v2PortText = it.filter(Char::isDigit).take(5) },
                                    label = { Text("Port") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.width(96.dp)
                                )
                            }
                            Spacer(modifier = Modifier.height(12.dp))

                            when (v2.protocol) {
                                V2RayProtocol.VLESS -> {
                                    OutlinedTextField(
                                        value = v2.idOrPassword,
                                        onValueChange = { draft = draft.copy(v2rayConfig = v2.copy(idOrPassword = it)) },
                                        label = { Text("UUID") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Spacer(modifier = Modifier.height(10.dp))
                                    OutlinedTextField(
                                        value = v2.encryption,
                                        onValueChange = { draft = draft.copy(v2rayConfig = v2.copy(encryption = it)) },
                                        label = { Text("Encryption") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Spacer(modifier = Modifier.height(10.dp))
                                    TunnelDropdownSelector(
                                        label = "Flow",
                                        selectedLabel = v2.flow,
                                        options = V2RayOptions.vlessFlows,
                                        optionLabel = { it },
                                        onSelect = { draft = draft.copy(v2rayConfig = v2.copy(flow = it)) }
                                    )
                                }
                                V2RayProtocol.VMESS -> {
                                    OutlinedTextField(
                                        value = v2.idOrPassword,
                                        onValueChange = { draft = draft.copy(v2rayConfig = v2.copy(idOrPassword = it)) },
                                        label = { Text("UUID") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Spacer(modifier = Modifier.height(10.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        OutlinedTextField(
                                            value = alterIdText,
                                            onValueChange = { alterIdText = it.filter(Char::isDigit).take(4) },
                                            label = { Text("alterId") },
                                            singleLine = true,
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            modifier = Modifier.width(100.dp)
                                        )
                                        Box(modifier = Modifier.weight(1f)) {
                                            TunnelDropdownSelector(
                                                label = "Cipher",
                                                selectedLabel = v2.encryption,
                                                options = V2RayOptions.vmessCiphers,
                                                optionLabel = { it },
                                                onSelect = { draft = draft.copy(v2rayConfig = v2.copy(encryption = it)) }
                                            )
                                        }
                                    }
                                }
                                V2RayProtocol.TROJAN -> {
                                    OutlinedTextField(
                                        value = v2.idOrPassword,
                                        onValueChange = { draft = draft.copy(v2rayConfig = v2.copy(idOrPassword = it)) },
                                        label = { Text("Password") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                V2RayProtocol.SHADOWSOCKS -> {
                                    TunnelDropdownSelector(
                                        label = "Method",
                                        selectedLabel = v2.method,
                                        options = V2RayOptions.ssMethods,
                                        optionLabel = { it },
                                        onSelect = { draft = draft.copy(v2rayConfig = v2.copy(method = it)) }
                                    )
                                    Spacer(modifier = Modifier.height(10.dp))
                                    OutlinedTextField(
                                        value = v2.idOrPassword,
                                        onValueChange = { draft = draft.copy(v2rayConfig = v2.copy(idOrPassword = it)) },
                                        label = { Text("Password") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                V2RayProtocol.SOCKS, V2RayProtocol.HTTP -> {
                                    OutlinedTextField(
                                        value = v2.user,
                                        onValueChange = { draft = draft.copy(v2rayConfig = v2.copy(user = it)) },
                                        label = { Text("User (optional)") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Spacer(modifier = Modifier.height(10.dp))
                                    OutlinedTextField(
                                        value = v2.pass,
                                        onValueChange = { draft = draft.copy(v2rayConfig = v2.copy(pass = it)) },
                                        label = { Text("Password (optional)") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                V2RayProtocol.CUSTOM -> Unit
                            }

                            if (v2.protocol in listOf(V2RayProtocol.VLESS, V2RayProtocol.VMESS, V2RayProtocol.TROJAN)) {
                                Spacer(modifier = Modifier.height(14.dp))
                                Text(
                                    text = "TRANSPORT & SECURITY",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                TunnelDropdownSelector(
                                    label = "Transport (h2 removed in Xray — use xhttp)",
                                    selectedLabel = v2.transport.label,
                                    options = V2RayTransport.supported,
                                    optionLabel = { it.label },
                                    onSelect = { draft = draft.copy(v2rayConfig = v2.copy(transport = it)) }
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                when (v2.transport) {
                                    V2RayTransport.TCP -> {
                                        TunnelDropdownSelector(
                                            label = "TCP Header",
                                            selectedLabel = v2.header,
                                            options = V2RayOptions.tcpHeaders,
                                            optionLabel = { it },
                                            onSelect = { draft = draft.copy(v2rayConfig = v2.copy(header = it)) }
                                        )
                                        if (v2.header == "http") {
                                            Spacer(modifier = Modifier.height(10.dp))
                                            OutlinedTextField(
                                                value = v2.host,
                                                onValueChange = { draft = draft.copy(v2rayConfig = v2.copy(host = it)) },
                                                label = { Text("Host") },
                                                singleLine = true,
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                            Spacer(modifier = Modifier.height(10.dp))
                                            OutlinedTextField(
                                                value = v2.path,
                                                onValueChange = { draft = draft.copy(v2rayConfig = v2.copy(path = it)) },
                                                label = { Text("Path") },
                                                singleLine = true,
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        }
                                    }
                                    V2RayTransport.WS, V2RayTransport.HTTPUPGRADE -> {
                                        OutlinedTextField(
                                            value = v2.host,
                                            onValueChange = { draft = draft.copy(v2rayConfig = v2.copy(host = it)) },
                                            label = { Text("Host") },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        Spacer(modifier = Modifier.height(10.dp))
                                        OutlinedTextField(
                                            value = v2.path,
                                            onValueChange = { draft = draft.copy(v2rayConfig = v2.copy(path = it)) },
                                            label = { Text("Path") },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                    V2RayTransport.GRPC -> {
                                        OutlinedTextField(
                                            value = v2.serviceName,
                                            onValueChange = { draft = draft.copy(v2rayConfig = v2.copy(serviceName = it)) },
                                            label = { Text("serviceName") },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        Spacer(modifier = Modifier.height(10.dp))
                                        TunnelDropdownSelector(
                                            label = "gRPC mode",
                                            selectedLabel = v2.mode,
                                            options = V2RayOptions.grpcModes,
                                            optionLabel = { it },
                                            onSelect = { draft = draft.copy(v2rayConfig = v2.copy(mode = it)) }
                                        )
                                    }
                                    V2RayTransport.XHTTP -> {
                                        OutlinedTextField(
                                            value = v2.host,
                                            onValueChange = { draft = draft.copy(v2rayConfig = v2.copy(host = it)) },
                                            label = { Text("Host") },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        Spacer(modifier = Modifier.height(10.dp))
                                        OutlinedTextField(
                                            value = v2.path,
                                            onValueChange = { draft = draft.copy(v2rayConfig = v2.copy(path = it)) },
                                            label = { Text("Path") },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        Spacer(modifier = Modifier.height(10.dp))
                                        TunnelDropdownSelector(
                                            label = "xhttp mode",
                                            selectedLabel = v2.mode,
                                            options = V2RayOptions.xhttpModes,
                                            optionLabel = { it },
                                            onSelect = { draft = draft.copy(v2rayConfig = v2.copy(mode = it)) }
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(10.dp))
                                TunnelDropdownSelector(
                                    label = "Security",
                                    selectedLabel = v2.security,
                                    options = V2RayOptions.securities,
                                    optionLabel = { it },
                                    onSelect = { draft = draft.copy(v2rayConfig = v2.copy(security = it)) }
                                )

                                if (v2.security == "tls" || v2.security == "reality") {
                                    Spacer(modifier = Modifier.height(10.dp))
                                    OutlinedTextField(
                                        value = v2.sni,
                                        onValueChange = { draft = draft.copy(v2rayConfig = v2.copy(sni = it)) },
                                        label = { Text("SNI") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Spacer(modifier = Modifier.height(10.dp))
                                    TunnelDropdownSelector(
                                        label = "Fingerprint",
                                        selectedLabel = v2.fingerprint,
                                        options = V2RayOptions.fingerprints,
                                        optionLabel = { it },
                                        onSelect = { draft = draft.copy(v2rayConfig = v2.copy(fingerprint = it)) }
                                    )
                                }

                                if (v2.security == "tls") {
                                    Spacer(modifier = Modifier.height(10.dp))
                                    OutlinedTextField(
                                        value = v2.alpn,
                                        onValueChange = { draft = draft.copy(v2rayConfig = v2.copy(alpn = it)) },
                                        label = { Text("ALPN (comma-separated)") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Spacer(modifier = Modifier.height(10.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("Allow insecure TLS", style = MaterialTheme.typography.bodyMedium)
                                        Switch(
                                            checked = v2.allowInsecure,
                                            onCheckedChange = { draft = draft.copy(v2rayConfig = v2.copy(allowInsecure = it)) }
                                        )
                                    }
                                }

                                if (v2.security == "reality") {
                                    Spacer(modifier = Modifier.height(10.dp))
                                    OutlinedTextField(
                                        value = v2.publicKey,
                                        onValueChange = { draft = draft.copy(v2rayConfig = v2.copy(publicKey = it)) },
                                        label = { Text("Public Key (pbk)") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Spacer(modifier = Modifier.height(10.dp))
                                    OutlinedTextField(
                                        value = v2.shortId,
                                        onValueChange = { draft = draft.copy(v2rayConfig = v2.copy(shortId = it)) },
                                        label = { Text("Short ID (sid)") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Spacer(modifier = Modifier.height(10.dp))
                                    OutlinedTextField(
                                        value = v2.spiderX,
                                        onValueChange = { draft = draft.copy(v2rayConfig = v2.copy(spiderX = it)) },
                                        label = { Text("SpiderX (spx)") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }

    if (showPayloadDialog) {
        val initHost = if (draft.type == ProfileType.EDGE_SSH) {
            draft.edgeHost.ifBlank { draft.edgeSni.ifBlank { draft.edgeAddress } }
        } else {
            draft.proxyHost.ifBlank { draft.sni.ifBlank { draft.sshHost } }
        }
        PayloadGeneratorDialog(
            initialHost = initHost,
            onDismiss = { showPayloadDialog = false },
            onSavePayload = { generated ->
                draft = if (draft.type == ProfileType.EDGE_SSH) {
                    draft.copy(edgePayload = generated)
                } else {
                    draft.copy(payload = generated)
                }
                showPayloadDialog = false
            }
        )
    }
}
