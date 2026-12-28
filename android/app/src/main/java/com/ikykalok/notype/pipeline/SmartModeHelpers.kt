package com.ikykalok.notype.pipeline

import com.ikykalok.notype.data.RunLogEntity
import com.ikykalok.notype.data.SmartDictationMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Per-App Auto-Mode Memory: remembers the user's preferred SmartDictationMode per app package,
 * falling back to sensible defaults (e.g. WhatsApp -> Chat/Hinglish, Gmail -> Professional).
 */
object PerAppModeMemory {
    private val json = Json { ignoreUnknownKeys = true }

    fun resolveMode(
        packageName: String?,
        perAppAutoModeEnabled: Boolean,
        perAppMapJson: String,
        fallbackMode: SmartDictationMode
    ): SmartDictationMode {
        if (!perAppAutoModeEnabled || packageName.isNullOrBlank()) return fallbackMode
        val map = decodeMap(perAppMapJson)
        val savedId = map[packageName]
        return if (!savedId.isNullOrBlank()) {
            SmartDictationMode.fromId(savedId)
        } else {
            SmartDictationMode.defaultForPackage(packageName)
        }
    }

    fun recordMode(perAppMapJson: String, packageName: String?, mode: SmartDictationMode): String {
        if (packageName.isNullOrBlank()) return perAppMapJson
        val map = decodeMap(perAppMapJson).toMutableMap()
        map[packageName] = mode.id
        return buildJsonObject {
            map.forEach { (k, v) -> put(k, v) }
        }.toString()
    }

    private fun decodeMap(raw: String): Map<String, String> {
        if (raw.isBlank() || raw == "{}") return emptyMap()
        return runCatching {
            val obj: JsonObject = json.parseToJsonElement(raw).jsonObject
            obj.mapNotNull { (k, v) ->
                val str = runCatching { v.jsonPrimitive.content }.getOrNull()
                if (!str.isNullOrBlank()) k to str else null
            }.toMap()
        }.getOrDefault(emptyMap())
    }
}

/**
 * Instant (<5ms) local deterministic polish used by Turbo Mode and Offline Pure Mode.
 */
object TurboLocalPolisher {
    private val MULTI_SPACE = Regex("[ \\t]{2,}")
    private val SPACE_BEFORE_PUNCT = Regex("\\s+([,.!?;:])")

    fun polish(raw: String): String {
        var text = raw.trim()
        if (text.isEmpty()) return ""
        text = text.replace(MULTI_SPACE, " ")
        text = text.replace(SPACE_BEFORE_PUNCT, "$1")
        val firstAlpha = text.indexOfFirst { it.isLetter() }
        if (firstAlpha == 0) {
            text = text.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        }
        return text
    }
}

/**
 * Spoken punctuation & undo commands (works identically Online and Offline).
 */
object SpokenCommandProcessor {
    data class Result(
        val text: String,
        val undoLastDictation: Boolean = false
    )

    private val SCRATCH_ALL_REGEX = Regex("(?i)(?:^|\\s)(?:scratch that|undo last|delete that|never mind that)[.!?,\\s]*$")
    private val NEW_PARAGRAPH_REGEX = Regex("(?i)\\bnew paragraph\\b[,.!?]*")
    private val NEW_LINE_REGEX = Regex("(?i)\\bnew line\\b[,.!?]*")

    fun apply(input: String, enabled: Boolean): Result {
        if (!enabled || input.isBlank()) return Result(input)
        val trimmed = input.trim()
        if (SCRATCH_ALL_REGEX.containsMatchIn(trimmed)) {
            val withoutCmd = trimmed.replace(SCRATCH_ALL_REGEX, "").trim()
            if (withoutCmd.isEmpty()) {
                return Result(text = "", undoLastDictation = true)
            }
            return Result(text = withoutCmd, undoLastDictation = false)
        }
        val formatted = trimmed
            .replace(NEW_PARAGRAPH_REGEX, "\n\n")
            .replace(NEW_LINE_REGEX, "\n")
            .replace(Regex("[ \\t]*\\n[ \\t]*"), "\n")
            .trim()
        return Result(text = formatted, undoLastDictation = false)
    }
}

/**
 * Local-only dictation speed & time-saved summary computed strictly from Room RunLog entries.
 */
data class LocalSpeedStats(
    val totalDictations: Int,
    val totalWords: Int,
    val estimatedMinutesSaved: Int
) {
    companion object {
        fun fromRunLogs(logs: List<RunLogEntity>): LocalSpeedStats {
            val now = System.currentTimeMillis()
            val weekAgo = now - 7L * 24L * 60L * 60L * 1000L
            val recent = logs.filter { it.timestampMillis >= weekAgo && it.cleanedTranscript.isNotBlank() }
            val words = recent.sumOf { entry ->
                entry.cleanedTranscript.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
            }
            // Average mobile typing ~35 WPM vs dictation ~135 WPM -> ~1 min saved per 48 dictated words
            val minutesSaved = (words / 48.0).toInt().coerceAtLeast(if (words > 0) 1 else 0)
            return LocalSpeedStats(
                totalDictations = recent.size,
                totalWords = words,
                estimatedMinutesSaved = minutesSaved
            )
        }
    }
}
