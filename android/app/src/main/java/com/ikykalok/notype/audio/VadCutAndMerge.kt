package com.ikykalok.notype.audio

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class SileroVadConfig(
    val threshold: Float = 0.50f,
    val minSpeechDurationMs: Int = 250,
    val minSilenceDurationMs: Int = 100,
    val maxSpeechDurationS: Double = 28.0,
    val speechPadMs: Int = 30,
    val samplesOverlapS: Double = 0.10
)

data class VadSpeechChunk(
    val startSeconds: Double,
    val endSeconds: Double,
    val samples: ShortArray
)

/**
 * WhisperX VAD-First Cut & Merge + Context-Aware Interleaved Batching (`asr.py` & `vads/vad.py`).
 * Detects speech intervals first, merges adjacent segments up to maxSpeechDurationS,
 * discards silence completely, and runs parallel interleaved streams with rolling context & boundary redo.
 */
object VadCutAndMerge {

    fun detectSpeechIntervals(
        samples: ShortArray,
        sampleRate: Int = VoiceActivityDetector.SAMPLE_RATE,
        config: SileroVadConfig = SileroVadConfig()
    ): List<Pair<Double, Double>> {
        if (samples.isEmpty() || sampleRate <= 0) return emptyList()
        val winSamples = max(1, (0.03 * sampleRate).toInt())
        val minSilenceWins = max(1, ((config.minSilenceDurationMs / 1000.0) / 0.03).toInt())
        val minSpeechS = config.minSpeechDurationMs / 1000.0
        val padS = config.speechPadMs / 1000.0
        val totalDur = samples.size.toDouble() / sampleRate

        val probs = mutableListOf<Float>()
        var i = 0
        while (i < samples.size) {
            val end = min(samples.size, i + winSamples)
            var sumSq = 0.0
            for (k in i until end) {
                val v = samples[k].toDouble()
                sumSq += v * v
            }
            val rms = sqrt(sumSq / (end - i)) / 32768.0
            probs += min(1.0f, (rms / 0.02).toFloat())
            i = end
        }

        val intervals = mutableListOf<Pair<Double, Double>>()
        var inSpeech = false
        var startIdx = 0
        var silentRun = 0

        for ((idx, p) in probs.withIndex()) {
            if (p >= config.threshold) {
                if (!inSpeech) {
                    inSpeech = true
                    startIdx = idx
                }
                silentRun = 0
            } else if (inSpeech) {
                silentRun++
                if (silentRun >= minSilenceWins) {
                    val endIdx = max(startIdx + 1, idx - silentRun + 1)
                    val s = max(0.0, startIdx * 0.03 - padS)
                    val e = min(totalDur, endIdx * 0.03 + padS)
                    if (e - s >= minSpeechS) intervals += (s to e)
                    inSpeech = false
                    silentRun = 0
                }
            }
        }
        if (inSpeech) {
            val s = max(0.0, startIdx * 0.03 - padS)
            if (totalDur - s >= minSpeechS) intervals += (s to totalDur)
        }
        return intervals
    }

    fun cutAndMerge(
        samples: ShortArray,
        sampleRate: Int = VoiceActivityDetector.SAMPLE_RATE,
        config: SileroVadConfig = SileroVadConfig()
    ): List<VadSpeechChunk> {
        val intervals = detectSpeechIntervals(samples, sampleRate, config)
        if (intervals.isEmpty()) return emptyList()

        val merged = mutableListOf<Pair<Double, Double>>()
        var curStart = intervals[0].first
        var curEnd = intervals[0].second
        for (idx in 1 until intervals.size) {
            val (s, e) = intervals[idx]
            if (e - curStart <= config.maxSpeechDurationS) {
                curEnd = max(curEnd, e)
            } else {
                merged += (curStart to curEnd)
                curStart = s
                curEnd = e
            }
        }
        merged += (curStart to curEnd)

        val finalSpans = mutableListOf<Pair<Double, Double>>()
        val overlap = max(0.0, config.samplesOverlapS)
        for ((s, e) in merged) {
            var pos = s
            while (e - pos > config.maxSpeechDurationS) {
                val endPos = pos + config.maxSpeechDurationS
                finalSpans += (pos to endPos)
                pos = max(pos + 0.1, endPos - overlap)
            }
            finalSpans += (pos to e)
        }

        return finalSpans.mapNotNull { (s, e) ->
            val i0 = (s * sampleRate).roundToInt().coerceIn(0, samples.size)
            val i1 = (e * sampleRate).roundToInt().coerceIn(i0, samples.size)
            if (i1 > i0) VadSpeechChunk(s, e, samples.copyOfRange(i0, i1)) else null
        }
    }

    fun partitionStreams(
        chunks: List<VadSpeechChunk>,
        batchSize: Int
    ): List<List<Pair<Int, VadSpeechChunk>>> {
        if (chunks.isEmpty()) return emptyList()
        if (batchSize <= 1) return listOf(chunks.mapIndexed { i, c -> i to c })
        val b = min(batchSize, chunks.size)
        val k = chunks.size / b
        val m = chunks.size % b
        val out = mutableListOf<List<Pair<Int, VadSpeechChunk>>>()
        var idx = 0
        for (s in 0 until b) {
            val len = k + if (s < m) 1 else 0
            out += (0 until len).map { off -> (idx + off) to chunks[idx + off] }
            idx += len
        }
        return out
    }

    suspend fun interleavedBatchTranscribe(
        chunks: List<VadSpeechChunk>,
        batchSize: Int = 4,
        maxContextChars: Int = 240,
        transcribeChunk: suspend (chunk: VadSpeechChunk, previousContext: String) -> String
    ): List<Pair<VadSpeechChunk, String>> = coroutineScope {
        if (chunks.isEmpty()) return@coroutineScope emptyList()
        val streams = partitionStreams(chunks, batchSize)
        val b = streams.size
        val results = MutableList(chunks.size) { "" }
        val streamTailCtx = MutableList(b) { "" }
        val semaphore = Semaphore(b)
        val maxSteps = streams.maxOf { it.size }

        for (step in 0 until maxSteps) {
            val jobs = (0 until b).mapNotNull { sIdx ->
                val stream = streams[sIdx]
                if (step >= stream.size) return@mapNotNull null
                val (origIdx, chunk) = stream[step]
                val prevCtx = streamTailCtx[sIdx].takeLast(maxContextChars)
                async(Dispatchers.IO) {
                    val txt = semaphore.withPermit { transcribeChunk(chunk, prevCtx) }.trim()
                    Triple(sIdx, origIdx, txt)
                }
            }
            for ((sIdx, origIdx, txt) in jobs.awaitAll()) {
                results[origIdx] = txt
                if (txt.isNotEmpty()) {
                    streamTailCtx[sIdx] = "${streamTailCtx[sIdx]} $txt".trim().takeLast(maxContextChars)
                }
            }
        }

        if (b > 1) {
            val redoJobs = (1 until b).mapNotNull { sIdx ->
                val first = streams[sIdx].firstOrNull() ?: return@mapNotNull null
                val wrapCtx = streamTailCtx[sIdx - 1].takeLast(maxContextChars)
                if (wrapCtx.isEmpty()) return@mapNotNull null
                async(Dispatchers.IO) {
                    val redone = semaphore.withPermit { transcribeChunk(first.second, wrapCtx) }.trim()
                    first.first to redone
                }
            }
            for ((origIdx, redone) in redoJobs.awaitAll()) {
                if (redone.isNotEmpty()) results[origIdx] = redone
            }
        }

        chunks.mapIndexed { idx, chunk -> chunk to results[idx] }
    }
}
