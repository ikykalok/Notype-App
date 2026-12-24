package com.ikykalok.notype.network

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import java.net.URI

/**
 * WhisperFlow Wire Protocol v1 streaming client (docs/protocol.md):
 * - GET /ready (protocol_version == 1 + models discovery)
 * - GET /health
 * - POST /transcribe_pcm_chunk (batch fallback)
 * - WebSocket /ws: binary 16 kHz mono int16 PCM + JSON start/flush/stop frames + non-monotonic partials
 */
class WhisperFlowClient(
    private val client: OkHttpClient = OpenAiCompatibleClient.defaultOkHttpClient()
) {
    private val json = Json { ignoreUnknownKeys = true }

    data class ReadyInfo(
        val status: String,
        val version: String,
        val protocolVersion: Int,
        val models: List<String>,
        val modelLoaded: Boolean
    )

    class StreamState {
        private val committed = mutableListOf<String>()
        private var pendingPartial = ""

        @Synchronized
        fun applyServerMessage(rawJson: String): String {
            val root = runCatching { Json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return currentText()
            val dataObj = root["data"] as? JsonObject ?: return currentText()
            val text = dataObj["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val isPartial = root["is_partial"]?.jsonPrimitive?.booleanOrNull ?: true
            if (isPartial) {
                pendingPartial = text
            } else {
                if (text.isNotEmpty()) committed.add(text)
                pendingPartial = ""
            }
            return currentText()
        }

        @Synchronized
        fun currentText(): String {
            val parts = committed.filter { it.isNotBlank() }.toMutableList()
            if (pendingPartial.isNotBlank()) parts.add(pendingPartial)
            return parts.joinToString(" ").trim()
        }

        @Synchronized
        fun finalizedText(): String = committed.filter { it.isNotBlank() }.joinToString(" ").trim()
    }

    suspend fun probeReady(rawUrl: String, apiKey: String = ""): ReadyInfo = withContext(Dispatchers.IO) {
        val httpBase = toHttpBaseUrl(rawUrl)
        val reqBuilder = Request.Builder().url("$httpBase/ready").get()
        if (apiKey.isNotBlank()) reqBuilder.header("x-api-key", apiKey.trim())
        client.newCall(reqBuilder.build()).execute().use { res ->
            if (!res.isSuccessful) {
                throw ProviderApiException("WhisperFlow /ready failed (HTTP ${res.code}).", res.code)
            }
            val body = res.body?.string().orEmpty()
            val obj = runCatching { json.parseToJsonElement(body).jsonObject }
                .getOrElse { throw ProviderApiException("Invalid WhisperFlow /ready response.") }
            val proto = obj["protocol_version"]?.jsonPrimitive?.intOrNull
                ?: throw ProviderApiException("Missing protocol_version from WhisperFlow /ready.")
            if (proto != PROTOCOL_VERSION) {
                throw ProviderApiException("Unsupported WhisperFlow protocol_version: $proto.")
            }
            val models = (obj["models"] as? JsonArray)
                ?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
                ?: emptyList()
            ReadyInfo(
                status = obj["status"]?.jsonPrimitive?.contentOrNull ?: "ok",
                version = obj["version"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                protocolVersion = proto,
                models = models,
                modelLoaded = obj["model_loaded"]?.jsonPrimitive?.booleanOrNull ?: false
            )
        }
    }

    suspend fun transcribePcmChunk(
        rawUrl: String,
        pcm16kBytes: ByteArray,
        modelName: String,
        prompt: String = "",
        apiKey: String = ""
    ): String = withContext(Dispatchers.IO) {
        val httpBase = toHttpBaseUrl(rawUrl)
        val bodyBuilder = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model_name", modelName.ifBlank { "tiny.en.pt" })
        if (prompt.isNotBlank()) {
            bodyBuilder.addFormDataPart("prompt", prompt.trim().take(800))
        }
        bodyBuilder.addFormDataPart(
            "files",
            "chunk.pcm",
            pcm16kBytes.toRequestBody("application/octet-stream".toMediaType())
        )
        val reqBuilder = Request.Builder()
            .url("$httpBase/transcribe_pcm_chunk")
            .post(bodyBuilder.build())
        if (apiKey.isNotBlank()) reqBuilder.header("x-api-key", apiKey.trim())
        client.newCall(reqBuilder.build()).execute().use { res ->
            if (!res.isSuccessful) {
                throw ProviderApiException("WhisperFlow chunk transcription failed (HTTP ${res.code}).", res.code)
            }
            val obj = runCatching { json.parseToJsonElement(res.body?.string().orEmpty()).jsonObject }
                .getOrElse { throw ProviderApiException("Invalid WhisperFlow response.") }
            obj["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        }
    }

    fun startSession(
        rawUrl: String,
        apiKey: String = "",
        model: String = "",
        language: String = "en",
        prompt: String = ""
    ): StreamingSession {
        val wsUrl = toWsUrl(rawUrl)
        val validation = ProviderUrlValidator.normalizePreservingPath(rawUrl)
        if (!validation.isValid) {
            throw ProviderApiException(validation.errorMessage ?: "Invalid WhisperFlow URL.")
        }
        val session = StreamingSession()
        val reqBuilder = Request.Builder().url(wsUrl)
        if (apiKey.isNotBlank()) reqBuilder.header("x-api-key", apiKey.trim())

        val ws = client.newWebSocket(reqBuilder.build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val startObj = buildJsonObject {
                    put("type", "start")
                    put("result", "text")
                    if (model.isNotBlank()) put("model", model.trim())
                    if (language.isNotBlank()) put("language", language.trim())
                    if (prompt.isNotBlank()) put("prompt", prompt.trim().take(800))
                }
                webSocket.send(startObj.toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val updated = session.streamState.applyServerMessage(text)
                session.emitText(updated)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                session.markFinished()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                session.markFinished()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                session.markFailed(t)
            }
        })
        session.attachSocket(ws)
        return session
    }

    class StreamingSession {
        val streamState = StreamState()
        private val _liveText = MutableStateFlow("")
        val liveText: StateFlow<String> = _liveText.asStateFlow()

        private val completion = CompletableDeferred<String>()
        @Volatile
        private var socket: WebSocket? = null

        internal fun attachSocket(ws: WebSocket) {
            socket = ws
        }

        internal fun emitText(text: String) {
            _liveText.value = text
        }

        internal fun markFinished() {
            if (!completion.isCompleted) {
                val result = streamState.finalizedText().ifBlank { streamState.currentText() }
                completion.complete(result)
            }
        }

        internal fun markFailed(error: Throwable) {
            if (!completion.isCompleted) {
                val fallback = streamState.finalizedText().ifBlank { streamState.currentText() }
                if (fallback.isNotBlank()) completion.complete(fallback)
                else completion.completeExceptionally(error)
            }
        }

        fun sendPcm16k(pcmBytes: ByteArray) {
            if (pcmBytes.isEmpty()) return
            socket?.send(pcmBytes.toByteString())
        }

        fun flush() {
            socket?.send("""{"type":"flush"}""")
        }

        suspend fun stopAndAwaitFinal(timeoutMs: Long = 8_000L): String {
            socket?.send("""{"type":"stop"}""")
            val awaited = withTimeoutOrNull(timeoutMs) { completion.await() }
            socket?.close(1000, null)
            return awaited ?: streamState.finalizedText().ifBlank { streamState.currentText() }
        }

        fun cancel() {
            socket?.cancel()
            if (!completion.isCompleted) completion.cancel()
        }
    }

    companion object {
        const val PROTOCOL_VERSION = 1

        fun toHttpBaseUrl(rawUrl: String): String {
            val uri = URI(rawUrl.trim().trimEnd('/'))
            val scheme = when (uri.scheme?.lowercase()) {
                "ws", "http" -> "http"
                "wss", "https" -> "https"
                else -> "http"
            }
            val port = if (uri.port != -1) ":${uri.port}" else ""
            val path = (uri.rawPath ?: "").trimEnd('/').removeSuffix("/ws")
            return "$scheme://${uri.host}$port$path"
        }

        fun toWsUrl(rawUrl: String): String {
            val uri = URI(rawUrl.trim().trimEnd('/'))
            val scheme = when (uri.scheme?.lowercase()) {
                "http", "ws" -> "ws"
                "https", "wss" -> "wss"
                else -> "ws"
            }
            val port = if (uri.port != -1) ":${uri.port}" else ""
            val rawPath = (uri.rawPath ?: "").trimEnd('/')
            val path = if (rawPath.endsWith("/ws")) rawPath else "$rawPath/ws"
            return "$scheme://${uri.host}$port$path"
        }
    }
}
