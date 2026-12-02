package com.example.model

enum class Backend(val cliValue: String, val displayLabel: String) {
    AUTO("auto", "Auto"),
    NATIVE("native", "Native"),
    DOCKER("docker", "Docker")
}

enum class AuthType(val displayLabel: String) {
    PRIVATE_KEY("Private Key"),
    PASSWORD("Password")
}

enum class SessionPhase(val displayLabel: String, val stepIndex: Int) {
    IDLE("Idle", 0),
    CONNECTING("Connecting SSH", 1),
    UPLOADING_BOOTSTRAP("Uploading Script", 2),
    REMOTE_SETUP("Provisioning Host", 3),
    WAITING_FOR_INPUT("Input Required", 3),
    STARTING_SERVICE("Starting Service", 4),
    WAITING_FOR_READY("Waiting for Ready", 5),
    STARTING_TUNNELS("Opening Tunnels", 6),
    READY("Ready", 7),
    FAILED("Failed", -1),
    DISCONNECTED("Disconnected", 0)
}

enum class ErrorCategory(val label: String) {
    AUTH_FAILURE("Authentication Failed"),
    HOST_KEY_MISMATCH("Host Key Mismatch"),
    UPLOAD_FAILURE("Script Upload Failed"),
    REMOTE_COMMAND_FAILURE("Remote Command Failed"),
    USER_CANCELLED("Cancelled"),
    READINESS_TIMEOUT("Readiness Timeout"),
    SERVICE_EXIT("Remote Service Exited"),
    TUNNEL_BIND_FAILURE("Local Tunnel Failed"),
    VALIDATION_ERROR("Validation Error"),
    CONNECTION_LOST("Connection Lost"),
    UNKNOWN("Error")
}

enum class LogLevel {
    INFO,
    STATUS,
    WARNING,
    ERROR,
    SUCCESS,
    RAW
}

data class LogLine(
    val id: Long,
    val timestampMs: Long,
    val text: String,
    val level: LogLevel = LogLevel.RAW
)

data class SshConnection(
    val user: String,
    val host: String,
    val port: Int,
    val privateKeyId: String? = null,
    val passwordSecretId: String? = null
)

data class ParsedSshInput(
    val user: String,
    val host: String,
    val port: Int,
    val identityFileHint: String? = null,
    val rawInput: String
)

data class BucketConfig(
    val bucketId: String = "",
    val hostDataPath: String = "/opt/hf4all-bucket",
    val modeLabel: String? = null // "LIVE_MOUNT" or "STAGED_SYNC"
) {
    val isEnabled: Boolean get() = bucketId.isNotBlank() && hostDataPath.isNotBlank()
}

data class LaunchRequest(
    val connectionId: Long,
    val spaceId: String?,
    val backend: Backend,
    val imageRef: String?,
    val gradioPort: Int?,
    val reauthenticate: Boolean,
    val sharedPath: String?,
    val filesPort: Int?,
    val preloadModels: Boolean,
    val modelRepos: List<String>,
    val useXet: Boolean,
    val startTunnel: Boolean,
    val openPages: Boolean,
    val bucketConfig: BucketConfig? = null
) {
    val isFileManagerOnly: Boolean get() = spaceId.isNullOrBlank()
    val filesEnabled: Boolean get() = !sharedPath.isNullOrBlank() && filesPort != null
}

data class PortForwardState(
    val remotePort: Int,
    val localPort: Int,
    val active: Boolean,
    val remappedFromCollision: Boolean = false
) {
    val localUrl: String get() = "http://127.0.0.1:$localPort"
    val remoteUrl: String get() = "http://127.0.0.1:$remotePort"
}

data class GpuCompatibilityPanel(
    val hostSummary: String? = null,
    val targetSummary: String? = null,
    val warnings: List<String> = emptyList(),
    val diagnosisLines: List<String> = emptyList()
) {
    val hasContent: Boolean
        get() = !hostSummary.isNullOrBlank() ||
            !targetSummary.isNullOrBlank() ||
            warnings.isNotEmpty() ||
            diagnosisLines.isNotEmpty()
}

sealed interface RemotePrompt {
    val message: String

    data class HfTokenPrompt(override val message: String) : RemotePrompt
    data class CivitaiTokenPrompt(override val message: String) : RemotePrompt
    data class ModelSelectionPrompt(
        override val message: String,
        val detectedModels: List<String>
    ) : RemotePrompt
    data class CompatibilityConfirmPrompt(
        override val message: String,
        val warnings: List<String>
    ) : RemotePrompt
    data class HostKeyConfirmPrompt(
        override val message: String,
        val host: String,
        val port: Int,
        val algorithm: String,
        val fingerprint: String,
        val previousFingerprint: String? = null
    ) : RemotePrompt
    data class RawFallbackPrompt(override val message: String) : RemotePrompt
}

data class SessionError(
    val category: ErrorCategory,
    val message: String,
    val exitCode: Int? = null,
    val tailLines: List<String> = emptyList()
)

data class ActiveSession(
    val deploymentId: Long? = null,
    val connectionId: Long? = null,
    val connectionLabel: String = "",
    val remoteHost: String = "",
    val remoteUser: String = "",
    val remoteSshPort: Int = 22,
    val request: LaunchRequest? = null,
    val resolvedBackend: Backend = Backend.DOCKER,
    val phase: SessionPhase = SessionPhase.IDLE,
    val sshConnected: Boolean = false,
    val logLines: List<LogLine> = emptyList(),
    val remoteProcessActive: Boolean = false,
    val gradioForward: PortForwardState? = null,
    val filesForward: PortForwardState? = null,
    val pendingPrompt: RemotePrompt? = null,
    val compatibilityPanel: GpuCompatibilityPanel = GpuCompatibilityPanel(),
    val bucketModeLabel: String? = null,
    val error: SessionError? = null,
    val activeManagementOutput: String? = null,
    val managementRunning: Boolean = false,
    val logsStreaming: Boolean = false
) {
    val gradioForwardActive: Boolean get() = gradioForward?.active == true
    val filesForwardActive: Boolean get() = filesForward?.active == true
}
