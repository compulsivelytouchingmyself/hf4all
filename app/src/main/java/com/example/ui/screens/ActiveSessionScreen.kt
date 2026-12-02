package com.example.ui.screens

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.MedicalServices
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Web
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.ActiveSession
import com.example.model.LogLevel
import com.example.model.SessionPhase
import com.example.ui.SessionSubTab
import com.example.ui.components.LoopbackWebTab
import com.example.ui.components.RemotePromptModal
import com.example.ui.theme.JetBrainsMonoFamily

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ActiveSessionScreen(
    session: ActiveSession,
    subTab: SessionSubTab,
    onSelectSubTab: (SessionSubTab) -> Unit,
    onRespondPrompt: (value: String, isSecret: Boolean) -> Unit,
    onRespondHostKey: (accepted: Boolean) -> Unit,
    onSendFallbackInput: (value: String, isSecret: Boolean) -> Unit,
    onReconnectTunnel: () -> Unit,
    onRerunLaunch: () -> Unit,
    onDisconnect: () -> Unit,
    onDoctor: () -> Unit,
    onStatus: () -> Unit,
    onToggleLogs: () -> Unit,
    onStop: (stopFiles: Boolean) -> Unit,
    onRestart: () -> Unit,
    onSyncBack: (bucketId: String, hostDataPath: String) -> Unit,
    onClearManagementOutput: () -> Unit,
    onExportSanitizedLog: () -> String,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    var showStopDialog by remember { mutableStateOf(false) }
    var stopFilesChecked by remember { mutableStateOf(false) }
    var showSyncBackDialog by remember { mutableStateOf(false) }
    var showRawInputBar by remember { mutableStateOf(false) }
    var rawInputText by remember { mutableStateOf("") }
    var rawInputSecret by remember { mutableStateOf(false) }

    if (subTab != SessionSubTab.CONSOLE) {
        BackHandler { onSelectSubTab(SessionSubTab.CONSOLE) }
    }

    session.pendingPrompt?.let { prompt ->
        RemotePromptModal(
            prompt = prompt,
            onRespondPrompt = onRespondPrompt,
            onRespondHostKey = onRespondHostKey
        )
    }

    if (showStopDialog) {
        AlertDialog(
            onDismissRequest = { showStopDialog = false },
            title = { Text("Stop Remote Service") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Stops the remote Space workload while preserving /opt/hf4all-cache and persistent data.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (session.filesForward != null || session.request?.filesEnabled == true) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = stopFilesChecked, onCheckedChange = { stopFilesChecked = it })
                            Text("Also stop the Copyparty file browser")
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    showStopDialog = false
                    onStop(stopFilesChecked)
                }) {
                    Text("Stop Service")
                }
            },
            dismissButton = {
                TextButton(onClick = { showStopDialog = false }) { Text("Cancel") }
            }
        )
    }

    val bucketCfg = session.request?.bucketConfig
    if (showSyncBackDialog && bucketCfg != null && bucketCfg.isEnabled) {
        AlertDialog(
            onDismissRequest = { showSyncBackDialog = false },
            icon = { Icon(Icons.Default.CloudUpload, contentDescription = null) },
            title = { Text("Confirm Bucket Sync Back") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Upload remote host outputs back to Hugging Face Bucket:")
                    Text(
                        "Source: ${bucketCfg.hostDataPath}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily)
                    )
                    Text(
                        "Destination: hf://buckets/${bucketCfg.bucketId}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    showSyncBackDialog = false
                    onSyncBack(bucketCfg.bucketId, bucketCfg.hostDataPath)
                }) {
                    Text("Sync Now")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSyncBackDialog = false }) { Text("Cancel") }
            }
        )
    }

    val spaceUrl = session.gradioForward?.takeIf { it.active }?.localUrl
    val filesUrl = session.filesForward?.takeIf { it.active }?.localUrl

    Column(modifier = modifier.fillMaxSize()) {
        // Sub-tabs: Console | Space | Files
        TabRow(selectedTabIndex = subTab.ordinal) {
            Tab(
                selected = subTab == SessionSubTab.CONSOLE,
                onClick = { onSelectSubTab(SessionSubTab.CONSOLE) },
                text = { Text(stringResource(R.string.tab_overview)) },
                icon = { Icon(Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(18.dp)) },
                modifier = Modifier.testTag("session_tab_console")
            )
            Tab(
                selected = subTab == SessionSubTab.SPACE,
                onClick = { if (spaceUrl != null) onSelectSubTab(SessionSubTab.SPACE) },
                enabled = spaceUrl != null,
                text = { Text(stringResource(R.string.tab_space)) },
                icon = { Icon(Icons.Default.Web, contentDescription = null, modifier = Modifier.size(18.dp)) },
                modifier = Modifier.testTag("session_tab_space")
            )
            Tab(
                selected = subTab == SessionSubTab.FILES,
                onClick = { if (filesUrl != null) onSelectSubTab(SessionSubTab.FILES) },
                enabled = filesUrl != null,
                text = { Text(stringResource(R.string.tab_files)) },
                icon = { Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp)) },
                modifier = Modifier.testTag("session_tab_files")
            )
        }

        when (subTab) {
            SessionSubTab.SPACE -> {
                if (spaceUrl != null) {
                    LoopbackWebTab(
                        url = spaceUrl,
                        title = session.request?.spaceId ?: "Space UI"
                    )
                }
            }
            SessionSubTab.FILES -> {
                if (filesUrl != null) {
                    LoopbackWebTab(
                        url = filesUrl,
                        title = "Files (${session.request?.sharedPath ?: "/data"})"
                    )
                }
            }
            SessionSubTab.CONSOLE -> {
                val logListState = rememberLazyListState()
                LaunchedEffect(session.logLines.size) {
                    if (session.logLines.isNotEmpty()) {
                        logListState.animateScrollToItem(session.logLines.lastIndex)
                    }
                }

                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 840.dp)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        // Phase & Endpoint Summary Card
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = session.request?.spaceId
                                                ?: if (session.request != null) "File Manager Only" else "No Active Session",
                                            style = MaterialTheme.typography.titleLarge
                                        )
                                        if (session.remoteHost.isNotBlank()) {
                                            Text(
                                                text = "${session.remoteUser}@${session.remoteHost}:${session.remoteSshPort} • ${session.resolvedBackend.displayLabel}",
                                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                                                color = MaterialTheme.colorScheme.secondary
                                            )
                                        }
                                    }
                                    PhaseBadge(phase = session.phase)
                                }

                                if (session.phase.stepIndex in 1..6) {
                                    LinearProgressIndicator(
                                        progress = { session.phase.stepIndex / 7f },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }

                                session.compatibilityPanel.hostSummary?.let { gpu ->
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.Memory,
                                            contentDescription = "GPU",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Text(
                                            text = gpu,
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }

                                // Endpoints
                                session.gradioForward?.let { fwd ->
                                    EndpointRow(
                                        label = "Space",
                                        localUrl = if (fwd.active) fwd.localUrl else null,
                                        remoteUrl = fwd.remoteUrl,
                                        remapped = fwd.remappedFromCollision,
                                        onOpen = { if (fwd.active) onSelectSubTab(SessionSubTab.SPACE) },
                                        onCopy = { clipboard.setText(AnnotatedString(if (fwd.active) fwd.localUrl else fwd.remoteUrl)) }
                                    )
                                }
                                session.filesForward?.let { fwd ->
                                    EndpointRow(
                                        label = "Files (${session.request?.sharedPath ?: "/data"})",
                                        localUrl = if (fwd.active) fwd.localUrl else null,
                                        remoteUrl = fwd.remoteUrl,
                                        remapped = fwd.remappedFromCollision,
                                        onOpen = { if (fwd.active) onSelectSubTab(SessionSubTab.FILES) },
                                        onCopy = { clipboard.setText(AnnotatedString(if (fwd.active) fwd.localUrl else fwd.remoteUrl)) }
                                    )
                                }
                                session.bucketModeLabel?.let { mode ->
                                    Text(
                                        text = "Bucket: $mode",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                }
                            }
                        }

                        // GPU Compatibility Warnings / Diagnosis Panel
                        if (session.compatibilityPanel.warnings.isNotEmpty() ||
                            session.compatibilityPanel.diagnosisLines.isNotEmpty()
                        ) {
                            Surface(
                                color = MaterialTheme.colorScheme.errorContainer,
                                shape = MaterialTheme.shapes.medium,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                                        Text("GPU Compatibility Panel", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onErrorContainer)
                                    }
                                    (session.compatibilityPanel.warnings + session.compatibilityPanel.diagnosisLines).forEach { msg ->
                                        Text(
                                            text = "• $msg",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    }
                                }
                            }
                        }

                        // Error Recovery Card
                        session.error?.let { err ->
                            Surface(
                                color = MaterialTheme.colorScheme.errorContainer,
                                shape = MaterialTheme.shapes.medium,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(Icons.Default.Error, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                                        Text(
                                            text = buildString {
                                                append(err.category.label)
                                                if (err.exitCode != null) append(" (exit ${err.exitCode})")
                                            },
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    }
                                    Text(
                                        text = err.message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (session.deploymentId != null) {
                                            FilledTonalButton(onClick = onReconnectTunnel) {
                                                Text("Reconnect Tunnel")
                                            }
                                        }
                                        OutlinedButton(onClick = onRerunLaunch) {
                                            Text("Retry Launch")
                                        }
                                    }
                                }
                            }
                        }

                        // Management & Control Action Chips
                        if (session.connectionId != null) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                if (session.deploymentId != null) {
                                    AssistChip(
                                        onClick = onReconnectTunnel,
                                        label = { Text(stringResource(R.string.action_reconnect_tunnel)) },
                                        leadingIcon = { Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                        modifier = Modifier.testTag("action_reconnect_tunnel")
                                    )
                                    AssistChip(
                                        onClick = onStatus,
                                        label = { Text(stringResource(R.string.action_status)) },
                                        leadingIcon = { Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                        modifier = Modifier.testTag("action_status")
                                    )
                                    AssistChip(
                                        onClick = onToggleLogs,
                                        label = { Text(if (session.logsStreaming) "Stop Logs" else stringResource(R.string.action_logs)) },
                                        leadingIcon = { Icon(Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                        modifier = Modifier.testTag("action_logs")
                                    )
                                    AssistChip(
                                        onClick = onRestart,
                                        label = { Text(stringResource(R.string.action_restart)) },
                                        leadingIcon = { Icon(Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                        modifier = Modifier.testTag("action_restart")
                                    )
                                    AssistChip(
                                        onClick = { showStopDialog = true },
                                        label = { Text(stringResource(R.string.action_stop)) },
                                        leadingIcon = { Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                        modifier = Modifier.testTag("action_stop")
                                    )
                                }
                                AssistChip(
                                    onClick = onDoctor,
                                    label = { Text(stringResource(R.string.action_doctor)) },
                                    leadingIcon = { Icon(Icons.Default.MedicalServices, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                    modifier = Modifier.testTag("action_doctor")
                                )
                                if (bucketCfg != null && bucketCfg.isEnabled) {
                                    AssistChip(
                                        onClick = { showSyncBackDialog = true },
                                        label = { Text(stringResource(R.string.action_sync_back)) },
                                        leadingIcon = { Icon(Icons.Default.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                        modifier = Modifier.testTag("action_sync_back")
                                    )
                                }
                                AssistChip(
                                    onClick = onDisconnect,
                                    label = { Text(stringResource(R.string.action_disconnect)) },
                                    leadingIcon = { Icon(Icons.Default.LinkOff, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                    modifier = Modifier.testTag("action_disconnect")
                                )
                                AssistChip(
                                    onClick = {
                                        val exported = onExportSanitizedLog()
                                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(Intent.EXTRA_SUBJECT, "HF4All Sanitized Session Log")
                                            putExtra(Intent.EXTRA_TEXT, exported)
                                        }
                                        context.startActivity(Intent.createChooser(shareIntent, "Export Sanitized Log"))
                                    },
                                    label = { Text(stringResource(R.string.action_export_log)) },
                                    leadingIcon = { Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                    modifier = Modifier.testTag("action_export_log")
                                )
                                AssistChip(
                                    onClick = { showRawInputBar = !showRawInputBar },
                                    label = { Text("PTY Input") }
                                )
                            }
                        }

                        // Management Output Panel
                        session.activeManagementOutput?.let { mgmtOut ->
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text("Remote Command Output", style = MaterialTheme.typography.labelLarge)
                                        TextButton(onClick = onClearManagementOutput) { Text("Dismiss") }
                                    }
                                    Text(
                                        text = mgmtOut,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily)
                                    )
                                }
                            }
                        }

                        if (session.managementRunning) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Text("Running remote management command...", style = MaterialTheme.typography.bodySmall)
                            }
                        }

                        // Live Scrollable Monospace Log Console
                        Surface(
                            color = MaterialTheme.colorScheme.background,
                            shape = MaterialTheme.shapes.medium,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                        ) {
                            if (session.logLines.isEmpty()) {
                                Box(
                                    modifier = Modifier.fillMaxSize().padding(24.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "Launch a Space or reconnect a saved deployment to stream live output here.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            } else {
                                LazyColumn(
                                    state = logListState,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(10.dp)
                                        .testTag("session_log_list"),
                                    verticalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    items(session.logLines, key = { it.id }) { line ->
                                        val color = when (line.level) {
                                            LogLevel.SUCCESS -> MaterialTheme.colorScheme.tertiary
                                            LogLevel.ERROR -> MaterialTheme.colorScheme.error
                                            LogLevel.WARNING -> MaterialTheme.colorScheme.primary
                                            LogLevel.STATUS -> MaterialTheme.colorScheme.secondary
                                            else -> MaterialTheme.colorScheme.onSurface
                                        }
                                        Text(
                                            text = line.text,
                                            color = color,
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily)
                                        )
                                    }
                                }
                            }
                        }

                        // Temporary Raw PTY Fallback Input Bar (prevents deadlocks on unexpected prompts)
                        if (showRawInputBar) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                OutlinedTextField(
                                    value = rawInputText,
                                    onValueChange = { rawInputText = it },
                                    label = { Text(if (rawInputSecret) "Secret PTY reply" else "Raw PTY reply") },
                                    singleLine = true,
                                    visualTransformation = if (rawInputSecret) {
                                        PasswordVisualTransformation()
                                    } else {
                                        VisualTransformation.None
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = { rawInputSecret = !rawInputSecret }) {
                                    Text(if (rawInputSecret) "Secret" else "Plain")
                                }
                                IconButton(
                                    onClick = {
                                        onSendFallbackInput(rawInputText, rawInputSecret)
                                        rawInputText = ""
                                    }
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send to PTY")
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
private fun PhaseBadge(phase: SessionPhase) {
    val (bg, fg) = when (phase) {
        SessionPhase.READY -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.tertiary
        SessionPhase.FAILED -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.error
        SessionPhase.WAITING_FOR_INPUT -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.primary
        SessionPhase.IDLE, SessionPhase.DISCONNECTED ->
            MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.secondary
    }
    Surface(color = bg, shape = MaterialTheme.shapes.small) {
        Text(
            text = phase.displayLabel,
            style = MaterialTheme.typography.labelMedium,
            color = fg,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
        )
    }
}

@Composable
private fun EndpointRow(
    label: String,
    localUrl: String?,
    remoteUrl: String,
    remapped: Boolean,
    onOpen: () -> Unit,
    onCopy: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.small)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                text = localUrl ?: "$remoteUrl (remote only)",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                color = if (localUrl != null) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurface
            )
            if (remapped) {
                Text(
                    text = "Local port shifted due to collision (remote $remoteUrl)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
        Row {
            if (localUrl != null) {
                TextButton(onClick = onOpen) { Text("Open") }
            }
            IconButton(onClick = onCopy) {
                Icon(Icons.Default.ContentCopy, contentDescription = "Copy URL", modifier = Modifier.size(18.dp))
            }
        }
    }
}
