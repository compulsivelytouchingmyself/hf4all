package com.example.domain

import com.example.model.Backend
import com.example.model.BucketConfig
import com.example.model.LaunchRequest

/**
 * Normalization, validation, backend auto-selection, and POSIX-safe remote bootstrap
 * argument construction matching `hf4all/cli.py`.
 */
object LaunchValidator {

    private val SPACE_ID_REGEX = Regex("^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$")
    private val SLUG_NON_ALNUM = Regex("[^a-z0-9]+")

    /**
     * Normalizes a Hugging Face Space URL or `owner/name` string.
     * Blank input returns `Result.success(null)` indicating File Manager Only mode.
     */
    fun normalizeSpace(raw: String): Result<String?> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return Result.success(null)

        var s = trimmed
        for (prefix in listOf("https://huggingface.co/spaces/", "http://huggingface.co/spaces/")) {
            if (s.startsWith(prefix, ignoreCase = true)) {
                s = s.substring(prefix.length)
                break
            }
        }
        val queryIdx = s.indexOf('?')
        if (queryIdx >= 0) {
            s = s.substring(0, queryIdx)
        }
        val hashIdx = s.indexOf('#')
        if (hashIdx >= 0) {
            s = s.substring(0, hashIdx)
        }
        s = s.trim('/')

