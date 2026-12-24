import Foundation

enum OfflineModelTier: String, Codable, CaseIterable {
    case mobile = "Mobile"
    case balanced = "Balanced"
    case pro = "Desktop Pro"
    case vad = "Silero VAD"
}

struct OfflineModelSpec: Identifiable, Equatable {
    let id: String
    let filename: String
    let title: String
    let tier: OfflineModelTier
    let sizeMB: Int
    let ramMB: Int
    let multilingual: Bool
    let supportsTranslation: Bool
    let supportsTinyDiarize: Bool
    let downloadURL: URL
}

enum OfflineModelCatalog {
    static let entries: [OfflineModelSpec] = [
        OfflineModelSpec(id: "tiny.en-q5_1", filename: "ggml-tiny.en-q5_1.bin", title: "Tiny English (Q5_1)", tier: .mobile, sizeMB: 31, ramMB: 125, multilingual: false, supportsTranslation: false, supportsTinyDiarize: false, downloadURL: URL(string: "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.en-q5_1.bin")!),
        OfflineModelSpec(id: "tiny-q5_1", filename: "ggml-tiny-q5_1.bin", title: "Tiny Multilingual (Q5_1)", tier: .mobile, sizeMB: 32, ramMB: 125, multilingual: true, supportsTranslation: true, supportsTinyDiarize: false, downloadURL: URL(string: "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny-q5_1.bin")!),
        OfflineModelSpec(id: "base.en-q5_1", filename: "ggml-base.en-q5_1.bin", title: "Base English (Q5_1)", tier: .mobile, sizeMB: 57, ramMB: 190, multilingual: false, supportsTranslation: false, supportsTinyDiarize: false, downloadURL: URL(string: "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.en-q5_1.bin")!),
        OfflineModelSpec(id: "base-q5_1", filename: "ggml-base-q5_1.bin", title: "Base Multilingual (Q5_1)", tier: .mobile, sizeMB: 57, ramMB: 190, multilingual: true, supportsTranslation: true, supportsTinyDiarize: false, downloadURL: URL(string: "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base-q5_1.bin")!),
        OfflineModelSpec(id: "small.en-q5_1", filename: "ggml-small.en-q5_1.bin", title: "Small English (Q5_1)", tier: .balanced, sizeMB: 190, ramMB: 480, multilingual: false, supportsTranslation: false, supportsTinyDiarize: false, downloadURL: URL(string: "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small.en-q5_1.bin")!),
        OfflineModelSpec(id: "small.en-tdrz", filename: "ggml-small.en-tdrz.bin", title: "Small English TinyDiarize", tier: .balanced, sizeMB: 235, ramMB: 650, multilingual: false, supportsTranslation: false, supportsTinyDiarize: true, downloadURL: URL(string: "https://huggingface.co/akashmjn/tinydiarize-whisper.cpp/resolve/main/ggml-small.en-tdrz.bin")!),
        OfflineModelSpec(id: "small", filename: "ggml-small.bin", title: "Small Multilingual", tier: .balanced, sizeMB: 466, ramMB: 852, multilingual: true, supportsTranslation: true, supportsTinyDiarize: false, downloadURL: URL(string: "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small.bin")!),
        OfflineModelSpec(id: "medium-q5_0", filename: "ggml-medium-q5_0.bin", title: "Medium Multilingual (Q5_0)", tier: .pro, sizeMB: 539, ramMB: 1200, multilingual: true, supportsTranslation: true, supportsTinyDiarize: false, downloadURL: URL(string: "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-medium-q5_0.bin")!),
        OfflineModelSpec(id: "large-v3-turbo-q5_0", filename: "ggml-large-v3-turbo-q5_0.bin", title: "Large v3 Turbo (Q5_0)", tier: .pro, sizeMB: 574, ramMB: 1300, multilingual: true, supportsTranslation: false, supportsTinyDiarize: false, downloadURL: URL(string: "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-large-v3-turbo-q5_0.bin")!),
        OfflineModelSpec(id: "large-v3-q5_0", filename: "ggml-large-v3-q5_0.bin", title: "Large v3 (Q5_0)", tier: .pro, sizeMB: 1080, ramMB: 1900, multilingual: true, supportsTranslation: true, supportsTinyDiarize: false, downloadURL: URL(string: "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-large-v3-q5_0.bin")!),
        OfflineModelSpec(id: "silero-vad-v6", filename: "ggml-silero-v6.2.0.bin", title: "Silero VAD GGML (v6.2.0)", tier: .vad, sizeMB: 1, ramMB: 25, multilingual: true, supportsTranslation: false, supportsTinyDiarize: false, downloadURL: URL(string: "https://huggingface.co/ggml-org/whisper-vad/resolve/main/ggml-silero-v6.2.0.bin")!)
    ]

