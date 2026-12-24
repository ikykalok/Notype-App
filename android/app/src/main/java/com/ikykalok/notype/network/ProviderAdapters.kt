package com.ikykalok.notype.network

import com.ikykalok.notype.audio.VoiceActivityDetector
import com.ikykalok.notype.data.CustomAsrConfig
import com.ikykalok.notype.pipeline.ThinkTagStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Native adapters for non-OpenAI cloud & custom ASR/LLM protocols:
 * - Sarvam AI (saaras:v4 / saaras:v3, 30s silence-snapped chunks, codemix/transcribe/verbatim/translate/translit)
 * - Anthropic Claude (/v1/messages)
 * - Google Gemini (/v1beta/models/{model}:generateContent)
 * - Deepgram (/v1/listen)
 * - ElevenLabs Scribe (/v1/speech-to-text)
 * - Custom ASR HTTP multipart adapter with configurable JSON dot-path extractor
 */
object ProviderAdapters {

    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val wavMediaType = "audio/wav".toMediaType()

    private val sarvamRestLanguages = setOf(
        "as", "bn", "brx", "doi", "en", "gu", "hi", "kn", "kok", "ks", "mai",
        "ml", "mni", "mr", "ne", "od", "pa", "sa", "sat", "sd", "ta", "te", "ur"
    )
    private val sarvamModes = setOf("codemix", "transcribe", "verbatim", "translate", "translit")

    fun sarvamLanguageCode(language: String): String? {
        val rawBase = language.trim().lowercase().substringBefore('-')
        val code = if (rawBase == "or") "od" else rawBase
        return if (code in sarvamRestLanguages) "$code-IN" else null
    }

    fun resolveSarvamMode(mode: String): String =
        if (mode in sarvamModes) mode else "codemix"

    fun sarvamKeyterms(vocabularyTerms: List<String>): List<String> =
        vocabularyTerms.map { it.trim() }.filter { it.isNotEmpty() && it.length <= 64 }.distinct().take(50)

    fun extractJsonDotPath(rawJson: String, dotPath: String): String {
        val root = runCatching { json.parseToJsonElement(rawJson) }.getOrNull() ?: return ""
        var current: JsonElement = root
        val segments = dotPath.ifBlank { "text" }.split('.')
        for (segment in segments) {
            current = when (current) {
                is JsonObject -> current[segment] ?: return ""
                is JsonArray -> {
                    val idx = segment.toIntOrNull() ?: return ""
                    current.getOrNull(idx) ?: return ""
                }
                else -> return ""
            }
        }
        return (current as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    }

    suspend fun transcribeSarvam(
        client: OkHttpClient,
        baseUrl: String,
        apiKey: String,
        model: String,
        wavFile: File,
        language: String,
        sarvamMode: String,
        vocabularyTerms: List<String>,
        timeoutSeconds: Int
    ): String = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) throw ProviderApiException("Sarvam AI requires an API subscription key.", 401)
        val cleanModel = model.ifBlank { "saaras:v4" }
        if (cleanModel !in setOf("saaras:v4", "saaras:v3")) {
            throw ProviderApiException("Unsupported Sarvam model: $cleanModel", 400)
        }
        val allBytes = wavFile.readBytes()
        val pcmBytes = if (allBytes.size > 44 && allBytes.copyOfRange(0, 4).contentEquals("RIFF".toByteArray())) {
            allBytes.copyOfRange(44, allBytes.size)
        } else {
            allBytes
        }
        val pcmShorts = VoiceActivityDetector.littleEndianBytesToShorts(pcmBytes)
        val chunks = VoiceActivityDetector.silenceChunk(pcmShorts, maxSeconds = 30.0)
        if (chunks.isEmpty()) return@withContext ""

        val endpoint = "${baseUrl.trimEnd('/')}/speech-to-text"
        val langCode = sarvamLanguageCode(language)
        val mode = resolveSarvamMode(sarvamMode)
        val terms = if (cleanModel == "saaras:v4") sarvamKeyterms(vocabularyTerms) else emptyList()
        val timedClient = client.newBuilder()
            .callTimeout(timeoutSeconds.toLong(), TimeUnit.SECONDS)
            .readTimeout(timeoutSeconds.toLong(), TimeUnit.SECONDS)
            .build()

