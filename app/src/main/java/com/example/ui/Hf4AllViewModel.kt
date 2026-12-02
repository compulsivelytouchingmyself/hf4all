package com.example.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.Hf4AllContainer
import com.example.data.local.ConnectionProfileEntity
import com.example.data.local.SavedDeploymentEntity
import com.example.domain.LaunchValidator
import com.example.model.ActiveSession
import com.example.model.AuthType
import com.example.model.Backend
import com.example.service.SessionUiEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class AppTab {
    CONNECTIONS,
    LAUNCH,
    SESSION,
    DEPLOYMENTS
}

enum class SessionSubTab {
    CONSOLE,
    SPACE,
    FILES
}

sealed interface ConnectionTestState {
    data object Testing : ConnectionTestState
    data class Success(val message: String) : ConnectionTestState
    data class Failure(val message: String) : ConnectionTestState
}

data class LaunchFormState(
    val selectedProfileId: Long? = null,
    val spaceInput: String = "",
    val backend: Backend = Backend.AUTO,
    val imageRefInput: String = "",
    val userEditedImageRef: Boolean = false,
    val gradioPortInput: String = "7860",
    val useXet: Boolean = false,
    val preloadModels: Boolean = false,
    val modelReposInput: String = "",
    val filesEnabled: Boolean = true,
    val sharedPathInput: String = "/data",
    val filesPortInput: String = "3923",
    val reauthenticate: Boolean = false,
    val openPages: Boolean = true,
    val startTunnel: Boolean = true,
    val showBucketSection: Boolean = false,
    val bucketIdInput: String = "",
    val bucketHostPathInput: String = "/opt/hf4all-bucket",
    val validationError: String? = null
) {
    val isFileManagerOnly: Boolean
        get() = spaceInput.trim().isEmpty()
}

class Hf4AllViewModel(private val container: Hf4AllContainer) : ViewModel() {

    private val repository = container.repository
    private val secretVault = container.secretVault
    private val coordinator = container.sessionCoordinator

    val profiles: StateFlow<List<ConnectionProfileEntity>> = repository.profiles
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val deployments: StateFlow<List<SavedDeploymentEntity>> = repository.deployments
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val session: StateFlow<ActiveSession> = coordinator.session
    val uiEvents: SharedFlow<SessionUiEvent> = coordinator.uiEvents

    private val _currentTab = MutableStateFlow(AppTab.CONNECTIONS)
    val currentTab: StateFlow<AppTab> = _currentTab.asStateFlow()

    private val _sessionSubTab = MutableStateFlow(SessionSubTab.CONSOLE)
    val sessionSubTab: StateFlow<SessionSubTab> = _sessionSubTab.asStateFlow()

    private val _launchForm = MutableStateFlow(LaunchFormState())
    val launchForm: StateFlow<LaunchFormState> = _launchForm.asStateFlow()

    private val _testStates = MutableStateFlow<Map<Long, ConnectionTestState>>(emptyMap())
    val testStates: StateFlow<Map<Long, ConnectionTestState>> = _testStates.asStateFlow()

    init {
        viewModelScope.launch {
            profiles.collect { list ->
                if (_launchForm.value.selectedProfileId == null && list.isNotEmpty()) {
                    selectLaunchProfile(list.first())
                }
            }
        }
        viewModelScope.launch {
            uiEvents.collect { ev ->
                if (ev is SessionUiEvent.OpenWebTabs) {
                    _currentTab.value = AppTab.SESSION
                    _sessionSubTab.value = when {
                        ev.openSpace -> SessionSubTab.SPACE
                        ev.openFiles -> SessionSubTab.FILES
                        else -> SessionSubTab.CONSOLE
                    }
                }
            }
        }
    }

    fun selectTab(tab: AppTab) {
        _currentTab.value = tab
    }

    fun selectSessionSubTab(subTab: SessionSubTab) {
        _sessionSubTab.value = subTab
    }

