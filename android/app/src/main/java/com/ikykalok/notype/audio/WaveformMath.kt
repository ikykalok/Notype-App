package com.ikykalok.notype.audio

import kotlin.math.PI
import kotlin.math.sin

/**
 * Pure 5-bar waveform amplitude math ported from Sources/WaveformAmplitude.swift.
 * Silent or muted input draws flat bars while quiet speech still animates smoothly.
 */
object WaveformMath {
    const val FULL_PULSE_LEVEL = 0.1f
    val BAR_MULTIPLIERS = floatArrayOf(1.2f, 2.1f, 2.9f, 2.1f, 1.2f)
    val REST_HEIGHTS = floatArrayOf(0.30f, 0.62f, 1.0f, 0.62f, 0.30f)

    fun barAmplitude(
        rawLevel: Float,
        multiplier: Float,
        index: Int,
        pulseTimeSeconds: Double?
    ): Float {
        val level = if (rawLevel.isFinite()) rawLevel.coerceAtLeast(0f) else 0f
        val base = (level * multiplier).coerceAtMost(1f)
        if (pulseTimeSeconds == null) return base

        val travelingWave = (0.5 + 0.5 * sin((pulseTimeSeconds * 6.2) - index * 0.78)).toFloat()
        val shimmer = (0.5 + 0.5 * sin((pulseTimeSeconds * 3.1) + index * 0.5)).toFloat()
        val pulse = travelingWave * 0.22f + shimmer * 0.06f

        val saturationRelief = base * (0.74f + pulse)
        val activity = (level / FULL_PULSE_LEVEL).coerceAtMost(1f)
        val quietPulse = (1f - base) * (0.04f + pulse * 0.28f) * activity
        return (saturationRelief + quietPulse).coerceIn(0f, 1f)
    }

    fun normalizePcmRms(samples: ShortArray, readCount: Int): Float {
        if (readCount <= 0) return 0f
        var sumSq = 0.0
        for (i in 0 until readCount) {
            val s = samples[i].toDouble() / Short.MAX_VALUE
            sumSq += s * s
        }
        val rms = kotlin.math.sqrt(sumSq / readCount).toFloat()
        // Map typical speech RMS (~0.01..0.3) smoothly into 0..1 matching macOS LiveAudioLevelNormalizer
        if (rms < 0.008f) return (rms / 0.008f) * 0.05f
        val boosted = (rms * 3.2f).coerceIn(0.12f, 1.0f)
        return boosted
    }
}
