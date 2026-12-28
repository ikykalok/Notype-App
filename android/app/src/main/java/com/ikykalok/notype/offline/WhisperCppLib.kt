package com.ikykalok.notype.offline

import com.ikykalok.notype.audio.SileroVadConfig
import com.ikykalok.notype.audio.VoiceActivityDetector
import com.ikykalok.notype.pipeline.AlignedSegment
import com.ikykalok.notype.pipeline.AlignedWord
import com.ikykalok.notype.pipeline.WhisperTextNormalizers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

/**
 * Safe JNI interface to native whisper.cpp + ggml CPU/NEON library (`libnotype_whisper.so`).
 * Pure-JVM unit tests safely inspect [isNativeAvailable] without throwing UnsatisfiedLinkError.
 */
object WhisperCppLib {
    private val attemptedLoad = AtomicBoolean(false)
    @Volatile
    private var loaded: Boolean = false

    fun isNativeAvailable(): Boolean {
        if (attemptedLoad.compareAndSet(false, true)) {
            loaded = runCatching {
                System.loadLibrary("notype_whisper")
                true
            }.getOrDefault(false)
        }
        return loaded
    }

    external fun nativeInitContext(modelPath: String): Long
    external fun nativeFreeContext(contextPtr: Long)
    external fun nativeDetectLanguage(contextPtr: Long, numThreads: Int, audioData: FloatArray): String
    external fun nativeFullTranscribe(
        contextPtr: Long,
        numThreads: Int,
        audioData: FloatArray,
        languageStr: String,
        initialPromptStr: String,
        translate: Boolean,
        tdrzEnable: Boolean,
        tokenTimestamps: Boolean,
        vadEnable: Boolean,
        vadModelPathStr: String,
        vadThreshold: Float,
        vadMinSpeechMs: Int,
        vadMinSilenceMs: Int,
        vadMaxSpeechS: Float,
        vadSpeechPadMs: Int
    ): Int

    external fun nativeGetSegmentCount(contextPtr: Long): Int
    external fun nativeGetSegmentText(contextPtr: Long, index: Int): String
    external fun nativeGetSegmentT0(contextPtr: Long, index: Int): Long
    external fun nativeGetSegmentT1(contextPtr: Long, index: Int): Long
    external fun nativeGetSegmentSpeakerTurnNext(contextPtr: Long, index: Int): Boolean
    external fun nativeGetSegmentNoSpeechProb(contextPtr: Long, index: Int): Float
    external fun nativeGetTokenCount(contextPtr: Long, segIndex: Int): Int
    external fun nativeGetTokenText(contextPtr: Long, segIndex: Int, tokIndex: Int): String
    external fun nativeGetTokenProb(contextPtr: Long, segIndex: Int, tokIndex: Int): Float
    external fun nativeGetTokenT0(contextPtr: Long, segIndex: Int, tokIndex: Int): Long
    external fun nativeGetTokenT1(contextPtr: Long, segIndex: Int, tokIndex: Int): Long
    external fun nativeGetDetectedLanguage(contextPtr: Long): String
    external fun nativeSystemInfo(): String
}

data class OfflineTranscriptionOutput(
    val text: String,
    val segments: List<AlignedSegment>,
    val detectedLanguage: String = ""
)

/**
 * Thread-safe offline whisper.cpp runtime manager with idle auto-unload and
 * real-time sliding-window capture support.
 */