    // --- Connection Profile Management ---

    fun saveConnectionProfile(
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
    ) {
        viewModelScope.launch {
            val keySecretId = if (importedKeyBytes != null && importedKeyBytes.isNotEmpty()) {
                secretVault.storeSecret(importedKeyBytes, existingKeySecretId)
            } else {
                existingKeySecretId
            }

            val passphraseSecretId = if (!keyPassphrase.isNullOrEmpty()) {
                secretVault.storeSecret(keyPassphrase.toByteArray(Charsets.UTF_8), existingKeyPassphraseId)
            } else {
                existingKeyPassphraseId
            }

            val passwordSecretId = if (!passwordPlain.isNullOrEmpty()) {
                secretVault.storeSecret(passwordPlain.toByteArray(Charsets.UTF_8), existingPasswordSecretId)
            } else {
                existingPasswordSecretId
            }

            val entity = ConnectionProfileEntity(
                id = existingId,
                displayName = displayName.trim().ifBlank { "$sshUser@$host" },
                originalSshText = originalSshText.trim(),
                sshUser = sshUser.trim().ifBlank { "root" },
                host = host.trim(),
                port = port,
                authType = authType.name,
                privateKeySecretId = keySecretId,
                privateKeyLabel = importedKeyLabel,
                keyPassphraseSecretId = passphraseSecretId,
                passwordSecretId = passwordSecretId,
                hostKeyFingerprint = existingHostKeyFingerprint,
                hostKeyAlgorithm = existingHostKeyAlgorithm
            )
            val savedId = repository.saveProfile(entity)
            if (_launchForm.value.selectedProfileId == null) {
                repository.getProfile(savedId)?.let { selectLaunchProfile(it) }
            }
        }
    }

    fun duplicateProfile(profile: ConnectionProfileEntity) {
        viewModelScope.launch { repository.duplicateProfile(profile) }
    }

    fun deleteProfile(profile: ConnectionProfileEntity) {
        viewModelScope.launch {
            repository.deleteProfile(profile)
            if (_launchForm.value.selectedProfileId == profile.id) {
                _launchForm.update { it.copy(selectedProfileId = null) }
            }
        }
    }

    fun clearHostKey(profileId: Long) {
        viewModelScope.launch { repository.updateHostKey(profileId, null, null) }
    }

    fun testConnection(profile: ConnectionProfileEntity) {
        viewModelScope.launch {
            _testStates.update { it + (profile.id to ConnectionTestState.Testing) }
            val result = coordinator.testConnection(profile)
            val next = result.fold(
                onSuccess = { ConnectionTestState.Success(it) },
                onFailure = { ConnectionTestState.Failure(it.message ?: "Test failed") }
            )
            _testStates.update { it + (profile.id to next) }
        }
    }

    fun connectAndPrepareLaunch(profile: ConnectionProfileEntity) {
        selectLaunchProfile(profile)
        coordinator.connectProfileOnly(profile)
        _currentTab.value = AppTab.LAUNCH
    }

    // --- Launch Form Updates ---

    fun selectLaunchProfile(profile: ConnectionProfileEntity) {
        _launchForm.update { current ->
            val updatedSpace = if (current.spaceInput.isBlank() && profile.lastSpaceId.isNotBlank()) {
                profile.lastSpaceId
            } else {
                current.spaceInput
            }
            val normalizedSpace = LaunchValidator.normalizeSpace(updatedSpace).getOrNull()
            current.copy(
                selectedProfileId = profile.id,
                backend = profile.lastBackendEnum(),
                spaceInput = updatedSpace,
                imageRefInput = if (!current.userEditedImageRef) {
                    LaunchValidator.suggestedDockerImage(normalizedSpace)
                } else {
                    current.imageRefInput
                },
                gradioPortInput = profile.lastGradioPort.toString(),
                filesPortInput = profile.lastFilesPort.toString(),
                sharedPathInput = profile.lastSharedPath,
                validationError = null
            )
        }
    }