    static func find(_ idOrFilename: String) -> OfflineModelSpec? {
        var clean = idOrFilename.trimmingCharacters(in: .whitespacesAndNewlines)
        if clean.hasPrefix("ggml-") { clean = String(clean.dropFirst(5)) }
        if clean.hasSuffix(".bin") { clean = String(clean.dropLast(4)) }
        return entries.first { $0.id == clean || $0.filename == idOrFilename }
    }
}

final class OfflineModelManager: ObservableObject {
    static let shared = OfflineModelManager()

    let modelsDirectory: URL
    @Published var downloadedModelIDs: Set<String> = []
    @Published var activeDownloadProgress: Double?
    @Published var activeDownloadModelID: String?
    private var downloadTask: Task<Void, Never>?

    init(modelsDirectory: URL? = nil) {
        if let modelsDirectory {
            self.modelsDirectory = modelsDirectory
        } else {
            let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
                ?? FileManager.default.temporaryDirectory
            self.modelsDirectory = appSupport.appendingPathComponent("Notype/models", isDirectory: true)
        }
        try? FileManager.default.createDirectory(at: self.modelsDirectory, withIntermediateDirectories: true)
        refreshDownloaded()
    }

    func modelURL(for idOrFilename: String) -> URL {
        let filename = OfflineModelCatalog.find(idOrFilename)?.filename ?? idOrFilename
        return modelsDirectory.appendingPathComponent(filename)
    }

    static func validateGGMLFile(at url: URL) -> Bool {
        guard let attrs = try? FileManager.default.attributesOfItem(atPath: url.path),
              let size = attrs[.size] as? NSNumber, size.int64Value >= 4096,
              let fh = try? FileHandle(forReadingFrom: url) else {
            return false
        }
        defer { try? fh.close() }
        let header = fh.readData(ofLength: 4)
        let ascii = String(data: header, encoding: .ascii)
        return ascii == "lmgg" || ascii == "ggml" || ascii == "GGUF"
    }

    func refreshDownloaded() {
        let files = (try? FileManager.default.contentsOfDirectory(at: modelsDirectory, includingPropertiesForKeys: nil)) ?? []
        let valid = files.filter { $0.pathExtension == "bin" && Self.validateGGMLFile(at: $0) }
        downloadedModelIDs = Set(valid.map { OfflineModelCatalog.find($0.lastPathComponent)?.id ?? $0.lastPathComponent })
    }

    func isDownloaded(_ idOrFilename: String) -> Bool {
        Self.validateGGMLFile(at: modelURL(for: idOrFilename))
    }

    func importLocalModel(from sourceURL: URL) throws -> URL {
        guard Self.validateGGMLFile(at: sourceURL) else {
            throw NSError(domain: "NotypeOffline", code: 1, userInfo: [NSLocalizedDescriptionKey: "Invalid GGML/GGUF model header."])
        }
        let dest = modelsDirectory.appendingPathComponent(sourceURL.lastPathComponent)
        if FileManager.default.fileExists(atPath: dest.path) {
            try FileManager.default.removeItem(at: dest)
        }
        try FileManager.default.copyItem(at: sourceURL, to: dest)
        refreshDownloaded()
        return dest
    }

    func deleteModel(_ idOrFilename: String) {
        let dest = modelURL(for: idOrFilename)
        let part = dest.appendingPathExtension("part")
        try? FileManager.default.removeItem(at: dest)
        try? FileManager.default.removeItem(at: part)
        refreshDownloaded()
    }

