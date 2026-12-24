package com.ikykalok.notype.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

data class ImportedTranscriptSegment(
    val startSeconds: Double,
    val endSeconds: Double,
    val text: String
)

/**
 * Decodes shared or picked audio/video files (.mp3, .wav, .m4a, .ogg, .opus, .flac, .webm, .mp4)
 * into 16 kHz mono int16 PCM via Android MediaExtractor + MediaCodec, splits at quiet 200ms pauses
 * using VoiceActivityDetector.silenceChunk, and exports .txt, .md, and .srt formats.
 */
object AudioImportProcessor {

    suspend fun decodeUriToPcm16kMono(context: Context, uri: Uri): ShortArray = withContext(Dispatchers.IO) {
        val extractor = MediaExtractor()
        extractor.setDataSource(context, uri, null)

        var audioTrackIndex = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith("audio/")) {
                audioTrackIndex = i
                format = f
                break
            }
        }
        if (audioTrackIndex < 0 || format == null) {
            extractor.release()
            throw IllegalArgumentException("No audio track found in selected file.")
        }

        extractor.selectTrack(audioTrackIndex)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val srcSampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val srcChannels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
            format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        } else {
            1
        }

        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        val pcmOut = ByteArrayOutputStream()
        val bufferInfo = MediaCodec.BufferInfo()
        var sawInputEos = false
        var sawOutputEos = false
        var currentChannels = srcChannels
        var currentRate = srcSampleRate

        try {
            while (!sawOutputEos) {
                if (!sawInputEos) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            sawInputEos = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                when {
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size > 0) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            val chunk = ByteArray(bufferInfo.size)
                            outBuf.get(chunk)
                            val monoShorts = downmixToMono(chunk, currentChannels)
                            val monoBytes = VoiceActivityDetector.shortsToLittleEndianBytes(monoShorts)
                            pcmOut.write(monoBytes)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            sawOutputEos = true
                        }
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFormat = codec.outputFormat
                        if (outFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            currentChannels = outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                        if (outFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            currentRate = outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
            runCatching { extractor.release() }
        }

        val monoShorts = VoiceActivityDetector.littleEndianBytesToShorts(pcmOut.toByteArray())
        VoiceActivityDetector.resamplePcm16(monoShorts, currentRate, VoiceActivityDetector.SAMPLE_RATE)
    }

    private fun downmixToMono(pcmBytes: ByteArray, channels: Int): ShortArray {
        val usable = pcmBytes.size - (pcmBytes.size % 2)
        val totalShorts = usable / 2
        val shorts = ShortArray(totalShorts)
        ByteBuffer.wrap(pcmBytes, 0, usable).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
        if (channels <= 1) return shorts

        val frameCount = totalShorts / channels
        val mono = ShortArray(frameCount)
        for (f in 0 until frameCount) {
            var sum = 0
            val base = f * channels
            for (c in 0 until channels) {
                sum += shorts[base + c].toInt()
            }
            mono[f] = (sum / channels).toShort()
        }
        return mono
    }

    fun exportSrt(segments: List<ImportedTranscriptSegment>): String {
        if (segments.isEmpty()) return ""
        return segments.mapIndexed { idx, seg ->
            "${idx + 1}\n${formatSrtTime(seg.startSeconds)} --> ${formatSrtTime(seg.endSeconds)}\n${seg.text.trim()}"
        }.joinToString("\n\n") + "\n"
    }

    fun exportMarkdown(title: String, segments: List<ImportedTranscriptSegment>): String {
        val sb = StringBuilder("# ").append(title).append("\n\n")
        for (seg in segments) {
            val totalSec = seg.startSeconds.toInt().coerceAtLeast(0)
            val mins = totalSec / 60
            val secs = totalSec % 60
            sb.append(String.format(Locale.US, "- **[%02d:%02d]** %s\n", mins, secs, seg.text.trim()))
        }
        return sb.toString()
    }

    fun exportPlainText(segments: List<ImportedTranscriptSegment>): String {
        return segments.mapNotNull { it.text.trim().takeIf { s -> s.isNotEmpty() } }.joinToString("\n\n")
    }

    private fun formatSrtTime(seconds: Double): String {
        val msTotal = (seconds * 1000.0).toLong().coerceAtLeast(0L)
        val hours = msTotal / 3_600_000L
        val mins = (msTotal % 3_600_000L) / 60_000L
        val secs = (msTotal % 60_000L) / 1000L
        val ms = msTotal % 1000L
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", hours, mins, secs, ms)
    }
}
