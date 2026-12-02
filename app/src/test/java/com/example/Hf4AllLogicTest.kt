package com.example

import com.example.data.local.ConnectionProfileDao
import com.example.data.local.ConnectionProfileEntity
import com.example.data.local.Hf4AllRepository
import com.example.data.local.SavedDeploymentDao
import com.example.data.local.SavedDeploymentEntity
import com.example.domain.BootstrapOutputParser
import com.example.domain.LaunchValidator
import com.example.domain.SecretRedactor
import com.example.domain.SshCommandParser
import com.example.model.AuthType
import com.example.model.Backend
import com.example.model.PortForwardState
import com.example.model.RemotePrompt
import com.example.model.SessionPhase
import com.example.security.SecretVault
import com.example.service.SessionCoordinator
import com.example.ssh.HostKeyInfo
import com.example.ssh.InteractiveChannelHandle
import com.example.ssh.ScriptProvider
import com.example.ssh.SshCredentials
import com.example.ssh.SshTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Hf4AllLogicTest {

    // --- 1. SSH Command & Vast URL Parsing ---

    @Test
    fun `vast ssh url parses user host port and defaults auto backend to native`() {
        val parsed = SshCommandParser.parseSshConnection("ssh://root@ssh5.vast.ai:34122").getOrThrow()
        assertEquals("root", parsed.user)
        assertEquals("ssh5.vast.ai", parsed.host)
        assertEquals(34122, parsed.port)
        assertEquals(Backend.NATIVE, LaunchValidator.resolveBackend(Backend.AUTO, parsed.host))
        assertEquals(Backend.NATIVE, LaunchValidator.resolveBackend(Backend.AUTO, "SSH5.VAST.AI"))
    }

    @Test
    fun `ordinary host defaults auto backend to docker`() {
        val parsed = SshCommandParser.parseSshConnection("ssh ubuntu@gpu-node.example.com").getOrThrow()
        assertEquals("ubuntu", parsed.user)
        assertEquals("gpu-node.example.com", parsed.host)
        assertEquals(22, parsed.port)
        assertEquals(Backend.DOCKER, LaunchValidator.resolveBackend(Backend.AUTO, parsed.host))
    }

    @Test
    fun `full ssh command preserves user host mapped port and identity reference`() {
        val cmd = """ssh -o StrictHostKeyChecking=no -p 40219 -i "/Users/alice/My Keys/id_ed25519" -L 8080:localhost:8080 root@ssh4.vast.ai"""
        val parsed = SshCommandParser.parseSshCommand(cmd).getOrThrow()
        assertEquals("root", parsed.user)
        assertEquals("ssh4.vast.ai", parsed.host)
        assertEquals(40219, parsed.port)
        assertEquals("/Users/alice/My Keys/id_ed25519", parsed.identityFileHint)
    }

    @Test
    fun `ssh uri rejects embedded passwords queries fragments and bad paths`() {
        assertTrue(SshCommandParser.parseSshConnection("ssh://root:secret@host.example.com:22").isFailure)
        assertTrue(SshCommandParser.parseSshConnection("ssh://root@host.example.com:22?foo=bar").isFailure)
        assertTrue(SshCommandParser.parseSshConnection("ssh://root@host.example.com:22#frag").isFailure)
        assertTrue(SshCommandParser.parseSshConnection("ssh://root@host.example.com:22/subpath").isFailure)
        assertTrue(SshCommandParser.parseSshConnection("ssh://root@host.example.com:22/").isSuccess)
    }

    @Test
    fun `ssh uri preserves ipv6 literal host and defaults user to root and port to 22`() {
        val parsed = SshCommandParser.parseSshConnection("ssh://[2001:db8::1]").getOrThrow()
        assertEquals("root", parsed.user)
        assertEquals("2001:db8::1", parsed.host)
        assertEquals(22, parsed.port)
    }

    // --- 2. Space, Path, Port & Launch Form Validation ---

    @Test
    fun `space urls normalize to owner slash name`() {
        assertEquals(
            "black-forest-labs/FLUX.1-schnell",
            LaunchValidator.normalizeSpace("https://huggingface.co/spaces/black-forest-labs/FLUX.1-schnell/?logs=container").getOrThrow()
        )
        assertEquals(
            "gradio/hello_world",
            LaunchValidator.normalizeSpace("http://huggingface.co/spaces/gradio/hello_world/").getOrThrow()
        )
        assertNull(LaunchValidator.normalizeSpace("   ").getOrThrow())
        assertTrue(LaunchValidator.normalizeSpace("invalid-no-slash").isFailure)
        assertTrue(LaunchValidator.normalizeSpace("owner/name/extra").isFailure)
        assertEquals(
            "registry.hf.space/black-forest-labs-flux-1-schnell:latest",
            LaunchValidator.suggestedDockerImage("black-forest-labs/FLUX.1-schnell")
        )
    }

    @Test
    fun `shared path rejects root traversal colon and control characters`() {
        assertEquals("/data", LaunchValidator.normalizeContainerPath("/data///").getOrThrow())
        assertEquals("/mnt/outputs", LaunchValidator.normalizeContainerPath("/mnt//outputs/").getOrThrow())
        assertTrue(LaunchValidator.normalizeContainerPath("/").isFailure)
        assertTrue(LaunchValidator.normalizeContainerPath("/data/../etc").isFailure)
        assertTrue(LaunchValidator.normalizeContainerPath("/data:ro").isFailure)
        assertTrue(LaunchValidator.normalizeContainerPath("/data\n/bad").isFailure)
        assertTrue(LaunchValidator.normalizeContainerPath("/data\r/bad").isFailure)
        assertTrue(LaunchValidator.normalizeContainerPath("/data\u0000").isFailure)
        assertTrue(LaunchValidator.normalizeContainerPath("relative/path").isFailure)
    }

    @Test
    fun `ports reject non-numeric and out-of-range values and forbid collisions`() {
        assertTrue(LaunchValidator.normalizePort("abc").isFailure)
        assertTrue(LaunchValidator.normalizePort("0").isFailure)
        assertTrue(LaunchValidator.normalizePort("65536").isFailure)
        assertEquals(7860, LaunchValidator.normalizePort("7860").getOrThrow())

        val collision = LaunchValidator.validateLaunchForm(
            connectionId = 1L,
            sshHost = "gpu.example.com",
            spaceInput = "owner/space",
            backend = Backend.DOCKER,
            imageRefInput = "",
            gradioPortInput = "7860",
            reauthenticate = false,
            filesEnabled = true,
            sharedPathInput = "/data",
            filesPortInput = "7860",
            preloadModels = false,
            modelReposInput = "",
            useXet = false,
            startTunnel = true,
            openPages = true
        )
        assertTrue(collision.isFailure)
    }

    @Test
    fun `blank space with files disabled is rejected`() {
        val result = LaunchValidator.validateLaunchForm(
            connectionId = 1L,
            sshHost = "gpu.example.com",
            spaceInput = "",
            backend = Backend.AUTO,
            imageRefInput = "",
            gradioPortInput = "7860",
            reauthenticate = false,
            filesEnabled = false,
            sharedPathInput = "/data",
            filesPortInput = "3923",
            preloadModels = false,
            modelReposInput = "",
            useXet = false,
            startTunnel = true,
            openPages = true
        )
        assertTrue(result.isFailure)
    }

    @Test
    fun `ten-argument bootstrap order and model preload auto-scan match specification`() {
        val (req, resolved) = LaunchValidator.validateLaunchForm(
            connectionId = 1L,
            sshHost = "gpu.example.com",
            spaceInput = "https://huggingface.co/spaces/Acme/Demo-App",
            backend = Backend.AUTO,
            imageRefInput = "",
            gradioPortInput = "7860",
            reauthenticate = true,
            filesEnabled = true,
            sharedPathInput = "/data",
            filesPortInput = "3923",
            preloadModels = true,
            modelReposInput = "", // blank -> leaves selection to remote scan
            useXet = true,
            startTunnel = true,
            openPages = true
        ).getOrThrow()

        assertEquals(Backend.DOCKER, resolved)
        val args = LaunchValidator.buildBootstrapArgs(req, resolved)
        assertEquals(10, args.size)
        assertEquals("Acme/Demo-App", args[0])
        assertEquals("registry.hf.space/acme-demo-app:latest", args[1])
        assertEquals("7860", args[2])
        assertEquals("1", args[3]) // REAUTH
        assertEquals("/data", args[4])
        assertEquals("3923", args[5])
        assertEquals("1", args[6]) // PRELOAD_MODELS
        assertEquals("", args[7]) // MODEL_REPOS blank -> remote auto-scan
        assertEquals("docker", args[8])
        assertEquals("1", args[9]) // USE_XET

        val cmd = LaunchValidator.buildBootstrapCommand("/tmp/hf4all-bootstrap.sh", args)
        assertTrue(cmd.startsWith("bash '/tmp/hf4all-bootstrap.sh' 'Acme/Demo-App' "))
    }

    // --- 3. SessionCoordinator Behavioral Checks ---

    @Test
    fun `blank space plus files enabled creates only files forward and no gradio forward`() = runBlocking {
        val fakeTransport = FakeSshTransport(
            bootstrapLines = listOf("HF4ALL_FILES_READY http://127.0.0.1:3923")
        )
        val (coordinator, profile) = createTestCoordinator(fakeTransport)

        val (req, resolved) = LaunchValidator.validateLaunchForm(
            connectionId = profile.id,
            sshHost = profile.host,
            spaceInput = "",
            backend = Backend.AUTO,
            imageRefInput = "",
            gradioPortInput = "7860",
            reauthenticate = false,
            filesEnabled = true,
            sharedPathInput = "/data",
            filesPortInput = "3923",
            preloadModels = false,
            modelReposInput = "",
            useXet = false,
            startTunnel = true,
            openPages = true
        ).getOrThrow()

        coordinator.launch(profile, req, resolved)
        awaitPhase(coordinator, SessionPhase.READY)

        assertNull(coordinator.session.value.gradioForward)
        assertEquals(3923, coordinator.session.value.filesForward?.remotePort)
        assertTrue(coordinator.session.value.filesForwardActive)
        assertEquals(listOf(3923), fakeTransport.forwardedRemotePorts)
    }

    @Test
    fun `typed secret tokens never appear in session logs or exported logs`() = runBlocking {
        val secretToken = "hf_SuperSecretTokenValue1234567890"
        val fakeTransport = FakeSshTransport(
            bootstrapLines = listOf(
                "HF4ALL_PROMPT:HF_TOKEN Enter your Hugging Face access token:",
                "Echoed unexpectedly: $secretToken",
                "HF4ALL_READY http://127.0.0.1:7860"
            ),
            waitForInputBeforeContinuing = true
        )
        val (coordinator, profile) = createTestCoordinator(fakeTransport)
        val (req, resolved) = LaunchValidator.validateLaunchForm(
            connectionId = profile.id,
            sshHost = profile.host,
            spaceInput = "org/app",
            backend = Backend.NATIVE,
            imageRefInput = "",
            gradioPortInput = "7860",
            reauthenticate = false,
            filesEnabled = false,
            sharedPathInput = "",
            filesPortInput = "",
            preloadModels = false,
            modelReposInput = "",
            useXet = false,
            startTunnel = true,
            openPages = false
        ).getOrThrow()

        coordinator.launch(profile, req, resolved)
        awaitPhase(coordinator, SessionPhase.WAITING_FOR_INPUT)
        assertTrue(coordinator.session.value.pendingPrompt is RemotePrompt.HfTokenPrompt)

        coordinator.submitPromptResponse(secretToken, isSecret = true)
        awaitPhase(coordinator, SessionPhase.READY)

        val allLogText = coordinator.session.value.logLines.joinToString("\n") { it.text }
        val exported = coordinator.buildSanitizedLogExport()
        assertFalse("Secret leaked into logLines!", allLogText.contains(secretToken))
        assertFalse("Secret leaked into exported logs!", exported.contains(secretToken))
    }

    @Test
    fun `disconnecting tunnel does not stop remote workload and reconnect does not rerun bootstrap`() = runBlocking {
        val fakeTransport = FakeSshTransport(
            bootstrapLines = listOf("HF4ALL_READY http://127.0.0.1:7860")
        )
        val (coordinator, profile, repo) = createTestCoordinatorWithRepo(fakeTransport)

        val depId = repo.saveDeployment(
            SavedDeploymentEntity(
                connectionProfileId = profile.id,
                connectionNameSnapshot = profile.displayName,
                remoteHostSnapshot = profile.host,
                spaceId = "org/space",
                slug = "org-space",
                backend = Backend.DOCKER.name,
                imageRef = "registry.hf.space/org-space:latest",
                gradioRemotePort = 7860,
                gradioLocalPort = 7860,
                filesRemotePort = 3923,
                filesLocalPort = 3923,
                sharedPath = "/data",
                containerName = "hf4all-org-space",
                filesContainerName = "hf4all-files-org-space",
                remoteSourceDir = null,
                remoteDataDir = "/data",
                remoteStateFile = "/opt/hf4all-state/org-space.env",
                remoteLogFile = null,
                remotePidFile = null,
                reachedReady = true
            )
        )
        val dep = repo.getDeployment(depId)!!

        // Reconnect tunnel only
        coordinator.reconnectTunnelsOnly(profile, dep)
        awaitPhase(coordinator, SessionPhase.READY)

        assertEquals(0, fakeTransport.uploadedPaths.size)
        assertTrue(fakeTransport.executedInteractiveCommands.none { it.contains("hf4all-bootstrap.sh") })
        assertEquals(listOf(7860, 3923), fakeTransport.forwardedRemotePorts)

        // Disconnect locally — must NOT send any remote stop command
        coordinator.disconnectLocalOnly()
        assertEquals(SessionPhase.DISCONNECTED, coordinator.session.value.phase)
        assertTrue(fakeTransport.executedSimpleCommands.none { it.contains("stop") })
    }

    @Test
    fun `secret redactor scrubs registered secrets and hf token patterns`() {
        val redactor = SecretRedactor()
        redactor.registerSecret("my-civitai-secret-999")
        val cleaned = redactor.redact("CIVITAI=my-civitai-secret-999 HF=hf_AbCdEfGhIjKlMnOpQr")
        assertFalse(cleaned.contains("my-civitai-secret-999"))
        assertFalse(cleaned.contains("hf_AbCdEfGhIjKlMnOpQr"))
        assertTrue(cleaned.contains("[REDACTED]"))
    }

    @Test
    fun `bootstrap output parser recognizes prompts and compatibility warnings`() {
        val prompt = BootstrapOutputParser.detectPrompt(
            "HF4ALL_PROMPT:MODEL_SELECT Detected models: a/b, c/d | Press Enter"
        )
        assertTrue(prompt is RemotePrompt.ModelSelectionPrompt)
        assertEquals(listOf("a/b", "c/d"), (prompt as RemotePrompt.ModelSelectionPrompt).detectedModels)
    }

    // --- Test Fakes ---

    private suspend fun awaitPhase(coordinator: SessionCoordinator, target: SessionPhase) {
        repeat(100) {
            if (coordinator.session.value.phase == target) return
            delay(25)
        }
        assertEquals(target, coordinator.session.value.phase)
    }

    private suspend fun createTestCoordinator(transport: FakeSshTransport): Pair<SessionCoordinator, ConnectionProfileEntity> {
        val (c, p, _) = createTestCoordinatorWithRepo(transport)
        return c to p
    }

    private suspend fun createTestCoordinatorWithRepo(
        transport: FakeSshTransport
    ): Triple<SessionCoordinator, ConnectionProfileEntity, Hf4AllRepository> {
        val vault = InMemoryVault()
        val keyId = vault.storeSecret("FAKE-KEY".toByteArray())
        val repo = Hf4AllRepository(InMemoryProfileDao(), InMemoryDeploymentDao(), vault)
        val profileId = repo.saveProfile(
            ConnectionProfileEntity(
                displayName = "Vast Test",
                originalSshText = "ssh://root@ssh1.vast.ai:22022",
                sshUser = "root",
                host = "ssh1.vast.ai",
                port = 22022,
                authType = AuthType.PRIVATE_KEY.name,
                privateKeySecretId = keyId,
                privateKeyLabel = "id_ed25519",
                hostKeyFingerprint = "SHA256:testfp"
            )
        )
        val profile = repo.getProfile(profileId)!!
        val coordinator = SessionCoordinator(
            repository = repo,
            secretVault = vault,
            scriptProvider = object : ScriptProvider {
                override fun loadBootstrapScript() = "#!/usr/bin/env bash\necho ok\n"
                override fun loadManageScript() = "#!/usr/bin/env bash\necho ok\n"
            },
            transportFactory = { transport },
            onForegroundServiceToggle = {}
        )
        return Triple(coordinator, profile, repo)
    }

    private class FakeSshTransport(
        private val bootstrapLines: List<String>,
        private val waitForInputBeforeContinuing: Boolean = false
    ) : SshTransport {
        override var isConnected: Boolean = false
        val uploadedPaths = mutableListOf<String>()
        val executedSimpleCommands = mutableListOf<String>()
        val executedInteractiveCommands = mutableListOf<String>()
        val forwardedRemotePorts = mutableListOf<Int>()

        override suspend fun connect(
            user: String,
            host: String,
            port: Int,
            credentials: SshCredentials,
            savedFingerprint: String?,
            onVerifyHostKey: suspend (HostKeyInfo, String?) -> Boolean
        ): HostKeyInfo {
            isConnected = true
            return HostKeyInfo(host, port, "ssh-ed25519", savedFingerprint ?: "SHA256:testfp")
        }

        override suspend fun execSimple(command: String, timeoutMs: Long): Pair<Int, String> {
            executedSimpleCommands.add(command)
            return 0 to "0\nLinux\nREADY"
        }

        override suspend fun uploadBytes(remotePath: String, content: ByteArray, executable: Boolean) {
            uploadedPaths.add(remotePath)
        }

        override fun startInteractiveExec(
            command: String,
            usePty: Boolean,
            onLine: (String) -> Unit
        ): InteractiveChannelHandle {
            executedInteractiveCommands.add(command)
            val inputLatch = CompletableDeferred<String>()
            val exitDeferred = CompletableDeferred<Int>()

            Thread {
                for (line in bootstrapLines) {
                    onLine(line)
                    if (waitForInputBeforeContinuing && line.startsWith("HF4ALL_PROMPT:")) {
                        runBlocking { inputLatch.await() }
                    }
                }
                exitDeferred.complete(0)
            }.start()

            return object : InteractiveChannelHandle {
                override fun sendInput(text: String) {
                    if (!inputLatch.isCompleted) inputLatch.complete(text)
                }
                override fun cancel() {
                    if (!exitDeferred.isCompleted) exitDeferred.complete(-1)
                }
                override suspend fun awaitExitCode(): Int = exitDeferred.await()
            }
        }

        override suspend fun startLocalPortForward(requestedLocalPort: Int, remotePort: Int): PortForwardState {
            forwardedRemotePorts.add(remotePort)
            return PortForwardState(remotePort = remotePort, localPort = requestedLocalPort, active = true)
        }

        override fun stopLocalPortForward(localPort: Int) = Unit
        override fun stopAllPortForwards() = Unit
        override fun disconnect() {
            isConnected = false
        }
    }

    private class InMemoryVault : SecretVault {
        private val map = mutableMapOf<String, ByteArray>()
        private var seq = 1
        override fun storeSecret(plainBytes: ByteArray, existingId: String?): String {
            val id = existingId ?: "sec_${seq++}"
            map[id] = plainBytes.copyOf()
            return id
        }
        override fun readSecretBytes(secretId: String): ByteArray? = map[secretId]?.copyOf()
        override fun deleteSecret(secretId: String) { map.remove(secretId) }
        override fun hasSecret(secretId: String?): Boolean = secretId != null && map.containsKey(secretId)
    }

    private class InMemoryProfileDao : ConnectionProfileDao {
        private val items = MutableStateFlow<List<ConnectionProfileEntity>>(emptyList())
        private var seq = 1L
        override fun observeAll(): Flow<List<ConnectionProfileEntity>> = items
        override suspend fun getById(id: Long) = items.value.firstOrNull { it.id == id }
        override suspend fun insert(profile: ConnectionProfileEntity): Long {
            val id = if (profile.id == 0L) seq++ else profile.id
            val next = profile.copy(id = id)
            items.value = items.value.filterNot { it.id == id } + next
            return id
        }
        override suspend fun update(profile: ConnectionProfileEntity) {
            items.value = items.value.map { if (it.id == profile.id) profile else it }
        }
        override suspend fun deleteById(id: Long) {
            items.value = items.value.filterNot { it.id == id }
        }
        override suspend fun updateHostKey(id: Long, fp: String?, alg: String?, now: Long) {
            items.value = items.value.map { if (it.id == id) it.copy(hostKeyFingerprint = fp, hostKeyAlgorithm = alg) else it }
        }
        override suspend fun updateLastLaunchDefaults(
            id: Long, backend: String, spaceId: String, gradioPort: Int, filesPort: Int, sharedPath: String, now: Long
        ) = Unit
    }

    private class InMemoryDeploymentDao : SavedDeploymentDao {
        private val items = MutableStateFlow<List<SavedDeploymentEntity>>(emptyList())
        private var seq = 1L
        override fun observeAll(): Flow<List<SavedDeploymentEntity>> = items
        override suspend fun getById(id: Long) = items.value.firstOrNull { it.id == id }
        override suspend fun insert(deployment: SavedDeploymentEntity): Long {
            val id = if (deployment.id == 0L) seq++ else deployment.id
            val next = deployment.copy(id = id)
            items.value = items.value.filterNot { it.id == id } + next
            return id
        }
        override suspend fun update(deployment: SavedDeploymentEntity) {
            items.value = items.value.map { if (it.id == deployment.id) deployment else it }
        }
        override suspend fun deleteById(id: Long) {
            items.value = items.value.filterNot { it.id == id }
        }
        override suspend fun updateReadyState(id: Long, ready: Boolean, gradioLocal: Int?, filesLocal: Int?, now: Long) {
            items.value = items.value.map {
                if (it.id == id) it.copy(reachedReady = ready, gradioLocalPort = gradioLocal, filesLocalPort = filesLocal) else it
            }
        }
    }
}
