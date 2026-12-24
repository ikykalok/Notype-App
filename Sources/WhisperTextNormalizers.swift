import Compression
import Foundation

struct AlignedWord: Codable, Equatable {
    var word: String
    var start: Double
    var end: Double
    var confidence: Double = 1.0
    var speaker: String?

    var lowConfidence: Bool { confidence < 0.65 }
}

struct AlignedSegment: Codable, Equatable {
    var start: Double
    var end: Double
    var text: String
    var speaker: String?
    var noSpeechProb: Double = 0.0
    var words: [AlignedWord] = []
}

struct SileroVADConfig: Equatable {
    var threshold: Float = 0.50
    var minSpeechDurationMs: Int = 250
    var minSilenceDurationMs: Int = 100
    var maxSpeechDurationS: Double = 28.0
    var speechPadMs: Int = 30
    var samplesOverlapS: Double = 0.10
}

enum WhisperTranslationStrategy: Equatable {
    case none
    case sttTranslate
    case transcribeThenLLMTranslate
    case warnTurboRequiresLLMOrMultilingual
}

/// Canonical 99-language Whisper registry, EnglishTextNormalizer (with standalone '1' fix),
/// turbo translation guardrail, compression-ratio loop checks, IntervalTree speaker assignment,
/// VAD-first cut & merge, interleaved context batching, and pro subtitle writers.
enum WhisperTextNormalizers {
    static let whisperLanguages: [String: String] = [
        "en": "english", "zh": "chinese", "de": "german", "es": "spanish", "ru": "russian",
        "ko": "korean", "fr": "french", "ja": "japanese", "pt": "portuguese", "tr": "turkish",
        "pl": "polish", "ca": "catalan", "nl": "dutch", "ar": "arabic", "sv": "swedish",
        "it": "italian", "id": "indonesian", "hi": "hindi", "fi": "finnish", "vi": "vietnamese",
        "he": "hebrew", "uk": "ukrainian", "el": "greek", "ms": "malay", "cs": "czech",
        "ro": "romanian", "da": "danish", "hu": "hungarian", "ta": "tamil", "no": "norwegian",
        "th": "thai", "ur": "urdu", "hr": "croatian", "bg": "bulgarian", "lt": "lithuanian",
        "la": "latin", "mi": "maori", "ml": "malayalam", "cy": "welsh", "sk": "slovak",
        "te": "telugu", "fa": "persian", "lv": "latvian", "bn": "bengali", "sr": "serbian",
        "az": "azerbaijani", "sl": "slovenian", "kn": "kannada", "et": "estonian", "mk": "macedonian",
        "br": "breton", "eu": "basque", "is": "icelandic", "hy": "armenian", "ne": "nepali",
        "mn": "mongolian", "bs": "bosnian", "kk": "kazakh", "sq": "albanian", "sw": "swahili",
        "gl": "galician", "mr": "marathi", "pa": "punjabi", "si": "sinhala", "km": "khmer",
        "sn": "shona", "yo": "yoruba", "so": "somali", "af": "afrikaans", "oc": "occitan",
        "ka": "georgian", "be": "belarusian", "tg": "tajik", "sd": "sindhi", "gu": "gujarati",
        "am": "amharic", "yi": "yiddish", "lo": "lao", "uz": "uzbek", "fo": "faroese",
        "ht": "haitian creole", "ps": "pashto", "tk": "turkmen", "nn": "nynorsk", "mt": "maltese",
        "sa": "sanskrit", "lb": "luxembourgish", "my": "myanmar", "bo": "tibetan", "tl": "tagalog",
        "mg": "malagasy", "as": "assamese", "tt": "tatar", "haw": "hawaiian", "ln": "lingala",
        "ha": "hausa", "ba": "bashkir", "jw": "javanese", "su": "sundanese", "yue": "cantonese"
    ]

    private static let extraDiacritics: [Character: String] = [
        "œ": "oe", "ø": "o", "æ": "ae", "ß": "ss", "đ": "d", "ð": "d", "þ": "th", "ł": "l"
    ]

    private static let wordNumbers: [String: Int64] = [
        "zero": 0, "o": 0, "oh": 0, "one": 1, "two": 2, "three": 3, "four": 4,
        "five": 5, "six": 6, "seven": 7, "eight": 8, "nine": 9, "ten": 10,
        "eleven": 11, "twelve": 12, "thirteen": 13, "fourteen": 14, "fifteen": 15,
        "sixteen": 16, "seventeen": 17, "eighteen": 18, "nineteen": 19,
        "twenty": 20, "thirty": 30, "forty": 40, "fifty": 50,
        "sixty": 60, "seventy": 70, "eighty": 80, "ninety": 90
    ]

