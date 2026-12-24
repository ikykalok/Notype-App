import Foundation
import os.log

private let wfLog = OSLog(subsystem: "so.notype", category: "WhisperFlow")

struct WhisperFlowReadyInfo: Equatable {
    let status: String
    let version: String
    let protocolVersion: Int
    let models: [String]
    let modelLoaded: Bool
}

/// Deterministic incremental state machine for WhisperFlow Wire Protocol v1.
/// Keeps committed segments and replaces only the active tail when `is_partial == true`.
final class WhisperFlowStreamState: @unchecked Sendable {
    private let lock = NSLock()
    private var committed: [String] = []
    private var pendingPartial = ""

    @discardableResult
    func applyServerMessage(_ rawJSON: String) -> String {
        guard let data = rawJSON.data(using: .utf8),
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let dataObj = obj["data"] as? [String: Any] else {
            return currentText()
        }
        let text = (dataObj["text"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let isPartial = (obj["is_partial"] as? Bool) ?? true

        lock.lock()
        defer { lock.unlock() }
        if isPartial {
            pendingPartial = text
        } else {
            if !text.isEmpty {
                committed.append(text)
            }
            pendingPartial = ""
        }
        return unlockedCurrentText()
    }

    func currentText() -> String {
        lock.lock()
        defer { lock.unlock() }
        return unlockedCurrentText()
    }

    func finalizedText() -> String {
        lock.lock()
        defer { lock.unlock() }
        return committed.filter { !$0.isEmpty }.joined(separator: " ")
    }

    private func unlockedCurrentText() -> String {
        var parts = committed.filter { !$0.isEmpty }
        if !pendingPartial.isEmpty {
            parts.append(pendingPartial)
        }
        return parts.joined(separator: " ").trimmingCharacters(in: .whitespacesAndNewlines)
    }
}

/// Native WhisperFlow Wire Protocol v1 client (`ws://host:8181/ws`, `GET /ready`,
/// `POST /transcribe_pcm_chunk`) conforming to `RealtimeTranscriptFinalizing`.
final class WhisperFlowStreamingService: NSObject, RealtimeTranscriptFinalizing, @unchecked Sendable {
    struct Configuration {
        let baseURL: String
        let apiKey: String
        let model: String
        let language: String
        let prompt: String
    }

    private let configuration: Configuration
    private let state = WhisperFlowStreamState()
    private var session: URLSession?
    private var socketTask: URLSessionWebSocketTask?
    private var receiveTask: Task<Void, Never>?
    private var stopContinuation: CheckedContinuation<String, Error>?
    private let lock = NSLock()
    private var isStopped = false
    private var terminalError: Error?

    var onPartialUpdate: ((String) -> Void)?

    init(configuration: Configuration) {
        self.configuration = configuration
        super.init()
    }

    static func httpBaseURL(from raw: String) -> URL? {
        var trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty { trimmed = "http://127.0.0.1:8181" }
        if trimmed.hasPrefix("ws://") {
            trimmed = "http://" + trimmed.dropFirst(5)
        } else if trimmed.hasPrefix("wss://") {
            trimmed = "https://" + trimmed.dropFirst(6)
        } else if !trimmed.hasPrefix("http://") && !trimmed.hasPrefix("https://") {
            trimmed = "http://" + trimmed
        }
        if trimmed.hasSuffix("/ws") {
            trimmed = String(trimmed.dropLast(3))
        }
        while trimmed.hasSuffix("/") {
            trimmed.removeLast()
        }
        return URL(string: trimmed)
    }

    static func webSocketURL(from raw: String) -> URL? {
        var trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty { trimmed = "ws://127.0.0.1:8181/ws" }
        if trimmed.hasPrefix("http://") {
            trimmed = "ws://" + trimmed.dropFirst(7)
        } else if trimmed.hasPrefix("https://") {
            trimmed = "wss://" + trimmed.dropFirst(8)
        } else if !trimmed.hasPrefix("ws://") && !trimmed.hasPrefix("wss://") {
            trimmed = "ws://" + trimmed
        }
        while trimmed.hasSuffix("/") { trimmed.removeLast() }
        if !trimmed.hasSuffix("/ws") {
            trimmed += "/ws"
        }
        return URL(string: trimmed)
    }

    static func probeReady(baseURL: String, apiKey: String = "") async throws -> WhisperFlowReadyInfo {
        guard let httpBase = httpBaseURL(from: baseURL) else {
            throw TranscriptionError.submissionFailed("Invalid provider URL")
        }
        var request = URLRequest(url: httpBase.appendingPathComponent("ready"))
        request.httpMethod = "GET"
        request.timeoutInterval = 8
        let cleanKey = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        if !cleanKey.isEmpty {
            request.setValue(cleanKey, forHTTPHeaderField: "x-api-key")
        }
        let (data, response) = try await LLMAPITransport.data(for: request)
        guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
            let code = (response as? HTTPURLResponse)?.statusCode ?? 0
            throw TranscriptionError.submissionFailed("WhisperFlow /ready returned HTTP \(code)")
        }
        guard let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw TranscriptionError.submissionFailed("Invalid WhisperFlow /ready response")
        }
        return WhisperFlowReadyInfo(
            status: obj["status"] as? String ?? "ok",
            version: obj["version"] as? String ?? "1",
            protocolVersion: obj["protocol_version"] as? Int ?? 1,
            models: obj["models"] as? [String] ?? [],
            modelLoaded: obj["model_loaded"] as? Bool ?? true
        )
    }

