package com.example.ui.screens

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.SavedDeploymentEntity
import com.example.ui.theme.JetBrainsMonoFamily
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeploymentsScreen(
    deployments: List<SavedDeploymentEntity>,
    onReconnectTunnel: (SavedDeploymentEntity) -> Unit,
    onManage: (SavedDeploymentEntity, action: String) -> Unit,
    onEditInLaunchForm: (SavedDeploymentEntity) -> Unit,
    onDelete: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.deployments_title),
                        style = MaterialTheme.typography.headlineMedium
                    )
                    Text(
                        text = "Reconnect tunnels or manage remote workloads without reprovisioning.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (deployments.isEmpty()) {
                item {
                    ElevatedCard(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth().padding(28.dp)
                        ) {
                            Icon(
                                Icons.Default.History,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(44.dp)
                            )
                            Text(
                                text = stringResource(R.string.empty_deployments_title),
                                style = MaterialTheme.typography.titleLarge
                            )
                            Text(
                                text = stringResource(R.string.empty_deployments_body),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(deployments, key = { it.id }) { dep ->
                    ElevatedCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("deployment_card_${dep.id}"),
                        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = dep.spaceId ?: "File Manager Only",
                                        style = MaterialTheme.typography.titleLarge
                                    )
                                    Text(
                                        text = "${dep.connectionNameSnapshot} • ${dep.remoteHostSnapshot}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Surface(
                                    color = if (dep.reachedReady) {
                                        MaterialTheme.colorScheme.tertiaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant
                                    },
                                    shape = MaterialTheme.shapes.small
                                ) {
                                    Text(
                                        text = if (dep.reachedReady) "READY" else "INCOMPLETE",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (dep.reachedReady) {
                                            MaterialTheme.colorScheme.tertiary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }

                            val details = buildString {
                                append(dep.backendEnum().displayLabel)
                                dep.gradioRemotePort?.let { append(" • Space :$it") }
                                dep.filesRemotePort?.let { append(" • Files :$it") }
                                dep.sharedPath?.let { append(" • $it") }
                            }
                            Text(
                                text = details,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                                color = MaterialTheme.colorScheme.secondary
                            )
                            Text(
                                text = "Last run: ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(dep.lastLaunchedAtMs))}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Button(
                                    onClick = { onReconnectTunnel(dep) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("reconnect_dep_${dep.id}")
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.size(4.dp))
                                    Text(stringResource(R.string.action_reconnect_tunnel))
                                }
                                IconButton(onClick = { onEditInLaunchForm(dep) }) {
                                    Icon(Icons.Default.Edit, contentDescription = "Open in Launch Form")
                                }
                                IconButton(onClick = { onDelete(dep.id) }) {
                                    Icon(
                                        Icons.Default.Delete,
                                        contentDescription = "Delete Deployment",
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }

                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                AssistChip(
                                    onClick = { onManage(dep, "status") },
                                    label = { Text("Status") },
                                    leadingIcon = { Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(15.dp)) }
                                )
                                AssistChip(
                                    onClick = { onManage(dep, "logs") },
                                    label = { Text("Logs") },
                                    leadingIcon = { Icon(Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(15.dp)) }
                                )
                                AssistChip(
                                    onClick = { onManage(dep, "restart") },
                                    label = { Text("Restart") },
                                    leadingIcon = { Icon(Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(15.dp)) }
                                )
                                AssistChip(
                                    onClick = { onManage(dep, "stop") },
                                    label = { Text("Stop") },
                                    leadingIcon = { Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(15.dp)) }
                                )
                                if (!dep.bucketId.isNullOrBlank()) {
                                    AssistChip(
                                        onClick = { onManage(dep, "sync_back") },
                                        label = { Text("Sync Back") },
                                        leadingIcon = { Icon(Icons.Default.CloudUpload, contentDescription = null, modifier = Modifier.size(15.dp)) }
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