class OfflineWhisperEngine(
    private val modelManager: OfflineModelManager
) {
    private val singleThread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val unloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var contextPtr: Long = 0L

    @Volatile
    private var loadedModelPath: String? = null

    @Volatile
    private var unloadJob: kotlinx.coroutines.Job? = null

    fun preferredThreads(): Int {
        val procs = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)
        return (procs / 2).coerceIn(2, 6)
    }

    suspend fun warmUp(modelIdOrFilename: String, idleUnloadSeconds: Int = 600): Boolean = withContext(singleThread) {
        if (!WhisperCppLib.isNativeAvailable()) return@withContext false
        val modelFile = modelManager.resolveModelFile(modelIdOrFilename) ?: return@withContext false
        if (!OfflineModelManager.validateGgmlFile(modelFile)) return@withContext false
        if (loadedModelPath == modelFile.absolutePath && contextPtr != 0L) {
            scheduleIdleUnload(idleUnloadSeconds)
            return@withContext true
        }
        if (contextPtr != 0L) WhisperCppLib.nativeFreeContext(contextPtr)
        val ptr = WhisperCppLib.nativeInitContext(modelFile.absolutePath)
        if (ptr != 0L) {
            contextPtr = ptr
            loadedModelPath = modelFile.absolutePath
            scheduleIdleUnload(idleUnloadSeconds)
            true
        } else {
            false
        }
    }

    suspend fun unloadModel() = withContext(singleThread) {
        if (contextPtr != 0L) {
            WhisperCppLib.nativeFreeContext(contextPtr)
            contextPtr = 0L
        }
        loadedModelPath = null
    }

    private fun scheduleIdleUnload(timeoutSeconds: Int) {
        unloadJob?.cancel()
        if (timeoutSeconds <= 0) return
        unloadJob = unloadScope.launch {
            delay(timeoutSeconds * 1000L)
            unloadModel()
        }
    }

    suspend fun transcribeWavFile(
        wavFile: File,
        modelIdOrFilename: String,
        language: String = "",
        initialPrompt: String = "",
        translate: Boolean = false,
        tdrzEnable: Boolean = false,
        tokenTimestamps: Boolean = false,
        vadConfig: SileroVadConfig? = null,
        vadModelId: String = "silero-vad-v6",
        idleUnloadSeconds: Int = 600
    ): OfflineTranscriptionOutput = withContext(singleThread) {
        if (!WhisperCppLib.isNativeAvailable()) {
            throw IllegalStateException("Offline native engine library is unavailable on this runtime.")
        }
        val modelFile = modelManager.resolveModelFile(modelIdOrFilename)
            ?: throw IllegalStateException("Offline model '$modelIdOrFilename' is not downloaded.")
        if (!OfflineModelManager.validateGgmlFile(modelFile)) {
            throw IllegalStateException("Model file '${modelFile.name}' failed GGML integrity verification.")
        }

        if (loadedModelPath != modelFile.absolutePath || contextPtr == 0L) {
            if (contextPtr != 0L) WhisperCppLib.nativeFreeContext(contextPtr)
            val ptr = WhisperCppLib.nativeInitContext(modelFile.absolutePath)
            if (ptr == 0L) {
                throw IllegalStateException("Failed to initialize whisper context for ${modelFile.name}.")
            }
            contextPtr = ptr
            loadedModelPath = modelFile.absolutePath
        }

        val floatSamples = readWavToFloatArray(wavFile)
        if (floatSamples.isEmpty()) {
            return@withContext OfflineTranscriptionOutput("", emptyList(), "")
        }

        val vadFile = modelManager.resolveModelFile(vadModelId)?.takeIf { OfflineModelManager.validateGgmlFile(it) }
        val useVad = vadConfig != null && vadFile != null
        val threads = preferredThreads()

        val rc = WhisperCppLib.nativeFullTranscribe(
            contextPtr = contextPtr,
            numThreads = threads,
            audioData = floatSamples,
            languageStr = language.trim(),
            initialPromptStr = initialPrompt.trim(),
            translate = translate,
            tdrzEnable = tdrzEnable,
            tokenTimestamps = tokenTimestamps,
            vadEnable = useVad,
            vadModelPathStr = vadFile?.absolutePath.orEmpty(),
            vadThreshold = vadConfig?.threshold ?: 0.50f,
            vadMinSpeechMs = vadConfig?.minSpeechDurationMs ?: 250,
            vadMinSilenceMs = vadConfig?.minSilenceDurationMs ?: 100,
            vadMaxSpeechS = vadConfig?.maxSpeechDurationS?.toFloat() ?: 28.0f,
            vadSpeechPadMs = vadConfig?.speechPadMs ?: 200
        )
        scheduleIdleUnload(idleUnloadSeconds)

        if (rc != 0) {
            throw IllegalStateException("whisper.cpp inference failed (code=$rc).")
        }

        val segCount = WhisperCppLib.nativeGetSegmentCount(contextPtr)
        val detectedLang = WhisperCppLib.nativeGetDetectedLanguage(contextPtr)
        val segments = mutableListOf<AlignedSegment>()
        var speakerIdx = 0

        for (i in 0 until segCount) {
            val rawText = WhisperCppLib.nativeGetSegmentText(contextPtr, i)
            val noSpeech = WhisperCppLib.nativeGetSegmentNoSpeechProb(contextPtr, i)
            val turnNext = WhisperCppLib.nativeGetSegmentSpeakerTurnNext(contextPtr, i)
            val startSec = WhisperCppLib.nativeGetSegmentT0(contextPtr, i) / 100.0
            val endSec = WhisperCppLib.nativeGetSegmentT1(contextPtr, i) / 100.0

            val clean = rawText.replace("[SPEAKER_TURN]", "").trim()
            val hasTurn = tdrzEnable && (rawText.contains("[SPEAKER_TURN]") || turnNext)

            if (clean.isNotEmpty() && !WhisperTextNormalizers.shouldSuppressHallucination(
                    text = clean,
                    noSpeechProb = noSpeech.toDouble(),
                    avgLogprob = null
                ).first
            ) {
                val tokCount = WhisperCppLib.nativeGetTokenCount(contextPtr, i)
                val words = mutableListOf<AlignedWord>()
                for (t in 0 until tokCount) {
                    val tokTxt = WhisperCppLib.nativeGetTokenText(contextPtr, i, t)
                    if (tokTxt.startsWith("[") && tokTxt.endsWith("]")) continue
                    val p = WhisperCppLib.nativeGetTokenProb(contextPtr, i, t)
                    val w0 = WhisperCppLib.nativeGetTokenT0(contextPtr, i, t) / 100.0
                    val w1 = WhisperCppLib.nativeGetTokenT1(contextPtr, i, t) / 100.0
                    if (tokTxt.isNotBlank()) {
                        words += AlignedWord(
                            word = tokTxt.trim(),
                            start = w0,
                            end = w1,
                            confidence = p.toDouble(),
                            speaker = if (tdrzEnable) "Speaker ${(speakerIdx % 2) + 1}" else null
                        )
                    }
                }
                segments += AlignedSegment(
                    start = startSec,
                    end = endSec,
                    text = clean,
                    speaker = if (tdrzEnable) "Speaker ${(speakerIdx % 2) + 1}" else null,
                    noSpeechProb = noSpeech.toDouble(),
                    words = words
                )
            }
            if (hasTurn) speakerIdx++
        }

        val combined = segments.joinToString(" ") { it.text }.trim()
        OfflineTranscriptionOutput(combined, segments, detectedLang)
    }

    private fun readWavToFloatArray(wavFile: File): FloatArray {
        val bytes = wavFile.readBytes()
        val pcm = extractPcm16Bytes(bytes)
        val shorts = VoiceActivityDetector.littleEndianBytesToShorts(pcm)
        return FloatArray(shorts.size) { idx -> shorts[idx] / 32768.0f }
    }

    private fun extractPcm16Bytes(bytes: ByteArray): ByteArray {
        if (bytes.size < 12 || !bytes.copyOfRange(0, 4).contentEquals("RIFF".toByteArray())) {
            return bytes
        }
        var offset = 12
        while (offset + 8 <= bytes.size) {
            val id = String(bytes, offset, 4, Charsets.US_ASCII)
            val chunkSize = (bytes[offset + 4].toInt() and 0xFF) or
                ((bytes[offset + 5].toInt() and 0xFF) shl 8) or
                ((bytes[offset + 6].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 7].toInt() and 0xFF) shl 24)
            val dataStart = offset + 8
            if (id == "data" && chunkSize >= 0) {
                val end = min(bytes.size, dataStart + chunkSize)
                return bytes.copyOfRange(dataStart, end)
            }
            if (chunkSize < 0) break
            offset = dataStart + chunkSize + (chunkSize and 1)
        }
        return if (bytes.size > 44) bytes.copyOfRange(44, bytes.size) else bytes
    }
}

