package com.example.service

import com.example.data.local.ConnectionProfileEntity
import com.example.data.local.Hf4AllRepository
import com.example.data.local.SavedDeploymentEntity
import com.example.domain.BootstrapOutputParser
import com.example.domain.LaunchValidator
import com.example.domain.ParsedLineEvent
import com.example.domain.SecretRedactor
import com.example.model.ActiveSession
import com.example.model.AuthType
import com.example.model.Backend
import com.example.model.ErrorCategory
import com.example.model.GpuCompatibilityPanel
import com.example.model.LaunchRequest
import com.example.model.LogLevel
import com.example.model.LogLine
import com.example.model.RemotePrompt
import com.example.model.SessionError
import com.example.model.SessionPhase
import com.example.security.SecretVault
import com.example.ssh.InteractiveChannelHandle
import com.example.ssh.ScriptProvider
import com.example.ssh.SshCredentials
import com.example.ssh.SshTransport
import com.example.ssh.SshTransportException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

sealed interface SessionUiEvent {
    data class OpenWebTabs(val openSpace: Boolean, val openFiles: Boolean) : SessionUiEvent
    data class ToastMessage(val message: String) : SessionUiEvent
}

/**
 * Coordinates SSH connectivity, remote bootstrap execution, interactive prompts,
 * local port forwarding, and management actions. Lives independently of Activity lifecycle
 * so Android activity recreation seamlessly rebinds to the active session.
 */
