package com.ikykalok.notype.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Voice Activity Detection, silence trimming, pause endpointing, and quiet-cut chunking.
 * Ported from whisper-flow-main (streaming.py/vad.py) and openwhispr-main
 * (trimSilence.js / SilenceChunker.swift).
 */
object VoiceActivityDetector {

    const val SAMPLE_RATE = 16_000
    private const val WINDOW_MS = 10
    private const val SILENCE_RATIO = 0.02f
    private const val KEEP_LEAD_MS = 200
    private const val KEEP_TRAIL_MS = 370
    const val DEFAULT_SILENCE_THRESHOLD = 500
    const val DEFAULT_PAUSE_MS = 600

    fun isSilent(pcmSamples: ShortArray, count: Int = pcmSamples.size, threshold: Int = DEFAULT_SILENCE_THRESHOLD): Boolean {
        if (count <= 0) return true
        if (threshold <= 0) return false
        var peak = 0
        var sumSq = 0.0
        var crossings = 0
        var prevPositive = pcmSamples[0] >= 0
        for (i in 0 until count) {
            val s = pcmSamples[i].toInt()
            val a = abs(s)
            if (a > peak) peak = a
            sumSq += s.toDouble() * s.toDouble()
            if (i > 0) {
                val pos = s >= 0
                if (pos != prevPositive) {
                    crossings++
                    prevPositive = pos
                }
            }
        }
        if (peak < threshold) return true
        val rms = sqrt(sumSq / count)
        val zcr = if (count > 1) crossings.toDouble() / (count - 1) else 0.0
        return rms < threshold * 0.25 && zcr > 0.45
    }

    fun trimSilence(
        pcmSamples: ShortArray,
        sampleRate: Int = SAMPLE_RATE,
        leadMs: Int = KEEP_LEAD_MS,
        trailMs: Int = KEEP_TRAIL_MS,
        minPeak: Int = 220
    ): ShortArray {
        if (pcmSamples.isEmpty() || sampleRate <= 0) return ShortArray(0)
        var peak = 0
        for (s in pcmSamples) {
            val a = abs(s.toInt())
            if (a > peak) peak = a
        }
        if (peak < minPeak) return ShortArray(0)

        val windowSize = max(1, (WINDOW_MS * sampleRate) / 1000)
        val windowCount = (pcmSamples.size + windowSize - 1) / windowSize
        val levels = FloatArray(windowCount)
        var maxLevel = 0f

        for (w in 0 until windowCount) {
            val start = w * windowSize
            val end = min(start + windowSize, pcmSamples.size)
            var energy = 0.0
            for (i in start until end) {
                val v = pcmSamples[i].toDouble()
                energy += v * v
            }
            val rms = sqrt(energy / (end - start)).toFloat()
            levels[w] = rms
            if (rms > maxLevel) maxLevel = rms
        }

        val threshold = maxLevel * SILENCE_RATIO
        val first = levels.indexOfFirst { it > threshold }
        if (first < 0) return ShortArray(0)
        val last = levels.indexOfLast { it > threshold }

        val leadSamples = (leadMs * sampleRate) / 1000
        val trailSamples = (trailMs * sampleRate) / 1000
        val startIdx = max(0, first * windowSize - leadSamples)
        val endIdx = min(pcmSamples.size, (last + 1) * windowSize + trailSamples)
        return pcmSamples.copyOfRange(startIdx, endIdx)
    }

