package com.ikykalok.notype.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * Low-latency 16 kHz mono 16-bit PCM AudioRecord capture writing compact RIFF WAV files,
 * with live normalized RMS audio level flow and automatic Bluetooth headset/earbuds routing.
 */
class WavAudioRecorder(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val _audioLevel = MutableStateFlow(0f)
    val audioLevel: StateFlow<Float> = _audioLevel.asStateFlow()

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private var audioRecord: AudioRecord? = null
    private var recordingJob: Job? = null
    private var activeFile: File? = null
    private var startTimeMillis: Long = 0L
    private var didEnableBluetoothRouting = false
    private var noiseSuppressor: NoiseSuppressor? = null
    private var automaticGainControl: AutomaticGainControl? = null
    private var acousticEchoCanceler: AcousticEchoCanceler? = null

    @Volatile
    var onMaxDurationReached: (() -> Unit)? = null

    @Volatile
    var onSilenceEndpointReached: (() -> Unit)? = null

    @Volatile
    var onPcmChunk: ((ByteArray) -> Unit)? = null

    private var endpointDetector: VoiceActivityDetector.PauseEndpointDetector? = null

    @SuppressLint("MissingPermission")
    fun start(autoEndpoint: Boolean = false): Result<File> {
        endpointDetector = if (autoEndpoint) VoiceActivityDetector.PauseEndpointDetector() else null
        if (_isRecording.value) {
            return activeFile?.let { Result.success(it) }
                ?: Result.failure(IllegalStateException("Recorder already active"))
        }

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf == AudioRecord.ERROR || minBuf == AudioRecord.ERROR_BAD_VALUE) {
            return Result.failure(IllegalStateException("Audio input format unsupported on this device."))
        }

        val bufferSize = maxOf(minBuf * 2, SAMPLE_RATE * 2 / 4) // >= 250ms buffer to avoid first-syllable drops
        val recorder = createBestAudioRecord(bufferSize)
            ?: return Result.failure(IllegalStateException("Could not initialize microphone recorder."))

        attachAudioEffects(recorder.audioSessionId)
        configureBluetoothMicRoutingIfConnected(recorder)

        val outDir = File(context.cacheDir, "recordings").apply { mkdirs() }
        val outFile = File(outDir, "notype_${UUID.randomUUID()}.wav")

        return try {
            recorder.startRecording()
            if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                recorder.release()
                releaseBluetoothRouting()
                return Result.failure(IllegalStateException("Microphone is busy or blocked by another app."))
            }

            audioRecord = recorder
            activeFile = outFile
            startTimeMillis = System.currentTimeMillis()
            _audioLevel.value = 0f
            _isRecording.value = true

            recordingJob = scope.launch {
                writePcmStreamToWav(recorder, outFile, bufferSize / 2)
            }
            Result.success(outFile)
        } catch (e: Exception) {
            runCatching { recorder.release() }
            releaseBluetoothRouting()
            Result.failure(e)
        }
    }

    suspend fun stop(trimVadSilence: Boolean = true): RecordedAudio? {
        if (!_isRecording.value && audioRecord == null) return null
        _isRecording.value = false
        _audioLevel.value = 0f

        val recorder = audioRecord
        audioRecord = null
        runCatching {
            if (recorder?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                recorder.stop()
            }
        }
        recordingJob?.join()
        recordingJob = null
        releaseAudioEffects()
        runCatching { recorder?.release() }
        releaseBluetoothRouting()
        endpointDetector = null

        val file = activeFile
        activeFile = null
        val durationSec = ((System.currentTimeMillis() - startTimeMillis).coerceAtLeast(0L)) / 1000.0
        if (file == null || !file.exists() || file.length() <= WAV_HEADER_SIZE) {
            file?.delete()
            return null
        }
        if (trimVadSilence) {
            val bytes = file.readBytes()
            val pcm = bytes.copyOfRange(WAV_HEADER_SIZE, bytes.size)
            val samples = VoiceActivityDetector.littleEndianBytesToShorts(pcm)
            val trimmed = VoiceActivityDetector.trimSilence(samples, SAMPLE_RATE)
            // Auto-skip silent taps (< 150ms speech at 16 kHz = 2400 samples)
            if (trimmed.size < 2400) {
                file.delete()
                return null
            }
            val normalized = VoiceActivityDetector.normalizePeakWithSoftLimiter(trimmed)
            file.writeBytes(VoiceActivityDetector.wavFromPcm16(normalized, SAMPLE_RATE))
        }
        return RecordedAudio(file = file, durationSeconds = durationSec)
    }

    fun cancelAndDiscard() {
        _isRecording.value = false
        _audioLevel.value = 0f
        val recorder = audioRecord
        audioRecord = null
        runCatching { recorder?.stop() }
        recordingJob?.cancel()
        recordingJob = null
        releaseAudioEffects()
        runCatching { recorder?.release() }
        releaseBluetoothRouting()
        activeFile?.delete()
        activeFile = null
    }

    @SuppressLint("MissingPermission")
    private fun createBestAudioRecord(bufferSize: Int): AudioRecord? {
        val sources = intArrayOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
        for (source in sources) {
            val candidate = try {
                AudioRecord.Builder()
                    .setAudioSource(source)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(bufferSize)
                    .build()
            } catch (_: Exception) {
                null
            }
            if (candidate != null) {
                if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                    return candidate
                }
                runCatching { candidate.release() }
            }
        }
        return null
    }

    private fun attachAudioEffects(audioSessionId: Int) {
        releaseAudioEffects()
        runCatching {
            if (NoiseSuppressor.isAvailable()) {
                noiseSuppressor = NoiseSuppressor.create(audioSessionId)?.apply { enabled = true }
            }
        }
        runCatching {
            if (AutomaticGainControl.isAvailable()) {
                automaticGainControl = AutomaticGainControl.create(audioSessionId)?.apply { enabled = true }
            }
        }
        runCatching {
            if (AcousticEchoCanceler.isAvailable()) {
                acousticEchoCanceler = AcousticEchoCanceler.create(audioSessionId)?.apply { enabled = true }
            }
        }
    }

    private fun releaseAudioEffects() {
        runCatching { noiseSuppressor?.release() }
        runCatching { automaticGainControl?.release() }
        runCatching { acousticEchoCanceler?.release() }
        noiseSuppressor = null
        automaticGainControl = null
        acousticEchoCanceler = null
    }

    private suspend fun writePcmStreamToWav(
        recorder: AudioRecord,
        outFile: File,
        chunkSamples: Int
    ) {
        val sampleBuffer = ShortArray(chunkSamples.coerceAtLeast(1024))
        val byteBuffer = ByteBuffer.allocate(sampleBuffer.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        var totalAudioBytes = 0L

        try {
            FileOutputStream(outFile).use { fos ->
                fos.write(ByteArray(WAV_HEADER_SIZE))
                val startedAt = System.currentTimeMillis()

                while (scope.isActive && _isRecording.value) {
                    val read = recorder.read(sampleBuffer, 0, sampleBuffer.size)
                    if (read > 0) {
                        _audioLevel.value = WaveformMath.normalizePcmRms(sampleBuffer, read)
                        byteBuffer.clear()
                        for (i in 0 until read) {
                            byteBuffer.putShort(sampleBuffer[i])
                        }
                        val chunkBytes = byteBuffer.array().copyOf(read * 2)
                        fos.write(chunkBytes)
                        totalAudioBytes += chunkBytes.size.toLong()
                        onPcmChunk?.invoke(chunkBytes)
                        if (endpointDetector?.feed(sampleBuffer, read) == true) {
                            onSilenceEndpointReached?.invoke()
                            break
                        }
                    } else if (read < 0) {
                        break
                    }

                    val elapsed = System.currentTimeMillis() - startedAt
                    if (elapsed >= MAX_DURATION_MS || totalAudioBytes >= MAX_AUDIO_BYTES) {
                        onMaxDurationReached?.invoke()
                        break
                    }
                }
                fos.flush()
            }
            patchWavHeader(outFile, totalAudioBytes)
        } catch (_: Exception) {
            // Caller handles incomplete/empty files on stop()
        }
    }

    private fun configureBluetoothMicRoutingIfConnected(recorder: AudioRecord) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val commDevices = audioManager.availableCommunicationDevices
                val btDevice = commDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                }
                if (btDevice != null) {
                    didEnableBluetoothRouting = audioManager.setCommunicationDevice(btDevice)
                }
                val inputDevices = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
                val preferredInput = inputDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                        it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET
                }
                if (preferredInput != null) {
                    recorder.preferredDevice = preferredInput
                }
            } else {
                val inputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
                val btInput = inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                if (btInput != null) {
                    recorder.preferredDevice = btInput
                }
            }
        }
    }

    private fun releaseBluetoothRouting() {
        if (!didEnableBluetoothRouting) return
        didEnableBluetoothRouting = false
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice()
            }
        }
    }

    data class RecordedAudio(
        val file: File,
        val durationSeconds: Double
    )

    companion object {
        const val SAMPLE_RATE = 16_000
        private const val CHANNELS = 1
        private const val BITS_PER_SAMPLE = 16
        private const val WAV_HEADER_SIZE = 44
        private const val MAX_DURATION_MS = 5L * 60L * 1000L // 5-minute safety guard
        private const val MAX_AUDIO_BYTES = 22L * 1024L * 1024L // Stay under 25 MB Whisper upload cap

        fun patchWavHeader(file: File, totalAudioBytes: Long) {
            if (!file.exists()) return
            val byteRate = (SAMPLE_RATE * CHANNELS * BITS_PER_SAMPLE / 8).toLong()
            val totalDataLen = totalAudioBytes + 36L
            val header = ByteBuffer.allocate(WAV_HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray(Charsets.US_ASCII))
                putInt(totalDataLen.toInt())
                put("WAVE".toByteArray(Charsets.US_ASCII))
                put("fmt ".toByteArray(Charsets.US_ASCII))
                putInt(16) // PCM chunk size
                putShort(1.toShort()) // PCM format
                putShort(CHANNELS.toShort())
                putInt(SAMPLE_RATE)
                putInt(byteRate.toInt())
                putShort((CHANNELS * BITS_PER_SAMPLE / 8).toShort())
                putShort(BITS_PER_SAMPLE.toShort())
                put("data".toByteArray(Charsets.US_ASCII))
                putInt(totalAudioBytes.toInt())
            }.array()

            RandomAccessFile(file, "rw").use { raf ->
                raf.seek(0)
                raf.write(header)
            }
        }
    }
}
