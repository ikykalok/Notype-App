package com.ikykalok.notype.network

import com.ikykalok.notype.data.ProviderPreset
import com.ikykalok.notype.data.ProviderProtocol

data class ApiAutoDetectResult(
    val success: Boolean,
    val preset: ProviderPreset,
    val baseUrl: String,
    val protocol: ProviderProtocol,
    val apiKey: String,
    val selectedSttModel: String,
    val selectedLlmModel: String,
    val selectedFallbackLlmModel: String,
    val supportsStt: Boolean,
    val supportsLlm: Boolean,
    val message: String,
    val rawModels: List<String> = emptyList()
)

/**
 * Single-box API key & local-server auto-detector.
 * Identifies provider by key prefix (or custom URL), probes live authentication,
 * selects verified working STT/LLM models, and rejects fake/invalid keys cleanly.
 */
object ApiAutoDetector {

    fun detectCandidates(rawKey: String, customBaseUrl: String = ""): List<ProviderPreset> {
        val cleanUrl = customBaseUrl.trim()
        val key = rawKey.trim()

        if (cleanUrl.isNotEmpty()) {
            val lowerUrl = cleanUrl.lowercase()
            return when {
                lowerUrl.contains(":31415") -> listOf(ProviderPreset.FREE_LLM_API)
                lowerUrl.startsWith("ws://") || lowerUrl.startsWith("wss://") -> listOf(ProviderPreset.WHISPERFLOW)
                lowerUrl.contains(":11434") -> listOf(ProviderPreset.OLLAMA)
                lowerUrl.contains(":1234") -> listOf(ProviderPreset.LM_STUDIO)
                lowerUrl.contains(":8080") -> listOf(ProviderPreset.WHISPER_SERVER)
                lowerUrl.contains("groq.com") -> listOf(ProviderPreset.GROQ)
                lowerUrl.contains("openai.com") -> listOf(ProviderPreset.OPENAI)
                lowerUrl.contains("openrouter.ai") -> listOf(ProviderPreset.OPENROUTER)
                lowerUrl.contains("anthropic.com") -> listOf(ProviderPreset.ANTHROPIC)
                lowerUrl.contains("generativelanguage.googleapis.com") -> listOf(ProviderPreset.GEMINI)
                lowerUrl.contains("sarvam.ai") -> listOf(ProviderPreset.SARVAM_AI)
                else -> listOf(ProviderPreset.CUSTOM)
            }
        }

        return when {
            key.startsWith("gsk_") -> listOf(ProviderPreset.GROQ)
            key.startsWith("sk-or-v1-") || key.startsWith("sk-or-") -> listOf(ProviderPreset.OPENROUTER)
            key.startsWith("sk-ant-") -> listOf(ProviderPreset.ANTHROPIC)
            key.startsWith("AIza") -> listOf(ProviderPreset.GEMINI)
            key.startsWith("fw_") -> listOf(ProviderPreset.FIREWORKS)
            key.startsWith("sk-proj-") || key.startsWith("sk-") ->
                listOf(ProviderPreset.OPENAI, ProviderPreset.TOGETHER, ProviderPreset.DEEPINFRA, ProviderPreset.FIREWORKS)
            else ->
                listOf(ProviderPreset.GROQ, ProviderPreset.OPENAI, ProviderPreset.OPENROUTER, ProviderPreset.DEEPGRAM)
        }
    }