    func cancelDownload() {
        downloadTask?.cancel()
        downloadTask = nil
        DispatchQueue.main.async {
            self.activeDownloadProgress = nil
            self.activeDownloadModelID = nil
        }
    }

    @MainActor
    func startDownload(spec: OfflineModelSpec) {
        cancelDownload()
        activeDownloadModelID = spec.id
        activeDownloadProgress = 0.0
        downloadTask = Task.detached(priority: .utility) { [weak self] in
            guard let self else { return }
            let dest = self.modelURL(for: spec.id)
            if Self.validateGGMLFile(at: dest) {
                await MainActor.run {
                    self.activeDownloadModelID = nil
                    self.activeDownloadProgress = nil
                    self.refreshDownloaded()
                }
                return
            }
            let part = dest.appendingPathExtension("part")
            let existingSize = ((try? FileManager.default.attributesOfItem(atPath: part.path))?[.size] as? NSNumber)?.int64Value ?? 0
            var req = URLRequest(url: spec.downloadURL)
            if existingSize > 0 {
                req.setValue("bytes=\(existingSize)-", forHTTPHeaderField: "Range")
            }
            do {
                let (bytes, response) = try await URLSession.shared.bytes(for: req)
                let http = response as? HTTPURLResponse
                let append = http?.statusCode == 206 && existingSize > 0
                let total = (http?.expectedContentLength ?? 0) + (append ? existingSize : 0)
                if !append { FileManager.default.createFile(atPath: part.path, contents: nil) }
                let handle = try FileHandle(forWritingTo: part)
                if append { try handle.seekToEnd() }
                var written = append ? existingSize : 0
                var buf = Data()
                buf.reserveCapacity(131_072)
                for try await b in bytes {
                    try Task.checkCancellation()
                    buf.append(b)
                    if buf.count >= 131_072 {
                        try handle.write(contentsOf: buf)
                        written += Int64(buf.count)
                        buf.removeAll(keepingCapacity: true)
                        if total > 0 {
                            let pct = Double(written) / Double(total)
                            await MainActor.run { self.activeDownloadProgress = pct }
                        }
                    }
                }
                if !buf.isEmpty {
                    try handle.write(contentsOf: buf)
                }
                try handle.close()
                guard Self.validateGGMLFile(at: part) else {
                    try? FileManager.default.removeItem(at: part)
                    throw NSError(domain: "NotypeOffline", code: 2, userInfo: [NSLocalizedDescriptionKey: "Corrupt GGML download."])
                }
                if FileManager.default.fileExists(atPath: dest.path) {
                    try FileManager.default.removeItem(at: dest)
                }
                try FileManager.default.moveItem(at: part, to: dest)
                await MainActor.run {
                    self.activeDownloadModelID = nil
                    self.activeDownloadProgress = nil
                    self.refreshDownloaded()
                }
            } catch {
                await MainActor.run {
                    self.activeDownloadModelID = nil
                    self.activeDownloadProgress = nil
                }
            }
        }
    }
}

/// Runs local whisper.cpp binary / Metal engine or whisper-server endpoint.
enum OfflineWhisperRunner {
    static func findWhisperCLI() -> URL? {
        if let bundled = Bundle.main.url(forResource: "whisper-cli", withExtension: nil) {
            return bundled
        }
        for candidate in [
            "/opt/homebrew/bin/whisper-cli",
            "/usr/local/bin/whisper-cli",
            "/opt/homebrew/bin/whisper-cpp"
        ] where FileManager.default.isExecutableFile(atPath: candidate) {
            return URL(fileURLWithPath: candidate)
        }
        return nil
    }

