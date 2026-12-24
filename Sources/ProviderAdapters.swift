import Foundation

enum NotypeSTTProtocol: String, Codable, CaseIterable, Identifiable {
    case openAICompatible = "openai_compatible"
    case offlineWhisperCPP = "offline_whisper_cpp"
    case whisperServer = "whisper_server"
    case whisperFlowWS = "whisperflow_ws"
    case sarvamAI = "sarvam_ai"
    case deepgram = "deepgram"
    case elevenLabs = "elevenlabs"
    case customASR = "custom_asr"

    var id: String { rawValue }
    var label: String {
        switch self {
        case .openAICompatible: return "OpenAI-Compatible"
        case .offlineWhisperCPP: return "Offline whisper.cpp (Zero API)"
        case .whisperServer: return "whisper.cpp Server"
        case .whisperFlowWS: return "WhisperFlow Streaming (WS)"
        case .sarvamAI: return "Sarvam AI (Saaras)"
        case .deepgram: return "Deepgram"
        case .elevenLabs: return "ElevenLabs Scribe"
        case .customASR: return "Custom ASR Adapter"
        }
    }
}

enum NotypeLLMProtocol: String, Codable, CaseIterable, Identifiable {
    case openAICompatible = "openai_compatible"
    case anthropic = "anthropic"
    case gemini = "gemini"

    var id: String { rawValue }
    var label: String {
        switch self {
        case .openAICompatible: return "OpenAI-Compatible"
        case .anthropic: return "Anthropic Claude"
        case .gemini: return "Google Gemini"
        }
    }
}

struct CustomAsrConfig: Codable, Equatable {
    var authHeader: String = "Authorization"
    var authPrefix: String = "Bearer "
    var audioField: String = "file"
    var responsePath: String = "text"
}

struct LocalModelCatalogEntry: Identifiable, Equatable {
    let id: String
    let engine: String
    let label: String
}

enum LocalModelCatalog {
    static let entries: [LocalModelCatalogEntry] = [
        LocalModelCatalogEntry(id: "tiny.en.pt", engine: "WhisperFlow", label: "WhisperFlow Tiny English (72 MB)"),
        LocalModelCatalogEntry(id: "base.en.pt", engine: "WhisperFlow", label: "WhisperFlow Base English (138 MB)"),
        LocalModelCatalogEntry(id: "ggml-base.en-q5_1.bin", engine: "whisper.cpp", label: "whisper.cpp Base English Q5 (56 MB)"),
        LocalModelCatalogEntry(id: "ggml-small.en-q5_1.bin", engine: "whisper.cpp", label: "whisper.cpp Small English Q5 (181 MB)"),
        LocalModelCatalogEntry(id: "parakeet-tdt-0.6b-v3", engine: "sherpa-onnx", label: "NVIDIA Parakeet TDT 0.6B v3"),
        LocalModelCatalogEntry(id: "llama3.2", engine: "Ollama", label: "Ollama Llama 3.2 (Local LLM)")
    ]
}

enum ProviderAdapters {
    private static let sarvamRestLanguages: Set<String> = [
        "as", "bn", "brx", "doi", "en", "gu", "hi", "kn", "kok", "ks", "mai",
        "ml", "mni", "mr", "ne", "od", "pa", "sa", "sat", "sd", "ta", "te", "ur"
    ]
    private static let sarvamModes: Set<String> = ["codemix", "transcribe", "verbatim", "translate", "translit"]

    static let translationModeSystemPrompt = """
    You are a live speech translator for dictation.
    Clean hesitations, filler words, and self-corrections from the spoken transcript, then output natural, accurate prose in the target language.
    Return ONLY the final translated text without quotes, labels, or explanations.
    """

    static let directAssistantSystemPrompt = """
    You are Notype's direct voice assistant.
    Answer the user's spoken request or command concisely and helpfully.
    If SELECTED_TEXT is provided, transform or answer about that selected text directly.
    If CONTEXT is provided, use it only as helpful context about what is on screen.
    Return only the response text ready to read, copy, or insert.
    """

    static let noteAIActions: [(label: String, instruction: String)] = [
        ("Summarize", "Summarize this note concisely with key takeaways."),
        ("Action Items", "Extract concrete action items from this note as bullet points."),
        ("Formalize", "Rewrite this note in a clear, polished, professional tone while keeping all facts."),
        ("Fix Grammar", "Fix grammar, spelling, and punctuation while preserving the author's voice."),
        ("Bullets", "Organize this note into clean bullet points.")
    ]