    fun updateSpaceInput(value: String) {
        _launchForm.update { current ->
            val normalized = LaunchValidator.normalizeSpace(value).getOrNull()
            val suggested = LaunchValidator.suggestedDockerImage(normalized)
            current.copy(
                spaceInput = value,
                imageRefInput = if (!current.userEditedImageRef) suggested else current.imageRefInput,
                validationError = null
            )
        }
    }

    fun updateLaunchForm(transform: (LaunchFormState) -> LaunchFormState) {
        _launchForm.update { transform(it).copy(validationError = null) }
    }

    fun populateFormFromDeployment(deployment: SavedDeploymentEntity) {
        _launchForm.update {
            it.copy(
                selectedProfileId = deployment.connectionProfileId,
                spaceInput = deployment.spaceId.orEmpty(),
                backend = deployment.backendEnum(),
                imageRefInput = deployment.imageRef.orEmpty(),
                userEditedImageRef = !deployment.imageRef.isNullOrBlank(),
                gradioPortInput = (deployment.gradioRemotePort ?: 7860).toString(),
                filesEnabled = deployment.filesRemotePort != null,
                sharedPathInput = deployment.sharedPath ?: "/data",
                filesPortInput = (deployment.filesRemotePort ?: 3923).toString(),
                bucketIdInput = deployment.bucketId.orEmpty(),
                bucketHostPathInput = deployment.bucketHostPath ?: "/opt/hf4all-bucket",
                showBucketSection = !deployment.bucketId.isNullOrBlank(),
                validationError = null
            )
        }
        _currentTab.value = AppTab.LAUNCH
    }

    fun submitLaunch() {
        val form = _launchForm.value
        val profile = profiles.value.firstOrNull { it.id == form.selectedProfileId }
        if (profile == null) {
            _launchForm.update { it.copy(validationError = "Select a saved SSH host profile first.") }
            return
        }
        val validated = LaunchValidator.validateLaunchForm(
            connectionId = profile.id,
            sshHost = profile.host,
            spaceInput = form.spaceInput,
            backend = form.backend,
            imageRefInput = form.imageRefInput,
            gradioPortInput = form.gradioPortInput,
            reauthenticate = form.reauthenticate,
            filesEnabled = form.filesEnabled,
            sharedPathInput = form.sharedPathInput,
            filesPortInput = form.filesPortInput,
            preloadModels = form.preloadModels,
            modelReposInput = form.modelReposInput,
            useXet = form.useXet,
            startTunnel = form.startTunnel,
            openPages = form.openPages,
            bucketIdInput = form.bucketIdInput,
            bucketHostPathInput = form.bucketHostPathInput
        )
        validated.fold(
            onSuccess = { (request, resolvedBackend) ->
                _sessionSubTab.value = SessionSubTab.CONSOLE
                _currentTab.value = AppTab.SESSION
                coordinator.launch(profile, request, resolvedBackend)
            },
            onFailure = { err ->
                _launchForm.update { it.copy(validationError = err.message ?: "Invalid launch configuration.") }
            }
        )
    }

    // --- Session & Management Actions ---

    fun respondToPrompt(value: String, isSecret: Boolean) {
        coordinator.submitPromptResponse(value, isSecret)
    }

    fun respondToHostKey(accepted: Boolean) {
        coordinator.respondToHostKey(accepted)
    }

    fun sendFallbackInput(value: String, isSecret: Boolean) {
        coordinator.sendRawFallbackInput(value, isSecret)
    }

    fun disconnectLocal() {
        coordinator.disconnectLocalOnly()
    }

    fun reconnectActiveTunnels() {
        viewModelScope.launch {
            val s = session.value
            val profileId = s.connectionId ?: return@launch
            val depId = s.deploymentId ?: return@launch
            val profile = repository.getProfile(profileId) ?: return@launch
            val deployment = repository.getDeployment(depId) ?: return@launch
            coordinator.reconnectTunnelsOnly(profile, deployment)
        }
    }