class SessionCoordinator(
    private val repository: Hf4AllRepository,
    private val secretVault: SecretVault,
    private val scriptProvider: ScriptProvider,
    private val transportFactory: () -> SshTransport,
    private val onForegroundServiceToggle: (active: Boolean) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _session = MutableStateFlow(ActiveSession())
    val session: StateFlow<ActiveSession> = _session.asStateFlow()

    private val _uiEvents = MutableSharedFlow<SessionUiEvent>(extraBufferCapacity = 16)
    val uiEvents: SharedFlow<SessionUiEvent> = _uiEvents.asSharedFlow()

    private val logIdGen = AtomicLong(1L)
    private val redactor = SecretRedactor()

    @Volatile
    private var transport: SshTransport? = null

    @Volatile
    private var connectedProfileId: Long? = null

    @Volatile
    private var activePtyChannel: InteractiveChannelHandle? = null

    @Volatile
    private var activeLogChannel: InteractiveChannelHandle? = null

    @Volatile
    private var hostKeyDecision: CompletableDeferred<Boolean>? = null

    private var activeLaunchJob: Job? = null

    fun launch(profile: ConnectionProfileEntity, request: LaunchRequest, resolvedBackend: Backend) {
        activeLaunchJob?.cancel()
        activeLogChannel?.cancel()
        activeLogChannel = null
        redactor.clear()

        activeLaunchJob = scope.launch {
            val slug = LaunchValidator.safeSlug(request.spaceId)
            val deploymentRecord = SavedDeploymentEntity(
                connectionProfileId = profile.id,
                connectionNameSnapshot = profile.displayName,
                remoteHostSnapshot = profile.host,
                spaceId = request.spaceId,
                slug = slug,
                backend = resolvedBackend.name,
                imageRef = request.imageRef,
                gradioRemotePort = request.gradioPort,
                gradioLocalPort = request.gradioPort,
                filesRemotePort = request.filesPort,
                filesLocalPort = request.filesPort,
                sharedPath = request.sharedPath,
                containerName = if (resolvedBackend == Backend.DOCKER && !request.isFileManagerOnly) "hf4all-$slug" else null,
                filesContainerName = if (resolvedBackend == Backend.DOCKER && request.filesEnabled) "hf4all-files-$slug" else null,
                remoteSourceDir = if (resolvedBackend == Backend.NATIVE && !request.isFileManagerOnly) "/opt/hf4all-spaces/$slug" else null,
                remoteDataDir = request.sharedPath,
                remoteStateFile = "/opt/hf4all-state/$slug.env",
                remoteLogFile = if (resolvedBackend == Backend.NATIVE && !request.isFileManagerOnly) "/opt/hf4all-logs/$slug.log" else "/opt/hf4all-files/copyparty.log",
                remotePidFile = if (resolvedBackend == Backend.NATIVE && !request.isFileManagerOnly) "/opt/hf4all-logs/$slug.pid" else "/opt/hf4all-files/copyparty.pid",
                bucketId = request.bucketConfig?.bucketId?.takeIf { it.isNotBlank() },
                bucketHostPath = request.bucketConfig?.hostDataPath?.takeIf { request.bucketConfig.isEnabled },
                reachedReady = false
            )
            val deploymentId = repository.saveDeployment(deploymentRecord)

            repository.updateLastLaunchDefaults(
                profileId = profile.id,
                backend = request.backend.name,
                spaceId = request.spaceId.orEmpty(),
                gradioPort = request.gradioPort ?: profile.lastGradioPort,
                filesPort = request.filesPort ?: profile.lastFilesPort,
                sharedPath = request.sharedPath ?: profile.lastSharedPath
            )

            _session.value = ActiveSession(
                deploymentId = deploymentId,
                connectionId = profile.id,
                connectionLabel = profile.displayName,
                remoteHost = profile.host,
                remoteUser = profile.sshUser,
                remoteSshPort = profile.port,
                request = request,
                resolvedBackend = resolvedBackend,
                phase = SessionPhase.CONNECTING,
                sshConnected = false,
                logLines = emptyList()
            )
            onForegroundServiceToggle(true)

            try {
                val ssh = ensureConnected(profile)
                appendLog("Connected to ${profile.sshUser}@${profile.host}:${profile.port}", LogLevel.STATUS)

                // Verify Linux host identity before uploading or provisioning
                val (_, idOut) = ssh.execSimple("id -u; uname -s; printf READY")
                if (!idOut.contains("Linux", ignoreCase = true) || !idOut.contains("READY")) {
                    throw SshTransportException(
                        ErrorCategory.REMOTE_COMMAND_FAILURE,
                        "Remote host did not return a Linux identity check (got: ${idOut.take(120)})."
                    )
                }
                appendLog("Verified remote Linux host.", LogLevel.INFO)

                // Optional Hugging Face Bucket preparation before Space bootstrap
                val bucket = request.bucketConfig
                if (bucket != null && bucket.isEnabled) {
                    appendLog("Preparing Hugging Face Bucket '${bucket.bucketId}' at ${bucket.hostDataPath}...", LogLevel.STATUS)
                    uploadManageScript(ssh)
                    val bucketCmd = "bash /tmp/hf4all-manage.sh prepare_bucket " +
                        "${LaunchValidator.posixQuote(bucket.bucketId)} " +
                        LaunchValidator.posixQuote(bucket.hostDataPath)
                    val handle = ssh.startInteractiveExec(bucketCmd, usePty = true) { rawLine ->
                        handleRemoteLine(rawLine)
                    }
                    activePtyChannel = handle
                    val bCode = handle.awaitExitCode()
                    activePtyChannel = null
                    if (bCode != 0) {
                        throw SshTransportException(
                            ErrorCategory.REMOTE_COMMAND_FAILURE,
                            "Bucket setup failed with exit code $bCode."
                        )
                    }
                }

                // Upload remote_bootstrap.sh (LF-normalized, verbatim body)
                updatePhase(SessionPhase.UPLOADING_BOOTSTRAP)
                appendLog("Uploading /tmp/hf4all-bootstrap.sh...", LogLevel.STATUS)
                val bootstrapBytes = LaunchValidator.normalizeScriptLf(scriptProvider.loadBootstrapScript())
                ssh.uploadBytes("/tmp/hf4all-bootstrap.sh", bootstrapBytes, executable = true)
                appendLog("Uploaded bootstrap script (${bootstrapBytes.size} bytes).", LogLevel.INFO)

                // Build exact 10-argument command
                val args = LaunchValidator.buildBootstrapArgs(request, resolvedBackend)
                val command = LaunchValidator.buildBootstrapCommand("/tmp/hf4all-bootstrap.sh", args)
                updatePhase(SessionPhase.REMOTE_SETUP)
                appendLog("Starting remote provisioning (${resolvedBackend.displayLabel})...", LogLevel.STATUS)

                var readyMarkerSeen = false
                var readyFilesOnly = false
                val pty = ssh.startInteractiveExec(command, usePty = true) { rawLine ->
                    val marker = handleRemoteLine(rawLine)
                    if (marker != null) {
                        readyMarkerSeen = true
                        readyFilesOnly = marker.isFilesOnly
                    }
                }
                activePtyChannel = pty
                val exitCode = pty.awaitExitCode()
                activePtyChannel = null

                if (!readyMarkerSeen) {
                    val cat = when {
                        exitCode == -1 -> ErrorCategory.USER_CANCELLED
                        _session.value.logLines.any { it.text.contains("timed out", ignoreCase = true) } ->
                            ErrorCategory.READINESS_TIMEOUT
                        else -> ErrorCategory.SERVICE_EXIT
                    }
                    failSession(
                        category = cat,
                        message = if (exitCode == 0) {
                            "Remote bootstrap exited without emitting HF4ALL_READY / HF4ALL_FILES_READY."
                        } else {
                            "Remote bootstrap exited with status $exitCode."
                        },
                        exitCode = exitCode
                    )
                    return@launch
                }

                _session.update { it.copy(remoteProcessActive = true, pendingPrompt = null) }
                appendLog(
                    if (readyFilesOnly) "Remote File Manager is READY." else "Remote Space is READY.",
                    LogLevel.SUCCESS
                )

                // Start local SSH port forwards if enabled
                bindRequestedTunnels(
                    ssh = ssh,
                    deploymentId = deploymentId,
                    startTunnel = request.startTunnel,
                    openPages = request.openPages,
                    gradioRemotePort = if (request.isFileManagerOnly) null else request.gradioPort,
                    filesRemotePort = if (request.filesEnabled) request.filesPort else null
                )
            } catch (e: CancellationException) {
                activePtyChannel?.cancel()
                activePtyChannel = null
                throw e
            } catch (e: SshTransportException) {
                failSession(e.category, e.message)
            } catch (e: Exception) {
                failSession(ErrorCategory.UNKNOWN, e.message ?: "Unexpected launch failure.")
            }
        }
    }

    /**
     * Reconnects SSH and re-binds local tunnels for a saved deployment WITHOUT rerunning bootstrap.
     */
    fun reconnectTunnelsOnly(profile: ConnectionProfileEntity, deployment: SavedDeploymentEntity) {
        activeLaunchJob?.cancel()
        activeLaunchJob = scope.launch {
            val request = LaunchRequest(
                connectionId = profile.id,
                spaceId = deployment.spaceId,
                backend = deployment.backendEnum(),
                imageRef = deployment.imageRef,
                gradioPort = deployment.gradioRemotePort,
                reauthenticate = false,
                sharedPath = deployment.sharedPath,
                filesPort = deployment.filesRemotePort,
                preloadModels = false,
                modelRepos = emptyList(),
                useXet = false,
                startTunnel = true,
                openPages = true,
                bucketConfig = deployment.bucketId?.let { bid ->
                    com.example.model.BucketConfig(bid, deployment.bucketHostPath ?: "/opt/hf4all-bucket")
                }
            )
            _session.update { current ->
                current.copy(
                    deploymentId = deployment.id,
                    connectionId = profile.id,
                    connectionLabel = profile.displayName,
                    remoteHost = profile.host,
                    remoteUser = profile.sshUser,
                    remoteSshPort = profile.port,
                    request = request,
                    resolvedBackend = deployment.backendEnum(),
                    phase = SessionPhase.CONNECTING,
                    error = null,
                    pendingPrompt = null
                )
            }
            onForegroundServiceToggle(true)
            appendLog("Reconnecting SSH tunnels for ${deployment.spaceId ?: "File Manager Only"} (no reprovisioning)...", LogLevel.STATUS)

            try {
                val ssh = ensureConnected(profile)
                _session.update { it.copy(remoteProcessActive = true) }
                bindRequestedTunnels(
                    ssh = ssh,
                    deploymentId = deployment.id,
                    startTunnel = true,
                    openPages = true,
                    gradioRemotePort = if (deployment.isFileManagerOnly) null else deployment.gradioRemotePort,
                    filesRemotePort = deployment.filesRemotePort
                )
            } catch (e: SshTransportException) {
                failSession(e.category, e.message)
            } catch (e: Exception) {
                failSession(ErrorCategory.CONNECTION_LOST, e.message ?: "Tunnel reconnect failed.")
            }
        }
    }

    fun connectProfileOnly(profile: ConnectionProfileEntity) {
        activeLaunchJob?.cancel()
        activeLaunchJob = scope.launch {
            _session.update {
                it.copy(
                    connectionId = profile.id,
                    connectionLabel = profile.displayName,
                    remoteHost = profile.host,
                    remoteUser = profile.sshUser,
                    remoteSshPort = profile.port,
                    phase = SessionPhase.CONNECTING,
                    error = null
                )
            }
            onForegroundServiceToggle(true)
            try {
                val ssh = ensureConnected(profile)
                val (_, out) = ssh.execSimple("id -u; uname -s; printf READY")
                if (!out.contains("Linux", ignoreCase = true) || !out.contains("READY")) {
                    throw SshTransportException(
                        ErrorCategory.REMOTE_COMMAND_FAILURE,
                        "Host check failed: expected Linux host."
                    )
                }
                appendLog("Connected to ${profile.displayName} (${profile.sshUser}@${profile.host}:${profile.port}).", LogLevel.SUCCESS)
                _session.update { it.copy(phase = SessionPhase.IDLE, sshConnected = true) }
                _uiEvents.tryEmit(SessionUiEvent.ToastMessage("Connected to ${profile.displayName}"))
            } catch (e: SshTransportException) {
                failSession(e.category, e.message)
            } catch (e: Exception) {
                failSession(ErrorCategory.CONNECTION_LOST, e.message ?: "Connection failed.")
            }
        }
    }

    suspend fun testConnection(profile: ConnectionProfileEntity): Result<String> {
        val testTransport = transportFactory()
        return try {
            val creds = resolveCredentials(profile)
            val info = testTransport.connect(
                user = profile.sshUser,
                host = profile.host,
                port = profile.port,
                credentials = creds,
                savedFingerprint = profile.hostKeyFingerprint,
                onVerifyHostKey = { observed, previous ->
                    requestHostKeyApproval(profile.id, observed, previous)
                }
            )
            if (profile.hostKeyFingerprint != info.fingerprint) {
                repository.updateHostKey(profile.id, info.fingerprint, info.algorithm)
            }
            val (_, out) = testTransport.execSimple("id -u; uname -s; printf READY")
            if (!out.contains("Linux", ignoreCase = true) || !out.contains("READY")) {
                Result.failure(IllegalStateException("Non-Linux host response: ${out.take(80)}"))
            } else {
                Result.success("Linux SSH OK (${info.algorithm} ${info.fingerprint.take(22)}...)")
            }
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            testTransport.disconnect()
        }
    }

    /**
     * Closes local SSH transport and local port forwards WITHOUT stopping remote containers/processes.
     */
    fun disconnectLocalOnly() {
        activeLaunchJob?.cancel()
        activePtyChannel?.cancel()
        activePtyChannel = null
        activeLogChannel?.cancel()
        activeLogChannel = null
        transport?.disconnect()
        transport = null
        connectedProfileId = null
        onForegroundServiceToggle(false)
        _session.update {
            it.copy(
                phase = SessionPhase.DISCONNECTED,
                sshConnected = false,
                gradioForward = it.gradioForward?.copy(active = false),
                filesForward = it.filesForward?.copy(active = false),
                pendingPrompt = null,
                logsStreaming = false
            )
        }
        appendLog("Disconnected local SSH session and tunnels (remote services untouched).", LogLevel.STATUS)
    }

    fun submitPromptResponse(value: String, isSecret: Boolean) {
        if (isSecret && value.isNotBlank()) {
            redactor.registerSecret(value)
            appendLog("[local] Submitted secret credential (redacted).", LogLevel.INFO)
        } else if (!isSecret) {
            val preview = value.ifBlank { "<enter>" }
            appendLog("[local] Sent input: $preview", LogLevel.INFO)
        }
        activePtyChannel?.sendInput("$value\n")
        _session.update {
            it.copy(
                pendingPrompt = null,
                phase = if (it.phase == SessionPhase.WAITING_FOR_INPUT) SessionPhase.REMOTE_SETUP else it.phase
            )
        }
    }

    fun sendRawFallbackInput(value: String, isSecret: Boolean = false) {
        submitPromptResponse(value, isSecret)
    }

    fun respondToHostKey(accepted: Boolean) {
        hostKeyDecision?.complete(accepted)
        hostKeyDecision = null
        _session.update { it.copy(pendingPrompt = null) }
    }

    // --- Remote Management Operations (hf4all.sh parity) ---

    fun runDoctor(profile: ConnectionProfileEntity) {
        runManagementCommand(profile, "Doctor") { ssh ->
            uploadManageScript(ssh)
            ssh.execSimple("bash /tmp/hf4all-manage.sh doctor", 20_000L)
        }
    }

    fun runStatus(profile: ConnectionProfileEntity, deployment: SavedDeploymentEntity) {
        runManagementCommand(profile, "Status") { ssh ->
            uploadManageScript(ssh)
            val cmd = listOf(
                "bash",
                "/tmp/hf4all-manage.sh",
                "status",
                deployment.backendEnum().cliValue,
                deployment.slug,
                deployment.gradioRemotePort?.toString().orEmpty(),
                deployment.filesRemotePort?.toString().orEmpty()
            ).joinToString(" ") { LaunchValidator.posixQuote(it) }
            ssh.execSimple(cmd, 15_000L)
        }
    }

    fun toggleRemoteLogs(profile: ConnectionProfileEntity, deployment: SavedDeploymentEntity) {
        if (activeLogChannel != null) {
            activeLogChannel?.cancel()
            activeLogChannel = null
            _session.update { it.copy(logsStreaming = false) }
            appendLog("Stopped streaming remote logs.", LogLevel.INFO)
            return
        }
        scope.launch {
            try {
                val ssh = ensureConnected(profile)
                uploadManageScript(ssh)
                val cmd = "bash /tmp/hf4all-manage.sh logs " +
                    "${LaunchValidator.posixQuote(deployment.backendEnum().cliValue)} " +
                    LaunchValidator.posixQuote(deployment.slug)
                _session.update { it.copy(logsStreaming = true) }
                appendLog("--- Streaming remote logs (tail -n 200) ---", LogLevel.STATUS)
                val handle = ssh.startInteractiveExec(cmd, usePty = false) { line ->
                    appendLog(BootstrapOutputParser.stripAnsi(line), LogLevel.RAW)
                }
                activeLogChannel = handle
                handle.awaitExitCode()
            } catch (e: Exception) {
                appendLog("Log stream ended: ${e.message}", LogLevel.WARNING)
            } finally {
                activeLogChannel = null
                _session.update { it.copy(logsStreaming = false) }
            }
        }
    }

    fun runStop(profile: ConnectionProfileEntity, deployment: SavedDeploymentEntity, stopFiles: Boolean) {
        runManagementCommand(profile, if (stopFiles) "Stop Space & Files" else "Stop Space") { ssh ->
            uploadManageScript(ssh)
            val cmd = "bash /tmp/hf4all-manage.sh stop " +
                "${LaunchValidator.posixQuote(deployment.backendEnum().cliValue)} " +
                "${LaunchValidator.posixQuote(deployment.slug)} " +
                if (stopFiles) "'1'" else "'0'"
            val res = ssh.execSimple(cmd, 25_000L)
            if (res.first == 0) {
                _session.update { it.copy(remoteProcessActive = false) }
            }
            res
        }
    }

    fun runRestart(profile: ConnectionProfileEntity, deployment: SavedDeploymentEntity) {
        scope.launch {
            _session.update { it.copy(managementRunning = true, phase = SessionPhase.STARTING_SERVICE) }
            appendLog("Restarting remote workload (${deployment.slug})...", LogLevel.STATUS)
            try {
                val ssh = ensureConnected(profile)
                uploadManageScript(ssh)
                val cmd = "bash /tmp/hf4all-manage.sh restart " +
                    "${LaunchValidator.posixQuote(deployment.backendEnum().cliValue)} " +
                    "${LaunchValidator.posixQuote(deployment.slug)} " +
                    LaunchValidator.posixQuote((deployment.gradioRemotePort ?: 7860).toString())
                var readySeen = false
                val handle = ssh.startInteractiveExec(cmd, usePty = true) { line ->
                    val marker = handleRemoteLine(line)
                    if (marker != null) readySeen = true
                }
                activePtyChannel = handle
                val code = handle.awaitExitCode()
                activePtyChannel = null
                if (code == 0 && readySeen) {
                    _session.update { it.copy(remoteProcessActive = true, managementRunning = false) }
                    bindRequestedTunnels(
                        ssh = ssh,
                        deploymentId = deployment.id,
                        startTunnel = true,
                        openPages = false,
                        gradioRemotePort = if (deployment.isFileManagerOnly) null else deployment.gradioRemotePort,
                        filesRemotePort = deployment.filesRemotePort
                    )
                    _uiEvents.tryEmit(SessionUiEvent.ToastMessage("Service restarted and tunnels refreshed"))
                } else {
                    failSession(ErrorCategory.SERVICE_EXIT, "Restart failed with exit code $code.", code)
                }
            } catch (e: Exception) {
                failSession(ErrorCategory.REMOTE_COMMAND_FAILURE, e.message ?: "Restart failed.")
            } finally {
                _session.update { it.copy(managementRunning = false) }
            }
        }
    }

    fun runSyncBack(profile: ConnectionProfileEntity, bucketId: String, hostDataPath: String) {
        scope.launch {
            _session.update { it.copy(managementRunning = true) }
            appendLog("Starting Bucket Sync Back: $hostDataPath -> hf://buckets/$bucketId", LogLevel.STATUS)
            try {
                val ssh = ensureConnected(profile)
                uploadManageScript(ssh)
                val cmd = "bash /tmp/hf4all-manage.sh sync_back " +
                    "${LaunchValidator.posixQuote(bucketId)} " +
                    LaunchValidator.posixQuote(hostDataPath)
                val handle = ssh.startInteractiveExec(cmd, usePty = true) { line ->
                    handleRemoteLine(line)
                }
                activePtyChannel = handle
                val code = handle.awaitExitCode()
                activePtyChannel = null
                if (code == 0) {
                    appendLog("Bucket Sync Back completed.", LogLevel.SUCCESS)
                    _uiEvents.tryEmit(SessionUiEvent.ToastMessage("Bucket sync complete"))
                } else {
                    appendLog("Bucket Sync Back exited with code $code.", LogLevel.ERROR)
                }
            } catch (e: Exception) {
                appendLog("Bucket Sync Back failed: ${e.message}", LogLevel.ERROR)
            } finally {
                _session.update { it.copy(managementRunning = false, pendingPrompt = null) }
            }
        }
    }

    fun clearManagementOutput() {
        _session.update { it.copy(activeManagementOutput = null) }
    }

    fun buildSanitizedLogExport(): String {
        val s = _session.value
        val header = buildString {
            appendLine("# HF4All Sanitized Session Log")
            appendLine("Host: ${s.remoteUser}@${s.remoteHost}:${s.remoteSshPort}")
            appendLine("Space: ${s.request?.spaceId ?: "File Manager Only"}")
            appendLine("Backend: ${s.resolvedBackend.displayLabel}")
            appendLine("Phase: ${s.phase.displayLabel}")
            appendLine("---")
        }
        val body = s.logLines.joinToString("\n") { redactor.redact(it.text) }
        return header + body
    }

    // --- Internal helpers ---

    private fun runManagementCommand(
        profile: ConnectionProfileEntity,
        label: String,
        block: suspend (SshTransport) -> Pair<Int, String>
    ) {
        scope.launch {
            _session.update { it.copy(managementRunning = true) }
            try {
                val ssh = ensureConnected(profile)
                val (code, out) = block(ssh)
                val clean = redactor.redact(BootstrapOutputParser.stripAnsi(out))
                appendLog("[$label] (exit $code)\n$clean", if (code == 0) LogLevel.INFO else LogLevel.WARNING)
                _session.update {
                    it.copy(
                        managementRunning = false,
                        activeManagementOutput = "[$label]\n$clean"
                    )
                }
            } catch (e: Exception) {
                appendLog("[$label] Failed: ${e.message}", LogLevel.ERROR)
                _session.update {
                    it.copy(
                        managementRunning = false,
                        activeManagementOutput = "[$label] Error: ${e.message}"
                    )
                }
            }
        }
    }

    private suspend fun ensureConnected(profile: ConnectionProfileEntity): SshTransport {
        val current = transport
        if (current != null && current.isConnected && connectedProfileId == profile.id) {
            _session.update { it.copy(sshConnected = true) }
            return current
        }
        current?.disconnect()

        val next = transportFactory()
        val creds = resolveCredentials(profile)
        val info = next.connect(
            user = profile.sshUser,
            host = profile.host,
            port = profile.port,
            credentials = creds,
            savedFingerprint = profile.hostKeyFingerprint,
            onVerifyHostKey = { observed, previous ->
                requestHostKeyApproval(profile.id, observed, previous)
            }
        )
        if (profile.hostKeyFingerprint != info.fingerprint) {
            repository.updateHostKey(profile.id, info.fingerprint, info.algorithm)
        }
        transport = next
        connectedProfileId = profile.id
        _session.update { it.copy(sshConnected = true) }
        return next
    }

    private suspend fun requestHostKeyApproval(
        profileId: Long,
        observed: com.example.ssh.HostKeyInfo,
        previousFingerprint: String?
    ): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        hostKeyDecision = deferred
        val msg = if (previousFingerprint == null) {
            "First time connecting to ${observed.host}:${observed.port}. Verify and trust this host key fingerprint?"
        } else {
            "WARNING: Host key changed for ${observed.host}:${observed.port}! Only replace if this GPU instance was recreated."
        }
        _session.update {
            it.copy(
                phase = SessionPhase.WAITING_FOR_INPUT,
                pendingPrompt = RemotePrompt.HostKeyConfirmPrompt(
                    message = msg,
                    host = observed.host,
                    port = observed.port,
                    algorithm = observed.algorithm,
                    fingerprint = observed.fingerprint,
                    previousFingerprint = previousFingerprint
                )
            )
        }
        val accepted = deferred.await()
        if (accepted) {
            repository.updateHostKey(profileId, observed.fingerprint, observed.algorithm)
        }
        return accepted
    }

    private fun resolveCredentials(profile: ConnectionProfileEntity): SshCredentials {
        return when (profile.authTypeEnum()) {
            AuthType.PRIVATE_KEY -> {
                val keyId = profile.privateKeySecretId
                    ?: throw SshTransportException(
                        ErrorCategory.AUTH_FAILURE,
                        "No SSH private key imported for '${profile.displayName}'. Edit the profile to import one."
                    )
                val keyBytes = secretVault.readSecretBytes(keyId)
                    ?: throw SshTransportException(
                        ErrorCategory.AUTH_FAILURE,
                        "Encrypted SSH private key is missing from Android Keystore vault."
                    )
                val passphrase = profile.keyPassphraseSecretId?.let { secretVault.readSecretBytes(it) }
                SshCredentials.PrivateKey(
                    keyBytes = keyBytes,
                    passphrase = passphrase,
                    keyName = profile.privateKeyLabel ?: "hf4all_key"
                )
            }
            AuthType.PASSWORD -> {
                val passId = profile.passwordSecretId
                    ?: throw SshTransportException(
                        ErrorCategory.AUTH_FAILURE,
                        "No SSH password stored for '${profile.displayName}'."
                    )
                val passBytes = secretVault.readSecretBytes(passId)
                    ?: throw SshTransportException(
                        ErrorCategory.AUTH_FAILURE,
                        "Encrypted SSH password is missing from Android Keystore vault."
                    )
                SshCredentials.Password(passBytes.toString(Charsets.UTF_8))
            }
        }
    }

    private suspend fun uploadManageScript(ssh: SshTransport) {
        val bytes = LaunchValidator.normalizeScriptLf(scriptProvider.loadManageScript())
        ssh.uploadBytes("/tmp/hf4all-manage.sh", bytes, executable = true)
    }

    private suspend fun bindRequestedTunnels(
        ssh: SshTransport,
        deploymentId: Long,
        startTunnel: Boolean,
        openPages: Boolean,
        gradioRemotePort: Int?,
        filesRemotePort: Int?
    ) {
        ssh.stopAllPortForwards()
        if (!startTunnel) {
            repository.updateDeploymentReady(deploymentId, true, gradioRemotePort, filesRemotePort)
            _session.update {
                it.copy(
                    phase = SessionPhase.READY,
                    gradioForward = gradioRemotePort?.let { rp ->
                        com.example.model.PortForwardState(rp, rp, active = false)
                    },
                    filesForward = filesRemotePort?.let { rp ->
                        com.example.model.PortForwardState(rp, rp, active = false)
                    }
                )
            }
            appendLog("Local tunneling disabled. Services remain bound to remote 127.0.0.1.", LogLevel.INFO)
            return
        }

        updatePhase(SessionPhase.STARTING_TUNNELS)
        val gradioFwd = gradioRemotePort?.let { rp ->
            val state = ssh.startLocalPortForward(rp, rp)
            if (state.remappedFromCollision) {
                appendLog(
                    "Local port $rp was busy; Space forwarded to ${state.localUrl} -> remote 127.0.0.1:$rp",
                    LogLevel.WARNING
                )
            } else {
                appendLog("Space tunnel listening at ${state.localUrl} -> remote 127.0.0.1:$rp", LogLevel.SUCCESS)
            }
            state
        }

        val filesFwd = filesRemotePort?.let { rp ->
            val state = ssh.startLocalPortForward(rp, rp)
            if (state.remappedFromCollision) {
                appendLog(
                    "Local port $rp was busy; Files forwarded to ${state.localUrl} -> remote 127.0.0.1:$rp",
                    LogLevel.WARNING
                )
            } else {
                appendLog("Files tunnel listening at ${state.localUrl} -> remote 127.0.0.1:$rp", LogLevel.SUCCESS)
            }
            state
        }

        repository.updateDeploymentReady(
            id = deploymentId,
            ready = true,
            gradioLocalPort = gradioFwd?.localPort,
            filesLocalPort = filesFwd?.localPort
        )

        _session.update {
            it.copy(
                phase = SessionPhase.READY,
                gradioForward = gradioFwd,
                filesForward = filesFwd,
                error = null
            )
        }

        if (openPages) {
            _uiEvents.tryEmit(
                SessionUiEvent.OpenWebTabs(
                    openSpace = gradioFwd != null,
                    openFiles = gradioFwd == null && filesFwd != null
                )
            )
        }
    }

    private fun handleRemoteLine(rawLine: String): ParsedLineEvent.ReadyMarker? {
        val clean = redactor.redact(BootstrapOutputParser.stripAnsi(rawLine))
        if (clean.isBlank()) return null

        val level = BootstrapOutputParser.classifyLevel(clean)
        appendLog(clean, level)

        var readyMarker: ParsedLineEvent.ReadyMarker? = null
        val events = BootstrapOutputParser.parseEvents(clean, _session.value.compatibilityPanel.warnings)
        for (ev in events) {
            when (ev) {
                is ParsedLineEvent.PhaseChanged -> updatePhase(ev.phase)
                is ParsedLineEvent.ReadyMarker -> readyMarker = ev
                is ParsedLineEvent.GpuSummaryLine -> _session.update {
                    it.copy(compatibilityPanel = it.compatibilityPanel.copy(hostSummary = ev.summary))
                }
                is ParsedLineEvent.TargetSummaryLine -> _session.update {
                    it.copy(compatibilityPanel = it.compatibilityPanel.copy(targetSummary = ev.summary))
                }
                is ParsedLineEvent.CompatWarningLine -> _session.update {
                    it.copy(
                        compatibilityPanel = it.compatibilityPanel.copy(
                            warnings = (it.compatibilityPanel.warnings + ev.warning).distinct()
                        )
                    )
                }
                is ParsedLineEvent.CompatDiagnosisLine -> _session.update {
                    it.copy(
                        compatibilityPanel = it.compatibilityPanel.copy(
                            diagnosisLines = (it.compatibilityPanel.diagnosisLines + ev.diagnosis).distinct()
                        )
                    )
                }
                is ParsedLineEvent.BucketModeDetected -> _session.update {
                    it.copy(bucketModeLabel = ev.mode)
                }
                is ParsedLineEvent.PromptDetected -> _session.update {
                    it.copy(phase = SessionPhase.WAITING_FOR_INPUT, pendingPrompt = ev.prompt)
                }
            }
        }
        return readyMarker
    }

    private fun updatePhase(phase: SessionPhase) {
        _session.update { it.copy(phase = phase) }
    }

    private fun failSession(category: ErrorCategory, message: String, exitCode: Int? = null) {
        appendLog("[${category.label}] $message", LogLevel.ERROR)
        val tail = _session.value.logLines.takeLast(20).map { it.text }
        _session.update {
            it.copy(
                phase = SessionPhase.FAILED,
                pendingPrompt = null,
                error = SessionError(
                    category = category,
                    message = message,
                    exitCode = exitCode,
                    tailLines = tail
                )
            )
        }
    }

    private fun appendLog(text: String, level: LogLevel) {
        val safeText = redactor.redact(text)
        val line = LogLine(
            id = logIdGen.getAndIncrement(),
            timestampMs = System.currentTimeMillis(),
            text = safeText,
            level = level
        )
        _session.update { state ->
            val updated = if (state.logLines.size >= MAX_LOG_LINES) {
                state.logLines.drop(state.logLines.size - MAX_LOG_LINES + 1) + line
            } else {
                state.logLines + line
            }
            state.copy(logLines = updated)
        }
    }

    companion object {
        private const val MAX_LOG_LINES = 1500
    }
}