        val out = mutableListOf<String>()
        for (chunk in chunks) {
            val chunkWav = VoiceActivityDetector.wavFromPcm16(chunk.samples, VoiceActivityDetector.SAMPLE_RATE)
            val bodyBuilder = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("model", cleanModel)
                .addFormDataPart("mode", mode)
            if (langCode != null) bodyBuilder.addFormDataPart("language_code", langCode)
            if (terms.isNotEmpty()) {
                val jsonTerms = buildJsonArray { terms.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
                bodyBuilder.addFormDataPart("keyterms", jsonTerms.toString())
            }
            bodyBuilder.addFormDataPart("file", "audio.wav", chunkWav.toRequestBody(wavMediaType))

            val req = Request.Builder()
                .url(endpoint)
                .post(bodyBuilder.build())
                .header("api-subscription-key", apiKey.trim())
                .header("Accept", "application/json")
                .build()

            timedClient.newCall(req).execute().use { res ->
                val raw = res.body?.string().orEmpty()
                if (!res.isSuccessful) {
                    throw ProviderApiException("Sarvam AI returned HTTP ${res.code}.", res.code)
                }
                val text = extractJsonDotPath(raw, "transcript")
                if (text.isNotEmpty()) out.add(text)
            }
        }
        out.joinToString(" ").trim()
    }