    fun reconnectDeploymentTunnels(deployment: SavedDeploymentEntity) {
        viewModelScope.launch {
            val profile = repository.getProfile(deployment.connectionProfileId) ?: return@launch
            _sessionSubTab.value = SessionSubTab.CONSOLE
            _currentTab.value = AppTab.SESSION
            coordinator.reconnectTunnelsOnly(profile, deployment)
        }
    }

    fun runDoctorForActive() {
        viewModelScope.launch {
            val profileId = session.value.connectionId ?: _launchForm.value.selectedProfileId ?: return@launch
            val profile = repository.getProfile(profileId) ?: return@launch
            coordinator.runDoctor(profile)
        }
    }

    fun runStatusForActive() {
        viewModelScope.launch {
            val s = session.value
            val profile = s.connectionId?.let { repository.getProfile(it) } ?: return@launch
            val dep = s.deploymentId?.let { repository.getDeployment(it) } ?: return@launch
            coordinator.runStatus(profile, dep)
        }
    }

    fun toggleLogsForActive() {
        viewModelScope.launch {
            val s = session.value
            val profile = s.connectionId?.let { repository.getProfile(it) } ?: return@launch
            val dep = s.deploymentId?.let { repository.getDeployment(it) } ?: return@launch
            coordinator.toggleRemoteLogs(profile, dep)
        }
    }

    fun runStopForActive(stopFiles: Boolean) {
        viewModelScope.launch {
            val s = session.value
            val profile = s.connectionId?.let { repository.getProfile(it) } ?: return@launch
            val dep = s.deploymentId?.let { repository.getDeployment(it) } ?: return@launch
            coordinator.runStop(profile, dep, stopFiles)
        }
    }

    fun runRestartForActive() {
        viewModelScope.launch {
            val s = session.value
            val profile = s.connectionId?.let { repository.getProfile(it) } ?: return@launch
            val dep = s.deploymentId?.let { repository.getDeployment(it) } ?: return@launch
            coordinator.runRestart(profile, dep)
        }
    }

    fun runSyncBackForActive(bucketId: String, hostDataPath: String) {
        viewModelScope.launch {
            val s = session.value
            val profile = s.connectionId?.let { repository.getProfile(it) } ?: return@launch
            coordinator.runSyncBack(profile, bucketId, hostDataPath)
        }
    }

    fun runManagementOnDeployment(
        deployment: SavedDeploymentEntity,
        action: String,
        stopFiles: Boolean = false
    ) {
        viewModelScope.launch {
            val profile = repository.getProfile(deployment.connectionProfileId) ?: return@launch
            _sessionSubTab.value = SessionSubTab.CONSOLE
            _currentTab.value = AppTab.SESSION
            when (action) {
                "doctor" -> coordinator.runDoctor(profile)
                "status" -> coordinator.runStatus(profile, deployment)
                "logs" -> coordinator.toggleRemoteLogs(profile, deployment)
                "stop" -> coordinator.runStop(profile, deployment, stopFiles)
                "restart" -> coordinator.runRestart(profile, deployment)
                "sync_back" -> {
                    val bid = deployment.bucketId ?: return@launch
                    val path = deployment.bucketHostPath ?: "/opt/hf4all-bucket"
                    coordinator.runSyncBack(profile, bid, path)
                }
            }
        }
    }

    fun deleteDeployment(id: Long) {
        viewModelScope.launch { repository.deleteDeployment(id) }
    }

    fun clearManagementOutput() {
        coordinator.clearManagementOutput()
    }

    fun buildSanitizedLogExport(): String = coordinator.buildSanitizedLogExport()

    class Factory(private val container: Hf4AllContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return Hf4AllViewModel(container) as T
        }
    }
}
