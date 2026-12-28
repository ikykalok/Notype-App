package com.ikykalok.notype.network

import com.ikykalok.notype.data.ProviderProtocol
import com.ikykalok.notype.pipeline.ThinkTagStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

class ProviderApiException(
    message: String,
    val statusCode: Int? = null,
    val retryAfterSeconds: Long = 60L
) : IOException(message)

data class ConnectionTestResult(
    val success: Boolean,
    val modelCount: Int,
    val message: String,
    val rawModels: List<String> = emptyList()
)

data class ChatMessage(
    val role: String,
    val content: String
)

class OpenAiCompatibleClient(
    baseClient: OkHttpClient = defaultOkHttpClient()
) {
    private val json = Json { ignoreUnknownKeys = true }
    val httpClient: OkHttpClient = baseClient
    private val client: OkHttpClient = baseClient

    suspend fun testProviderConnection(
        baseUrl: String,
        apiKey: String,
        protocol: ProviderProtocol,
        isFreeLlmApi: Boolean = false
    ): ConnectionTestResult = when (protocol) {
        ProviderProtocol.WHISPERFLOW_WS -> {
            runCatching {
                val info = WhisperFlowClient(httpClient).probeReady(baseUrl, apiKey)
                ConnectionTestResult(
                    success = true,
                    modelCount = info.models.size,
                    message = "WhisperFlow v${info.version} ready (${info.models.size} models)",
                    rawModels = info.models
                )
            }.getOrElse {
                ConnectionTestResult(false, 0, it.message ?: "WhisperFlow server unreachable.")
            }
        }
        ProviderProtocol.ANTHROPIC -> ConnectionTestResult(
            success = apiKey.isNotBlank(),
            modelCount = 3,
            message = if (apiKey.isNotBlank()) "Anthropic key configured" else "Enter your Anthropic API key.",
            rawModels = listOf("claude-sonnet-4-6", "claude-haiku-4-5", "claude-opus-4-6")
        )
        ProviderProtocol.GEMINI -> ConnectionTestResult(
            success = apiKey.isNotBlank(),
            modelCount = 3,
            message = if (apiKey.isNotBlank()) "Gemini key configured" else "Enter your Google AI Studio API key.",
            rawModels = listOf("gemini-2.5-flash", "gemini-2.5-flash-lite", "gemini-2.5-pro")
        )
        ProviderProtocol.SARVAM_AI -> ConnectionTestResult(
            success = apiKey.isNotBlank(),
            modelCount = 2,
            message = if (apiKey.isNotBlank()) "Sarvam AI key configured" else "Enter your Sarvam subscription key.",
            rawModels = listOf("saaras:v4", "saaras:v3")
        )
        ProviderProtocol.DEEPGRAM -> ConnectionTestResult(
            success = apiKey.isNotBlank(),
            modelCount = 2,
            message = if (apiKey.isNotBlank()) "Deepgram key configured" else "Enter your Deepgram API key.",
            rawModels = listOf("nova-3", "nova-3-medical")
        )
        ProviderProtocol.ELEVENLABS -> ConnectionTestResult(
            success = apiKey.isNotBlank(),
            modelCount = 1,
            message = if (apiKey.isNotBlank()) "ElevenLabs key configured" else "Enter your ElevenLabs API key.",
            rawModels = listOf("scribe_v3")
        )
        ProviderProtocol.CUSTOM_ASR -> ConnectionTestResult(
            success = baseUrl.isNotBlank(),
            modelCount = 1,
            message = "Custom ASR endpoint saved",
            rawModels = listOf("default")
        )
        ProviderProtocol.OPENAI_COMPATIBLE -> testConnection(baseUrl, apiKey, isFreeLlmApi)
    }

    suspend fun fetchModels(
        baseUrl: String,
        apiKey: String,
        isFreeLlmApi: Boolean = false
    ): List<String> = withContext(Dispatchers.IO) {
        val validation = ProviderUrlValidator.normalizePreservingPath(baseUrl)
        if (!validation.isValid) {
            throw ProviderApiException(validation.errorMessage ?: "Invalid provider Base URL.")
        }
        val cleanBase = validation.normalizedUrl
        val timedClient = client.newBuilder()
            .callTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()

        // Try /models?available=true first (FreeLLMAPI & compatible routers), then fallback to /models.
        val primaryUrl = "$cleanBase/models?available=true"
        val primaryOutcome = executeGet(timedClient, primaryUrl, apiKey)
        if (primaryOutcome.isSuccess) {
            val ids = ModelDiscoveryService.parseModelIds(primaryOutcome.body)
            if (ids.isNotEmpty() || !isFreeLlmApi) {
                return@withContext ids
            }
        } else if (primaryOutcome.statusCode in setOf(401, 403)) {
            throw ProviderApiException(
                friendlyHttpMessage("Model discovery", primaryOutcome.statusCode ?: 401, cleanBase),
                statusCode = primaryOutcome.statusCode
            )
        }

        val fallbackUrl = "$cleanBase/models"
        val fallbackOutcome = executeGet(timedClient, fallbackUrl, apiKey)
        if (!fallbackOutcome.isSuccess) {
            throw ProviderApiException(
                fallbackOutcome.errorMessage
                    ?: friendlyHttpMessage("Model discovery", fallbackOutcome.statusCode ?: 0, cleanBase),
                statusCode = fallbackOutcome.statusCode
            )
        }
        ModelDiscoveryService.parseModelIds(fallbackOutcome.body)
    }

    suspend fun testConnection(
        baseUrl: String,
        apiKey: String,
        isFreeLlmApi: Boolean = false
    ): ConnectionTestResult = withContext(Dispatchers.IO) {
        val validation = ProviderUrlValidator.normalizePreservingPath(baseUrl)
        if (!validation.isValid) {
            return@withContext ConnectionTestResult(
                success = false,
                modelCount = 0,
                message = validation.errorMessage ?: "Invalid Base URL."
            )
        }
        return@withContext try {
            val models = fetchModels(validation.normalizedUrl, apiKey, isFreeLlmApi)
            val label = if (models.size == 1) "1 model found" else "${models.size} models found"
            ConnectionTestResult(
                success = true,
                modelCount = models.size,
                message = "Connected ($label)",
                rawModels = models
            )
        } catch (e: ProviderApiException) {
            ConnectionTestResult(
                success = false,
                modelCount = 0,
                message = e.message ?: "Connection test failed."
            )
        } catch (e: Exception) {
            ConnectionTestResult(
                success = false,
                modelCount = 0,
                message = friendlyNetworkMessage(e)
            )
        }
    }

    /**
     * Uploads audio to /audio/transcriptions and returns the raw JSON (or plain text) response body
     * so HallucinationFilter can inspect Whisper segment `no_speech_prob`.
     */
    suspend fun transcribeRaw(
        baseUrl: String,
        apiKey: String,
        model: String,
        audioFile: File,
        language: String = "",
        promptHint: String = "",
        timeoutSeconds: Int = 30
    ): String = withContext(Dispatchers.IO) {
        val validation = ProviderUrlValidator.normalizePreservingPath(baseUrl)
        if (!validation.isValid) {
            throw ProviderApiException(validation.errorMessage ?: "Invalid transcription URL.")
        }
        val cleanModel = model.trim()
        if (cleanModel.isEmpty()) {
            throw ProviderApiException("No speech-to-text model configured.")
        }

        val primaryFormat = responseFormatForModel(cleanModel)
        val mimeType = when {
            audioFile.name.endsWith(".wav", ignoreCase = true) -> "audio/wav"
            audioFile.name.endsWith(".m4a", ignoreCase = true) -> "audio/mp4"
            audioFile.name.endsWith(".mp3", ignoreCase = true) -> "audio/mpeg"
            else -> "audio/wav"
        }.toMediaType()

        fun buildMultipart(format: String): MultipartBody {
            val multipartBuilder = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("model", cleanModel)
                .addFormDataPart("response_format", format)

            val cleanLang = normalizeCloudWhisperLanguage(language)
            if (!cleanLang.isNullOrEmpty()) {
                multipartBuilder.addFormDataPart("language", cleanLang)
            }
            val effectiveHint = if (language.trim().equals("hinglish", ignoreCase = true) && promptHint.isBlank()) {
                "Transcribe Hindi and English speech cleanly."
            } else {
                promptHint.trim()
            }
            if (effectiveHint.isNotEmpty()) {
                multipartBuilder.addFormDataPart("prompt", effectiveHint)
            }
            multipartBuilder.addFormDataPart(
                "file",
                audioFile.name.ifBlank { "audio.wav" },
                audioFile.asRequestBody(mimeType)
            )
            return multipartBuilder.build()
        }

        fun buildReq(format: String): Request {
            val url = "${validation.normalizedUrl}/audio/transcriptions"
            val requestBuilder = Request.Builder()
                .url(url)
                .post(buildMultipart(format))
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
            val cleanKey = apiKey.trim()
            if (cleanKey.isNotEmpty()) {
                requestBuilder.header("Authorization", "Bearer $cleanKey")
            }
            return requestBuilder.build()
        }

        val timedClient = client.newBuilder()
            .callTimeout(timeoutSeconds.toLong(), TimeUnit.SECONDS)
            .readTimeout(timeoutSeconds.toLong(), TimeUnit.SECONDS)
            .writeTimeout(timeoutSeconds.toLong(), TimeUnit.SECONDS)
            .build()

        try {
            executeCall(timedClient, buildReq(primaryFormat), "Speech transcription", validation.normalizedUrl, cleanModel)
        } catch (e: ProviderApiException) {
            if (primaryFormat == "verbose_json" && (e.statusCode == 400 || e.statusCode == 422)) {
                executeCall(timedClient, buildReq("json"), "Speech transcription", validation.normalizedUrl, cleanModel)
            } else {
                throw e
            }
        }
    }

    /**
     * Fires a lightweight background TLS/HTTP2 socket preconnect to the active API host so
     * the connection is already warm by the time the user finishes speaking.
     */
    fun prewarmHost(baseUrl: String) {
        val validation = ProviderUrlValidator.normalizePreservingPath(baseUrl)
        if (!validation.isValid) return
        val normalized = validation.normalizedUrl
        if (!normalized.startsWith("http://") && !normalized.startsWith("https://")) return
        val req = Request.Builder()
            .url(normalized)
            .head()
            .header("User-Agent", USER_AGENT)
            .build()
        client.newCall(req).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) = Unit
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                response.close()
            }
        })
    }

    suspend fun chatCompletion(
        baseUrl: String,
        apiKey: String,
        model: String,
        messages: List<ChatMessage>,
        temperature: Double = 0.0,
        timeoutSeconds: Int = 30
    ): String = withContext(Dispatchers.IO) {
        val validation = ProviderUrlValidator.normalizePreservingPath(baseUrl)
        if (!validation.isValid) {
            throw ProviderApiException(validation.errorMessage ?: "Invalid LLM Base URL.")
        }
        val cleanModel = model.trim()
        if (cleanModel.isEmpty()) {
            throw ProviderApiException("No LLM cleanup model configured.")
        }

        val includeExtraOptions = isGptOssOrQwenModel(cleanModel)
        val payloadWithOptions = buildChatPayload(cleanModel, messages, temperature, includeExtraOptions)

        val timedClient = client.newBuilder()
            .callTimeout(timeoutSeconds.toLong(), TimeUnit.SECONDS)
            .readTimeout(timeoutSeconds.toLong(), TimeUnit.SECONDS)
            .build()

        val responseJson = try {
            postChatJson(timedClient, validation.normalizedUrl, apiKey, cleanModel, payloadWithOptions)
        } catch (e: ProviderApiException) {
            if (e.statusCode == 400 && includeExtraOptions) {
                val strippedPayload = buildChatPayload(cleanModel, messages, temperature, includeExtras = false)
                postChatJson(timedClient, validation.normalizedUrl, apiKey, cleanModel, strippedPayload)
            } else {
                throw e
            }
        }

        val rawContent = extractChoiceContent(responseJson)
        val cleaned = ThinkTagStripper.strip(rawContent)
        if (cleaned.isBlank()) {
            throw ProviderApiException("Provider returned an empty response.")
        }
        cleaned
    }

    private fun postChatJson(
        timedClient: OkHttpClient,
        baseUrl: String,
        apiKey: String,
        model: String,
        payload: JsonObject
    ): String {
        val requestBuilder = Request.Builder()
            .url("$baseUrl/chat/completions")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")

        val cleanKey = apiKey.trim()
        if (cleanKey.isNotEmpty()) {
            requestBuilder.header("Authorization", "Bearer $cleanKey")
        }

        return executeCall(timedClient, requestBuilder.build(), "Text processing", baseUrl, model)
    }

    private fun buildChatPayload(
        model: String,
        messages: List<ChatMessage>,
        temperature: Double,
        includeExtras: Boolean
    ): JsonObject {
        val lower = model.lowercase()
        val inputChars = messages.sumOf { it.content.length }
        val boundedTokens = ((inputChars / 2.2) + 96).toInt().coerceIn(160, 2048)
        return buildJsonObject {
            put("model", model)
            put("temperature", temperature)
            if (!lower.contains("gpt-oss")) {
                put("max_tokens", boundedTokens)
            }
            if (includeExtras) {
                when {
                    lower.contains("gpt-oss") -> {
                        put("reasoning_effort", "low")
                        put("max_completion_tokens", 4096)
                        put("include_reasoning", false)
                    }
                    lower.contains("qwen3.8") || lower.contains("qwen3.6") -> {
                        put("reasoning_effort", "none")
                        put("include_reasoning", false)
                    }
                }
            }
            put("messages", buildJsonArray {
                messages.forEach { msg ->
                    add(buildJsonObject {
                        put("role", msg.role)
                        put("content", msg.content)
                    })
                }
            })
        }
    }

    private fun extractChoiceContent(responseBody: String): String {
        val root = runCatching { json.parseToJsonElement(responseBody).jsonObject }
            .getOrElse { throw ProviderApiException("Provider returned invalid JSON.") }
        val choices = root["choices"] as? JsonArray
            ?: throw ProviderApiException("Provider response missing choices.")
        val first = choices.firstOrNull()?.jsonObject
            ?: throw ProviderApiException("Provider returned empty choices.")
        val message = first["message"]?.jsonObject
            ?: throw ProviderApiException("Provider response missing message.")
        return message["content"]?.jsonPrimitive?.contentOrNull
            ?: throw ProviderApiException("Provider response missing message.content.")
    }

    private fun executeCall(
        timedClient: OkHttpClient,
        request: Request,
        stage: String,
        baseUrl: String,
        model: String
    ): String {
        var lastError: Exception? = null
        for (attempt in 0..1) {
            val response = try {
                timedClient.newCall(request).execute()
            } catch (e: Exception) {
                lastError = e
                if (attempt == 0 && (e is SocketTimeoutException || e is java.io.IOException)) {
                    runCatching { Thread.sleep(220L) }
                    continue
                }
                throw ProviderApiException(friendlyNetworkMessage(e))
            }

            var retryTransient = false
            response.use { res ->
                val bodyString = res.body?.string().orEmpty()
                if (res.isSuccessful) {
                    return bodyString
                }
                val code = res.code
                if (attempt == 0 && code in setOf(502, 503, 504)) {
                    retryTransient = true
                } else {
                    val retryAfter = res.header("Retry-After")?.toLongOrNull()?.coerceIn(1L, 86_400L) ?: 60L
                    if (code == 429) {
                        LlmCooldownManager.setCooldown(baseUrl, model, retryAfter)
                    }
                    throw ProviderApiException(
                        message = friendlyHttpMessage(stage, code, baseUrl),
                        statusCode = code,
                        retryAfterSeconds = retryAfter
                    )
                }
            }
            if (retryTransient) {
                runCatching { Thread.sleep(220L) }
                continue
            }
        }
        throw ProviderApiException(friendlyNetworkMessage(lastError ?: java.io.IOException("Transient error")))
    }

    private data class GetOutcome(
        val isSuccess: Boolean,
        val statusCode: Int?,
        val body: String,
        val errorMessage: String?
    )

    private fun executeGet(timedClient: OkHttpClient, url: String, apiKey: String): GetOutcome {
        val builder = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
        val cleanKey = apiKey.trim()
        if (cleanKey.isNotEmpty()) {
            builder.header("Authorization", "Bearer $cleanKey")
        }

        return try {
            timedClient.newCall(builder.build()).execute().use { res ->
                val body = res.body?.string().orEmpty()
                if (res.isSuccessful) {
                    GetOutcome(true, res.code, body, null)
                } else {
                    GetOutcome(false, res.code, body, null)
                }
            }
        } catch (e: Exception) {
            GetOutcome(false, null, "", friendlyNetworkMessage(e))
        }
    }

    companion object {
        private const val USER_AGENT = "Notype-Android/1.0"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private val VERBOSE_JSON_MODELS = setOf(
            "whisper-1",
            "whisper-large-v3",
            "whisper-large-v3-turbo"
        )

        fun responseFormatForModel(model: String): String {
            return if (model.trim().lowercase() in VERBOSE_JSON_MODELS) "verbose_json" else "json"
        }

        /**
         * Sanitizes language codes before sending to OpenAI/Groq Whisper `/audio/transcriptions`.
         * Never passes literal `"auto"` or `"hinglish"` (which cause HTTP 400 on cloud Whisper APIs).
         */
        fun normalizeCloudWhisperLanguage(raw: String): String? {
            val clean = raw.trim().lowercase()
            if (clean.isEmpty() || clean == "auto" || clean == "auto-detect" || clean == "hinglish") {
                return null
            }
            val primary = clean.substringBefore("-").substringBefore("_")
            return primary.takeIf { it.length in 2..3 && it.all { ch -> ch.isLetter() } }
        }

        private fun isGptOssOrQwenModel(model: String): Boolean {
            val lower = model.lowercase()
            return lower.contains("gpt-oss") || lower.contains("qwen3.8") || lower.contains("qwen3.6")
        }

        fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectionPool(okhttp3.ConnectionPool(5, 5, TimeUnit.MINUTES))
            .retryOnConnectionFailure(true)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        fun friendlyHttpMessage(stage: String, statusCode: Int, baseUrl: String): String {
            return when (statusCode) {
                401 -> "401 Unauthorized — check your API key."
                403 -> "403 Forbidden — check API key permissions or model access."
                404 -> "404 Endpoint not found — verify Base URL ($baseUrl)."
                413 -> "413 Audio file too large — try a shorter recording."
                400 -> "400 Bad request — verify model ID and Base URL."
                429 -> "429 Rate limit reached — wait a moment or try fallback model."
                in 500..599 -> "Server error (HTTP $statusCode) — provider temporarily unavailable."
                else -> "$stage failed (HTTP $statusCode)."
            }
        }

        fun friendlyNetworkMessage(error: Throwable): String {
            return when (error) {
                is SocketTimeoutException -> "Request timed out — server took too long to respond."
                is ConnectException -> "Server unreachable — verify URL, port, and local network."
                is UnknownHostException -> "Host not found — check internet connection or Base URL."
                is SSLException -> "TLS/SSL error — verify HTTPS certificate or use local HTTP."
                else -> "Network error: ${error.localizedMessage ?: "could not reach server"}"
            }
        }
    }
}
