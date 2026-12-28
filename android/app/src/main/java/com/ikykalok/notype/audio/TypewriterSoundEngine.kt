package com.ikykalok.notype.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

enum class TypewriterSoundKind {
    KEY, SPACE, BACKSPACE, RETURN, BELL
}

/**
 * Synthesizes tactile mechanical typewriter sounds using PCM AudioTrack,
 * ported directly from Sources/TypewriterSound.swift with zero audio asset bloat.
 */
object TypewriterSoundEngine {

    private const val SAMPLE_RATE = 44_100
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cache: Map<TypewriterSoundKind, ShortArray> by lazy {
        TypewriterSoundKind.entries.associateWith { synthesize(it) }
    }

    @Volatile
    var mutedForRecording: Boolean = false

    fun play(kind: TypewriterSoundKind, enabled: Boolean) {
        if (!enabled || mutedForRecording) return
        scope.launch {
            val pcm = cache[kind] ?: return@launch
            runCatching {
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(pcm.size * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()

                track.write(pcm, 0, pcm.size)
                track.setVolume(
                    when (kind) {
                        TypewriterSoundKind.BELL -> 0.25f
                        TypewriterSoundKind.RETURN -> 0.55f
                        else -> 0.35f
                    }
                )
                track.play()
                val durationMs = ((pcm.size.toDouble() / SAMPLE_RATE) * 1000.0).toLong() + 40L
                kotlinx.coroutines.delay(durationMs)
                track.stop()
                track.release()
            }
        }
    }

    private fun synthesize(kind: TypewriterSoundKind): ShortArray {
        val durationSec = when (kind) {
            TypewriterSoundKind.KEY, TypewriterSoundKind.BACKSPACE -> 0.08
            TypewriterSoundKind.SPACE -> 0.11
            TypewriterSoundKind.RETURN -> 0.45
            TypewriterSoundKind.BELL -> 0.75
        }
        val frames = (durationSec * SAMPLE_RATE).toInt()
        val output = ShortArray(frames)

        var seed = (kind.ordinal * 977 + 131).toLong()
        fun nextNoise(): Double {
            seed = (seed * 6364136223846793005L + 1442695040888963407L)
            val normalized = ((seed ushr 16) and 0xFFFF).toDouble() / 65535.0
            return normalized * 2.0 - 1.0
        }

        var highPassed = 0.0
        var prevNoise = 0.0
        var lowPassed = 0.0

        fun click(t: Double, start: Double, brightness: Double, decay: Double, gain: Double): Double {
            if (t < start) return 0.0
            val local = t - start
            val raw = nextNoise()
            highPassed = brightness * (highPassed + raw - prevNoise)
            prevNoise = raw
            return highPassed * exp(-local / decay) * gain
        }

        fun thud(t: Double, start: Double, freq: Double, decay: Double, gain: Double): Double {
            if (t < start) return 0.0
            val local = t - start
            return sin(2.0 * PI * freq * local) * exp(-local / decay) * gain
        }

        for (i in 0 until frames) {
            val t = i.toDouble() / SAMPLE_RATE
            var v = 0.0
            when (kind) {
                TypewriterSoundKind.KEY -> {
                    v += click(t, 0.0, 0.55, 0.004, 0.32)
                    v += thud(t, 0.0, 240.0, 0.012, 0.16)
                }
                TypewriterSoundKind.BACKSPACE -> {
                    v += click(t, 0.0, 0.55, 0.004, 0.28)
                    v += thud(t, 0.0, 200.0, 0.012, 0.14)
                }
                TypewriterSoundKind.SPACE -> {
                    v += click(t, 0.0, 0.50, 0.006, 0.26)
                    v += thud(t, 0.0, 170.0, 0.016, 0.18)
                }
                TypewriterSoundKind.RETURN -> {
                    for (step in 0 until 8) {
                        v += click(t, step * 0.032, 0.80, 0.003, 0.34)
                    }
                    v += click(t, 0.30, 0.70, 0.012, 0.85)
                    v += thud(t, 0.30, 95.0, 0.06, 0.75)
                }
                TypewriterSoundKind.BELL -> {
                    val ring = sin(2.0 * PI * 2093.0 * t) * 0.5 +
                        sin(2.0 * PI * 4186.0 * 1.003 * t) * 0.22 +
                        sin(2.0 * PI * 5422.0 * t) * 0.10
                    v += ring * exp(-t / 0.32) * 0.6
                    v += click(t, 0.0, 0.90, 0.003, 0.35)
                }
            }
            lowPassed += (v - lowPassed) * 0.32
            val clamped = min(1.0, maxOf(-1.0, lowPassed))
            output[i] = (clamped * Short.MAX_VALUE).toInt().toShort()
        }
        return output
    }
}
