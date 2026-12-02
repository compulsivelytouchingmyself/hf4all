package com.example.domain

import com.example.model.LogLevel
import com.example.model.RemotePrompt
import com.example.model.SessionPhase
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Scrubs any secret entered by the user during a session from visible logs and log exports.
 */
class SecretRedactor {
    private val secrets = CopyOnWriteArrayList<String>()

    fun registerSecret(secret: String) {
        val trimmed = secret.trim()
        if (trimmed.length >= 4 && !secrets.contains(trimmed)) {
            secrets.add(trimmed)
        }
    }

    fun redact(text: String): String {
        var out = text
        for (secret in secrets) {
            if (secret.isNotEmpty() && out.contains(secret)) {
                out = out.replace(secret, "[REDACTED]")
            }
        }
        // Also redact common HF token shapes if echoed unexpectedly
        out = HF_TOKEN_REGEX.replace(out, "hf_[REDACTED]")
        return out
    }

    fun clear() {
        secrets.clear()
    }

    companion object {
        private val HF_TOKEN_REGEX = Regex("""hf_[A-Za-z0-9]{12,}""")
    }
}

sealed interface ParsedLineEvent {
    data class PhaseChanged(val phase: SessionPhase) : ParsedLineEvent
    data class ReadyMarker(val isFilesOnly: Boolean, val endpointUrl: String) : ParsedLineEvent
    data class GpuSummaryLine(val summary: String) : ParsedLineEvent
    data class TargetSummaryLine(val summary: String) : ParsedLineEvent
    data class CompatWarningLine(val warning: String) : ParsedLineEvent
    data class CompatDiagnosisLine(val diagnosis: String) : ParsedLineEvent
    data class BucketModeDetected(val mode: String) : ParsedLineEvent
    data class PromptDetected(val prompt: RemotePrompt) : ParsedLineEvent
}

/**
 * Interprets live PTY stdout/stderr lines from `remote_bootstrap.sh` and `remote_manage.sh`.
 */
object BootstrapOutputParser {

    private val ANSI_REGEX = Regex("""\u001B\[[0-9;]*[A-Za-z]""")

    fun stripAnsi(line: String): String = ANSI_REGEX.replace(line, "").trimEnd('\r')

    fun classifyLevel(cleanLine: String): LogLevel {
        return when {
            cleanLine.contains("HF4ALL_READY") || cleanLine.contains("HF4ALL_FILES_READY") ||
                cleanLine.contains("BUCKET_SYNC_COMPLETE") -> LogLevel.SUCCESS
            cleanLine.contains("[hf4all][error]") || cleanLine.contains("[compat-diagnosis]") -> LogLevel.ERROR
            cleanLine.contains("[compat-warning]") || cleanLine.startsWith("WARNING", ignoreCase = true) -> LogLevel.WARNING
            cleanLine.startsWith("[hf4all]") -> LogLevel.STATUS
            else -> LogLevel.RAW
        }
    }

