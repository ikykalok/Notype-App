package com.ikykalok.notype.offline

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

enum class OfflineModelTier(val label: String) {
    MOBILE("Mobile Fast"),
    BALANCED("Balanced"),
    PRO("Desktop Pro"),
    VAD("Silero VAD")
}

data class OfflineModelSpec(
    val id: String,
    val filename: String,
    val title: String,
    val tier: OfflineModelTier,
    val sizeMb: Int,
    val ramMb: Int,
    val multilingual: Boolean,
    val supportsTranslation: Boolean,
    val supportsTinyDiarize: Boolean,
    val downloadUrl: String,
    val description: String = ""
)

data class ModelDownloadProgress(
    val modelId: String,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val mbPerSecond: Float
)

object OfflineModelCatalog {
    val entries: List<OfflineModelSpec> = listOf(
        OfflineModelSpec(
            "tiny.en-q5_1", "ggml-tiny.en-q5_1.bin", "Tiny English (Q5_1)", OfflineModelTier.MOBILE, 31, 125,
            multilingual = false, supportsTranslation = false, supportsTinyDiarize = false,
            downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.en-q5_1.bin?download=true",
            description = "Fastest offline English model (~31 MB)."
        ),
        OfflineModelSpec(
            "tiny-q5_1", "ggml-tiny-q5_1.bin", "Tiny Multilingual (Q5_1)", OfflineModelTier.MOBILE, 32, 125,
            multilingual = true, supportsTranslation = true, supportsTinyDiarize = false,
            downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny-q5_1.bin?download=true",
            description = "Ultra-light 99-language offline model."
        ),
        OfflineModelSpec(
            "tiny.en", "ggml-tiny.en.bin", "Tiny English", OfflineModelTier.MOBILE, 75, 273,
            multilingual = false, supportsTranslation = false, supportsTinyDiarize = false,
            downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.en.bin?download=true"
        ),
        OfflineModelSpec(
            "tiny", "ggml-tiny.bin", "Tiny Multilingual", OfflineModelTier.MOBILE, 75, 273,
            multilingual = true, supportsTranslation = true, supportsTinyDiarize = false,
            downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.bin?download=true"
        ),
        OfflineModelSpec(
            "base.en-q5_1", "ggml-base.en-q5_1.bin", "Base English (Q5_1)", OfflineModelTier.MOBILE, 57, 190,
            multilingual = false, supportsTranslation = false, supportsTinyDiarize = false,
            downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.en-q5_1.bin?download=true",
            description = "Recommended mobile accuracy + speed balance."
        ),
        OfflineModelSpec(
            "base-q5_1", "ggml-base-q5_1.bin", "Base Multilingual (Q5_1)", OfflineModelTier.MOBILE, 57, 190,
            multilingual = true, supportsTranslation = true, supportsTinyDiarize = false,
            downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base-q5_1.bin?download=true"
        ),
        OfflineModelSpec(
            "base.en", "ggml-base.en.bin", "Base English", OfflineModelTier.MOBILE, 142, 388,
            multilingual = false, supportsTranslation = false, supportsTinyDiarize = false,
            downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.en.bin?download=true"
        ),
        OfflineModelSpec(
            "base", "ggml-base.bin", "Base Multilingual", OfflineModelTier.MOBILE, 142, 388,
            multilingual = true, supportsTranslation = true, supportsTinyDiarize = false,
            downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.bin?download=true"
        ),
        OfflineModelSpec(
            "small.en-q5_1", "ggml-small.en-q5_1.bin", "Small English (Q5_1)", OfflineModelTier.BALANCED, 190, 480,
            multilingual = false, supportsTranslation = false, supportsTinyDiarize = false,
            downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small.en-q5_1.bin?download=true"
        ),
        OfflineModelSpec(
            "small-q5_1", "ggml-small-q5_1.bin", "Small Multilingual (Q5_1)", OfflineModelTier.BALANCED, 190, 480,
            multilingual = true, supportsTranslation = true, supportsTinyDiarize = false,
            downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small-q5_1.bin?download=true"
        ),
        OfflineModelSpec(
            "small.en-tdrz", "ggml-small.en-tdrz.bin", "Small English TinyDiarize", OfflineModelTier.BALANCED, 235, 650,
            multilingual = false, supportsTranslation = false, supportsTinyDiarize = true,
            downloadUrl = "https://huggingface.co/akashmjn/tinydiarize-whisper.cpp/resolve/main/ggml-small.en-tdrz.bin?download=true",
            description = "Adds zero-token offline speaker turn detection."
        ),
        OfflineModelSpec(
            "small", "ggml-small.bin", "Small Multilingual", OfflineModelTier.BALANCED, 466, 852,
            multilingual = true, supportsTranslation = true, supportsTinyDiarize = false,
            downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small.bin?download=true"
        ),
        OfflineModelSpec(
            "medium-q5_0", "ggml-medium-q5_0.bin", "Medium Multilingual (Q5_0)", OfflineModelTier.PRO, 539, 1200,
            multilingual = true, supportsTranslation = true, supportsTinyDiarize = false,
            downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-medium-q5_0.bin?download=true"
        ),
        OfflineModelSpec(
            "large-v3-turbo-q5_0", "ggml-large-v3-turbo-q5_0.bin", "Large v3 Turbo (Q5_0)", OfflineModelTier.PRO, 574, 1300,
            multilingual = true, supportsTranslation = false, supportsTinyDiarize = false,
            downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-large-v3-turbo-q5_0.bin?download=true"
        ),
        OfflineModelSpec(
            "silero-vad-v6", "ggml-silero-v6.2.0.bin", "Silero VAD GGML (v6.2.0)", OfflineModelTier.VAD, 1, 25,
            multilingual = true, supportsTranslation = false, supportsTinyDiarize = false,
            downloadUrl = "https://huggingface.co/ggml-org/whisper-vad/resolve/main/ggml-silero-v6.2.0.bin?download=true",
            description = "864 KB neural speech detector eliminating silence hallucinations."
        )
    )

