package com.ikykalok.notype.audio

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Android on-device / system SpeechRecognizer fallback for users who pair an LLM-only
 * provider (such as FreeLLMAPI or Ollama) without a Whisper STT endpoint.
 */
class AndroidSpeechRecognizerFallback(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var activeContinuation: CancellableContinuation<String>? = null
    private val latestPartial = StringBuilder()

    private val _audioLevel = MutableStateFlow(0f)
    val audioLevel: StateFlow<Float> = _audioLevel.asStateFlow()

    fun isAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(context)

    suspend fun listenOnce(languageTag: String = ""): String = suspendCancellableCoroutine { cont ->
        mainHandler.post {
            if (!isAvailable()) {
                cont.resumeWithException(IllegalStateException("On-device SpeechRecognizer is unavailable on this device."))
                return@post
            }
            cleanupInternal()
            latestPartial.clear()
            activeContinuation = cont

            val sr = SpeechRecognizer.createSpeechRecognizer(context.applicationContext)
            recognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {
                    val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                    _audioLevel.value = normalized
                }
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    _audioLevel.value = 0f
                }

                override fun onError(error: Int) {
                    _audioLevel.value = 0f
                    val partial = latestPartial.toString().trim()
                    val c = activeContinuation
                    activeContinuation = null
                    cleanupInternal()
                    if (c != null && c.isActive) {
                        if (partial.isNotEmpty() && error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                            c.resume(partial)
                        } else if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                            c.resume("")
                        } else {
                            c.resumeWithException(IllegalStateException(errorMessage(error)))
                        }
                    }
                }

                override fun onResults(results: Bundle?) {
                    _audioLevel.value = 0f
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val best = matches?.firstOrNull()?.trim().orEmpty()
                    val c = activeContinuation
                    activeContinuation = null
                    cleanupInternal()
                    if (c != null && c.isActive) {
                        c.resume(best)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val text = matches?.firstOrNull()?.trim().orEmpty()
                    if (text.isNotEmpty()) {
                        latestPartial.clear()
                        latestPartial.append(text)
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                if (languageTag.isNotBlank()) {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
                }
            }
            sr.startListening(intent)
        }

        cont.invokeOnCancellation {
            mainHandler.post {
                activeContinuation = null
                cleanupInternal()
            }
        }
    }

    fun stopListening() {
        mainHandler.post {
            _audioLevel.value = 0f
            runCatching { recognizer?.stopListening() }
        }
    }

    fun cancel() {
        mainHandler.post {
            _audioLevel.value = 0f
            val c = activeContinuation
            activeContinuation = null
            cleanupInternal()
            if (c != null && c.isActive) c.cancel()
        }
    }

    private fun cleanupInternal() {
        runCatching {
            recognizer?.cancel()
            recognizer?.destroy()
        }
        recognizer = null
    }

    private fun errorMessage(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_AUDIO -> "Audio recording error in SpeechRecognizer."
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is required."
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
            "On-device speech engine needs network or offline language pack."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer is busy."
        else -> "Speech recognition error ($code)."
    }
}