    suspend fun detectAndVerify(
        client: OpenAiCompatibleClient,
        rawKey: String,
        customBaseUrl: String = ""
    ): ApiAutoDetectResult {
        val key = rawKey.trim()
        val customUrl = customBaseUrl.trim()
        if (key.isEmpty() && customUrl.isEmpty()) {
            return ApiAutoDetectResult(
                success = false,
                preset = ProviderPreset.GROQ,
                baseUrl = ProviderPreset.GROQ.defaultBaseUrl,
                protocol = ProviderProtocol.OPENAI_COMPATIBLE,
                apiKey = "",
                selectedSttModel = "",
                selectedLlmModel = "",
                selectedFallbackLlmModel = "",
                supportsStt = false,
                supportsLlm = false,
                message = "Paste an API key or enter a local server URL."
            )
        }

        val candidates = detectCandidates(key, customUrl)
        var firstAuthFailure: ApiAutoDetectResult? = null
        var lastFailure: ApiAutoDetectResult? = null

        for (preset in candidates) {
            val baseUrl = if (customUrl.isNotEmpty()) customUrl else preset.defaultBaseUrl
            val isFreeLlm = preset == ProviderPreset.FREE_LLM_API || baseUrl.contains(":31415")
            val test = client.testProviderConnection(
                baseUrl = baseUrl,
                apiKey = key,
                protocol = preset.protocol,
                isFreeLlmApi = isFreeLlm
            )
            if (test.success) {
                val (stt, llm, fallback) = pickBestModels(preset, test.rawModels, isFreeLlm)
                val capabilityNote = when {
                    preset.supportsStt && preset.supportsLlm -> "Voice + AI Cleanup ready"
                    preset.supportsStt -> "Voice STT ready"
                    else -> "AI Cleanup ready (auto-paired with On-Device/Offline STT)"
                }
                return ApiAutoDetectResult(
                    success = true,
                    preset = preset,
                    baseUrl = baseUrl,
                    protocol = preset.protocol,
                    apiKey = key,
                    selectedSttModel = stt,
                    selectedLlmModel = llm,
                    selectedFallbackLlmModel = fallback,
                    supportsStt = preset.supportsStt,
                    supportsLlm = preset.supportsLlm,
                    message = "${preset.displayName} verified! $capabilityNote",
                    rawModels = test.rawModels
                )
            } else {
                val isAuthErr = test.message.contains("401") || test.message.contains("403")
                val failure = ApiAutoDetectResult(
                    success = false,
                    preset = preset,
                    baseUrl = baseUrl,
                    protocol = preset.protocol,
                    apiKey = key,
                    selectedSttModel = preset.defaultSttModel,
                    selectedLlmModel = preset.defaultLlmModel,
                    selectedFallbackLlmModel = preset.defaultFallbackModel,
                    supportsStt = preset.supportsStt,
                    supportsLlm = preset.supportsLlm,
                    message = if (isAuthErr) {
                        "Invalid API key — rejected by ${preset.displayName}. Please check your key."
                    } else {
                        "${preset.displayName}: ${test.message}"
                    }
                )
                if (isAuthErr && firstAuthFailure == null) firstAuthFailure = failure
                lastFailure = failure
            }
        }

        return firstAuthFailure ?: lastFailure ?: ApiAutoDetectResult(
            success = false,
            preset = ProviderPreset.CUSTOM,
            baseUrl = customUrl,
            protocol = ProviderProtocol.OPENAI_COMPATIBLE,
            apiKey = key,
            selectedSttModel = "",
            selectedLlmModel = "",
            selectedFallbackLlmModel = "",
            supportsStt = false,
            supportsLlm = false,
            message = "Could not verify provider connection."
        )
    }

    fun pickBestModels(
        preset: ProviderPreset,
        rawModels: List<String>,
        isFreeLlmApi: Boolean
    ): Triple<String, String, String> {
        val cleaned = rawModels
            .map { it.trim() }
            .filter { it.isNotEmpty() && !(isFreeLlmApi && it.equals("fusion", ignoreCase = true)) }

        if (isFreeLlmApi) {
            val llm = cleaned.firstOrNull { it.equals("auto:fast", true) }
                ?: cleaned.firstOrNull { it.equals("auto", true) }
                ?: cleaned.firstOrNull { it.startsWith("auto:", true) }
                ?: cleaned.firstOrNull()
                ?: "auto:fast"
            val fb = cleaned.firstOrNull { it.equals("auto:reliable", true) }
                ?: cleaned.firstOrNull { it.equals("auto:smart", true) }
                ?: "auto:reliable"
            return Triple("", llm, fb)
        }

        val stt = if (!preset.supportsStt) {
            ""
        } else {
            val sttPrefs = when (preset) {
                ProviderPreset.GROQ -> listOf("whisper-large-v3-turbo", "whisper-large-v3", "distil-whisper-large-v3-en")
                ProviderPreset.OPENAI -> listOf("whisper-1", "gpt-4o-mini-transcribe", "gpt-4o-transcribe")
                else -> listOf(preset.defaultSttModel)
            }
            sttPrefs.firstOrNull { pref -> cleaned.any { it.equals(pref, ignoreCase = true) } }
                ?: cleaned.firstOrNull { it.contains("whisper", ignoreCase = true) }
                ?: preset.defaultSttModel
        }

        val llm = if (!preset.supportsLlm) {
            ""
        } else {
            val llmPrefs = when (preset) {
                ProviderPreset.GROQ -> listOf(
                    "llama-3.3-70b-versatile",
                    "llama-3.1-8b-instant",
                    "openai/gpt-oss-20b",
                    "qwen/qwen3-32b"
                )
                ProviderPreset.OPENAI -> listOf("gpt-4o-mini", "gpt-4.1-mini", "gpt-4o")
                ProviderPreset.OPENROUTER -> listOf("openai/gpt-4o-mini", "google/gemini-2.5-flash", "meta-llama/llama-3.3-70b-instruct")
                else -> listOf(preset.defaultLlmModel)
            }
            llmPrefs.firstOrNull { pref -> cleaned.any { it.equals(pref, ignoreCase = true) } }
                ?: cleaned.firstOrNull { !it.contains("whisper", true) && !it.contains("tts", true) && !it.contains("embed", true) }
                ?: preset.defaultLlmModel
        }

        val fallback = if (!preset.supportsLlm) {
            ""
        } else {
            cleaned.firstOrNull {
                !it.equals(llm, true) && !it.contains("whisper", true) && !it.contains("tts", true) && !it.contains("embed", true)
            } ?: preset.defaultFallbackModel
        }

        return Triple(stt, llm, fallback)
    }
}