    fun parseEvents(cleanLine: String, existingWarnings: List<String> = emptyList()): List<ParsedLineEvent> {
        val events = mutableListOf<ParsedLineEvent>()
        val trimmed = cleanLine.trim()
        if (trimmed.isEmpty()) return events

        // Ready markers
        if (trimmed.startsWith("HF4ALL_FILES_READY")) {
            val url = trimmed.substringAfter("HF4ALL_FILES_READY").trim()
            events.add(ParsedLineEvent.ReadyMarker(isFilesOnly = true, endpointUrl = url))
            return events
        }
        if (trimmed.startsWith("HF4ALL_READY")) {
            val url = trimmed.substringAfter("HF4ALL_READY").trim()
            events.add(ParsedLineEvent.ReadyMarker(isFilesOnly = false, endpointUrl = url))
            return events
        }

        // Phase transitions
        when {
            trimmed.contains("PHASE:REMOTE_SETUP") -> events.add(ParsedLineEvent.PhaseChanged(SessionPhase.REMOTE_SETUP))
            trimmed.contains("PHASE:STARTING_SERVICE") -> events.add(ParsedLineEvent.PhaseChanged(SessionPhase.STARTING_SERVICE))
            trimmed.contains("PHASE:WAITING_FOR_READY") -> events.add(ParsedLineEvent.PhaseChanged(SessionPhase.WAITING_FOR_READY))
        }

        // GPU & Compatibility metadata
        if (trimmed.startsWith("[hf4all][gpu]")) {
            events.add(ParsedLineEvent.GpuSummaryLine(trimmed.removePrefix("[hf4all][gpu]").trim()))
        }
        if (trimmed.startsWith("[hf4all][target]")) {
            events.add(ParsedLineEvent.TargetSummaryLine(trimmed.removePrefix("[hf4all][target]").trim()))
        }
        if (trimmed.startsWith("[hf4all][compat-warning]")) {
            events.add(ParsedLineEvent.CompatWarningLine(trimmed.removePrefix("[hf4all][compat-warning]").trim()))
        }
        if (trimmed.contains("[compat-diagnosis]")) {
            events.add(ParsedLineEvent.CompatDiagnosisLine(trimmed.substringAfter("[compat-diagnosis]").trim()))
        }

        // Bucket mode markers
        if (trimmed.contains("BUCKET_MODE:LIVE_MOUNT")) {
            events.add(ParsedLineEvent.BucketModeDetected("Live Mount (hf-mount)"))
        } else if (trimmed.contains("BUCKET_MODE:STAGED_SYNC")) {
            events.add(ParsedLineEvent.BucketModeDetected("Staged Sync (manual Sync Back required)"))
        }

        // Interactive prompt detection
        detectPrompt(trimmed, existingWarnings)?.let { prompt ->
            events.add(ParsedLineEvent.PromptDetected(prompt))
        }

        return events
    }

    fun detectPrompt(trimmed: String, existingWarnings: List<String> = emptyList()): RemotePrompt? {
        return when {
            trimmed.startsWith("HF4ALL_PROMPT:HF_TOKEN") -> {
                RemotePrompt.HfTokenPrompt(
                    trimmed.removePrefix("HF4ALL_PROMPT:HF_TOKEN").trim()
                        .ifBlank { "Enter your Hugging Face access token:" }
                )
            }
            trimmed.contains("Enter your token", ignoreCase = true) ||
                trimmed.contains("Token (add your token", ignoreCase = true) ||
                trimmed.contains("Hugging Face access token", ignoreCase = true) -> {
                RemotePrompt.HfTokenPrompt(trimmed)
            }
            trimmed.startsWith("HF4ALL_PROMPT:CIVITAI_TOKEN") ||
                trimmed.contains("Civitai API token", ignoreCase = true) -> {
                RemotePrompt.CivitaiTokenPrompt(
                    trimmed.removePrefix("HF4ALL_PROMPT:CIVITAI_TOKEN").trim()
                        .ifBlank { "Optional Civitai API token (leave blank to skip):" }
                )
            }
            trimmed.startsWith("HF4ALL_PROMPT:MODEL_SELECT") -> {
                val body = trimmed.removePrefix("HF4ALL_PROMPT:MODEL_SELECT").trim()
                val detected = if (body.startsWith("Detected models:")) {
                    body.substringAfter("Detected models:")
                        .substringBefore("|")
                        .split(",")
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                } else {
                    emptyList()
                }
                RemotePrompt.ModelSelectionPrompt(
                    message = body,
                    detectedModels = detected
                )
            }
            trimmed.startsWith("HF4ALL_PROMPT:COMPAT_CONFIRM") ||
                trimmed.contains("Continue anyway? [y/N]", ignoreCase = true) -> {
                RemotePrompt.CompatibilityConfirmPrompt(
                    message = trimmed.removePrefix("HF4ALL_PROMPT:COMPAT_CONFIRM").trim()
                        .ifBlank { "Compatibility warning detected. Continue anyway?" },
                    warnings = existingWarnings
                )
            }
            else -> null
        }
    }
}