    static let meetingAIActions: [(label: String, instruction: String)] = [
        ("Summary", "Write a concise executive summary of this meeting transcript with key themes."),
        ("Action Items", "Extract all action items with owners and due dates (only from what was spoken) as a bullet list."),
        ("Key Decisions", "List the concrete decisions made in this meeting."),
        ("Follow-up Email", "Draft a brief, ready-to-send follow-up email summarizing the meeting and next steps.")
    ]

    static func sarvamLanguageCode(_ language: String) -> String? {
        let base = language.trimmingCharacters(in: .whitespacesAndNewlines)
            .lowercased()
            .split(separator: "-")
            .first
            .map(String.init) ?? ""
        let mapped = (base == "or") ? "od" : base
        return sarvamRestLanguages.contains(mapped) ? "\(mapped)-IN" : nil
    }

    static func resolveSarvamMode(_ mode: String) -> String {
        sarvamModes.contains(mode) ? mode : "codemix"
    }

    static func extractJSONDotPath(_ data: Data, dotPath: String) -> String {
        guard let root = try? JSONSerialization.jsonObject(with: data) else { return "" }
        let segments = (dotPath.isEmpty ? "text" : dotPath).split(separator: ".").map(String.init)
        var current: Any = root
        for segment in segments {
            if let dict = current as? [String: Any], let next = dict[segment] {
                current = next
            } else if let arr = current as? [Any], let idx = Int(segment), idx >= 0, idx < arr.count {
                current = arr[idx]
            } else {
                return ""
            }
        }
        return (current as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
    }

    static func transcribeSarvam(
        fileURL: URL,
        baseURL: String,
        apiKey: String,
        model: String,
        language: String,
        sarvamMode: String,
        timeoutSeconds: TimeInterval = 30
    ) async throws -> String {
        let cleanKey = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanKey.isEmpty else {
            throw TranscriptionError.submissionFailed("Sarvam AI requires an API subscription key.")
        }
        let cleanModel = model.isEmpty ? "saaras:v4" : model
        let rawBytes = try Data(contentsOf: fileURL)
        let pcmData = rawBytes.count > 44 && rawBytes.starts(with: Data("RIFF".utf8))
            ? rawBytes.subdata(in: 44..<rawBytes.count)
            : rawBytes
        let samples = VoiceActivityDetector.int16Samples(from: pcmData)
        let chunks = VoiceActivityDetector.silenceChunk(samples, maxSeconds: 30.0)
        guard !chunks.isEmpty else { return "" }

        var base = baseURL.trimmingCharacters(in: .whitespacesAndNewlines)
        if base.isEmpty { base = "https://api.sarvam.ai" }
        while base.hasSuffix("/") { base.removeLast() }
        guard let endpoint = URL(string: "\(base)/speech-to-text") else {
            throw TranscriptionError.submissionFailed("Invalid provider URL")
        }

        var parts: [String] = []
        for (idx, chunk) in chunks.enumerated() {
            let wav = VoiceActivityDetector.wavFromPCM16(VoiceActivityDetector.int16Samples(from: chunk.pcm16Data))
            let boundary = UUID().uuidString
            var body = Data()
            func appendField(_ name: String, _ value: String) {
                body.append(contentsOf: "--\(boundary)\r\nContent-Disposition: form-data; name=\"\(name)\"\r\n\r\n\(value)\r\n".utf8)
            }
            body.append(contentsOf: "--\(boundary)\r\nContent-Disposition: form-data; name=\"file\"; filename=\"chunk_\(idx).wav\"\r\nContent-Type: audio/wav\r\n\r\n".utf8)
            body.append(wav)
            body.append(contentsOf: "\r\n".utf8)
            appendField("model", cleanModel)
            appendField("mode", resolveSarvamMode(sarvamMode))
            appendField("language_code", sarvamLanguageCode(language) ?? "unknown")
            body.append(contentsOf: "--\(boundary)--\r\n".utf8)

            var req = URLRequest(url: endpoint)
            req.httpMethod = "POST"
            req.timeoutInterval = timeoutSeconds
            req.setValue(cleanKey, forHTTPHeaderField: "api-subscription-key")
            req.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")

            let (data, response) = try await LLMAPITransport.upload(for: req, from: body)
            guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
                let code = (response as? HTTPURLResponse)?.statusCode ?? 0
                throw TranscriptionError.submissionFailed("Sarvam HTTP \(code)")
            }
            let text = extractJSONDotPath(data, dotPath: "transcript")
            if !text.isEmpty { parts.append(text) }
        }
        return parts.joined(separator: " ")
    }

