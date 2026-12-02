package com.example.ssh

import com.example.model.ErrorCategory
import com.example.model.PortForwardState

sealed interface SshCredentials {
    data class PrivateKey(
        val keyBytes: ByteArray,
        val passphrase: ByteArray? = null,
        val keyName: String = "imported_key"
    ) : SshCredentials

    data class Password(val password: String) : SshCredentials
}

data class HostKeyInfo(
    val host: String,
    val port: Int,
    val algorithm: String,
    val fingerprint: String
)

class SshTransportException(
    val category: ErrorCategory,
    override val message: String,
    cause: Throwable? = null
) : Exception(message, cause)

interface InteractiveChannelHandle {
    fun sendInput(text: String)
    fun cancel()
    suspend fun awaitExitCode(): Int
}

interface SshTransport {
    val isConnected: Boolean

    suspend fun connect(
        user: String,
        host: String,
        port: Int,
        credentials: SshCredentials,
        savedFingerprint: String?,
        onVerifyHostKey: suspend (info: HostKeyInfo, previousFingerprint: String?) -> Boolean
    ): HostKeyInfo

    suspend fun execSimple(command: String, timeoutMs: Long = 15_000L): Pair<Int, String>

    suspend fun uploadBytes(remotePath: String, content: ByteArray, executable: Boolean = true)

    fun startInteractiveExec(
        command: String,
        usePty: Boolean = true,
        onLine: (String) -> Unit
    ): InteractiveChannelHandle

    suspend fun startLocalPortForward(requestedLocalPort: Int, remotePort: Int): PortForwardState

    fun stopLocalPortForward(localPort: Int)

    fun stopAllPortForwards()

    fun disconnect()
}

interface ScriptProvider {
    fun loadBootstrapScript(): String
    fun loadManageScript(): String
}