    static func transcribePCMChunk(
        wavFileURL: URL,
        baseURL: String,
        apiKey: String,
        model: String,
        language: String,
        timeoutSeconds: TimeInterval = 30
    ) async throws -> String {
        guard let httpBase = httpBaseURL(from: baseURL) else {
            throw TranscriptionError.submissionFailed("Invalid provider URL")
        }
        let rawBytes = try Data(contentsOf: wavFileURL)
        let pcmData = rawBytes.count > 44 && rawBytes.starts(with: Data("RIFF".utf8))
            ? rawBytes.subdata(in: 44..<rawBytes.count)
            : rawBytes
        var comps = URLComponents(url: httpBase.appendingPathComponent("transcribe_pcm_chunk"), resolvingAgainstBaseURL: false)
        var items: [URLQueryItem] = []
        if !model.isEmpty { items.append(URLQueryItem(name: "model", value: model)) }
        if !language.isEmpty { items.append(URLQueryItem(name: "language", value: language)) }
        if !items.isEmpty { comps?.queryItems = items }

        guard let url = comps?.url else { throw TranscriptionError.submissionFailed("Invalid provider URL") }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.timeoutInterval = timeoutSeconds
        req.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
        let cleanKey = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        if !cleanKey.isEmpty { req.setValue(cleanKey, forHTTPHeaderField: "x-api-key") }

        let (data, response) = try await LLMAPITransport.upload(for: req, from: pcmData)
        guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
            let code = (response as? HTTPURLResponse)?.statusCode ?? 0
            throw TranscriptionError.submissionFailed("WhisperFlow /transcribe_pcm_chunk HTTP \(code)")
        }
        if let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
            if let t = obj["text"] as? String { return t.trimmingCharacters(in: .whitespacesAndNewlines) }
            if let d = obj["data"] as? [String: Any], let t = d["text"] as? String {
                return t.trimmingCharacters(in: .whitespacesAndNewlines)
            }
        }
        return ""
    }

    func start() throws {
        guard let url = Self.webSocketURL(from: configuration.baseURL) else {
            throw TranscriptionError.submissionFailed("Invalid provider URL")
        }
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 10
        let urlSession = URLSession(configuration: cfg)
        self.session = urlSession

        var request = URLRequest(url: url)
        let cleanKey = configuration.apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        if !cleanKey.isEmpty {
            request.setValue(cleanKey, forHTTPHeaderField: "x-api-key")
        }
        let task = urlSession.webSocketTask(with: request)
        self.socketTask = task
        task.resume()

        var startPayload: [String: Any] = ["type": "start"]
        if !configuration.model.isEmpty { startPayload["model"] = configuration.model }
        if !configuration.language.isEmpty { startPayload["language"] = configuration.language }
        if !configuration.prompt.isEmpty { startPayload["prompt"] = configuration.prompt }
        if let jsonData = try? JSONSerialization.data(withJSONObject: startPayload),
           let jsonText = String(data: jsonData, encoding: .utf8) {
            task.send(.string(jsonText)) { err in
                if let err {
                    os_log(.error, log: wfLog, "WhisperFlow start frame error: %{public}@", err.localizedDescription)
                }
            }
        }

        receiveTask = Task { [weak self] in
            await self?.receiveLoop(task: task)
        }
    }

    /// Accepts 24 kHz or 16 kHz mono int16 PCM and resamples to 16 kHz mono before streaming.
    func appendPCM16(_ pcmData: Data, sampleRate: Int = 24_000) {
        guard let task = socketTask, !pcmData.isEmpty else { return }
        let outData: Data
        if sampleRate == VoiceActivityDetector.defaultSampleRate {
            outData = pcmData
        } else {
            let src = VoiceActivityDetector.int16Samples(from: pcmData)
            let resampled = VoiceActivityDetector.resamplePCM16(src, fromRate: sampleRate, toRate: VoiceActivityDetector.defaultSampleRate)
            outData = VoiceActivityDetector.pcm16Data(from: resampled)
        }
        task.send(.data(outData)) { _ in }
    }

    func flush() {
        socketTask?.send(.string(#"{"type":"flush"}"#)) { _ in }
    }

    func commitAndAwaitFinal() async throws -> String {
        let alreadyStopped: (stopped: Bool, text: String, err: Error?) = lock.withLock {
            (isStopped, state.currentText(), terminalError)
        }
        if alreadyStopped.stopped {
            if let err = alreadyStopped.err, alreadyStopped.text.isEmpty { throw err }
            return alreadyStopped.text
        }

        return try await withCheckedThrowingContinuation { cont in
            lock.withLock {
                stopContinuation = cont
            }

            socketTask?.send(.string(#"{"type":"stop"}"#)) { [weak self] err in
                if let err {
                    self?.completeStop(with: .failure(err))
                }
            }

            Task { [weak self] in
                try? await Task.sleep(nanoseconds: 6_000_000_000)
                guard let self else { return }
                let text = self.state.currentText()
                self.completeStop(with: .success(text))
            }
        }
    }

    func cancel() {
        completeStop(with: .success(state.currentText()))
        receiveTask?.cancel()
        receiveTask = nil
        socketTask?.cancel(with: .normalClosure, reason: nil)
        socketTask = nil
        session?.invalidateAndCancel()
        session = nil
    }

    private func receiveLoop(task: URLSessionWebSocketTask) async {
        while !Task.isCancelled {
            do {
                let message = try await task.receive()
                if case .string(let raw) = message {
                    let updated = state.applyServerMessage(raw)
                    onPartialUpdate?(updated)
                    let awaitingStop = lock.withLock { stopContinuation != nil }
                    if let data = raw.data(using: .utf8),
                       let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
                       (obj["is_partial"] as? Bool) == false,
                       awaitingStop {
                        completeStop(with: .success(updated))
                        return
                    }
                }
            } catch {
                lock.withLock {
                    terminalError = error
                }
                let text = state.currentText()
                if text.isEmpty {
                    completeStop(with: .failure(error))
                } else {
                    completeStop(with: .success(text))
                }
                return
            }
        }
    }

    private func completeStop(with result: Result<String, Error>) {
        lock.lock()
        isStopped = true
        let cont = stopContinuation
        stopContinuation = nil
        lock.unlock()
        cont?.resume(with: result)
    }
}
