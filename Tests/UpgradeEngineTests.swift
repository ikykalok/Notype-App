import Foundation

enum UpgradeEngineTests {
    static func run() {
        testVadSilenceAndEndpointing()
        testWhisperFlowStreamState()
        testVoiceSnippetsExpansion()
        testProviderAdapters()
        testTranscriptExporterAndMeetings()
        testOfflineCatalogAndNormalizersAndDiarization()
    }

    private static func testOfflineCatalogAndNormalizersAndDiarization() {
        assert(OfflineModelCatalog.entries.count >= 10)
        let tmpDir = FileManager.default.temporaryDirectory.appendingPathComponent("notype_models_\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: tmpDir) }
        let mgr = OfflineModelManager(modelsDirectory: tmpDir)
        var fake = Data("lmgg".utf8)
        fake.append(Data(count: 5000))
        let fileURL = mgr.modelURL(for: "tiny.en-q5_1")
        try? fake.write(to: fileURL)
        assert(OfflineModelManager.validateGGMLFile(at: fileURL))

        assert(WhisperTextNormalizers.whisperLanguages.count >= 99)
        assert(WhisperTextNormalizers.normalizeEnglish("I saw 1 cat and $1 or 1.5%") == "i saw one cat and $1 or 1.5%")
        assert(
            WhisperTextNormalizers.resolveTranslationStrategy(
                sttModel: "large-v3-turbo", targetLanguage: "English", llmAvailable: false
            ) == .warnTurboRequiresLLMOrMultilingual
        )

        let speech = (0..<16_000).map { Int16(8000.0 * sin(Double($0) * 0.2)) }
        let fullPcm = speech + [Int16](repeating: 0, count: 32_000) + speech
        let merged = WhisperTextNormalizers.vadCutAndMerge(samples: fullPcm, config: SileroVADConfig(threshold: 0.5, minSpeechDurationMs: 250, minSilenceDurationMs: 100, maxSpeechDurationS: 1.5, speechPadMs: 30, samplesOverlapS: 0.1))
        assert(merged.count >= 2)

        let seg = AlignedSegment(start: 0, end: 3, text: "Hello Notype", words: [AlignedWord(word: "Hello", start: 0.1, end: 0.5), AlignedWord(word: "Notype", start: 1.8, end: 2.4)])
        let diarized = WhisperTextNormalizers.assignWordSpeakers(diarizeSegments: [(0.0, 1.4, "SPEAKER_00"), (1.5, 3.0, "SPEAKER_01")], segments: [seg])
        assert(diarized[0].words[0].speaker == "SPEAKER_00")
        assert(diarized[0].words[1].speaker == "SPEAKER_01")

        let vtt = WhisperTextNormalizers.exportProSubtitles(diarized, format: "vtt", includeSpeakers: true)
        let tsv = WhisperTextNormalizers.exportProSubtitles(diarized, format: "tsv")
        let ass = WhisperTextNormalizers.exportProSubtitles(diarized, format: "ass", highlightWords: true)
        assert(vtt.hasPrefix("WEBVTT"))
        assert(tsv.contains("start\tend\ttext"))
        assert(ass.contains("Dialogue: 0,"))
    }

    private static func testVadSilenceAndEndpointing() {
        let silence = [Int16](repeating: 0, count: 16_000)
        assert(VoiceActivityDetector.isSilent(silence), "Zero buffer must be silent")
        assert(VoiceActivityDetector.trimSilence(silence).isEmpty, "Trimming silence should yield empty")

        let speech = (0..<8_000).map { Int16(8000.0 * sin(Double($0) * 0.2)) }
        let padded = [Int16](repeating: 0, count: 8_000) + speech + [Int16](repeating: 0, count: 16_000)
        assert(!VoiceActivityDetector.isSilent(padded), "Speech must not be classified as silent")
        let trimmed = VoiceActivityDetector.trimSilence(padded)
        assert(trimmed.count < padded.count && trimmed.count >= speech.count, "Trimmed audio preserves speech bounds")

        let detector = VoiceActivityDetector.PauseEndpointDetector(sampleRate: 16_000, pauseMs: 200)
        assert(!detector.feed(speech))
        let chunk100ms = [Int16](repeating: 0, count: 1_600)
        assert(!detector.feed(chunk100ms))
        assert(detector.feed(chunk100ms), "200ms trailing pause should trigger endpoint")
    }

    private static func testWhisperFlowStreamState() {
        let state = WhisperFlowStreamState()
        assert(state.applyServerMessage(#"{"is_partial":true,"data":{"text":"hello"}}"#) == "hello")
        assert(state.applyServerMessage(#"{"is_partial":true,"data":{"text":"hello world"}}"#) == "hello world")
        assert(state.applyServerMessage(#"{"is_partial":false,"data":{"text":"Hello, world."}}"#) == "Hello, world.")
        assert(state.finalizedText() == "Hello, world.")
        state.applyServerMessage(#"{"is_partial":true,"data":{"text":"Next"}}"#)
        assert(state.currentText() == "Hello, world. Next")
    }

    private static func testVoiceSnippetsExpansion() {
        let snippets = [
            VoiceSnippet(trigger: "insert email", replacement: "team@notype.app"),
            VoiceSnippet(trigger: "İstanbul note", replacement: "Signed at İstanbul")
        ]
        let expanded = VoiceSnippetsEngine.expand("Please insert email for istanbul note", snippets: snippets)
        assert(expanded == "Please team@notype.app for Signed at İstanbul", "Expected snippet expansion, got \(expanded)")

        let untouched = VoiceSnippetsEngine.expand("reinsert emailx", snippets: snippets)
        assert(untouched == "reinsert emailx", "Should not expand inside word boundaries")
    }

    private static func testProviderAdapters() {
        assert(ProviderAdapters.sarvamLanguageCode("hi") == "hi-IN")
        assert(ProviderAdapters.sarvamLanguageCode("en-US") == "en-IN")
        assert(ProviderAdapters.sarvamLanguageCode("") == nil)

        let jsonData = Data(#"{"data":{"results":[{"transcript":"Namaste"}]}}"#.utf8)
        assert(ProviderAdapters.extractJSONDotPath(jsonData, dotPath: "data.results.0.transcript") == "Namaste")
    }

    private static func testTranscriptExporterAndMeetings() {
        let segs = [
            ImportedTranscriptSegment(startSeconds: 0.0, endSeconds: 2.5, text: "First"),
            ImportedTranscriptSegment(startSeconds: 2.5, endSeconds: 65.5, text: "Second")
        ]
        let srt = TranscriptExporter.exportSRT(segs)
        assert(srt.contains("00:00:00,000 --> 00:00:02,500"))
        assert(srt.contains("00:01:05,500"))

        let tmpURL = FileManager.default.temporaryDirectory.appendingPathComponent("notype_meetings_test_\(UUID().uuidString).json")
        defer { try? FileManager.default.removeItem(at: tmpURL) }
        let store = MeetingSessionStore(fileURL: tmpURL)
        let session = store.createSession(title: "Sync")
        store.appendSegment(sessionID: session.id, segment: MeetingSegment(startSeconds: 0, endSeconds: 5, speaker: "Speaker 1", text: "Hello"))
        store.renameSpeaker(sessionID: session.id, from: "Speaker 1", to: "Harsh")
        assert(store.sessions.first?.segments.first?.speaker == "Harsh")
    }
}
