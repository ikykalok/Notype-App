package com.ikykalok.notype

import com.ikykalok.notype.audio.AudioImportProcessor
import com.ikykalok.notype.audio.ImportedTranscriptSegment
import com.ikykalok.notype.audio.SileroVadConfig
import com.ikykalok.notype.audio.VadCutAndMerge
import com.ikykalok.notype.audio.VoiceActivityDetector
import com.ikykalok.notype.data.CustomAsrConfig
import com.ikykalok.notype.data.VoiceSnippetEntity
import com.ikykalok.notype.network.ProviderAdapters
import com.ikykalok.notype.network.WhisperFlowClient
import com.ikykalok.notype.offline.OfflineModelCatalog
import com.ikykalok.notype.offline.OfflineModelManager
import com.ikykalok.notype.offline.WhisperCppLib
import com.ikykalok.notype.pipeline.AlignedSegment
import com.ikykalok.notype.pipeline.AlignedWord
import com.ikykalok.notype.pipeline.SnippetsEngine
import com.ikykalok.notype.pipeline.WhisperTextNormalizers
import java.io.File
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class UpgradeEnginesTest {

    @Test
    fun vad_silentAndTrimSilence_behavesCorrectly() {
        val silence = ShortArray(16000) { 0 }
        assertTrue(VoiceActivityDetector.isSilent(silence))
        assertEquals(0, VoiceActivityDetector.trimSilence(silence).size)

        val tone = ShortArray(8000) { i -> (8000.0 * sin(i * 0.2)).toInt().toShort() }
        val padded = ShortArray(8000) { 0 } + tone + ShortArray(16000) { 0 }
        assertFalse(VoiceActivityDetector.isSilent(padded))
        val trimmed = VoiceActivityDetector.trimSilence(padded)
        assertTrue("Trimmed audio should be meaningfully shorter", trimmed.size < padded.size)
        assertTrue("Trimmed audio preserves speech", trimmed.size >= tone.size)
    }

    @Test
    fun vad_pauseEndpointDetector_triggersAfterTrailingSilence() {
        val detector = VoiceActivityDetector.PauseEndpointDetector(
            sampleRate = 16000,
            pauseMs = 200
        )
        val speech = ShortArray(3200) { i -> (7000.0 * sin(i * 0.2)).toInt().toShort() }
        assertFalse(detector.feed(speech))

        val silence = ShortArray(1600) { 0 } // 100ms
        assertFalse(detector.feed(silence))
        assertTrue(detector.feed(silence)) // 200ms total trailing silence triggers endpoint
    }

    @Test
    fun whisperFlow_streamState_handlesPartialAndFinalReplacement() {
        val state = WhisperFlowClient.StreamState()
        assertEquals("hello", state.applyServerMessage("""{"is_partial":true,"data":{"text":"hello"}}"""))
        assertEquals("hello world", state.applyServerMessage("""{"is_partial":true,"data":{"text":"hello world"}}"""))
        assertEquals("Hello, world.", state.applyServerMessage("""{"is_partial":false,"data":{"text":"Hello, world."}}"""))
        assertEquals("Hello, world.", state.finalizedText())

        state.applyServerMessage("""{"is_partial":true,"data":{"text":"How are"}}""")
        assertEquals("Hello, world. How are", state.currentText())
        assertEquals("Hello, world. How are you?", state.applyServerMessage("""{"is_partial":false,"data":{"text":"How are you?"}}"""))
    }

    @Test
    fun snippetsEngine_unicodeBoundaryAndTurkishFolding() {
        val snippets = listOf(
            VoiceSnippetEntity("1", "insert email", "team@notype.app"),
            VoiceSnippetEntity("2", "İstanbul note", "Signed at İstanbul office")
        )
        val expanded = SnippetsEngine.expand("Please insert email and read istanbul note", snippets)
        assertEquals("Please team@notype.app and read Signed at İstanbul office", expanded)

        // Should NOT expand mid-word
        val partial = SnippetsEngine.expand("reinsert emailx", snippets)
        assertEquals("reinsert emailx", partial)
    }

    @Test
    fun providerAdapters_sarvamNormalizationAndCustomAsrJsonExtraction() {
        assertEquals("hi-IN", ProviderAdapters.sarvamLanguageCode("hi"))
        assertEquals("en-IN", ProviderAdapters.sarvamLanguageCode("en"))
        assertNull(ProviderAdapters.sarvamLanguageCode(""))

        val jsonPayload = """{"status":"ok","data":{"results":[{"transcript":"Namaste world"}]}}"""
        assertEquals(
            "Namaste world",
            ProviderAdapters.extractJsonDotPath(jsonPayload, "data.results.0.transcript")
        )
        assertEquals(
            "Bearer",
            CustomAsrConfig().authPrefix.trim()
        )
    }

    @Test
    fun audioImportProcessor_exportsValidSrtAndMarkdown() {
        val segments = listOf(
            ImportedTranscriptSegment(0.0, 2.5, "First line."),
            ImportedTranscriptSegment(2.5, 65.125, "Second line.")
        )
        val srt = AudioImportProcessor.exportSrt(segments)
        assertTrue(srt.contains("00:00:00,000 --> 00:00:02,500"))
        assertTrue(srt.contains("00:01:05,125"))
        val md = AudioImportProcessor.exportMarkdown("Demo Call", segments)
        assertTrue(md.startsWith("# Demo Call"))
    }

    @Test
    fun offlineCatalog_normalizers_diarization_and_vadCutMerge() {
        assertTrue(OfflineModelCatalog.entries.size >= 15)
        val tmpDir = createTempDirectory("notype_models").toFile()
        try {
            val mgr = OfflineModelManager(tmpDir)
            val good = File(tmpDir, "ggml-tiny.en-q5_1.bin")
            good.writeBytes(ByteArray(5000).also { "lmgg".toByteArray().copyInto(it) })
            assertTrue(mgr.isDownloaded("tiny.en-q5_1"))
        } finally {
            tmpDir.deleteRecursively()
        }

        // Pure-JVM unit tests must not fail when libnotype_whisper.so is absent on host JVM
        assertFalse(WhisperCppLib.isNativeAvailable())

        assertTrue(WhisperTextNormalizers.WHISPER_LANGUAGES.size >= 99)
        assertEquals(
            "i saw one cat and paid $1 or 1.5%",
            WhisperTextNormalizers.normalizeEnglish("I saw 1 cat and paid $1 or 1.5%")
        )
        assertEquals(
            WhisperTextNormalizers.TranslationStrategy.WARN_TURBO_REQUIRES_LLM_OR_MULTILINGUAL,
            WhisperTextNormalizers.resolveTranslationStrategy("large-v3-turbo", "English", llmAvailable = false)
        )

        val segs = listOf(
            AlignedSegment(
                0.0,
                3.0,
                "Hello world from Notype",
                words = listOf(AlignedWord("Hello", 0.1, 0.5), AlignedWord("Notype", 1.8, 2.4))
            )
        )
        val diarized = WhisperTextNormalizers.assignWordSpeakers(
            listOf(Triple(0.0, 1.4, "SPEAKER_00"), Triple(1.5, 3.0, "SPEAKER_01")),
            segs
        )
        assertEquals("SPEAKER_00", diarized[0].words[0].speaker)
        assertEquals("SPEAKER_01", diarized[0].words[1].speaker)

        val vtt = WhisperTextNormalizers.exportSubtitles(diarized, "vtt", includeSpeakers = true)
        val tsv = WhisperTextNormalizers.exportSubtitles(diarized, "tsv")
        val ass = WhisperTextNormalizers.exportSubtitles(diarized, "ass", highlightWords = true)
        assertTrue(vtt.startsWith("WEBVTT"))
        assertTrue(tsv.contains("start\tend\ttext"))
        assertTrue(ass.contains("Dialogue: 0,"))

        val speech = ShortArray(16000) { i -> (8000.0 * sin(i * 0.2)).toInt().toShort() }
        val fullPcm = speech + ShortArray(32000) { 0 } + speech
        val merged = VadCutAndMerge.cutAndMerge(fullPcm, config = SileroVadConfig(maxSpeechDurationS = 1.5))
        assertTrue(merged.size >= 2)
    }
}
