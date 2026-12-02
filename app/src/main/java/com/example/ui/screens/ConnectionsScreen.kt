package com.example.ui.screens

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.ConnectionProfileEntity
import com.example.domain.LaunchValidator
import com.example.domain.SshCommandParser
import com.example.model.AuthType
import com.example.model.Backend
import com.example.ui.ConnectionTestState
import com.example.ui.theme.JetBrainsMonoFamily

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConnectionsScreen(
    profiles: List<ConnectionProfileEntity>,
    testStates: Map<Long, ConnectionTestState>,
    connectedProfileId: Long?,
    onConnect: (ConnectionProfileEntity) -> Unit,
    onTest: (ConnectionProfileEntity) -> Unit,
    onDuplicate: (ConnectionProfileEntity) -> Unit,
    onDelete: (ConnectionProfileEntity) -> Unit,
    onClearHostKey: (Long) -> Unit,
    onSaveProfile: (
        existingId: Long,
        displayName: String,
        originalSshText: String,
        sshUser: String,
        host: String,
        port: Int,
        authType: AuthType,
        importedKeyBytes: ByteArray?,
        importedKeyLabel: String?,
        existingKeySecretId: String?,
        keyPassphrase: String?,
        existingKeyPassphraseId: String?,
        passwordPlain: String?,
        existingPasswordSecretId: String?,
        existingHostKeyFingerprint: String?,
        existingHostKeyAlgorithm: String?
    ) -> Unit,
    modifier: Modifier = Modifier
) {
    var editingProfile by remember { mutableStateOf<ConnectionProfileEntity?>(null) }
    var showNewEditor by remember { mutableStateOf(false) }

    if (showNewEditor || editingProfile != null) {
        BackHandler {
            showNewEditor = false
            editingProfile = null
        }
        ConnectionEditorView(
            initial = editingProfile,
            onDismiss = {
                showNewEditor = false
                editingProfile = null
            },
            onClearHostKey = onClearHostKey,
            onSave = { id, name, raw, user, host, port, auth, keyBytes, keyLabel, keyId, pass, passId, pwd, pwdId, fp, alg ->
                onSaveProfile(id, name, raw, user, host, port, auth, keyBytes, keyLabel, keyId, pass, passId, pwd, pwdId, fp, alg)
                showNewEditor = false
                editingProfile = null
            },
            modifier = modifier
        )
        return
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                // Hero mission control banner
                Surface(
                    shape = MaterialTheme.shapes.large,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.linearGradient(
                                    listOf(
                                        MaterialTheme.colorScheme.surface,
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                    )
                                )
                            )
                            .padding(20.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(R.string.connections_title),
                                        style = MaterialTheme.typography.headlineMedium
                                    )
                                    Text(
                                        text = stringResource(R.string.connections_subtitle),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Default.Computer,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(34.dp)
                                )
                            }
                            Button(
                                onClick = { showNewEditor = true },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("new_connection_button")
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null)
                                Spacer(Modifier.size(8.dp))
                                Text(stringResource(R.string.action_new_connection))
                            }
                        }
                    }
                }
            }

            if (profiles.isEmpty()) {
                item {
                    ElevatedCard(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.elevatedCardColors(
                            containerColor = MaterialTheme.colorScheme.surface
                        )
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(28.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Link,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(44.dp)
                            )
                            Text(
                                text = stringResource(R.string.empty_connections_title),
                                style = MaterialTheme.typography.titleLarge
                            )
                            Text(
                                text = stringResource(R.string.empty_connections_body),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(profiles, key = { it.id }) { profile ->
                    val autoBackend = LaunchValidator.resolveBackend(Backend.AUTO, profile.host)
                    val testState = testStates[profile.id]
                    val isConnected = connectedProfileId == profile.id

                    ElevatedCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("connection_card_${profile.id}"),
                        colors = CardDefaults.elevatedCardColors(
                            containerColor = MaterialTheme.colorScheme.surface
                        )
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = profile.displayName,
                                        style = MaterialTheme.typography.titleLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${profile.sshUser}@${profile.host}:${profile.port}",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = JetBrainsMonoFamily
                                        ),
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                }
                                if (isConnected) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.tertiaryContainer,
                                        shape = MaterialTheme.shapes.small
                                    ) {
                                        Text(
                                            text = "ACTIVE",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.tertiary,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }

                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                StatusPill(
                                    icon = if (profile.authTypeEnum() == AuthType.PRIVATE_KEY) Icons.Default.Key else Icons.Default.Lock,
                                    label = if (profile.authTypeEnum() == AuthType.PRIVATE_KEY) {
                                        profile.privateKeyLabel ?: "Private Key"
                                    } else {
                                        "Password"
                                    }
                                )
                                StatusPill(
                                    icon = Icons.Default.Computer,
                                    label = "Auto → ${autoBackend.displayLabel}"
                                )
                                if (!profile.hostKeyFingerprint.isNullOrBlank()) {
                                    StatusPill(
                                        icon = Icons.Default.VerifiedUser,
                                        label = "Host Key Pinned"
                                    )
                                }
                            }

                            if (testState != null) {
                                when (testState) {
                                    is ConnectionTestState.Testing -> {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                            Text("Testing SSH & Linux identity...", style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                    is ConnectionTestState.Success -> {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.CheckCircle,
                                                contentDescription = "Success",
                                                tint = MaterialTheme.colorScheme.tertiary,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Text(
                                                testState.message,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.tertiary
                                            )
                                        }
                                    }
                                    is ConnectionTestState.Failure -> {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.Error,
                                                contentDescription = "Failed",
                                                tint = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Text(
                                                testState.message,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.error
                                            )
                                        }
                                    }
                                }
                            }

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Button(
                                    onClick = { onConnect(profile) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("connect_profile_${profile.id}")
                                ) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.size(4.dp))
                                    Text(stringResource(R.string.action_connect))
                                }
                                FilledTonalButton(
                                    onClick = { onTest(profile) },
                                    modifier = Modifier.testTag("test_profile_${profile.id}")
                                ) {
                                    Icon(Icons.Default.NetworkCheck, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.size(4.dp))
                                    Text(stringResource(R.string.action_test))
                                }
                            }

                            Row(
                                horizontalArrangement = Arrangement.End,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                IconButton(
                                    onClick = { editingProfile = profile },
                                    modifier = Modifier.testTag("edit_profile_${profile.id}")
                                ) {
                                    Icon(Icons.Default.Edit, contentDescription = stringResource(R.string.action_edit))
                                }
                                IconButton(
                                    onClick = { onDuplicate(profile) },
                                    modifier = Modifier.testTag("duplicate_profile_${profile.id}")
                                ) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = stringResource(R.string.action_duplicate))
                                }
                                IconButton(
                                    onClick = { onDelete(profile) },
                                    modifier = Modifier.testTag("delete_profile_${profile.id}")
                                ) {
                                    Icon(
                                        Icons.Default.Delete,
                                        contentDescription = stringResource(R.string.action_delete),
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.small
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(13.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ConnectionEditorView(
    initial: ConnectionProfileEntity?,
    onDismiss: () -> Unit,
    onClearHostKey: (Long) -> Unit,
    onSave: (
        existingId: Long,
        displayName: String,
        originalSshText: String,
        sshUser: String,
        host: String,
        port: Int,
        authType: AuthType,
        importedKeyBytes: ByteArray?,
        importedKeyLabel: String?,
        existingKeySecretId: String?,
        keyPassphrase: String?,
        existingKeyPassphraseId: String?,
        passwordPlain: String?,
        existingPasswordSecretId: String?,
        existingHostKeyFingerprint: String?,
        existingHostKeyAlgorithm: String?
    ) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    var rawSshInput by remember { mutableStateOf(initial?.originalSshText.orEmpty()) }
    var parseMessage by remember { mutableStateOf<String?>(null) }
    var parseError by remember { mutableStateOf<String?>(null) }

    var displayName by remember { mutableStateOf(initial?.displayName.orEmpty()) }
    var sshUser by remember { mutableStateOf(initial?.sshUser ?: "root") }
    var host by remember { mutableStateOf(initial?.host.orEmpty()) }
    var portInput by remember { mutableStateOf((initial?.port ?: 22).toString()) }
    var authType by remember { mutableStateOf(initial?.authTypeEnum() ?: AuthType.PRIVATE_KEY) }

    var importedKeyBytes by remember { mutableStateOf<ByteArray?>(null) }
    var importedKeyLabel by remember { mutableStateOf(initial?.privateKeyLabel) }
    var keyHintFromCommand by remember { mutableStateOf<String?>(null) }
    var keyPassphrase by remember { mutableStateOf("") }
    var passwordPlain by remember { mutableStateOf("") }
    var hostKeyFp by remember { mutableStateOf(initial?.hostKeyFingerprint) }
    var hostKeyAlg by remember { mutableStateOf(initial?.hostKeyAlgorithm) }
    var formError by remember { mutableStateOf<String?>(null) }

    val keyPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (bytes != null && bytes.isNotEmpty()) {
                    importedKeyBytes = bytes
                    val fileName = resolveFileName(context, uri) ?: "imported_key"
                    importedKeyLabel = fileName
                    formError = null
                } else {
                    formError = "Selected key file is empty."
                }
            }.onFailure {
                formError = "Could not read key file: ${it.message}"
            }
        }
    }

    fun applyParsedSsh(raw: String) {
        val result = SshCommandParser.parseSshConnection(raw)
        result.fold(
            onSuccess = { parsed ->
                sshUser = parsed.user
                host = parsed.host
                portInput = parsed.port.toString()
                if (displayName.isBlank()) {
                    displayName = if (parsed.host.endsWith(".vast.ai", ignoreCase = true)) {
                        "Vast GPU (${parsed.port})"
                    } else {
                        parsed.host
                    }
                }
                if (parsed.identityFileHint != null) {
                    keyHintFromCommand = parsed.identityFileHint
                    authType = AuthType.PRIVATE_KEY
                }
                parseError = null
                parseMessage = "Parsed ${parsed.user}@${parsed.host}:${parsed.port}"
            },
            onFailure = { err ->
                parseMessage = null
                parseError = err.message
            }
        )
    }

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = if (initial == null) "New GPU Host" else "Edit Host Profile",
                    style = MaterialTheme.typography.headlineSmall
                )
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }

            // Paste SSH Command / Vast URL card
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Quick Paste SSH Command or Vast ssh:// URL", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(
                        value = rawSshInput,
                        onValueChange = {
                            rawSshInput = it
                            if (it.isNotBlank()) applyParsedSsh(it)
                        },
                        label = { Text("ssh -p 12345 root@ssh4.vast.ai or ssh://...") },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFamily),
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("ssh_paste_input")
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            onClick = {
                                val pasted = clipboard.getText()?.text.orEmpty()
                                if (pasted.isNotBlank()) {
                                    rawSshInput = pasted
                                    applyParsedSsh(pasted)
                                }
                            },
                            modifier = Modifier.testTag("paste_clipboard_button")
                        ) {
                            Text("Paste from Clipboard")
                        }
                        OutlinedButton(
                            onClick = { applyParsedSsh(rawSshInput) },
                            enabled = rawSshInput.isNotBlank(),
                            modifier = Modifier.testTag("parse_ssh_button")
                        ) {
                            Text("Parse")
                        }
                    }
                    parseMessage?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                    }
                    parseError?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }

            OutlinedTextField(
                value = displayName,
                onValueChange = { displayName = it },
                label = { Text("Display Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("profile_name_input")
            )

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = sshUser,
                    onValueChange = { sshUser = it },
                    label = { Text("SSH User") },
                    singleLine = true,
                    modifier = Modifier.weight(1f).testTag("profile_user_input")
                )
                OutlinedTextField(
                    value = portInput,
                    onValueChange = { portInput = it.filter { ch -> ch.isDigit() } },
                    label = { Text("Port") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(0.7f).testTag("profile_port_input")
                )
            }

            OutlinedTextField(
                value = host,
                onValueChange = { host = it },
                label = { Text("Hostname or IP") },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = JetBrainsMonoFamily),
                modifier = Modifier.fillMaxWidth().testTag("profile_host_input")
            )

            // Auth method selector
            Text("Authentication", style = MaterialTheme.typography.titleMedium)
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                AuthType.entries.forEachIndexed { idx, type ->
                    SegmentedButton(
                        selected = authType == type,
                        onClick = { authType = type },
                        shape = SegmentedButtonDefaults.itemShape(idx, AuthType.entries.size),
                        modifier = Modifier.testTag("auth_type_${type.name.lowercase()}")
                    ) {
                        Text(type.displayLabel)
                    }
                }
            }

            if (authType == AuthType.PRIVATE_KEY) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (keyHintFromCommand != null && importedKeyBytes == null && initial?.privateKeySecretId == null) {
                            Text(
                                "Command referenced '$keyHintFromCommand'. Import that key file into Android encrypted storage:",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        val keyStatus = when {
                            importedKeyBytes != null -> "Ready to encrypt: ${importedKeyLabel ?: "private_key"} (${importedKeyBytes!!.size} bytes)"
                            initial?.privateKeySecretId != null -> "Encrypted key stored: ${importedKeyLabel ?: "imported_key"}"
                            else -> "No private key imported yet."
                        }
                        Text(keyStatus, style = MaterialTheme.typography.bodyMedium)
                        FilledTonalButton(
                            onClick = { keyPicker.launch(arrayOf("*/*")) },
                            modifier = Modifier.testTag("import_key_button")
                        ) {
                            Icon(Icons.Default.FileOpen, contentDescription = null)
                            Spacer(Modifier.size(8.dp))
                            Text("Import SSH Private Key")
                        }
                        OutlinedTextField(
                            value = keyPassphrase,
                            onValueChange = { keyPassphrase = it },
                            label = {
                                Text(
                                    if (initial?.keyPassphraseSecretId != null) {
                                        "Key Passphrase (leave blank to keep stored)"
                                    } else {
                                        "Key Passphrase (Optional)"
                                    }
                                )
                            },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth().testTag("key_passphrase_input")
                        )
                    }
                }
            } else {
                OutlinedTextField(
                    value = passwordPlain,
                    onValueChange = { passwordPlain = it },
                    label = {
                        Text(
                            if (initial?.passwordSecretId != null) {
                                "SSH Password (leave blank to keep stored)"
                            } else {
                                "SSH Password (Keystore-encrypted)"
                            }
                        )
                    },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth().testTag("ssh_password_input")
                )
            }

            if (initial != null && !hostKeyFp.isNullOrBlank()) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth().padding(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Pinned Host Key (${hostKeyAlg ?: "ssh"})", style = MaterialTheme.typography.labelLarge)
                            Text(
                                hostKeyFp!!,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        TextButton(onClick = {
                            onClearHostKey(initial.id)
                            hostKeyFp = null
                            hostKeyAlg = null
                        }) {
                            Text("Reset")
                        }
                    }
                }
            }

            formError?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }

            Button(
                onClick = {
                    val parsedPort = portInput.toIntOrNull()
                    if (host.isBlank()) {
                        formError = "Hostname is required."
                        return@Button
                    }
                    if (parsedPort == null || parsedPort !in 1..65535) {
                        formError = "Port must be between 1 and 65535."
                        return@Button
                    }
                    if (authType == AuthType.PRIVATE_KEY &&
                        importedKeyBytes == null &&
                        initial?.privateKeySecretId == null
                    ) {
                        formError = "Import an SSH private key or switch authentication to Password."
                        return@Button
                    }
                    if (authType == AuthType.PASSWORD &&
                        passwordPlain.isBlank() &&
                        initial?.passwordSecretId == null
                    ) {
                        formError = "Enter an SSH password."
                        return@Button
                    }
                    onSave(
                        initial?.id ?: 0L,
                        displayName,
                        rawSshInput,
                        sshUser,
                        host,
                        parsedPort,
                        authType,
                        importedKeyBytes,
                        importedKeyLabel,
                        initial?.privateKeySecretId,
                        keyPassphrase.ifEmpty { null },
                        initial?.keyPassphraseSecretId,
                        passwordPlain.ifEmpty { null },
                        initial?.passwordSecretId,
                        hostKeyFp,
                        hostKeyAlg
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("save_profile_button")
            ) {
                Text("Save Connection Profile")
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

private fun resolveFileName(context: android.content.Context, uri: Uri): String? {
    return context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        } ?: uri.lastPathSegment?.substringAfterLast('/')
}