    static func transcribeFile(
        wavFileURL: URL,
        modelID: String,
        language: String,
        translate: Bool,
        tdrz: Bool,
        vadConfig: SileroVADConfig?,
        vadModelID: String = "silero-vad-v6"
    ) async throws -> (text: String, segments: [AlignedSegment]) {
        let mgr = OfflineModelManager.shared
        let modelURL = mgr.modelURL(for: modelID)
        guard OfflineModelManager.validateGGMLFile(at: modelURL) else {
            throw TranscriptionError.submissionFailed("Offline model \(modelID) is not downloaded. Open Settings to download it.")
        }
        guard let cliURL = findWhisperCLI() else {
            throw TranscriptionError.submissionFailed("whisper-cli binary not found in bundle or /opt/homebrew/bin.")
        }

        let outBase = FileManager.default.temporaryDirectory.appendingPathComponent("notype_wcpp_\(UUID().uuidString)")
        let jsonOutURL = outBase.appendingPathExtension("json")
        defer { try? FileManager.default.removeItem(at: jsonOutURL) }

        var args = [
            "-m", modelURL.path,
            "-f", wavFileURL.path,
            "-oj", "-of", outBase.path,
            "--entropy-thold", "2.4",
            "--logprob-thold", "-1.0",
            "--no-speech-thold", "0.6"
        ]
        args += ["-l", language.isEmpty ? "auto" : language]
        if translate { args.append("-tr") }
        if tdrz { args.append("-tdrz") }
        let vadURL = mgr.modelURL(for: vadModelID)
        if let vadConfig, OfflineModelManager.validateGGMLFile(at: vadURL) {
            args += [
                "--vad", "--vad-model", vadURL.path,
                "--vad-threshold", String(format: "%.2f", vadConfig.threshold),
                "--vad-min-speech-duration-ms", "\(vadConfig.minSpeechDurationMs)",
                "--vad-min-silence-duration-ms", "\(vadConfig.minSilenceDurationMs)",
                "--vad-speech-pad-ms", "\(vadConfig.speechPadMs)"
            ]
        }

        try await withCheckedThrowingContinuation { (cont: CheckedContinuation<Void, Error>) in
            let proc = Process()
            proc.executableURL = cliURL
            proc.arguments = args
            proc.terminationHandler = { p in
                if p.terminationStatus == 0 {
                    cont.resume()
                } else {
                    cont.resume(throwing: TranscriptionError.submissionFailed("whisper-cli exited \(p.terminationStatus)"))
                }
            }
            do {
                try proc.run()
            } catch {
                cont.resume(throwing: error)
            }
        }

        let data = try Data(contentsOf: jsonOutURL)
        return parseWhisperCPPJSON(data, tdrz: tdrz)
    }

    static func parseWhisperCPPJSON(_ data: Data, tdrz: Bool) -> (text: String, segments: [AlignedSegment]) {
        guard let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let items = obj["transcription"] as? [[String: Any]] else {
            return ("", [])
        }
        var segs: [AlignedSegment] = []
        for item in items {
            let offsets = item["offsets"] as? [String: Any]
            let s = ((offsets?["from"] as? Double) ?? 0) / 1000.0
            let e = ((offsets?["to"] as? Double) ?? 0) / 1000.0
            let rawTxt = (item["text"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            if WhisperTextNormalizers.shouldSuppressHallucination(text: rawTxt).suppress {
                continue
            }
            var words: [AlignedWord] = []
            if let toks = item["tokens"] as? [[String: Any]] {
                for tok in toks {
                    let wt = (tok["text"] as? String) ?? ""
                    if wt.hasPrefix("[") && wt.hasSuffix("]") { continue }
                    let toff = tok["offsets"] as? [String: Any]
                    let w0 = ((toff?["from"] as? Double) ?? (s * 1000)) / 1000.0
                    let w1 = ((toff?["to"] as? Double) ?? (e * 1000)) / 1000.0
                    let p = (tok["p"] as? Double) ?? 1.0
                    let cleanW = wt.trimmingCharacters(in: .whitespacesAndNewlines)
                    if !cleanW.isEmpty {
                        words.append(AlignedWord(word: cleanW, start: w0, end: w1, confidence: p, speaker: nil))
                    }
                }
            }
            segs.append(AlignedSegment(start: s, end: e, text: rawTxt, speaker: nil, noSpeechProb: 0, words: words))
        }
        if tdrz {
            segs = WhisperTextNormalizers.parseTinyDiarizeTurns(segs)
        }
        let combined = segs.map(\.text).joined(separator: " ").trimmingCharacters(in: .whitespacesAndNewlines)
        return (combined, segs)
    }
}
