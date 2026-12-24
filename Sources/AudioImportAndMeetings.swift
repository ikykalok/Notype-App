import AVFoundation
import Foundation

struct ImportedTranscriptSegment: Codable, Equatable {
    let startSeconds: Double
    let endSeconds: Double
    let text: String
}

enum TranscriptExporter {
    static func exportSRT(_ segments: [ImportedTranscriptSegment]) -> String {
        segments.enumerated().map { idx, seg in
            "\(idx + 1)\n\(formatSRTTime(seg.startSeconds)) --> \(formatSRTTime(seg.endSeconds))\n\(seg.text)\n"
        }.joined(separator: "\n")
    }

    static func exportMarkdown(title: String, segments: [ImportedTranscriptSegment]) -> String {
        let body = segments.map { "- **[\(formatMMSS($0.startSeconds))]** \($0.text)" }.joined(separator: "\n")
        return "# \(title)\n\n\(body)\n"
    }

    static func exportPlainText(_ segments: [ImportedTranscriptSegment]) -> String {
        segments.map(\.text).joined(separator: "\n\n")
    }

    private static func formatSRTTime(_ seconds: Double) -> String {
        let totalMs = max(0, Int((seconds * 1000.0).rounded()))
        let h = totalMs / 3_600_000
        let m = (totalMs % 3_600_000) / 60_000
        let s = (totalMs % 60_000) / 1000
        let ms = totalMs % 1000
        return String(format: "%02d:%02d:%02d,%03d", h, m, s, ms)
    }

    private static func formatMMSS(_ seconds: Double) -> String {
        let total = max(0, Int(seconds.rounded()))
        return String(format: "%02d:%02d", total / 60, total % 60)
    }
}

/// Decodes macOS audio & video files (.mp3, .wav, .m4a, .ogg, .flac, .mp4, .mov)
/// to 16 kHz mono int16 PCM and splits long tracks at 200ms quiet boundaries.
enum AudioFileImporter {
    static func decodeAudioFileToPCM16kMono(url: URL) async throws -> [Int16] {
        let asset = AVURLAsset(url: url)
        let tracks = try await asset.loadTracks(withMediaType: .audio)
        guard let audioTrack = tracks.first else {
            throw NSError(domain: "NotypeAudioImport", code: 1, userInfo: [NSLocalizedDescriptionKey: "No audio track found in file."])
        }

        let reader = try AVAssetReader(asset: asset)
        let outputSettings: [String: Any] = [
            AVFormatIDKey: kAudioFormatLinearPCM,
            AVSampleRateKey: VoiceActivityDetector.defaultSampleRate,
            AVNumberOfChannelsKey: 1,
            AVLinearPCMBitDepthKey: 16,
            AVLinearPCMIsFloatKey: false,
            AVLinearPCMIsBigEndianKey: false,
            AVLinearPCMIsNonInterleaved: false
        ]
        let output = AVAssetReaderTrackOutput(track: audioTrack, outputSettings: outputSettings)
        output.alwaysCopiesSampleData = false
        guard reader.canAdd(output) else {
            throw NSError(domain: "NotypeAudioImport", code: 2, userInfo: [NSLocalizedDescriptionKey: "Unsupported audio stream format."])
        }
        reader.add(output)
        guard reader.startReading() else {
            throw reader.error ?? NSError(domain: "NotypeAudioImport", code: 3, userInfo: [NSLocalizedDescriptionKey: "Failed to decode audio file."])
        }

        var pcmData = Data()
        while let sampleBuffer = output.copyNextSampleBuffer() {
            if let blockBuffer = CMSampleBufferGetDataBuffer(sampleBuffer) {
                var length = 0
                var dataPtr: UnsafeMutablePointer<Int8>?
                if CMBlockBufferGetDataPointer(blockBuffer, atOffset: 0, lengthAtOffsetOut: nil, totalLengthOut: &length, dataPointerOut: &dataPtr) == kCMBlockBufferNoErr,
                   let dataPtr, length > 0 {
                    pcmData.append(Data(bytes: dataPtr, count: length))
                }
            }
        }
        return VoiceActivityDetector.int16Samples(from: pcmData)
    }
}

struct MeetingSegment: Codable, Identifiable, Equatable {
    var id: UUID = UUID()
    var startSeconds: Double
    var endSeconds: Double
    var speaker: String
    var text: String
}

struct MeetingSession: Codable, Identifiable, Equatable {
    var id: UUID = UUID()
    var title: String
    var folder: String = ""
    var pinned: Bool = false
    var segments: [MeetingSegment] = []
    var aiSummary: String = ""
    var createdAt: Date = Date()
    var updatedAt: Date = Date()
}

/// Crash-safe local Meeting Session store persisted atomically to Application Support.
final class MeetingSessionStore: ObservableObject {
    static let shared = MeetingSessionStore()

    @Published var sessions: [MeetingSession] = []
    private let fileURL: URL

    init(fileURL: URL? = nil) {
        if let fileURL {
            self.fileURL = fileURL
        } else {
            let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
                ?? FileManager.default.temporaryDirectory
            let dir = appSupport.appendingPathComponent("Notype", isDirectory: true)
            try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            self.fileURL = dir.appendingPathComponent("meetings.json")
        }
        load()
    }

    func load() {
        guard let data = try? Data(contentsOf: fileURL),
              let decoded = try? JSONDecoder().decode([MeetingSession].self, from: data) else {
            sessions = []
            return
        }
        sessions = decoded.sorted { lhs, rhs in
            if lhs.pinned != rhs.pinned { return lhs.pinned && !rhs.pinned }
            return lhs.updatedAt > rhs.updatedAt
        }
    }

    func saveNow() {
        if let data = try? JSONEncoder().encode(sessions) {
            try? data.write(to: fileURL, options: .atomic)
        }
    }

    @discardableResult
    func createSession(title: String = "Meeting Notes", folder: String = "Meetings") -> MeetingSession {
        let session = MeetingSession(title: title, folder: folder)
        sessions.insert(session, at: 0)
        saveNow()
        return session
    }

    func appendSegment(sessionID: UUID, segment: MeetingSegment) {
        guard let idx = sessions.firstIndex(where: { $0.id == sessionID }) else { return }
        sessions[idx].segments.append(segment)
        sessions[idx].updatedAt = Date()
        saveNow()
    }

    func renameSpeaker(sessionID: UUID, from oldName: String, to newName: String) {
        let clean = newName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty, let idx = sessions.firstIndex(where: { $0.id == sessionID }) else { return }
        for sIdx in sessions[idx].segments.indices where sessions[idx].segments[sIdx].speaker == oldName {
            sessions[idx].segments[sIdx].speaker = clean
        }
        sessions[idx].updatedAt = Date()
        saveNow()
    }

    func setSummary(sessionID: UUID, summary: String) {
        guard let idx = sessions.firstIndex(where: { $0.id == sessionID }) else { return }
        sessions[idx].aiSummary = summary
        sessions[idx].updatedAt = Date()
        saveNow()
    }

    func search(query: String) -> [MeetingSession] {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard !q.isEmpty else { return sessions }
        return sessions.filter { session in
            session.title.lowercased().contains(q)
                || session.aiSummary.lowercased().contains(q)
                || session.segments.contains { $0.text.lowercased().contains(q) }
        }
    }

    func delete(sessionID: UUID) {
        sessions.removeAll { $0.id == sessionID }
        saveNow()
    }
}