/**
 * Sliding-window PCM accumulator for offline live partial transcripts (`stepMs = 500`, `lengthMs = 5000`).
 */
class OfflineSlidingWindowBuffer(
    private val stepMs: Int = 500,
    private val lengthMs: Int = 5000,
    private val sampleRate: Int = 16_000
) {
    private val stepBytes = ((stepMs / 1000.0) * sampleRate).toInt() * 2
    private val maxBytes = ((lengthMs / 1000.0) * sampleRate).toInt() * 2
    private val buffer = ByteArrayOutputStream()
    private var sinceLastStep = 0

    @Synchronized
    fun appendAndCheckStep(pcm16kBytes: ByteArray): ByteArray? {
        if (pcm16kBytes.isEmpty()) return null
        val current = buffer.toByteArray() + pcm16kBytes
        val trimmed = if (current.size > maxBytes) {
            current.copyOfRange(current.size - maxBytes, current.size)
        } else {
            current
        }
        buffer.reset()
        buffer.write(trimmed)
        sinceLastStep += pcm16kBytes.size
        return if (sinceLastStep >= stepBytes) {
            sinceLastStep = 0
            trimmed
        } else {
            null
        }
    }

    @Synchronized
    fun reset() {
        buffer.reset()
        sinceLastStep = 0
    }
}