    /**
     * Gently boosts quiet microphone recordings toward a comfortable speech level using a
     * bounded gain + soft-knee limiter so soft speech transcribes accurately without clipping.
     */
    fun normalizePeakWithSoftLimiter(
        samples: ShortArray,
        targetPeak: Int = 24_576,
        minPeakToBoost: Int = 350,
        maxGain: Float = 8.0f
    ): ShortArray {
        if (samples.isEmpty()) return samples
        var peak = 0
        for (s in samples) {
            val a = abs(s.toInt())
            if (a > peak) peak = a
        }
        if (peak < minPeakToBoost || peak >= targetPeak) return samples

        val gain = (targetPeak.toFloat() / peak.toFloat()).coerceIn(1.0f, maxGain)
        if (gain <= 1.05f) return samples

        val out = ShortArray(samples.size)
        val softThreshold = 29_491.0f // 0.90 of Short.MAX_VALUE
        for (i in samples.indices) {
            val scaled = samples[i].toFloat() * gain
            val limited = if (abs(scaled) <= softThreshold) {
                scaled
            } else {
                val sign = if (scaled >= 0f) 1f else -1f
                val excess = abs(scaled) - softThreshold
                val headroom = Short.MAX_VALUE.toFloat() - softThreshold
                sign * (softThreshold + headroom * (excess / (excess + headroom)))
            }
            out[i] = limited.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    fun resamplePcm16(samples: ShortArray, srcRate: Int, dstRate: Int = SAMPLE_RATE): ShortArray {
        if (samples.isEmpty() || srcRate == dstRate || srcRate <= 0 || dstRate <= 0) return samples
        val ratio = srcRate.toDouble() / dstRate.toDouble()
        val outLen = max(1, (samples.size / ratio).toInt())
        val out = ShortArray(outLen)
        val n = samples.size
        for (i in 0 until outLen) {
            val pos = i * ratio
            val idx = pos.toInt()
            out[i] = if (idx >= n - 1) {
                samples[n - 1]
            } else {
                val frac = pos - idx
                val v = (samples[idx] * (1.0 - frac) + samples[idx + 1] * frac).roundToInt()
                v.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }
        return out
    }

    fun shortsToLittleEndianBytes(samples: ShortArray, count: Int = samples.size): ByteArray {
        val buf = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) {
            buf.putShort(samples[i])
        }
        return buf.array()
    }

    fun littleEndianBytesToShorts(bytes: ByteArray): ShortArray {
        val usable = bytes.size - (bytes.size % 2)
        val out = ShortArray(usable / 2)
        ByteBuffer.wrap(bytes, 0, usable).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(out)
        return out
    }

    fun wavFromPcm16(samples: ShortArray, sampleRate: Int = SAMPLE_RATE): ByteArray {
        val pcmBytes = shortsToLittleEndianBytes(samples)
        val dataSize = pcmBytes.size
        val byteRate = sampleRate * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1.toShort())
            putShort(1.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(2.toShort())
            putShort(16.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()
        return header + pcmBytes
    }

    data class AudioChunk(
        val startSeconds: Double,
        val endSeconds: Double,
        val samples: ShortArray
    )

    fun silenceChunk(
        samples: ShortArray,
        maxSeconds: Double = 30.0,
        maxBytes: Int = 22 * 1024 * 1024,
        sampleRate: Int = SAMPLE_RATE,
        snapSeconds: Double = 10.0,
        quietFrameMs: Int = 200
    ): List<AudioChunk> {
        if (samples.isEmpty()) return emptyList()
        val maxFramesByTime = max(1, (maxSeconds * sampleRate).toInt())
        val maxFramesByBytes = max(1, (maxBytes - 44) / 2)
        val maxFrames = min(maxFramesByTime, maxFramesByBytes)
        val holdFrames = min((snapSeconds * sampleRate).toInt(), maxFrames / 2)
        val quietFrames = max(1, (sampleRate * quietFrameMs) / 1000)

        val chunks = mutableListOf<AudioChunk>()
        var pos = 0
        val total = samples.size

        while (pos < total) {
            val remaining = total - pos
            if (remaining <= maxFrames) {
                chunks.add(
                    AudioChunk(
                        startSeconds = pos.toDouble() / sampleRate,
                        endSeconds = total.toDouble() / sampleRate,
                        samples = samples.copyOfRange(pos, total)
                    )
                )
                break
            }

            val searchStart = pos + max(1, maxFrames - holdFrames)
            val searchEnd = pos + maxFrames
            val frameCount = max(0, (searchEnd - searchStart) / quietFrames)
            val cut = if (frameCount <= 0) {
                searchEnd
            } else {
                var bestFrame = 0
                var bestEnergy = Double.MAX_VALUE
                for (f in 0 until frameCount) {
                    val fStart = searchStart + f * quietFrames
                    val fEnd = fStart + quietFrames
                    var energy = 0.0
                    for (i in fStart until fEnd) {
                        val v = samples[i].toDouble()
                        energy += v * v
                    }
                    if (energy < bestEnergy) {
                        bestEnergy = energy
                        bestFrame = f
                    }
                }
                (searchStart + bestFrame * quietFrames + quietFrames / 2).coerceIn(pos + 1, pos + maxFrames)
            }

            chunks.add(
                AudioChunk(
                    startSeconds = pos.toDouble() / sampleRate,
                    endSeconds = cut.toDouble() / sampleRate,
                    samples = samples.copyOfRange(pos, cut)
                )
            )
            pos = cut
        }
        return chunks
    }

    class PauseEndpointDetector(
        private val sampleRate: Int = SAMPLE_RATE,
        private val pauseMs: Int = DEFAULT_PAUSE_MS,
        private val threshold: Int = DEFAULT_SILENCE_THRESHOLD
    ) {
        var hasSpeech: Boolean = false
            private set
        var silentMs: Double = 0.0
            private set

        fun feed(samples: ShortArray, count: Int = samples.size): Boolean {
            if (count <= 0) return false
            val chunkMs = (count.toDouble() / sampleRate) * 1000.0
            if (isSilent(samples, count, threshold)) {
                if (hasSpeech) silentMs += chunkMs
            } else {
                hasSpeech = true
                silentMs = 0.0
            }
            return hasSpeech && silentMs >= pauseMs
        }

        fun reset() {
            hasSpeech = false
            silentMs = 0.0
        }
    }
}
