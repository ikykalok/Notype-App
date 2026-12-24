package com.ikykalok.notype.network

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Discovers, parses, and smart-filters OpenAI-compatible & FreeLLMAPI models.
 * Handles router pinning (auto, auto:fast, auto:smart, auto:reliable, auto:balanced, auto:cheap,
 * plus any auto:* ID, strictly excluding "fusion") and capability filtering.
 */
object ModelDiscoveryService {

    private val json = Json { ignoreUnknownKeys = true }

    val pinnedFreeLlmRouters: List<String> = listOf(
        "auto",
        "auto:fast",
        "auto:smart",
        "auto:reliable",
        "auto:balanced",
        "auto:cheap"
    )

    private val nonChatKeywords = listOf(
        "embedding",
        "embed",
        "whisper",
        "tts",
        "dall-e",
        "flux",
        "stable-diffusion",
        "moderation",
        "rerank",
        "orpheus",
        "transcribe",
        "speech",
        "audio-preview",
        "imagen"
    )

    private val sttKeywords = listOf(
        "whisper",
        "transcribe",
        "stt",
        "asr"
    )

    data class DiscoveredModels(
        val routerModels: List<String>,
        val chatModels: List<String>,
        val sttModels: List<String>,
        val allModels: List<String>
    )

    fun parseModelIds(responseBody: String): List<String> {
        val trimmed = responseBody.trim()
        if (trimmed.isEmpty()) return emptyList()

        val root = runCatching { json.parseToJsonElement(trimmed) }.getOrNull() ?: return emptyList()
        val array: JsonArray? = when (root) {
            is JsonObject -> root["data"]?.let { it as? JsonArray }
                ?: root["models"]?.let { it as? JsonArray }
            is JsonArray -> root
            else -> null
        }
        if (array == null) return emptyList()

        return array.mapNotNull { element ->
            when (element) {
                is JsonObject -> element["id"]?.jsonPrimitive?.contentOrNull
                    ?: element["name"]?.jsonPrimitive?.contentOrNull
                else -> element.jsonPrimitive.contentOrNull
            }?.trim()?.takeIf { it.isNotEmpty() }
        }.distinct()
    }

    fun organizeModels(
        rawModelIds: List<String>,
        isFreeLlmApi: Boolean,
        showAllModels: Boolean = false
    ): DiscoveredModels {
        // Never include "fusion" in the auto-populated router list.
        val cleaned = rawModelIds
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

        val discoveredAuto = cleaned.filter {
            val lower = it.lowercase()
            (lower == "auto" || lower.startsWith("auto:")) && lower != "fusion"
        }

        val routers = if (isFreeLlmApi || discoveredAuto.isNotEmpty()) {
            (pinnedFreeLlmRouters + discoveredAuto)
                .filter { !it.equals("fusion", ignoreCase = true) }
                .distinct()
        } else {
            emptyList()
        }

        val nonRouterModels = cleaned.filter {
            val lower = it.lowercase()
            lower != "fusion" && lower != "auto" && !lower.startsWith("auto:")
        }

        val chatModels = if (showAllModels) {
            nonRouterModels.sorted()
        } else {
            nonRouterModels.filter { isLikelyChatModel(it) }.sorted()
        }

        val sttModels = if (showAllModels) {
            cleaned.sorted()
        } else {
            nonRouterModels.filter { isLikelySttModel(it) }.sorted()
        }

        return DiscoveredModels(
            routerModels = routers,
            chatModels = chatModels,
            sttModels = sttModels,
            allModels = cleaned.sorted()
        )
    }

    fun isLikelyChatModel(modelId: String): Boolean {
        val lower = modelId.lowercase()
        if (lower == "fusion") return false
        return nonChatKeywords.none { keyword -> lower.contains(keyword) }
    }

    fun isLikelySttModel(modelId: String): Boolean {
        val lower = modelId.lowercase()
        return sttKeywords.any { keyword -> lower.contains(keyword) }
    }

    fun isAutoRouterModel(modelId: String): Boolean {
        val lower = modelId.trim().lowercase()
        return (lower == "auto" || lower.startsWith("auto:")) && lower != "fusion"
    }
}
