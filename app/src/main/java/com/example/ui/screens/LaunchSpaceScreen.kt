package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.ConnectionProfileEntity
import com.example.domain.LaunchValidator
import com.example.model.Backend
import com.example.ui.LaunchFormState
import com.example.ui.theme.JetBrainsMonoFamily

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LaunchSpaceScreen(
    profiles: List<ConnectionProfileEntity>,
    form: LaunchFormState,
    onSelectProfile: (ConnectionProfileEntity) -> Unit,
    onUpdateSpace: (String) -> Unit,
    onUpdateForm: ((LaunchFormState) -> LaunchFormState) -> Unit,
    onGoToConnections: () -> Unit,
    onLaunch: () -> Unit,
    modifier: Modifier = Modifier
) {
    val selectedProfile = profiles.firstOrNull { it.id == form.selectedProfileId }
    val resolvedBackend = selectedProfile?.let {
        LaunchValidator.resolveBackend(form.backend, it.host)
    } ?: if (form.backend == Backend.NATIVE) Backend.NATIVE else Backend.DOCKER
    val normalizedSpaceResult = remember(form.spaceInput) {
        LaunchValidator.normalizeSpace(form.spaceInput)
    }
    var profileMenuExpanded by remember { mutableStateOf(false) }

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Mode Header
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    Text(
                        text = stringResource(R.string.launch_title),
                        style = MaterialTheme.typography.headlineMedium
                    )
                    Text(
                        text = if (form.isFileManagerOnly) {
                            "Leave Space blank to start remote Copyparty only"
                        } else {
                            "Automated remote Linux GPU provisioning over SSH"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Surface(
                    color = if (form.isFileManagerOnly) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        MaterialTheme.colorScheme.primaryContainer
                    },
                    shape = MaterialTheme.shapes.small
                ) {
                    Text(
                        text = if (form.isFileManagerOnly) {
                            stringResource(R.string.launch_mode_files_only)
                        } else {
                            stringResource(R.string.launch_mode_space)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (form.isFileManagerOnly) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }

            // SSH Profile Dropdown
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Target GPU Host", style = MaterialTheme.typography.titleMedium)
                    if (profiles.isEmpty()) {
                        Text(
                            "Add an SSH host profile first before launching.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(onClick = onGoToConnections) {
                            Text("Go to Hosts")
                        }
                    } else {
                        ExposedDropdownMenuBox(
                            expanded = profileMenuExpanded,
                            onExpandedChange = { profileMenuExpanded = it }
                        ) {
                            OutlinedTextField(
                                value = selectedProfile?.let { "${it.displayName} (${it.sshUser}@${it.host}:${it.port})" }
                                    ?: "Select SSH host",
                                onValueChange = {},
                                readOnly = true,
                                label = { Text("SSH Connection Profile") },
                                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = profileMenuExpanded) },
                                modifier = Modifier
                                    .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                                    .fillMaxWidth()
                                    .testTag("launch_profile_dropdown")
                            )
                            ExposedDropdownMenu(
                                expanded = profileMenuExpanded,
                                onDismissRequest = { profileMenuExpanded = false }
                            ) {
                                profiles.forEach { profile ->
                                    DropdownMenuItem(
                                        text = {
                                            Column {
                                                Text(profile.displayName, style = MaterialTheme.typography.titleSmall)
                                                Text(
                                                    "${profile.sshUser}@${profile.host}:${profile.port}",
                                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily)
                                                )
                                            }
                                        },
                                        onClick = {
                                            onSelectProfile(profile)
                                            profileMenuExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Space Input Card
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Hugging Face Space", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(
                        value = form.spaceInput,
                        onValueChange = onUpdateSpace,
                        label = { Text("Space URL or owner/name (blank = File Manager Only)") },
                        placeholder = { Text("black-forest-labs/FLUX.1-schnell") },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = JetBrainsMonoFamily),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("launch_space_input")
                    )
                    if (!form.isFileManagerOnly) {
                        normalizedSpaceResult.fold(
                            onSuccess = { clean ->
                                if (clean != null) {
                                    Text(
                                        text = "Normalized: $clean  •  Slug: ${LaunchValidator.safeSlug(clean)}",
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                                        color = MaterialTheme.colorScheme.tertiary
                                    )
                                }
                            },
                            onFailure = { err ->
                                Text(
                                    text = err.message.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        )
                    }
                }
            }

            // Space-only Execution Controls (hidden in File Manager Only mode)
            AnimatedVisibility(visible = !form.isFileManagerOnly) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Runtime Backend", style = MaterialTheme.typography.titleMedium)
                            if (form.backend == Backend.AUTO && selectedProfile != null) {
                                Text(
                                    text = "Resolves → ${resolvedBackend.displayLabel}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                            }
                        }

                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            Backend.entries.forEachIndexed { idx, b ->
                                SegmentedButton(
                                    selected = form.backend == b,
                                    onClick = { onUpdateForm { it.copy(backend = b) } },
                                    shape = SegmentedButtonDefaults.itemShape(idx, Backend.entries.size),
                                    modifier = Modifier.testTag("backend_${b.cliValue}")
                                ) {
                                    Text(b.displayLabel)
                                }
                            }
                        }

                        OutlinedTextField(
                            value = form.gradioPortInput,
                            onValueChange = { v ->
                                onUpdateForm { it.copy(gradioPortInput = v.filter(Char::isDigit)) }
                            },
                            label = { Text("Gradio Port (default 7860)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("launch_gradio_port_input")
                        )

                        AnimatedVisibility(visible = resolvedBackend == Backend.DOCKER) {
                            OutlinedTextField(
                                value = form.imageRefInput,
                                onValueChange = { v ->
                                    onUpdateForm { it.copy(imageRefInput = v, userEditedImageRef = true) }
                                },
                                label = { Text("Docker Image Reference") },
                                placeholder = { Text("registry.hf.space/owner-name:latest") },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFamily),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("launch_docker_image_input")
                            )
                        }

                        SwitchRow(
                            title = "Use Xet high-performance downloads",
                            subtitle = "Falls back to standard Hub download on error",
                            checked = form.useXet,
                            onCheckedChange = { c -> onUpdateForm { it.copy(useXet = c) } },
                            tag = "switch_use_xet"
                        )
                        SwitchRow(
                            title = "Pre-download models into persistent cache",
                            subtitle = "Leave list blank to auto-scan Space source (80 GB cap)",
                            checked = form.preloadModels,
                            onCheckedChange = { c -> onUpdateForm { it.copy(preloadModels = c) } },
                            tag = "switch_preload_models"
                        )
                        AnimatedVisibility(visible = form.preloadModels) {
                            OutlinedTextField(
                                value = form.modelReposInput,
                                onValueChange = { v -> onUpdateForm { it.copy(modelReposInput = v) } },
                                label = { Text("Optional Model Repos (comma-separated, blank = auto-scan)") },
                                placeholder = { Text("black-forest-labs/FLUX.1-schnell") },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("launch_model_repos_input")
                            )
                        }
                        SwitchRow(
                            title = "Force Hugging Face reauthentication",
                            subtitle = "Prompts for a fresh HF token on the remote host",
                            checked = form.reauthenticate,
                            onCheckedChange = { c -> onUpdateForm { it.copy(reauthenticate = c) } },
                            tag = "switch_reauth"
                        )
                    }
                }
            }

            // File Browser Card (always shown; required when Space is blank)
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                        Text(
                            text = if (form.isFileManagerOnly) "File Manager (Required)" else "File Browser (Copyparty)",
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                    SwitchRow(
                        title = "Start file browser",
                        subtitle = "Loopback-only Copyparty admin UI for outputs & uploads",
                        checked = form.filesEnabled,
                        onCheckedChange = { c -> onUpdateForm { it.copy(filesEnabled = c) } },
                        tag = "switch_files_enabled"
                    )
                    AnimatedVisibility(visible = form.filesEnabled) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedTextField(
                                value = form.sharedPathInput,
                                onValueChange = { v -> onUpdateForm { it.copy(sharedPathInput = v) } },
                                label = { Text("Shared remote/container folder (default /data)") },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFamily),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("launch_shared_path_input")
                            )
                            OutlinedTextField(
                                value = form.filesPortInput,
                                onValueChange = { v ->
                                    onUpdateForm { it.copy(filesPortInput = v.filter(Char::isDigit)) }
                                },
                                label = { Text("File Browser Port (default 3923)") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("launch_files_port_input")
                            )
                        }
                    }
                }
            }

            // Tunnel & Browser Options
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Local Tunnel & Tabs", style = MaterialTheme.typography.titleMedium)
                    SwitchRow(
                        title = "Start local SSH tunnel",
                        subtitle = "Forwards remote 127.0.0.1 ports to this phone inside a foreground service",
                        checked = form.startTunnel,
                        onCheckedChange = { c -> onUpdateForm { it.copy(startTunnel = c) } },
                        tag = "switch_start_tunnel"
                    )
                    SwitchRow(
                        title = "Open pages automatically",
                        subtitle = "Switches to embedded Space / Files tab as soon as ready",
                        checked = form.openPages,
                        onCheckedChange = { c -> onUpdateForm { it.copy(openPages = c) } },
                        tag = "switch_open_pages"
                    )
                }
            }

            // Optional Advanced Bucket Section
            AnimatedVisibility(visible = !form.isFileManagerOnly) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        TextButton(
                            onClick = { onUpdateForm { it.copy(showBucketSection = !it.showBucketSection) } },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.CloudUpload, contentDescription = null)
                            Spacer(Modifier.size(8.dp))
                            Text(
                                "Advanced: Hugging Face Bucket Sync",
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                imageVector = if (form.showBucketSection) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = null
                            )
                        }
                        AnimatedVisibility(visible = form.showBucketSection) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.padding(top = 8.dp)
                            ) {
                                Text(
                                    "Mounts live via hf-mount if installed remotely; otherwise stages via hf buckets sync (requires Sync Back to upload changes).",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                OutlinedTextField(
                                    value = form.bucketIdInput,
                                    onValueChange = { v -> onUpdateForm { it.copy(bucketIdInput = v) } },
                                    label = { Text("Hugging Face Bucket ID (Optional)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth().testTag("launch_bucket_id_input")
                                )
                                OutlinedTextField(
                                    value = form.bucketHostPathInput,
                                    onValueChange = { v -> onUpdateForm { it.copy(bucketHostPathInput = v) } },
                                    label = { Text("Remote Host Data Path") },
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFamily),
                                    modifier = Modifier.fillMaxWidth().testTag("launch_bucket_path_input")
                                )
                            }
                        }
                    }
                }
            }

            // Validation Error Banner (preserves all completed form fields)
            form.validationError?.let { err ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(12.dp)
                    ) {
                        Icon(
                            Icons.Default.Warning,
                            contentDescription = "Validation error",
                            tint = MaterialTheme.colorScheme.error
                        )
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }

            Button(
                onClick = onLaunch,
                enabled = selectedProfile != null,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .testTag("launch_button")
            ) {
                Icon(Icons.Default.RocketLaunch, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text(
                    text = if (form.isFileManagerOnly) "Launch File Manager" else stringResource(R.string.action_launch),
                    style = MaterialTheme.typography.titleMedium
                )
            }

            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tag: String
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(tag)
        )
    }
}
