package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.model.RemotePrompt
import com.example.ui.theme.JetBrainsMonoFamily

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RemotePromptModal(
    prompt: RemotePrompt,
    onRespondPrompt: (value: String, isSecret: Boolean) -> Unit,
    onRespondHostKey: (accepted: Boolean) -> Unit
) {
    when (prompt) {
        is RemotePrompt.HostKeyConfirmPrompt -> {
            val isMismatch = prompt.previousFingerprint != null
            AlertDialog(
                onDismissRequest = { onRespondHostKey(false) },
                icon = {
                    Icon(
                        imageVector = if (isMismatch) Icons.Default.Warning else Icons.Default.Security,
                        contentDescription = "SSH Host Key Verification",
                        tint = if (isMismatch) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                    )
                },
                title = {
                    Text(if (isMismatch) "Host Key Changed" else "Verify SSH Host Key")
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(prompt.message, style = MaterialTheme.typography.bodyMedium)
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    "${prompt.host}:${prompt.port} (${prompt.algorithm})",
                                    style = MaterialTheme.typography.labelLarge
                                )
                                Text(
                                    prompt.fingerprint,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                                    color = MaterialTheme.colorScheme.secondary
                                )
                                if (prompt.previousFingerprint != null) {
                                    Text(
                                        "Previous: ${prompt.previousFingerprint}",
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = { onRespondHostKey(true) },
                        colors = if (isMismatch) {
                            ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                        } else {
                            ButtonDefaults.buttonColors()
                        },
                        modifier = Modifier.testTag("hostkey_trust_button")
                    ) {
                        Text(if (isMismatch) "Replace & Trust" else "Trust Host Key")
                    }
                },
                dismissButton = {
                    OutlinedButton(
                        onClick = { onRespondHostKey(false) },
                        modifier = Modifier.testTag("hostkey_reject_button")
                    ) {
                        Text("Reject")
                    }
                }
            )
        }

        is RemotePrompt.HfTokenPrompt -> {
            var token by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = {},
                icon = { Icon(Icons.Default.Key, contentDescription = "Hugging Face Token") },
                title = { Text("Hugging Face Login") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(prompt.message, style = MaterialTheme.typography.bodyMedium)
                        OutlinedTextField(
                            value = token,
                            onValueChange = { token = it },
                            label = { Text("HF Access Token (hf_...)") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("prompt_hf_token_input")
                        )
                        Text(
                            "Sent directly to the remote SSH PTY. Never logged or saved in deployment records.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = { onRespondPrompt(token.trim(), true) },
                        enabled = token.isNotBlank(),
                        modifier = Modifier.testTag("prompt_hf_token_submit")
                    ) {
                        Text("Authenticate")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { onRespondPrompt("", true) }) {
                        Text("Cancel")
                    }
                }
            )
        }

        is RemotePrompt.CivitaiTokenPrompt -> {
            var token by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { onRespondPrompt("", true) },
                icon = { Icon(Icons.Default.Key, contentDescription = "Civitai Token") },
                title = { Text("Optional Civitai Token") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(prompt.message, style = MaterialTheme.typography.bodyMedium)
                        OutlinedTextField(
                            value = token,
                            onValueChange = { token = it },
                            label = { Text("Civitai API Token (Optional)") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("prompt_civitai_token_input")
                        )
                        Text(
                            "Leave blank to skip. Never logged or persisted on Android.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = { onRespondPrompt(token.trim(), true) },
                        modifier = Modifier.testTag("prompt_civitai_submit")
                    ) {
                        Text(if (token.isBlank()) "Skip" else "Send Token")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { onRespondPrompt("", true) }) {
                        Text("Skip")
                    }
                }
            )
        }

        is RemotePrompt.ModelSelectionPrompt -> {
            var customRepos by remember { mutableStateOf(prompt.detectedModels.joinToString("\n")) }
            AlertDialog(
                onDismissRequest = {},
                icon = { Icon(Icons.Default.Storage, contentDescription = "Model Preload") },
                title = { Text("Preload Models") },
                text = {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.verticalScroll(rememberScrollState())
                    ) {
                        if (prompt.detectedModels.isNotEmpty()) {
                            Text(
                                "Detected ${prompt.detectedModels.size} Hugging Face model repo(s):",
                                style = MaterialTheme.typography.labelLarge
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                prompt.detectedModels.forEach { repo ->
                                    AssistChip(onClick = {}, label = { Text(repo) })
                                }
                            }
                        } else {
                            Text(
                                "No model repositories were auto-detected. Enter owner/name repos below or skip.",
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                        OutlinedTextField(
                            value = customRepos,
                            onValueChange = { customRepos = it },
                            label = { Text("Model repos (one per line or comma-separated)") },
                            minLines = 3,
                            maxLines = 6,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("prompt_models_input")
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            val normalized = customRepos
                                .split(Regex("[\\s,]+"))
                                .filter { it.isNotBlank() }
                                .joinToString(",")
                            onRespondPrompt(normalized, false)
                        },
                        modifier = Modifier.testTag("prompt_models_confirm")
                    ) {
                        Text(if (customRepos.isBlank()) "Skip" else "Preload Selected")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { onRespondPrompt("none", false) }) {
                        Text("Skip Preload")
                    }
                }
            )
        }

        is RemotePrompt.CompatibilityConfirmPrompt -> {
            AlertDialog(
                onDismissRequest = { onRespondPrompt("n", false) },
                icon = {
                    Icon(
                        Icons.Default.Warning,
                        contentDescription = "GPU Compatibility Warning",
                        tint = MaterialTheme.colorScheme.error
                    )
                },
                title = { Text("GPU / CUDA Compatibility Notice") },
                text = {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.verticalScroll(rememberScrollState())
                    ) {
                        Text(prompt.message, style = MaterialTheme.typography.bodyMedium)
                        prompt.warnings.forEach { w ->
                            Surface(
                                color = MaterialTheme.colorScheme.errorContainer,
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = w,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(8.dp)
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = { onRespondPrompt("y", false) },
                        modifier = Modifier.testTag("prompt_compat_continue")
                    ) {
                        Text("Continue Anyway")
                    }
                },
                dismissButton = {
                    OutlinedButton(
                        onClick = { onRespondPrompt("n", false) },
                        modifier = Modifier.testTag("prompt_compat_cancel")
                    ) {
                        Text("Cancel Launch")
                    }
                }
            )
        }

        is RemotePrompt.RawFallbackPrompt -> {
            var input by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = {},
                title = { Text("Remote Host Input Requested") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(prompt.message, style = MaterialTheme.typography.bodyMedium)
                        OutlinedTextField(
                            value = input,
                            onValueChange = { input = it },
                            label = { Text("Response") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                },
                confirmButton = {
                    Button(onClick = { onRespondPrompt(input, false) }) {
                        Text("Send")
                    }
                }
            )
        }
    }
}