    suspend fun transcribeElevenLabs(
        client: OkHttpClient,
        baseUrl: String,
        apiKey: String,
        model: String,
        wavFile: File,
        language: String,
        timeoutSeconds: Int
    ): String = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) throw ProviderApiException("ElevenLabs requires an API key.", 401)
        val bodyBuilder = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model_id", model.ifBlank { "scribe_v3" })
            .addFormDataPart("tag_audio_events", "false")
        val lang = language.trim().substringBefore('-').lowercase()
        if (lang.isNotEmpty()) bodyBuilder.addFormDataPart("language_code", lang)
        bodyBuilder.addFormDataPart("file", wavFile.name, wavFile.readBytes().toRequestBody(wavMediaType))

        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/speech-to-text")
            .post(bodyBuilder.build())
            .header("xi-api-key", apiKey.trim())
            .header("Accept", "application/json")
            .build()

        val timedClient = client.newBuilder()
            .callTimeout(timeoutSeconds.toLong(), TimeUnit.SECONDS)
            .readTimeout(timeoutSeconds.toLong(), TimeUnit.SECONDS)
            .build()

        timedClient.newCall(req).execute().use { res ->
            val raw = res.body?.string().orEmpty()
            if (res.code == 400 && raw.contains("audio_too_short")) return@withContext ""
            if (!res.isSuccessful) throw ProviderApiException("ElevenLabs returned HTTP ${res.code}.", res.code)
            val text = extractJsonDotPath(raw, "text")
            if (text == "[pause]") "" else text
        }
    }

    suspend fun transcribeDeepgram(
        client: OkHttpClient,
        baseUrl: String,
        apiKey: String,
        model: String,
        wavFile: File,
        language: String,
        timeoutSeconds: Int
    ): String = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) throw ProviderApiException("Deepgram requires an API key.", 401)
        val cleanModel = model.ifBlank { "nova-3" }
        val lang = language.trim().substringBefore('-').lowercase()
        val query = if (lang.isNotEmpty()) "model=$cleanModel&smart_format=true&language=$lang"
        else "model=$cleanModel&smart_format=true&detect_language=true"

        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/listen?$query")
            .post(wavFile.readBytes().toRequestBody(wavMediaType))
            .header("Authorization", "Token ${apiKey.trim()}")
            .header("Content-Type", "audio/wav")
            .header("Accept", "application/json")
            .build()

        val timedClient = client.newBuilder()
            .callTimeout(timeoutSeconds.toLong(), TimeUnit.SECONDS)
            .readTimeout(timeoutSeconds.toLong(), TimeUnit.SECONDS)
            .build()

        timedClient.newCall(req).execute().use { res ->
            val raw = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw ProviderApiException("Deepgram returned HTTP ${res.code}.", res.code)
            extractJsonDotPath(raw, "results.channels.0.alternatives.0.transcript")
        }
    }

    suspend fun transcribeCustomAsr(
        client: OkHttpClient,
        url: String,
        apiKey: String,
        model: String,
        wavFile: File,
        language: String,
        configJson: String,
        timeoutSeconds: Int
    ): String = withContext(Dispatchers.IO) {
        val cfg = runCatching {
            if (configJson.isBlank()) CustomAsrConfig()
            else json.decodeFromString<CustomAsrConfig>(configJson)
        }.getOrDefault(CustomAsrConfig())

        val bodyBuilder = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart(cfg.audioField.ifBlank { "file" }, wavFile.name, wavFile.readBytes().toRequestBody(wavMediaType))
        if (model.isNotBlank()) bodyBuilder.addFormDataPart("model", model)
        if (language.isNotBlank()) bodyBuilder.addFormDataPart("language", language)

        val reqBuilder = Request.Builder()
            .url(url.trim())
            .post(bodyBuilder.build())
            .header("Accept", "application/json")
        if (apiKey.isNotBlank() && cfg.authHeader.isNotBlank()) {
            reqBuilder.header(cfg.authHeader.trim(), "${cfg.authPrefix}${apiKey.trim()}")
        }

        val timedClient = client.newBuilder()
            .callTimeout(timeoutSeconds.toLong(), TimeUnit.SECONDS)
            .readTimeout(timeoutSeconds.toLong(), TimeUnit.SECONDS)
            .build()

        timedClient.newCall(reqBuilder.build()).execute().use { res ->
            val raw = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw ProviderApiException("Custom ASR returned HTTP ${res.code}.", res.code)
            extractJsonDotPath(raw, cfg.responsePath.ifBlank { "text" })
        }
    }

    suspend fun chatAnthropic(
        client: OkHttpClient,
        baseUrl: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        userMessage: String,
        timeoutSeconds: Int
    ): String = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) throw ProviderApiException("Anthropic requires an API key.", 401)
        val payload = buildJsonObject {
            put("model", model.ifBlank { "claude-sonnet-4-6" })
            put("max_tokens", 4096)
            put("temperature", 0.0)
            put("system", systemPrompt)
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("content", userMessage)
                })
            })
        }
        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/messages")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("x-api-key", apiKey.trim())
            .header("anthropic-version", "2023-06-01")
            .header("Content-Type", "application/json")
            .build()

        val timedClient = client.newBuilder()
            .callTimeout(timeoutSeconds.toLong(), TimeUnit.SECONDS)
            .readTimeout(timeoutSeconds.toLong(), TimeUnit.SECONDS)
            .build()

        timedClient.newCall(req).execute().use { res ->
            val raw = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw ProviderApiException("Anthropic returned HTTP ${res.code}.", res.code)
            val obj = runCatching { json.parseToJsonElement(raw).jsonObject }
                .getOrElse { throw ProviderApiException("Invalid Anthropic JSON response.") }
            val contentArray = obj["content"] as? JsonArray ?: throw ProviderApiException("Missing Anthropic content.")
            val combined = contentArray.mapNotNull { elem ->
                val block = elem as? JsonObject ?: return@mapNotNull null
                if (block["type"]?.jsonPrimitive?.contentOrNull == "text") {
                    block["text"]?.jsonPrimitive?.contentOrNull
                } else {
                    null
                }
            }.joinToString("")
            val cleaned = ThinkTagStripper.strip(combined)
            if (cleaned.isBlank()) throw ProviderApiException("Anthropic returned empty content.")
            cleaned
        }
    }

    suspend fun chatGemini(
        client: OkHttpClient,
        baseUrl: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        userMessage: String,
        timeoutSeconds: Int
    ): String = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) throw ProviderApiException("Google Gemini requires an API key.", 401)
        val cleanModel = model.ifBlank { "gemini-2.5-flash" }.removePrefix("models/").trim()
        val payload = buildJsonObject {
            put("systemInstruction", buildJsonObject {
                put("parts", buildJsonArray { add(buildJsonObject { put("text", systemPrompt) }) })
            })
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("parts", buildJsonArray { add(buildJsonObject { put("text", userMessage) }) })
                })
            })
            put("generationConfig", buildJsonObject { put("temperature", 0.0) })
        }
        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/models/$cleanModel:generateContent")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("x-goog-api-key", apiKey.trim())
            .header("Content-Type", "application/json")
            .build()

        val timedClient = client.newBuilder()
            .callTimeout(timeoutSeconds.toLong(), TimeUnit.SECONDS)
            .readTimeout(timeoutSeconds.toLong(), TimeUnit.SECONDS)
            .build()

        timedClient.newCall(req).execute().use { res ->
            val raw = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw ProviderApiException("Gemini returned HTTP ${res.code}.", res.code)
            val text = extractJsonDotPath(raw, "candidates.0.content.parts.0.text")
            val cleaned = ThinkTagStripper.strip(text)
            if (cleaned.isBlank()) throw ProviderApiException("Gemini returned empty content.")
            cleaned
        }
    }
}