    fun findByIdOrFilename(idOrName: String): OfflineModelSpec? {
        val clean = idOrName.trim().removeSuffix(".bin").removePrefix("ggml-")
        return entries.firstOrNull { it.id == clean || it.filename == idOrName.trim() }
    }
}

class OfflineModelManager(
    val modelsDir: File,
    httpClient: OkHttpClient = defaultDownloadHttpClient()
) {
    private val downloadClient: OkHttpClient = httpClient.newBuilder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.MINUTES)
        .writeTimeout(60, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS)
        .build()

    init {
        modelsDir.mkdirs()
    }

    private val _downloadProgress = MutableStateFlow<ModelDownloadProgress?>(null)
    val downloadProgress: StateFlow<ModelDownloadProgress?> = _downloadProgress.asStateFlow()

    private val _downloadError = MutableStateFlow<String?>(null)
    val downloadError: StateFlow<String?> = _downloadError.asStateFlow()

    private val _downloadedIds = MutableStateFlow(refreshDownloadedSet())
    val downloadedIds: StateFlow<Set<String>> = _downloadedIds.asStateFlow()

    private val activeCancelFlag = AtomicBoolean(false)

    fun ensureBundledVadExtracted(context: Context) {
        val dest = File(modelsDir, "ggml-silero-v6.2.0.bin")
        if (validateGgmlFile(dest)) return
        runCatching {
            context.assets.open("models/ggml-silero-v6.2.0.bin").use { input ->
                val tmp = File(modelsDir, "ggml-silero-v6.2.0.bin.tmp")
                FileOutputStream(tmp).use { output -> input.copyTo(output) }
                if (validateGgmlFile(tmp)) {
                    if (dest.exists()) dest.delete()
                    tmp.renameTo(dest)
                    refreshState()
                } else {
                    tmp.delete()
                }
            }
        }
    }

    private fun refreshDownloadedSet(): Set<String> {
        val files = modelsDir.listFiles()?.filter { it.isFile && it.extension == "bin" }.orEmpty()
        return files.filter { validateGgmlFile(it) }.map { file ->
            OfflineModelCatalog.findByIdOrFilename(file.name)?.id ?: file.name
        }.toSet()
    }

    fun refreshState() {
        _downloadedIds.value = refreshDownloadedSet()
    }

    fun resolveModelFile(idOrFilename: String): File? {
        val spec = OfflineModelCatalog.findByIdOrFilename(idOrFilename)
        val candidate = if (spec != null) {
            File(modelsDir, spec.filename)
        } else {
            File(modelsDir, idOrFilename.trim())
        }
        return candidate.takeIf { it.isFile }
    }

    fun isDownloaded(idOrFilename: String): Boolean {
        val file = resolveModelFile(idOrFilename) ?: return false
        return validateGgmlFile(file)
    }

    fun deleteModel(idOrFilename: String) {
        val filename = OfflineModelCatalog.findByIdOrFilename(idOrFilename)?.filename ?: idOrFilename
        val target = File(modelsDir, filename)
        val partial = File(modelsDir, "$filename.part")
        target.delete()
        partial.delete()
        refreshState()
    }

    fun cancelActiveDownload() {
        activeCancelFlag.set(true)
    }

    suspend fun importLocalModelUri(context: Context, uri: Uri, filenameHint: String): File = withContext(Dispatchers.IO) {
        val safeName = filenameHint.substringAfterLast('/').ifBlank { "imported_model.bin" }
        val tmp = File(modelsDir, "$safeName.import")
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(tmp).use { output -> input.copyTo(output) }
        } ?: throw IllegalStateException("Could not open selected file.")

        if (!validateGgmlFile(tmp)) {
            tmp.delete()
            throw IllegalArgumentException("Selected file is not a valid GGML/GGUF model binary.")
        }
        val dest = File(modelsDir, safeName)
        if (dest.exists()) dest.delete()
        tmp.renameTo(dest)
        refreshState()
        dest
    }

    suspend fun downloadModel(spec: OfflineModelSpec): File = withContext(Dispatchers.IO) {
        val dest = File(modelsDir, spec.filename)
        if (validateGgmlFile(dest)) {
            refreshState()
            return@withContext dest
        }

        activeCancelFlag.set(false)
        _downloadError.value = null
        val part = File(modelsDir, "${spec.filename}.part")
        val existing = if (part.exists()) part.length() else 0L

        val reqBuilder = Request.Builder()
            .url(spec.downloadUrl)
            .header("User-Agent", "Notype/1.0.1 (Android)")
        if (existing > 0L) {
            reqBuilder.header("Range", "bytes=$existing-")
        }

        try {
            downloadClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Download failed (HTTP ${resp.code})")
                }
                val append = resp.code == 206 && existing > 0L
                val contentLen = resp.body?.contentLength() ?: -1L
                val total = if (contentLen > 0L) (if (append) existing + contentLen else contentLen) else (spec.sizeMb.toLong() * 1024L * 1024L)
                val bodyStream = resp.body?.byteStream() ?: throw IllegalStateException("Empty download body")

                var downloaded = if (append) existing else 0L
                val startedMs = System.currentTimeMillis()
                val buf = ByteArray(128 * 1024)

                FileOutputStream(part, append).use { out ->
                    while (true) {
                        if (activeCancelFlag.get()) {
                            _downloadProgress.value = null
                            throw IllegalStateException("Download cancelled.")
                        }
                        val n = bodyStream.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        downloaded += n
                        val elapsedSec = ((System.currentTimeMillis() - startedMs).coerceAtLeast(1L)) / 1000.0f
                        val speed = ((downloaded - (if (append) existing else 0L)) / (1024f * 1024f)) / elapsedSec
                        _downloadProgress.value = ModelDownloadProgress(spec.id, downloaded, total, speed)
                    }
                }
            }
        } catch (t: Throwable) {
            _downloadProgress.value = null
            _downloadError.value = t.message ?: "Model download failed."
            throw t
        }

        _downloadProgress.value = null
        if (!validateGgmlFile(part)) {
            part.delete()
            throw IllegalStateException("Downloaded file failed GGML header integrity check.")
        }
        if (dest.exists()) dest.delete()
        part.renameTo(dest)
        refreshState()
        dest
    }

    companion object {
        private val validMagics = listOf("lmgg", "ggml", "GGUF")

        fun defaultDownloadHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.MINUTES)
            .writeTimeout(60, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .build()

        fun validateGgmlFile(file: File): Boolean {
            if (!file.isFile || file.length() < 4096L) return false
            val header = ByteArray(4)
            file.inputStream().use { input ->
                if (input.read(header) < 4) return false
            }
            val magicStr = String(header, Charsets.US_ASCII)
            return magicStr in validMagics
        }
    }
}
