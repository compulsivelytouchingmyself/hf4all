package com.example.ssh

import com.example.model.ErrorCategory
import com.example.model.PortForwardState
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.UserInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.security.Security
import java.util.Base64
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean

class JschSshTransport : SshTransport {

    private var session: Session? = null
    private val activeLocalPorts = CopyOnWriteArraySet<Int>()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        ensureBouncyCastle()
    }

    override val isConnected: Boolean
        get() = session?.isConnected == true

    override suspend fun connect(
        user: String,
        host: String,
        port: Int,
        credentials: SshCredentials,
        savedFingerprint: String?,
        onVerifyHostKey: suspend (HostKeyInfo, String?) -> Boolean
    ): HostKeyInfo = withContext(Dispatchers.IO) {
        disconnect()

        val jsch = JSch()
        var observedHostKeyInfo: HostKeyInfo? = null
        var hostKeyMismatchRejected = false

        val repo = object : HostKeyRepository {
            override fun check(checkHost: String?, key: ByteArray?): Int {
                if (key == null) return HostKeyRepository.NOT_INCLUDED
                val hk = HostKey(checkHost ?: host, key)
                val sha256Fp = computeSha256Fingerprint(key)
                val info = HostKeyInfo(
                    host = host,
                    port = port,
                    algorithm = hk.type ?: "ssh-key",
                    fingerprint = sha256Fp
                )
                observedHostKeyInfo = info
                if (savedFingerprint != null && savedFingerprint == sha256Fp) {
                    return HostKeyRepository.OK
                }
                val accepted = runBlocking {
                    onVerifyHostKey(info, savedFingerprint)
                }
                return if (accepted) {
                    HostKeyRepository.OK
                } else {
                    if (savedFingerprint != null) hostKeyMismatchRejected = true
                    HostKeyRepository.CHANGED
                }
            }

            override fun add(hostkey: HostKey?, ui: UserInfo?) = Unit
            override fun remove(host: String?, type: String?) = Unit
            override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
            override fun getKnownHostsRepositoryID(): String = "hf4all-in-memory"
            override fun getHostKey(): Array<HostKey> = emptyArray()
            override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
        }
        jsch.hostKeyRepository = repo

        when (credentials) {
            is SshCredentials.PrivateKey -> {
                try {
                    jsch.addIdentity(
                        credentials.keyName,
                        credentials.keyBytes.copyOf(),
                        null,
                        credentials.passphrase?.copyOf()
                    )
                } catch (e: Exception) {
                    throw SshTransportException(
                        ErrorCategory.AUTH_FAILURE,
                        "Failed to load SSH private key (wrong passphrase or unsupported format): ${e.message}",
                        e
                    )
                }
            }
            is SshCredentials.Password -> Unit
        }

        val newSession = jsch.getSession(user, host, port).apply {
            setConfig("StrictHostKeyChecking", "yes")
            setConfig(
                "PreferredAuthentications",
                when (credentials) {
                    is SshCredentials.PrivateKey -> "publickey,keyboard-interactive,password"
                    is SshCredentials.Password -> "password,keyboard-interactive,publickey"
                }
            )
            serverAliveInterval = 15_000
            serverAliveCountMax = 3
            if (credentials is SshCredentials.Password) {
                setPassword(credentials.password)
                userInfo = object : UserInfo {
                    override fun getPassphrase(): String? = null
                    override fun getPassword(): String = credentials.password
                    override fun promptPassword(message: String?): Boolean = true
                    override fun promptPassphrase(message: String?): Boolean = false
                    override fun promptYesNo(message: String?): Boolean = false
                    override fun showMessage(message: String?) = Unit
                }
            }
        }

        try {
            newSession.connect(CONNECT_TIMEOUT_MS)
            session = newSession
            observedHostKeyInfo ?: HostKeyInfo(host, port, "ssh-key", savedFingerprint.orEmpty())
        } catch (e: JSchException) {
            runCatching { newSession.disconnect() }
            val msg = e.message.orEmpty()
            val category = when {
                hostKeyMismatchRejected || msg.contains("HostKey has been changed", ignoreCase = true) ->
                    ErrorCategory.HOST_KEY_MISMATCH
                msg.contains("reject HostKey", ignoreCase = true) ->
                    ErrorCategory.USER_CANCELLED
                msg.contains("Auth fail", ignoreCase = true) ||
                    msg.contains("USERAUTH fail", ignoreCase = true) ||
                    msg.contains("Auth cancel", ignoreCase = true) ->
                    ErrorCategory.AUTH_FAILURE
                else -> ErrorCategory.CONNECTION_LOST
            }
            throw SshTransportException(category, msg.ifBlank { "SSH connection failed." }, e)
        }
    }

    override suspend fun execSimple(command: String, timeoutMs: Long): Pair<Int, String> =
        withContext(Dispatchers.IO) {
            val s = requireSession()
            val channel = s.openChannel("exec") as ChannelExec
            try {
                channel.setCommand(command)
                val out = ByteArrayOutputStream()
                val err = ByteArrayOutputStream()
                channel.outputStream = out
                channel.setErrStream(err)
                channel.connect(timeoutMs.toInt().coerceIn(3_000, 30_000))
                val deadline = System.currentTimeMillis() + timeoutMs
                while (!channel.isClosed && System.currentTimeMillis() < deadline) {
                    Thread.sleep(50)
                }
                val combined = (out.toString(Charsets.UTF_8.name()) + "\n" + err.toString(Charsets.UTF_8.name())).trim()
                channel.exitStatus to combined
            } catch (e: Exception) {
                throw SshTransportException(
                    ErrorCategory.REMOTE_COMMAND_FAILURE,
                    "Remote command failed: ${e.message}",
                    e
                )
            } finally {
                runCatching { channel.disconnect() }
            }
        }

    override suspend fun uploadBytes(remotePath: String, content: ByteArray, executable: Boolean) =
        withContext(Dispatchers.IO) {
            val s = requireSession()
            val sftp = s.openChannel("sftp") as ChannelSftp
            try {
                sftp.connect(15_000)
                sftp.put(ByteArrayInputStream(content), remotePath, ChannelSftp.OVERWRITE)
                if (executable) {
                    runCatching { sftp.chmod(0x1C0, remotePath) } // 0700
                }
            } catch (e: Exception) {
                throw SshTransportException(
                    ErrorCategory.UPLOAD_FAILURE,
                    "Failed to upload $remotePath via SFTP: ${e.message}",
                    e
                )
            } finally {
                runCatching { sftp.disconnect() }
            }
            if (executable) {
                execSimple("chmod +x '${remotePath.replace("'", "'\\''")}'", 10_000L)
            }
        }

    override fun startInteractiveExec(
        command: String,
        usePty: Boolean,
        onLine: (String) -> Unit
    ): InteractiveChannelHandle {
        val s = requireSession()
        val channel = s.openChannel("exec") as ChannelExec
        channel.setCommand(command)
        channel.setPty(usePty)
        if (usePty) {
            channel.setPtyType("xterm")
            channel.setPtySize(160, 48, 0, 0)
        }

        val exitDeferred = CompletableDeferred<Int>()
        val cancelled = AtomicBoolean(false)
        val stdin: OutputStream = channel.outputStream
        val stdout = channel.inputStream
        val stderr = if (!usePty) channel.extInputStream else null

        ioScope.launch {
            try {
                channel.connect(15_000)
                val lineBuffer = StringBuilder()
                val readBuf = ByteArray(4096)

                while (!cancelled.get()) {
                    var readAny = false
                    while (stdout.available() > 0) {
                        val n = stdout.read(readBuf)
                        if (n <= 0) break
                        readAny = true
                        val chunk = String(readBuf, 0, n, Charsets.UTF_8)
                        for (ch in chunk) {
                            if (ch == '\n') {
                                onLine(lineBuffer.toString())
                                lineBuffer.setLength(0)
                            } else if (ch != '\r') {
                                lineBuffer.append(ch)
                            }
                        }
                    }
                    if (stderr != null) {
                        while (stderr.available() > 0) {
                            val n = stderr.read(readBuf)
                            if (n <= 0) break
                            readAny = true
                            val chunk = String(readBuf, 0, n, Charsets.UTF_8)
                            chunk.split('\n').forEach { part ->
                                val clean = part.trimEnd('\r')
                                if (clean.isNotEmpty()) onLine(clean)
                            }
                        }
                    }
                    // Flush prompt lines that do not end with newline
                    if (!readAny && lineBuffer.isNotEmpty()) {
                        val pending = lineBuffer.toString()
                        if (pending.endsWith(":") || pending.endsWith(": ") ||
                            pending.endsWith("? ") || pending.endsWith("[y/N]") ||
                            pending.contains("HF4ALL_PROMPT:")
                        ) {
                            onLine(pending)
                            lineBuffer.setLength(0)
                        }
                    }
                    if (channel.isClosed && stdout.available() <= 0) {
                        if (lineBuffer.isNotEmpty()) {
                            onLine(lineBuffer.toString())
                            lineBuffer.setLength(0)
                        }
                        break
                    }
                    if (!readAny) {
                        Thread.sleep(40)
                    }
                }
                exitDeferred.complete(if (cancelled.get()) -1 else channel.exitStatus)
            } catch (e: Exception) {
                if (!exitDeferred.isCompleted) {
                    if (cancelled.get()) {
                        exitDeferred.complete(-1)
                    } else {
                        exitDeferred.completeExceptionally(
                            SshTransportException(
                                ErrorCategory.REMOTE_COMMAND_FAILURE,
                                "SSH stream interrupted: ${e.message}",
                                e
                            )
                        )
                    }
                }
            } finally {
                runCatching { channel.disconnect() }
            }
        }

        return object : InteractiveChannelHandle {
            override fun sendInput(text: String) {
                ioScope.launch {
                    runCatching {
                        stdin.write(text.toByteArray(Charsets.UTF_8))
                        stdin.flush()
                    }
                }
            }

            override fun cancel() {
                cancelled.set(true)
                runCatching { channel.disconnect() }
                if (!exitDeferred.isCompleted) exitDeferred.complete(-1)
            }

            override suspend fun awaitExitCode(): Int = exitDeferred.await()
        }
    }

    override suspend fun startLocalPortForward(
        requestedLocalPort: Int,
        remotePort: Int
    ): PortForwardState = withContext(Dispatchers.IO) {
        val s = requireSession()
        val chosenLocalPort = pickAvailableLocalPort(requestedLocalPort)
        val remapped = chosenLocalPort != requestedLocalPort
        try {
            val boundPort = s.setPortForwardingL("127.0.0.1", chosenLocalPort, "127.0.0.1", remotePort)
            activeLocalPorts.add(boundPort)
            PortForwardState(
                remotePort = remotePort,
                localPort = boundPort,
                active = true,
                remappedFromCollision = remapped || boundPort != requestedLocalPort
            )
        } catch (e: Exception) {
            throw SshTransportException(
                ErrorCategory.TUNNEL_BIND_FAILURE,
                "Failed to bind local port $chosenLocalPort -> remote 127.0.0.1:$remotePort: ${e.message}",
                e
            )
        }
    }

    override fun stopLocalPortForward(localPort: Int) {
        val s = session ?: return
        runCatching { s.delPortForwardingL("127.0.0.1", localPort) }
        activeLocalPorts.remove(localPort)
    }

    override fun stopAllPortForwards() {
        val s = session
        val ports = activeLocalPorts.toList()
        ports.forEach { port ->
            if (s != null) {
                runCatching { s.delPortForwardingL("127.0.0.1", port) }
            }
            activeLocalPorts.remove(port)
        }
    }

    override fun disconnect() {
        stopAllPortForwards()
        runCatching { session?.disconnect() }
        session = null
    }

    private fun requireSession(): Session {
        val s = session
        if (s == null || !s.isConnected) {
            throw SshTransportException(ErrorCategory.CONNECTION_LOST, "SSH session is not connected.")
        }
        return s
    }

    private fun pickAvailableLocalPort(preferred: Int): Int {
        if (isLocalPortFree(preferred)) return preferred
        // Try nearby ports first for predictable local URLs, then OS ephemeral port
        for (offset in 1..20) {
            val candidate = preferred + offset
            if (candidate in 1025..65535 && isLocalPortFree(candidate)) {
                return candidate
            }
        }
        return ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
    }

    private fun isLocalPortFree(port: Int): Boolean {
        return try {
            ServerSocket(port, 1, InetAddress.getByName("127.0.0.1")).use { true }
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 15_000

        @Volatile
        private var bcRegistered = false

        private fun ensureBouncyCastle() {
            if (!bcRegistered) {
                synchronized(this) {
                    if (!bcRegistered) {
                        runCatching {
                            if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
                                Security.addProvider(BouncyCastleProvider())
                            }
                        }
                        bcRegistered = true
                    }
                }
            }
        }

        fun computeSha256Fingerprint(keyBytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(keyBytes)
            val b64 = Base64.getEncoder().withoutPadding().encodeToString(digest)
            return "SHA256:$b64"
        }
    }
}