    private static let multipliers: [String: Int64] = [
        "hundred": 100, "thousand": 1_000, "million": 1_000_000, "billion": 1_000_000_000
    ]

    static func normalizeBasic(_ input: String, removeDiacritics: Bool = false) -> String {
        var s = input.lowercased()
        s = s.replacingOccurrences(of: #"[<\[][^>\]]*[>\]]"#, with: "", options: .regularExpression)
        s = s.replacingOccurrences(of: #"\(([^)]+?)\)"#, with: "", options: .regularExpression)
        var out = ""
        let mappedSource = removeDiacritics ? s.decomposedStringWithCanonicalMapping : s.precomposedStringWithCanonicalMapping
        for scalar in mappedSource.unicodeScalars {
            let ch = Character(scalar)
            if removeDiacritics, let extra = extraDiacritics[ch] {
                out += extra
            } else if removeDiacritics && scalar.properties.generalCategory == .nonspacingMark {
                continue
            } else if CharacterSet.alphanumerics.contains(scalar) || CharacterSet.whitespacesAndNewlines.contains(scalar) {
                out.unicodeScalars.append(scalar)
            } else {
                out.append(" ")
            }
        }
        return out.replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    static func normalizeEnglish(_ input: String) -> String {
        var s = input.lowercased()
        s = s.replacingOccurrences(of: #"[<\[][^>\]]*[>\]]"#, with: "", options: .regularExpression)
        s = s.replacingOccurrences(of: #"\(([^)]+?)\)"#, with: "", options: .regularExpression)
        s = s.replacingOccurrences(of: #"\b(hmm|mm|mhm|mmm|uh|um)\b"#, with: "", options: .regularExpression)

        let replacers: [(String, String)] = [
            (#"\bwon't\b"#, "will not"), (#"\bcan't\b"#, "can not"), (#"\blet's\b"#, "let us"),
            (#"n't\b"#, " not"), (#"'re\b"#, " are"), (#"'s\b"#, " is"),
            (#"'d\b"#, " would"), (#"'ll\b"#, " will"), (#"'ve\b"#, " have"), (#"'m\b"#, " am")
        ]
        for (pat, rep) in replacers {
            s = s.replacingOccurrences(of: pat, with: rep, options: .regularExpression)
        }
        s = s.replacingOccurrences(of: #"(\d),(\d)"#, with: "$1$2", options: .regularExpression)
        s = s.replacingOccurrences(of: #"\.([^0-9]|$)"#, with: " $1", options: .regularExpression)

        let keepSet: Set<Unicode.Scalar> = [".", "%", "$", "¢", "€", "£"]
        var cleaned = ""
        for scalar in s.decomposedStringWithCanonicalMapping.unicodeScalars {
            if keepSet.contains(scalar) || CharacterSet.alphanumerics.contains(scalar) || CharacterSet.whitespacesAndNewlines.contains(scalar) {
                cleaned.unicodeScalars.append(scalar)
            } else if scalar.properties.generalCategory != .nonspacingMark {
                cleaned.append(" ")
            }
        }

        var tokens: [String] = []
        var acc: Int64?
        for tok in cleaned.split(whereSeparator: \.isWhitespace).map(String.init) {
            if let v = wordNumbers[tok] {
                acc = (acc ?? 0) + v
            } else if let m = multipliers[tok], let cur = acc {
                acc = cur * m
            } else {
                if let cur = acc {
                    tokens.append(String(cur))
                    acc = nil
                }
                tokens.append(tok)
            }
        }
        if let cur = acc { tokens.append(String(cur)) }

        var joined = tokens.joined(separator: " ")
        joined = joined.replacingOccurrences(of: #"(?<!\S)1(s?)(?!\S)"#, with: "one$1", options: .regularExpression)
        joined = joined.replacingOccurrences(of: #"[.$¢€£]([^0-9])"#, with: " $1", options: .regularExpression)
        joined = joined.replacingOccurrences(of: #"([^0-9])%"#, with: "$1 ", options: .regularExpression)
        return joined.replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    static func isTurboModel(_ modelName: String) -> Bool {
        modelName.trimmingCharacters(in: .whitespacesAndNewlines).lowercased().contains("turbo")
    }

    static func resolveTranslationStrategy(
        sttModel: String,
        targetLanguage: String,
        llmAvailable: Bool
    ) -> WhisperTranslationStrategy {
        let target = targetLanguage.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if target.isEmpty { return .none }
        if isTurboModel(sttModel) {
            return llmAvailable ? .transcribeThenLLMTranslate : .warnTurboRequiresLLMOrMultilingual
        }
        if llmAvailable { return .transcribeThenLLMTranslate }
        return (target == "en" || target == "english") ? .sttTranslate : .transcribeThenLLMTranslate
    }

    static func compressionRatio(_ text: String) -> Double {
        let raw = Array(text.utf8)
        guard !raw.isEmpty else { return 0.0 }
        let dstCapacity = max(64, raw.count + 64)
        var dst = [UInt8](repeating: 0, count: dstCapacity)
        let compressedCount = raw.withUnsafeBufferPointer { srcPtr in
            compression_encode_buffer(
                &dst,
                dstCapacity,
                srcPtr.baseAddress!,
                raw.count,
                nil,
                COMPRESSION_ZLIB
            )
        }
        guard compressedCount > 0 else { return 1.0 }
        return Double(raw.count) / Double(compressedCount)
    }

    static func shouldSuppressHallucination(
        text: String,
        compressionRatioOverride: Double? = nil,
        avgLogprob: Double? = nil,
        noSpeechProb: Double? = nil
    ) -> (suppress: Bool, reason: String) {
        let clean = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if clean.isEmpty { return (true, "empty") }
        let ratio = compressionRatioOverride ?? compressionRatio(clean)
        if ratio > 2.4 && clean.count >= 24 {
            return (true, String(format: "compression_ratio=%.2f", ratio))
        }
        if let nsp = noSpeechProb, nsp > 0.6 && (avgLogprob == nil || avgLogprob! < -1.0) {
            return (true, String(format: "no_speech=%.2f", nsp))
        }
        return (false, "")
    }

    static func assignWordSpeakers(
        diarizeSegments: [(start: Double, end: Double, speaker: String)],
        segments: [AlignedSegment],
        fillNearest: Bool = true
    ) -> [AlignedSegment] {
        guard !segments.isEmpty, !diarizeSegments.isEmpty else { return segments }
        let sorted = diarizeSegments.sorted { $0.start < $1.start }

        func pickSpeaker(start s: Double, end e: Double) -> String? {
            var lo = 0
            var hi = sorted.count
            while lo < hi {
                let mid = (lo + hi) >> 1
                if sorted[mid].start < e { lo = mid + 1 } else { hi = mid }
            }
            var totals: [String: Double] = [:]
            for idx in 0..<lo {
                if sorted[idx].end > s {
                    let overlap = min(sorted[idx].end, e) - max(sorted[idx].start, s)
                    if overlap > 0 {
                        totals[sorted[idx].speaker, default: 0.0] += overlap
                    }
                }
            }
            if let best = totals.max(by: { $0.value < $1.value })?.key {
                return best
            }
            guard fillNearest else { return nil }
            let midPt = (s + e) * 0.5
            return sorted.min(by: { abs((($0.start + $0.end) * 0.5) - midPt) < abs((($1.start + $1.end) * 0.5) - midPt) })?.speaker
        }

        return segments.map { seg in
            var copy = seg
            let segSpk = pickSpeaker(start: seg.start, end: seg.end) ?? seg.speaker
            copy.speaker = segSpk
            copy.words = seg.words.map { w in
                var wCopy = w
                wCopy.speaker = pickSpeaker(start: w.start, end: w.end) ?? segSpk
                return wCopy
            }
            return copy
        }
    }

    static func parseTinyDiarizeTurns(_ segments: [AlignedSegment]) -> [AlignedSegment] {
        var out: [AlignedSegment] = []
        var spkIdx = 0
        for seg in segments {
            let hasMarker = seg.text.contains("[SPEAKER_TURN]")
            let clean = seg.text.replacingOccurrences(of: "[SPEAKER_TURN]", with: "")
                .trimmingCharacters(in: .whitespacesAndNewlines)
            if !clean.isEmpty {
                var updated = seg
                updated.text = clean
                updated.speaker = "Speaker \((spkIdx % 2) + 1)"
                out.append(updated)
            }
            if hasMarker { spkIdx += 1 }
        }
        return out
    }

    static func vadCutAndMerge(
        samples: [Int16],
        sampleRate: Int = VoiceActivityDetector.defaultSampleRate,
        config: SileroVADConfig = SileroVADConfig()
    ) -> [SilenceAudioChunk] {
        guard !samples.isEmpty, sampleRate > 0 else { return [] }
        let win = max(1, Int(0.03 * Double(sampleRate)))
        let minSilenceWins = max(1, Int((Double(config.minSilenceDurationMs) / 1000.0) / 0.03))
        let minSpeechS = Double(config.minSpeechDurationMs) / 1000.0
        let padS = Double(config.speechPadMs) / 1000.0
        let totalDur = Double(samples.count) / Double(sampleRate)

        var probs: [Float] = []
        var i = 0
        while i < samples.count {
            let end = min(samples.count, i + win)
            var sumSq = 0.0
            for k in i..<end {
                let v = Double(samples[k])
                sumSq += v * v
            }
            let rms = sqrt(sumSq / Double(end - i)) / 32768.0
            probs.append(min(1.0, Float(rms / 0.02)))
            i = end
        }

        var intervals: [(Double, Double)] = []
        var inSpeech = false
        var startIdx = 0
        var silentRun = 0
        for (idx, p) in probs.enumerated() {
            if p >= config.threshold {
                if !inSpeech { inSpeech = true; startIdx = idx }
                silentRun = 0
            } else if inSpeech {
                silentRun += 1
                if silentRun >= minSilenceWins {
                    let endIdx = max(startIdx + 1, idx - silentRun + 1)
                    let s = max(0.0, Double(startIdx) * 0.03 - padS)
                    let e = min(totalDur, Double(endIdx) * 0.03 + padS)
                    if e - s >= minSpeechS { intervals.append((s, e)) }
                    inSpeech = false
                    silentRun = 0
                }
            }
        }
        if inSpeech {
            let s = max(0.0, Double(startIdx) * 0.03 - padS)
            if totalDur - s >= minSpeechS { intervals.append((s, totalDur)) }
        }
        guard !intervals.isEmpty else { return [] }

        var merged: [(Double, Double)] = []
        var curStart = intervals[0].0
        var curEnd = intervals[0].1
        for (s, e) in intervals.dropFirst() {
            if e - curStart <= config.maxSpeechDurationS {
                curEnd = max(curEnd, e)
            } else {
                merged.append((curStart, curEnd))
                curStart = s; curEnd = e
            }
        }
        merged.append((curStart, curEnd))

        var finalSpans: [(Double, Double)] = []
        let overlap = max(0.0, config.samplesOverlapS)
        for (s, e) in merged {
            var pos = s
            while e - pos > config.maxSpeechDurationS {
                let endPos = pos + config.maxSpeechDurationS
                finalSpans.append((pos, endPos))
                pos = max(pos + 0.1, endPos - overlap)
            }
            finalSpans.append((pos, e))
        }

        return finalSpans.compactMap { (s, e) in
            let i0 = max(0, min(samples.count, Int((s * Double(sampleRate)).rounded())))
            let i1 = max(i0, min(samples.count, Int((e * Double(sampleRate)).rounded())))
            guard i1 > i0 else { return nil }
            let slice = Array(samples[i0..<i1])
            return SilenceAudioChunk(startSeconds: s, endSeconds: e, pcm16Data: VoiceActivityDetector.pcm16Data(from: slice))
        }
    }

    static func interleavedBatchTranscribe(
        chunks: [SilenceAudioChunk],
        batchSize: Int = 4,
        maxContextChars: Int = 240,
        transcribeChunk: @escaping @Sendable (SilenceAudioChunk, String) async throws -> String
    ) async throws -> [(SilenceAudioChunk, String)] {
        guard !chunks.isEmpty else { return [] }
        let b = batchSize <= 1 ? 1 : min(batchSize, chunks.count)
        let k = chunks.count / b
        let m = chunks.count % b
        var streams: [[(Int, SilenceAudioChunk)]] = []
        var offset = 0
        for s in 0..<b {
            let len = k + (s < m ? 1 : 0)
            streams.append((0..<len).map { (offset + $0, chunks[offset + $0]) })
            offset += len
        }

        var results = [String](repeating: "", count: chunks.count)
        var tailCtx = [String](repeating: "", count: b)
        let maxSteps = streams.map(\.count).max() ?? 0

        for step in 0..<maxSteps {
            let stepResults = try await withThrowingTaskGroup(of: (Int, Int, String).self) { group in
                for sIdx in 0..<b where step < streams[sIdx].count {
                    let (origIdx, chunk) = streams[sIdx][step]
                    let prev = String(tailCtx[sIdx].suffix(maxContextChars))
                    group.addTask {
                        let txt = try await transcribeChunk(chunk, prev).trimmingCharacters(in: .whitespacesAndNewlines)
                        return (sIdx, origIdx, txt)
                    }
                }
                var collected: [(Int, Int, String)] = []
                for try await item in group { collected.append(item) }
                return collected
            }
            for (sIdx, origIdx, txt) in stepResults {
                results[origIdx] = txt
                if !txt.isEmpty {
                    tailCtx[sIdx] = String("\(tailCtx[sIdx]) \(txt)".trimmingCharacters(in: .whitespacesAndNewlines).suffix(maxContextChars))
                }
            }
        }

        if b > 1 {
            let redo = try await withThrowingTaskGroup(of: (Int, String).self) { group in
                for sIdx in 1..<b {
                    if let first = streams[sIdx].first {
                        let wrapCtx = String(tailCtx[sIdx - 1].suffix(maxContextChars))
                        if !wrapCtx.isEmpty {
                            group.addTask {
                                let txt = try await transcribeChunk(first.1, wrapCtx).trimmingCharacters(in: .whitespacesAndNewlines)
                                return (first.0, txt)
                            }
                        }
                    }
                }
                var collected: [(Int, String)] = []
                for try await item in group { collected.append(item) }
                return collected
            }
            for (origIdx, txt) in redo where !txt.isEmpty {
                results[origIdx] = txt
            }
        }

        return Array(zip(chunks, results))
    }

    static func exportProSubtitles(
        _ segments: [AlignedSegment],
        format: String,
        maxLineWidth: Int = 42,
        maxLineCount: Int = 2,
        highlightWords: Bool = false,
        includeSpeakers: Bool = false
    ) -> String {
        switch format.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: ".")) {
        case "tsv":
            var lines = ["start\tend\ttext"]
            for s in segments {
                let pref = (includeSpeakers && !(s.speaker ?? "").isEmpty) ? "[\(s.speaker!)] " : ""
                lines.append("\(Int((s.start * 1000).rounded()))\t\(Int((s.end * 1000).rounded()))\t\(pref)\(s.text.trimmingCharacters(in: .whitespacesAndNewlines))")
            }
            return lines.joined(separator: "\n") + "\n"
        case "json":
            let enc = JSONEncoder()
            enc.outputFormatting = .prettyPrinted
            return (try? String(data: enc.encode(segments), encoding: .utf8)) ?? "[]"
        case "txt":
            return segments.filter { !$0.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
                .map { s in
                    let pref = (includeSpeakers && !(s.speaker ?? "").isEmpty) ? "[\(s.speaker!)] " : ""
                    return "\(pref)\(s.text.trimmingCharacters(in: .whitespacesAndNewlines))"
                }.joined(separator: "\n\n")
        case "vtt":
            let cues = buildCues(segments, maxLineWidth: maxLineWidth, maxLineCount: maxLineCount, highlightWords: highlightWords, includeSpeakers: includeSpeakers)
            return "WEBVTT\n\n" + cues.map { "\(fmtTs($0.0, sep: ".", alwaysHours: false)) --> \(fmtTs($0.1, sep: ".", alwaysHours: false))\n\($0.2)" }.joined(separator: "\n\n") + "\n"
        case "ass":
            let cues = buildCues(segments, maxLineWidth: maxLineWidth, maxLineCount: maxLineCount, highlightWords: highlightWords, includeSpeakers: includeSpeakers)
            let header = "[Script Info]\nScriptType: v4.00+\n\n[V4+ Styles]\nFormat: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding\nStyle: Default,Arial,20,&H00FFFFFF,&H0000FFFF,&H00000000,&H64000000,1,2,1,2,10,10,10,1\n\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n"
            let events = cues.map { s, e, t in
                let ass = t.replacingOccurrences(of: "<u>", with: #"{\u1}"#).replacingOccurrences(of: "</u>", with: #"{\u0}"#).replacingOccurrences(of: "\n", with: #"\N"#)
                return "Dialogue: 0,\(fmtAss(s)),\(fmtAss(e)),Default,,0,0,0,,\(ass)"
            }
            return header + events.joined(separator: "\n") + "\n"
        default:
            let cues = buildCues(segments, maxLineWidth: maxLineWidth, maxLineCount: maxLineCount, highlightWords: highlightWords, includeSpeakers: includeSpeakers)
            return cues.enumerated().map { idx, c in
                "\(idx + 1)\n\(fmtTs(c.0, sep: ",", alwaysHours: true)) --> \(fmtTs(c.1, sep: ",", alwaysHours: true))\n\(c.2)"
            }.joined(separator: "\n\n") + "\n"
        }
    }

    private static func buildCues(
        _ segments: [AlignedSegment],
        maxLineWidth: Int,
        maxLineCount: Int,
        highlightWords: Bool,
        includeSpeakers: Bool
    ) -> [(Double, Double, String)] {
        var cues: [(Double, Double, String)] = []
        for seg in segments {
            let words = seg.words.isEmpty ? monotonicWords(seg) : seg.words
            let pref = (includeSpeakers && !(seg.speaker ?? "").isEmpty) ? "[\(seg.speaker!)] " : ""
            if words.isEmpty {
                cues.append((seg.start, seg.end, "\(pref)\(seg.text.trimmingCharacters(in: .whitespacesAndNewlines))"))
                continue
            }
            let maxChars = maxLineWidth * maxLineCount
            var blocks: [[AlignedWord]] = []
            var cur: [AlignedWord] = []
            var curLen = 0
            for w in words {
                if !cur.isEmpty && curLen + 1 + w.word.count > maxChars {
                    blocks.append(cur)
                    cur = [w]
                    curLen = w.word.count
                } else {
                    curLen += (cur.isEmpty ? 0 : 1) + w.word.count
                    cur.append(w)
                }
            }
            if !cur.isEmpty { blocks.append(cur) }
            for block in blocks {
                if highlightWords {
                    for (hi, hw) in block.enumerated() {
                        let txt = block.enumerated().map { idx, w in idx == hi ? "<u>\(w.word)</u>" : w.word }.joined(separator: " ")
                        cues.append((hw.start, max(hw.end, hw.start + 0.05), "\(pref)\(txt)"))
                    }
                } else {
                    var lines: [String] = []
                    var line = ""
                    for w in block {
                        let cand = line.isEmpty ? w.word : "\(line) \(w.word)"
                        if !line.isEmpty && cand.count > maxLineWidth {
                            lines.append(line); line = w.word
                        } else {
                            line = cand
                        }
                    }
                    if !line.isEmpty { lines.append(line) }
                    cues.append((block.first!.start, block.last!.end, "\(pref)\(lines.joined(separator: "\n"))"))
                }
            }
        }
        return cues
    }

    private static func monotonicWords(_ seg: AlignedSegment) -> [AlignedWord] {
        let tokens = seg.text.split(whereSeparator: \.isWhitespace).map(String.init)
        guard !tokens.isEmpty else { return [] }
        let weights = tokens.map { max(1, $0.filter(\.isLetter).count) }
        let totalW = max(1, weights.reduce(0, +))
        let dur = max(0.05, seg.end - seg.start)
        var t = seg.start
        return zip(tokens, weights).map { tok, w in
            let dt = dur * (Double(w) / Double(totalW))
            let word = AlignedWord(word: tok, start: t, end: min(seg.end, t + dt), confidence: 1.0, speaker: seg.speaker)
            t += dt
            return word
        }
    }

    private static func fmtTs(_ seconds: Double, sep: String, alwaysHours: Bool) -> String {
        let msTotal = max(0, Int((seconds * 1000.0).rounded()))
        let h = msTotal / 3_600_000
        let m = (msTotal % 3_600_000) / 60_000
        let s = (msTotal % 60_000) / 1000
        let ms = msTotal % 1000
        if alwaysHours || h > 0 {
            return String(format: "%02d:%02d:%02d%@%03d", h, m, s, sep, ms)
        }
        return String(format: "%02d:%02d%@%03d", m, s, sep, ms)
    }

    private static func fmtAss(_ seconds: Double) -> String {
        let cs = max(0, Int((seconds * 100.0).rounded()))
        let h = cs / 360_000
        let m = (cs % 360_000) / 6_000
        let s = (cs % 6_000) / 100
        let c = cs % 100
        return String(format: "%d:%02d:%02d.%02d", h, m, s, c)
    }
}
