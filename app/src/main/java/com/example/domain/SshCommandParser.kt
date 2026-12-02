package com.example.domain

import com.example.model.ParsedSshInput
import java.net.URI

/**
 * Parses either a Vast-style `ssh://` URL or a full POSIX `ssh` command line
 * into a structured [ParsedSshInput].
 */
object SshCommandParser {

    // SSH flags that consume a following argument token (in addition to -p, -i, -o)
    private val FLAGS_WITH_VALUE = setOf(
        "-b", "-c", "-D", "-E", "-e", "-F", "-I", "-J", "-L", "-l",
        "-m", "-O", "-Q", "-R", "-S", "-W", "-w", "-B"
    )

    fun parseSshConnection(rawInput: String): Result<ParsedSshInput> {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Enter an SSH command or ssh:// URL."))
        }
        return if (trimmed.startsWith("ssh://", ignoreCase = true)) {
            parseSshUri(trimmed)
        } else {
            parseShellCommand(trimmed)
        }
    }

    /** Compatibility wrapper matching the original CLI function name. */
    fun parseSshCommand(rawInput: String): Result<ParsedSshInput> = parseSshConnection(rawInput)

    private fun parseSshUri(trimmed: String): Result<ParsedSshInput> {
        val uri = try {
            URI(trimmed)
        } catch (e: Exception) {
            return Result.failure(IllegalArgumentException("Invalid ssh:// URL: ${e.message}"))
        }

        if (!uri.scheme.equals("ssh", ignoreCase = true)) {
            return Result.failure(IllegalArgumentException("Unsupported URI scheme: ${uri.scheme}"))
        }
        if (uri.rawQuery != null) {
            return Result.failure(IllegalArgumentException("SSH URLs cannot contain query parameters."))
        }
        if (uri.rawFragment != null) {
            return Result.failure(IllegalArgumentException("SSH URLs cannot contain URL fragments."))
        }
        val path = uri.rawPath.orEmpty()
        if (path.isNotEmpty() && path != "/") {
            return Result.failure(IllegalArgumentException("SSH URLs may only contain an empty path or '/'."))
        }

        val userInfo = uri.rawUserInfo
        val user = if (userInfo.isNullOrEmpty()) {
            "root"
        } else {
            if (userInfo.contains(':')) {
                return Result.failure(
                    IllegalArgumentException("Passwords embedded in ssh:// URLs are not allowed.")
                )
            }
            userInfo
        }

        val rawHost = uri.host
        if (rawHost.isNullOrBlank()) {
            return Result.failure(IllegalArgumentException("SSH URL must include a hostname."))
        }
        // Preserve literal IPv6 host cleanly without brackets for JSch, or keep normalized literal
        val normalizedHost = rawHost.removePrefix("[").removeSuffix("]")
        if (normalizedHost.isBlank()) {
            return Result.failure(IllegalArgumentException("SSH URL must include a hostname."))
        }

        val port = if (uri.port == -1) 22 else uri.port
        if (port !in 1..65535) {
            return Result.failure(IllegalArgumentException("SSH port must be between 1 and 65535."))
        }

        return Result.success(
            ParsedSshInput(
                user = user,
                host = normalizedHost,
                port = port,
                identityFileHint = null,
                rawInput = trimmed
            )
        )
    }

    private fun parseShellCommand(trimmed: String): Result<ParsedSshInput> {
        val tokens = tokenizeShell(trimmed).getOrElse { return Result.failure(it) }
        if (tokens.isEmpty()) {
            return Result.failure(IllegalArgumentException("Enter an SSH command."))
        }

        val exeName = tokens.first()
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .lowercase()
        if (exeName != "ssh" && exeName != "ssh.exe") {
            return Result.failure(
                IllegalArgumentException("Command must start with ssh (found '${tokens.first()}').")
            )
        }

        var port: Int? = null
        var identityHint: String? = null
        var explicitUser: String? = null
        var endpointToken: String? = null

        var i = 1
        while (i < tokens.size) {
            val tok = tokens[i]
            when {
                tok == "--" -> {
                    if (i + 1 < tokens.size && endpointToken == null) {
                        endpointToken = tokens[i + 1]
                    }
                    break
                }
                tok == "-p" || tok == "--port" -> {
                    if (i + 1 >= tokens.size) {
                        return Result.failure(IllegalArgumentException("Missing port number after $tok."))
                    }
                    port = parsePortToken(tokens[i + 1]).getOrElse { return Result.failure(it) }
                    i += 2
                }
                tok.startsWith("--port=") -> {
                    port = parsePortToken(tok.substringAfter("=")).getOrElse { return Result.failure(it) }
                    i += 1
                }
                tok.startsWith("-p") && tok.length > 2 -> {
                    port = parsePortToken(tok.substring(2)).getOrElse { return Result.failure(it) }
                    i += 1
                }
                tok == "-i" || tok == "--identity-file" -> {
                    if (i + 1 >= tokens.size) {
                        return Result.failure(IllegalArgumentException("Missing identity file path after $tok."))
                    }
                    identityHint = tokens[i + 1]
                    i += 2
                }
                tok.startsWith("--identity-file=") -> {
                    identityHint = tok.substringAfter("=")
                    i += 1
                }
                tok.startsWith("-i") && tok.length > 2 -> {
                    identityHint = tok.substring(2)
                    i += 1
                }
                tok == "-o" -> {
                    if (i + 1 >= tokens.size) {
                        return Result.failure(IllegalArgumentException("Missing option value after -o."))
                    }
                    i += 2
                }
                tok.startsWith("-o") && tok.length > 2 -> {
                    i += 1
                }
                tok == "-l" -> {
                    if (i + 1 < tokens.size) {
                        explicitUser = tokens[i + 1]
                    }
                    i += 2
                }
                tok in FLAGS_WITH_VALUE -> {
                    i += 2
                }
                tok.startsWith("-") -> {
                    // Ignore other single/combined boolean flags like -t, -v, -N, -4, -6, -A
                    i += 1
                }
                else -> {
                    if (endpointToken == null) {
                        endpointToken = tok
                    }
                    // Anything after endpoint in an ssh command is a remote command; ignore.
                    break
                }
            }
        }

        val endpoint = endpointToken
            ?: return Result.failure(IllegalArgumentException("No SSH host endpoint found in command."))

        if (endpoint.startsWith("ssh://", ignoreCase = true)) {
            val uriParsed = parseSshUri(endpoint).getOrElse { return Result.failure(it) }
            return Result.success(
                uriParsed.copy(
                    port = port ?: uriParsed.port,
                    identityFileHint = identityHint ?: uriParsed.identityFileHint,
                    rawInput = trimmed
                )
            )
        }

        val lastAt = endpoint.lastIndexOf('@')
        val user: String
        val hostPart: String
        if (lastAt >= 0) {
            user = endpoint.substring(0, lastAt).ifBlank { explicitUser ?: "root" }
            hostPart = endpoint.substring(lastAt + 1)
        } else {
            user = explicitUser ?: "root"
            hostPart = endpoint
        }

        val normalizedHost = hostPart.trim().removePrefix("[").removeSuffix("]")
        if (normalizedHost.isBlank()) {
            return Result.failure(IllegalArgumentException("SSH endpoint must include a hostname."))
        }

        val finalPort = port ?: 22
        if (finalPort !in 1..65535) {
            return Result.failure(IllegalArgumentException("SSH port must be between 1 and 65535."))
        }

        return Result.success(
            ParsedSshInput(
                user = user,
                host = normalizedHost,
                port = finalPort,
                identityFileHint = identityHint,
                rawInput = trimmed
            )
        )
    }

    private fun parsePortToken(value: String): Result<Int> {
        val parsed = value.trim().toIntOrNull()
            ?: return Result.failure(IllegalArgumentException("Invalid SSH port: '$value'."))
        if (parsed !in 1..65535) {
            return Result.failure(IllegalArgumentException("SSH port must be between 1 and 65535."))
        }
        return Result.success(parsed)
    }

    internal fun tokenizeShell(input: String): Result<List<String>> {
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var inSingle = false
        var inDouble = false
        var escaping = false
        var tokenStarted = false

        for (ch in input) {
            when {
                escaping -> {
                    current.append(ch)
                    escaping = false
                    tokenStarted = true
                }
                inSingle -> {
                    if (ch == '\'') {
                        inSingle = false
                    } else {
                        current.append(ch)
                    }
                }
                inDouble -> {
                    when (ch) {
                        '"' -> inDouble = false
                        '\\' -> escaping = true
                        else -> current.append(ch)
                    }
                }
                else -> {
                    when (ch) {
                        '\'' -> {
                            inSingle = true
                            tokenStarted = true
                        }
                        '"' -> {
                            inDouble = true
                            tokenStarted = true
                        }
                        '\\' -> {
                            escaping = true
                            tokenStarted = true
                        }
                        ' ', '\t', '\n', '\r' -> {
                            if (tokenStarted) {
                                tokens.add(current.toString())
                                current.clear()
                                tokenStarted = false
                            }
                        }
                        else -> {
                            current.append(ch)
                            tokenStarted = true
                        }
                    }
                }
            }
        }
        if (inSingle || inDouble || escaping) {
            return Result.failure(IllegalArgumentException("Unterminated quote or escape in SSH command."))
        }
        if (tokenStarted) {
            tokens.add(current.toString())
        }
        return Result.success(tokens)
    }
}