        if (s.isEmpty()) return Result.success(null)
        if (!SPACE_ID_REGEX.matches(s)) {
            return Result.failure(
                IllegalArgumentException(
                    "Space must be 'owner/name' (letters, digits, '.', '_', '-')."
                )
            )
        }
        return Result.success(s)
    }

    /** Deterministic deployment slug matching remote `safe_slug`. */
    fun safeSlug(spaceId: String?): String {
        if (spaceId.isNullOrBlank()) return "standalone"
        return SLUG_NON_ALNUM
            .replace(spaceId.lowercase(), "-")
            .trim('-')
            .ifBlank { "standalone" }
    }

    /** Alias matching `image_slug` from `cli.py`. */
    fun imageSlug(spaceId: String): String = safeSlug(spaceId)

    /** Suggested Docker image reference for a Hugging Face Space. */
    fun suggestedDockerImage(spaceId: String?): String {
        if (spaceId.isNullOrBlank()) return ""
        return "registry.hf.space/${safeSlug(spaceId)}:latest"
    }

    /** Auto backend chooses Native on `.vast.ai` hosts (case-insensitive), Docker elsewhere. */
    fun resolveBackend(requested: Backend, sshHost: String): Backend {
        if (requested != Backend.AUTO) return requested
        val normalizedHost = sshHost.trim().lowercase()
        return if (normalizedHost.endsWith(".vast.ai")) Backend.NATIVE else Backend.DOCKER
    }

    fun normalizePort(raw: String, fieldLabel: String = "Port"): Result<Int> {
        val trimmed = raw.trim()
        val parsed = trimmed.toIntOrNull()
            ?: return Result.failure(IllegalArgumentException("$fieldLabel must be a number (1–65535)."))
        if (parsed !in 1..65535) {
            return Result.failure(IllegalArgumentException("$fieldLabel must be between 1 and 65535."))
        }
        return Result.success(parsed)
    }

    /**
     * Validates an absolute POSIX path for the shared remote/container folder.
     * Rejects `/`, `..` segments, newline, carriage return, NUL, and `:`.
     */
    fun normalizeContainerPath(raw: String): Result<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Shared folder path cannot be blank."))
        }
        if (trimmed.any { it == '\n' || it == '\r' || it == '\u0000' || it == ':' }) {
            return Result.failure(
                IllegalArgumentException("Shared path cannot contain ':', NUL, or newline characters.")
            )
        }
        if (!trimmed.startsWith('/')) {
            return Result.failure(
                IllegalArgumentException("Shared path must be an absolute POSIX path starting with '/'.")
            )
        }
        val collapsed = trimmed.replace(Regex("/+"), "/")
        val withoutTrailing = if (collapsed.length > 1) collapsed.trimEnd('/') else collapsed
        if (withoutTrailing == "/") {
            return Result.failure(IllegalArgumentException("Shared path cannot be '/'."))
        }
        val segments = withoutTrailing.split('/')
        if (segments.any { it == ".." }) {
            return Result.failure(IllegalArgumentException("Shared path cannot contain '..' segments."))
        }
        return Result.success(withoutTrailing)
    }

    /** Parses, deduplicates, and validates comma/whitespace-separated Hugging Face model repo IDs. */
    fun normalizeModelRepos(raw: String): Result<List<String>> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return Result.success(emptyList())
        val tokens = trimmed.split(Regex("[\\s,]+")).filter { it.isNotBlank() }
        val result = LinkedHashSet<String>()
        for (tok in tokens) {
            if (!SPACE_ID_REGEX.matches(tok)) {
                return Result.failure(
                    IllegalArgumentException("Invalid model repo '$tok'; expected owner/name.")
                )
            }
            result.add(tok)
        }
        return Result.success(result.toList())
    }

    fun validateLaunchForm(
        connectionId: Long?,
        sshHost: String,
        spaceInput: String,
        backend: Backend,
        imageRefInput: String,
        gradioPortInput: String,
        reauthenticate: Boolean,
        filesEnabled: Boolean,
        sharedPathInput: String,
        filesPortInput: String,
        preloadModels: Boolean,
        modelReposInput: String,
        useXet: Boolean,
        startTunnel: Boolean,
        openPages: Boolean,
        bucketIdInput: String = "",
        bucketHostPathInput: String = "/opt/hf4all-bucket"
    ): Result<Pair<LaunchRequest, Backend>> {
        if (connectionId == null || connectionId <= 0L || sshHost.isBlank()) {
            return Result.failure(IllegalArgumentException("Select a saved SSH connection profile first."))
        }

        val spaceId = normalizeSpace(spaceInput).getOrElse { return Result.failure(it) }
        val isFileManagerOnly = spaceId == null
        val resolvedBackend = resolveBackend(backend, sshHost)

        if (isFileManagerOnly && !filesEnabled) {
            return Result.failure(
                IllegalArgumentException("File Manager Only mode requires the file browser to be enabled.")
            )
        }

        val gradioPort = if (isFileManagerOnly) {
            null
        } else {
            normalizePort(gradioPortInput, "Gradio port").getOrElse { return Result.failure(it) }
        }

        val sharedPath: String?
        val filesPort: Int?
        if (filesEnabled) {
            sharedPath = normalizeContainerPath(sharedPathInput).getOrElse { return Result.failure(it) }
            filesPort = normalizePort(filesPortInput, "File Browser port").getOrElse { return Result.failure(it) }
        } else {
            sharedPath = null
            filesPort = null
        }

        if (gradioPort != null && filesPort != null && gradioPort == filesPort) {
            return Result.failure(
                IllegalArgumentException("Gradio port and File Browser port must be different.")
            )
        }

        val finalImageRef = if (!isFileManagerOnly && resolvedBackend == Backend.DOCKER) {
            val candidate = imageRefInput.trim().ifBlank { suggestedDockerImage(spaceId) }
            if (candidate.isBlank()) {
                return Result.failure(IllegalArgumentException("Docker backend requires an image reference."))
            }
            candidate
        } else {
            null
        }

        val modelRepos = if (!isFileManagerOnly && preloadModels) {
            normalizeModelRepos(modelReposInput).getOrElse { return Result.failure(it) }
        } else {
            emptyList()
        }

        val bucketConfig = if (bucketIdInput.trim().isNotEmpty()) {
            val cleanBucketPath = normalizeContainerPath(bucketHostPathInput)
                .getOrElse { return Result.failure(IllegalArgumentException("Bucket path: ${it.message}")) }
            BucketConfig(bucketId = bucketIdInput.trim(), hostDataPath = cleanBucketPath)
        } else {
            null
        }

        val request = LaunchRequest(
            connectionId = connectionId,
            spaceId = spaceId,
            backend = backend,
            imageRef = finalImageRef,
            gradioPort = gradioPort,
            reauthenticate = if (isFileManagerOnly) false else reauthenticate,
            sharedPath = sharedPath,
            filesPort = filesPort,
            preloadModels = if (isFileManagerOnly) false else preloadModels,
            modelRepos = modelRepos,
            useXet = if (isFileManagerOnly) false else useXet,
            startTunnel = startTunnel,
            openPages = openPages,
            bucketConfig = bucketConfig
        )
        return Result.success(request to resolvedBackend)
    }

    /**
     * Constructs the exact ten positional arguments expected by `remote_bootstrap.sh`:
     * 1  SPACE_ID        (blank for File Manager Only)
     * 2  IMAGE_REF       (blank for Native or File Manager Only)
     * 3  GRADIO_PORT     (blank for File Manager Only)
     * 4  REAUTH          (1 or 0)
     * 5  SHARED_PATH     (blank when file browser is disabled)
     * 6  FILES_PORT      (blank when file browser is disabled)
     * 7  PRELOAD_MODELS  (1 or 0)
     * 8  MODEL_REPOS     (comma-separated or blank)
     * 9  BACKEND         (native or docker)
     * 10 USE_XET         (1 or 0)
     */
    fun buildBootstrapArgs(request: LaunchRequest, resolvedBackend: Backend): List<String> {
        val backendStr = if (resolvedBackend == Backend.NATIVE) "native" else "docker"
        return listOf(
            request.spaceId.orEmpty(),
            if (request.isFileManagerOnly || resolvedBackend == Backend.NATIVE) "" else request.imageRef.orEmpty(),
            if (request.isFileManagerOnly) "" else (request.gradioPort?.toString() ?: "7860"),
            if (!request.isFileManagerOnly && request.reauthenticate) "1" else "0",
            request.sharedPath.orEmpty(),
            request.filesPort?.toString().orEmpty(),
            if (!request.isFileManagerOnly && request.preloadModels) "1" else "0",
            if (!request.isFileManagerOnly && request.preloadModels) request.modelRepos.joinToString(",") else "",
            backendStr,
            if (!request.isFileManagerOnly && request.useXet) "1" else "0"
        )
    }

    /** POSIX single-quote escaping safe for all arguments including empty strings. */
    fun posixQuote(arg: String): String = "'" + arg.replace("'", "'\\''") + "'"

    fun buildBootstrapCommand(remoteScriptPath: String, args: List<String>): String {
        val quotedArgs = args.joinToString(" ") { posixQuote(it) }
        return "bash ${posixQuote(remoteScriptPath)} $quotedArgs"
    }

    /** Normalizes script bytes to LF line endings without modifying script body. */
    fun normalizeScriptLf(scriptText: String): ByteArray {
        return scriptText.replace("\r\n", "\n").replace("\r", "\n").toByteArray(Charsets.UTF_8)
    }
}
