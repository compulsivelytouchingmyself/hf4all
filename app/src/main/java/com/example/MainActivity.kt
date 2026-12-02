package com.example

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.model.SessionPhase
import com.example.service.SessionUiEvent
import com.example.ui.AppTab
import com.example.ui.Hf4AllViewModel
import com.example.ui.screens.ActiveSessionScreen
import com.example.ui.screens.ConnectionsScreen
import com.example.ui.screens.DeploymentsScreen
import com.example.ui.screens.LaunchSpaceScreen
import com.example.ui.theme.Hf4AllTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = Hf4AllContainer.getInstance(applicationContext)
        setContent {
            Hf4AllTheme {
                val vm: Hf4AllViewModel = viewModel(factory = Hf4AllViewModel.Factory(container))
                Hf4AllAppRoot(viewModel = vm)
            }
        }
    }
}

@Composable
fun Hf4AllAppRoot(viewModel: Hf4AllViewModel) {
    val context = LocalContext.current
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val deployments by viewModel.deployments.collectAsStateWithLifecycle()
    val session by viewModel.session.collectAsStateWithLifecycle()
    val launchForm by viewModel.launchForm.collectAsStateWithLifecycle()
    val testStates by viewModel.testStates.collectAsStateWithLifecycle()
    val currentTab by viewModel.currentTab.collectAsStateWithLifecycle()
    val sessionSubTab by viewModel.sessionSubTab.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }

    // Request POST_NOTIFICATIONS gracefully on Android 13+ for foreground SSH tunnel status
    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ -> }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    LaunchedEffect(Unit) {
        viewModel.uiEvents.collect { ev ->
            if (ev is SessionUiEvent.ToastMessage) {
                snackbarHostState.showSnackbar(ev.message)
            }
        }
    }

    val navItems = listOf(
        Triple(AppTab.CONNECTIONS, R.string.nav_connections, Icons.Default.Computer),
        Triple(AppTab.LAUNCH, R.string.nav_launch, Icons.Default.RocketLaunch),
        Triple(AppTab.SESSION, R.string.nav_session, Icons.Default.Terminal),
        Triple(AppTab.DEPLOYMENTS, R.string.nav_deployments, Icons.Default.History)
    )

    val hasActiveSessionBadge = session.phase == SessionPhase.READY ||
        session.phase == SessionPhase.WAITING_FOR_INPUT ||
        session.phase.stepIndex in 1..6

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                if (!useRail) {
                    NavigationBar {
                        navItems.forEach { (tab, labelRes, icon) ->
                            NavigationBarItem(
                                selected = currentTab == tab,
                                onClick = { viewModel.selectTab(tab) },
                                icon = {
                                    if (tab == AppTab.SESSION && hasActiveSessionBadge) {
                                        BadgedBox(
                                            badge = {
                                                Badge(
                                                    containerColor = if (session.phase == SessionPhase.READY) {
                                                        MaterialTheme.colorScheme.tertiary
                                                    } else {
                                                        MaterialTheme.colorScheme.primary
                                                    }
                                                )
                                            }
                                        ) {
                                            Icon(icon, contentDescription = stringResource(labelRes))
                                        }
                                    } else {
                                        Icon(icon, contentDescription = stringResource(labelRes))
                                    }
                                },
                                label = { Text(stringResource(labelRes)) },
                                modifier = Modifier.testTag("nav_${tab.name.lowercase()}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail {
                        navItems.forEach { (tab, labelRes, icon) ->
                            NavigationRailItem(
                                selected = currentTab == tab,
                                onClick = { viewModel.selectTab(tab) },
                                icon = {
                                    if (tab == AppTab.SESSION && hasActiveSessionBadge) {
                                        BadgedBox(badge = { Badge() }) {
                                            Icon(icon, contentDescription = stringResource(labelRes))
                                        }
                                    } else {
                                        Icon(icon, contentDescription = stringResource(labelRes))
                                    }
                                },
                                label = { Text(stringResource(labelRes)) },
                                modifier = Modifier.testTag("nav_${tab.name.lowercase()}")
                            )
                        }
                    }
                }

                when (currentTab) {
                    AppTab.CONNECTIONS -> ConnectionsScreen(
                        profiles = profiles,
                        testStates = testStates,
                        connectedProfileId = if (session.sshConnected) session.connectionId else null,
                        onConnect = viewModel::connectAndPrepareLaunch,
                        onTest = viewModel::testConnection,
                        onDuplicate = viewModel::duplicateProfile,
                        onDelete = viewModel::deleteProfile,
                        onClearHostKey = viewModel::clearHostKey,
                        onSaveProfile = viewModel::saveConnectionProfile,
                        modifier = Modifier.weight(1f)
                    )

                    AppTab.LAUNCH -> LaunchSpaceScreen(
                        profiles = profiles,
                        form = launchForm,
                        onSelectProfile = viewModel::selectLaunchProfile,
                        onUpdateSpace = viewModel::updateSpaceInput,
                        onUpdateForm = viewModel::updateLaunchForm,
                        onGoToConnections = { viewModel.selectTab(AppTab.CONNECTIONS) },
                        onLaunch = viewModel::submitLaunch,
                        modifier = Modifier.weight(1f)
                    )

                    AppTab.SESSION -> ActiveSessionScreen(
                        session = session,
                        subTab = sessionSubTab,
                        onSelectSubTab = viewModel::selectSessionSubTab,
                        onRespondPrompt = viewModel::respondToPrompt,
                        onRespondHostKey = viewModel::respondToHostKey,
                        onSendFallbackInput = viewModel::sendFallbackInput,
                        onReconnectTunnel = viewModel::reconnectActiveTunnels,
                        onRerunLaunch = viewModel::submitLaunch,
                        onDisconnect = viewModel::disconnectLocal,
                        onDoctor = viewModel::runDoctorForActive,
                        onStatus = viewModel::runStatusForActive,
                        onToggleLogs = viewModel::toggleLogsForActive,
                        onStop = viewModel::runStopForActive,
                        onRestart = viewModel::runRestartForActive,
                        onSyncBack = viewModel::runSyncBackForActive,
                        onClearManagementOutput = viewModel::clearManagementOutput,
                        onExportSanitizedLog = viewModel::buildSanitizedLogExport,
                        modifier = Modifier.weight(1f)
                    )

                    AppTab.DEPLOYMENTS -> DeploymentsScreen(
                        deployments = deployments,
                        onReconnectTunnel = viewModel::reconnectDeploymentTunnels,
                        onManage = { dep, action -> viewModel.runManagementOnDeployment(dep, action) },
                        onEditInLaunchForm = viewModel::populateFormFromDeployment,
                        onDelete = viewModel::deleteDeployment,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}