    static func transcribeDeepgram(
        fileURL: URL,
        baseURL: String,
        apiKey: String,
        model: String,
        language: String,
        timeoutSeconds: TimeInterval = 30
    ) async throws -> String {
        let cleanKey = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanKey.isEmpty else {
            throw TranscriptionError.submissionFailed("Deepgram requires an API key.")
        }
        var base = baseURL.trimmingCharacters(in: .whitespacesAndNewlines)
        if base.isEmpty { base = "https://api.deepgram.com/v1" }
        while base.hasSuffix("/") { base.removeLast() }
        var comps = URLComponents(string: "\(base)/listen")
        var q = [
            URLQueryItem(name: "model", value: model.isEmpty ? "nova-3" : model),
            URLQueryItem(name: "smart_format", value: "true")
        ]
        if !language.isEmpty { q.append(URLQueryItem(name: "language", value: language)) }
        comps?.queryItems = q
        guard let url = comps?.url else { throw TranscriptionError.submissionFailed("Invalid provider URL") }

        let wavData = try Data(contentsOf: fileURL)
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.timeoutInterval = timeoutSeconds
        req.setValue("Token \(cleanKey)", forHTTPHeaderField: "Authorization")
        req.setValue("audio/wav", forHTTPHeaderField: "Content-Type")

        let (data, response) = try await LLMAPITransport.upload(for: req, from: wavData)
        guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
            let code = (response as? HTTPURLResponse)?.statusCode ?? 0
            throw TranscriptionError.submissionFailed("Deepgram HTTP \(code)")
        }
        return extractJSONDotPath(data, dotPath: "results.channels.0.alternatives.0.transcript")
    }

    static func transcribeElevenLabs(
        fileURL: URL,
        baseURL: String,
        apiKey: String,
        model: String,
        language: String,
        timeoutSeconds: TimeInterval = 30
    ) async throws -> String {
        let cleanKey = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanKey.isEmpty else {
            throw TranscriptionError.submissionFailed("ElevenLabs requires an API key.")
        }
        var base = baseURL.trimmingCharacters(in: .whitespacesAndNewlines)
        if base.isEmpty { base = "https://api.elevenlabs.io/v1" }
        while base.hasSuffix("/") { base.removeLast() }
        guard let url = URL(string: "\(base)/speech-to-text") else {
            throw TranscriptionError.submissionFailed("Invalid provider URL")
        }
        let wavData = try Data(contentsOf: fileURL)
        let boundary = UUID().uuidString
        var body = Data()
        body.append(contentsOf: "--\(boundary)\r\nContent-Disposition: form-data; name=\"file\"; filename=\"audio.wav\"\r\nContent-Type: audio/wav\r\n\r\n".utf8)
        body.append(wavData)
        body.append(contentsOf: "\r\n--\(boundary)\r\nContent-Disposition: form-data; name=\"model_id\"\r\n\r\n\(model.isEmpty ? "scribe_v3" : model)\r\n".utf8)
        if !language.isEmpty {
            body.append(contentsOf: "--\(boundary)\r\nContent-Disposition: form-data; name=\"language_code\"\r\n\r\n\(language)\r\n".utf8)
        }
        body.append(contentsOf: "--\(boundary)--\r\n".utf8)

        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.timeoutInterval = timeoutSeconds
        req.setValue(cleanKey, forHTTPHeaderField: "xi-api-key")
        req.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")
        let (data, response) = try await LLMAPITransport.upload(for: req, from: body)
        guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
            let code = (response as? HTTPURLResponse)?.statusCode ?? 0
            throw TranscriptionError.submissionFailed("ElevenLabs HTTP \(code)")
        }
        return extractJSONDotPath(data, dotPath: "text")
    }

    static func transcribeCustomASR(
        fileURL: URL,
        baseURL: String,
        apiKey: String,
        model: String,
        language: String,
        config: CustomAsrConfig,
        timeoutSeconds: TimeInterval = 30
    ) async throws -> String {
        guard let url = URL(string: baseURL.trimmingCharacters(in: .whitespacesAndNewlines)) else {
            throw TranscriptionError.submissionFailed("Invalid provider URL")
        }
        let wavData = try Data(contentsOf: fileURL)
        let boundary = UUID().uuidString
        let audioField = config.audioField.isEmpty ? "file" : config.audioField
        var body = Data()
        body.append(contentsOf: "--\(boundary)\r\nContent-Disposition: form-data; name=\"\(audioField)\"; filename=\"audio.wav\"\r\nContent-Type: audio/wav\r\n\r\n".utf8)
        body.append(wavData)
        body.append(contentsOf: "\r\n".utf8)
        if !model.isEmpty {
            body.append(contentsOf: "--\(boundary)\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\n\(model)\r\n".utf8)
        }
        if !language.isEmpty {
            body.append(contentsOf: "--\(boundary)\r\nContent-Disposition: form-data; name=\"language\"\r\n\r\n\(language)\r\n".utf8)
        }
        body.append(contentsOf: "--\(boundary)--\r\n".utf8)

        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.timeoutInterval = timeoutSeconds
        let cleanKey = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        if !cleanKey.isEmpty {
            let header = config.authHeader.isEmpty ? "Authorization" : config.authHeader
            req.setValue("\(config.authPrefix)\(cleanKey)", forHTTPHeaderField: header)
        }
        req.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")
        let (data, response) = try await LLMAPITransport.upload(for: req, from: body)
        guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
            let code = (response as? HTTPURLResponse)?.statusCode ?? 0
            throw TranscriptionError.submissionFailed("Custom ASR HTTP \(code)")
        }
        return extractJSONDotPath(data, dotPath: config.responsePath)
    }

    static func completeAnthropic(
        baseURL: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        userMessage: String,
        timeoutSeconds: TimeInterval = 30
    ) async throws -> String {
        let cleanKey = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanKey.isEmpty else {
            throw TranscriptionError.submissionFailed("Anthropic API key is missing.")
        }
        var base = baseURL.trimmingCharacters(in: .whitespacesAndNewlines)
        if base.isEmpty { base = "https://api.anthropic.com/v1" }
        while base.hasSuffix("/") { base.removeLast() }
        if !base.hasSuffix("/v1") { base += "/v1" }
        guard let url = URL(string: "\(base)/messages") else { throw TranscriptionError.submissionFailed("Invalid provider URL") }

        var payload: [String: Any] = [
            "model": model.isEmpty ? "claude-sonnet-4-6" : model,
            "max_tokens": 1024,
            "messages": [["role": "user", "content": userMessage]]
        ]
        if !systemPrompt.isEmpty {
            payload["system"] = systemPrompt
        }

        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.timeoutInterval = timeoutSeconds
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue(cleanKey, forHTTPHeaderField: "x-api-key")
        req.setValue("2023-06-01", forHTTPHeaderField: "anthropic-version")
        req.httpBody = try JSONSerialization.data(withJSONObject: payload)

        let (data, response) = try await LLMAPITransport.data(for: req)
        guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
            let code = (response as? HTTPURLResponse)?.statusCode ?? 0
            throw TranscriptionError.submissionFailed("Anthropic HTTP \(code)")
        }
        if let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
           let blocks = obj["content"] as? [[String: Any]] {
            let text = blocks.compactMap { ($0["type"] as? String) == "text" ? ($0["text"] as? String) : nil }.joined()
            return ModelConfiguration.stripThinkTags(text).trimmingCharacters(in: .whitespacesAndNewlines)
        }
        return ""
    }

    static func completeGemini(
        baseURL: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        userMessage: String,
        timeoutSeconds: TimeInterval = 30
    ) async throws -> String {
        let cleanKey = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanKey.isEmpty else {
            throw TranscriptionError.submissionFailed("Gemini API key is missing.")
        }
        var base = baseURL.trimmingCharacters(in: .whitespacesAndNewlines)
        if base.isEmpty { base = "https://generativelanguage.googleapis.com/v1beta" }
        while base.hasSuffix("/") { base.removeLast() }
        let modelId = (model.isEmpty ? "gemini-2.5-flash" : model)
            .replacingOccurrences(of: "models/", with: "")
        guard let url = URL(string: "\(base)/models/\(modelId):generateContent") else {
            throw TranscriptionError.submissionFailed("Invalid provider URL")
        }

        var payload: [String: Any] = [
            "contents": [["role": "user", "parts": [["text": userMessage]]]]
        ]
        if !systemPrompt.isEmpty {
            payload["systemInstruction"] = ["parts": [["text": systemPrompt]]]
        }

        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.timeoutInterval = timeoutSeconds
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue(cleanKey, forHTTPHeaderField: "x-goog-api-key")
        req.httpBody = try JSONSerialization.data(withJSONObject: payload)

        let (data, response) = try await LLMAPITransport.data(for: req)
        guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
            let code = (response as? HTTPURLResponse)?.statusCode ?? 0
            throw TranscriptionError.submissionFailed("Gemini HTTP \(code)")
        }
        let raw = extractJSONDotPath(data, dotPath: "candidates.0.content.parts.0.text")
        return ModelConfiguration.stripThinkTags(raw).trimmingCharacters(in: .whitespacesAndNewlines)
    }
}
