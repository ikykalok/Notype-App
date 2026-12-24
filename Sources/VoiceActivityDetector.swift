import Foundation

struct SilenceAudioChunk: Equatable, Sendable {
    let startSeconds: Double
    let endSeconds: Double
    let pcm16Data: Data
}

/// Energy + zero-crossing Voice Activity Detection (VAD), silence trimming,
/// pause endpointing, PCM resampling, and 200ms-quiet-cut long-audio chunking
/// ported from whisper-flow-main and openwhispr-mobile.
enum VoiceActivityDetector {
    static let defaultSampleRate = 16_000
    static let defaultSilenceThreshold: Int32 = 400
    static let defaultLeadTrimFrames = 800
    static let defaultTailTrimFrames = 5_920
    static let defaultPauseMs = 600.0

    static func int16Samples(from pcmData: Data) -> [Int16] {
        let count = pcmData.count / 2
        guard count > 0 else { return [] }
        return pcmData.withUnsafeBytes { raw in
            let ptr = raw.bindMemory(to: Int16.self)
            return (0..<count).map { Int16(littleEndian: ptr[$0]) }
        }
    }

    static func pcm16Data(from samples: [Int16]) -> Data {
        var data = Data(capacity: samples.count * 2)
        for sample in samples {
            var le = sample.littleEndian
            withUnsafeBytes(of: &le) { data.append(contentsOf: $0) }
        }
        return data
    }

    static func rmsEnergy(of samples: [Int16], range: Range<Int>? = nil) -> Double {
        let sliceRange = range ?? (0..<samples.count)
        guard !sliceRange.isEmpty else { return 0.0 }
        var sumSq = 0.0
        for i in sliceRange {
            let v = Double(samples[i])
            sumSq += v * v
        }
        return sqrt(sumSq / Double(sliceRange.count))
    }

    static func zeroCrossingRate(of samples: [Int16], range: Range<Int>? = nil) -> Double {
        let sliceRange = range ?? (0..<samples.count)
        guard sliceRange.count > 1 else { return 0.0 }
        var crossings = 0
        var prev = samples[sliceRange.lowerBound] >= 0
        for i in (sliceRange.lowerBound + 1)..<sliceRange.upperBound {
            let cur = samples[i] >= 0
            if cur != prev {
                crossings += 1
                prev = cur
            }
        }
        return Double(crossings) / Double(sliceRange.count - 1)
    }

    static func isSilent(
        _ samples: [Int16],
        threshold: Int32 = defaultSilenceThreshold
    ) -> Bool {
        guard !samples.isEmpty else { return true }
        var peak: Int32 = 0
        var sumAbs: Int64 = 0
        for s in samples {
            let a = abs(Int32(s))
            if a > peak { peak = a }
            sumAbs += Int64(a)
        }
        let meanAbs = Double(sumAbs) / Double(samples.count)
        let zcr = zeroCrossingRate(of: samples)
        if Double(peak) < Double(threshold) * 1.1 && meanAbs < Double(threshold) * 0.35 {
            return true
        }
        // Pure ultra-high-frequency hiss with tiny amplitude is non-speech noise
        return zcr > 0.45 && meanAbs < Double(threshold) * 0.5
    }

    static func trimSilence(
        _ samples: [Int16],
        threshold: Int32 = defaultSilenceThreshold,
        leadKeepFrames: Int = defaultLeadTrimFrames,
        tailKeepFrames: Int = defaultTailTrimFrames
    ) -> [Int16] {
        guard !samples.isEmpty else { return [] }
        let thresh = Int32(threshold)
        guard let firstNonSilent = samples.firstIndex(where: { abs(Int32($0)) >= thresh }),
              let lastNonSilent = samples.lastIndex(where: { abs(Int32($0)) >= thresh }) else {
            return []
        }
        let start = max(0, firstNonSilent - leadKeepFrames)
        let end = min(samples.count, lastNonSilent + 1 + tailKeepFrames)
        guard start < end else { return [] }
        return Array(samples[start..<end])
    }

    static func resamplePCM16(
        _ samples: [Int16],
        fromRate: Int,
        toRate: Int = defaultSampleRate
    ) -> [Int16] {
        guard !samples.isEmpty, fromRate > 0, toRate > 0, fromRate != toRate else {
            return samples
        }
        let ratio = Double(fromRate) / Double(toRate)
        let outLen = max(1, Int(Double(samples.count) / ratio))
        var out = [Int16](repeating: 0, count: outLen)
        let n = samples.count
        for i in 0..<outLen {
            let pos = Double(i) * ratio
            let idx = Int(pos)
            if idx >= n - 1 {
                out[i] = samples[n - 1]
            } else {
                let frac = pos - Double(idx)
                let interp = Double(samples[idx]) * (1.0 - frac) + Double(samples[idx + 1]) * frac
                let clamped = max(Double(Int16.min), min(Double(Int16.max), interp.rounded()))
                out[i] = Int16(clamped)
            }
        }
        return out
    }

    static func wavFromPCM16(_ samples: [Int16], sampleRate: Int = defaultSampleRate) -> Data {
        let pcm = pcm16Data(from: samples)
        let dataSize = UInt32(pcm.count)
        let riffSize = UInt32(36) + dataSize
        let rate = UInt32(sampleRate)
        let byteRate = UInt32(sampleRate * 2)

        var header = Data(capacity: 44 + pcm.count)
        header.append(contentsOf: "RIFF".utf8)
        appendLE(&header, riffSize)
        header.append(contentsOf: "WAVE".utf8)
        header.append(contentsOf: "fmt ".utf8)
        appendLE(&header, UInt32(16))
        appendLE(&header, UInt16(1))
        appendLE(&header, UInt16(1))
        appendLE(&header, rate)
        appendLE(&header, byteRate)
        appendLE(&header, UInt16(2))
        appendLE(&header, UInt16(16))
        header.append(contentsOf: "data".utf8)
        appendLE(&header, dataSize)
        header.append(pcm)
        return header
    }

    private static func appendLE<T: FixedWidthInteger>(_ data: inout Data, _ value: T) {
        var le = value.littleEndian
        withUnsafeBytes(of: &le) { data.append(contentsOf: $0) }
    }

    static func silenceChunk(
        _ samples: [Int16],
        maxSeconds: Double = 30.0,
        maxBytes: Int = 22 * 1024 * 1024,
        sampleRate: Int = defaultSampleRate,
        snapSeconds: Double = 10.0,
        quietFrameMs: Int = 200
    ) -> [SilenceAudioChunk] {
        guard !samples.isEmpty else { return [] }
        let maxFramesByTime = max(1, Int(maxSeconds * Double(sampleRate)))
        let maxFramesByBytes = max(1, (maxBytes - 44) / 2)
        let maxFrames = min(maxFramesByTime, maxFramesByBytes)
        let holdFrames = min(Int(snapSeconds * Double(sampleRate)), maxFrames / 2)
        let quietFrames = max(1, (sampleRate * quietFrameMs) / 1000)

        var chunks: [SilenceAudioChunk] = []
        var pos = 0
        let total = samples.count

        while pos < total {
            let remaining = total - pos
            let cut: Int
            if remaining <= maxFrames {
                cut = total
            } else {
                let searchStart = pos + holdFrames
                let searchEnd = pos + maxFrames
                let frameCount = max(1, (searchEnd - searchStart) / quietFrames)
                var bestFrame = 0
                var bestEnergy = Double.greatestFiniteMagnitude
                for f in 0..<frameCount {
                    let fStart = searchStart + f * quietFrames
                    let fEnd = min(total, fStart + quietFrames)
                    var energy = 0.0
                    for i in fStart..<fEnd {
                        let v = Double(samples[i])
                        energy += v * v
                    }
                    if energy < bestEnergy {
                        bestEnergy = energy
                        bestFrame = f
                    }
                }
                cut = min(pos + maxFrames, max(pos + 1, searchStart + bestFrame * quietFrames + quietFrames / 2))
            }
            let slice = Array(samples[pos..<cut])
            chunks.append(
                SilenceAudioChunk(
                    startSeconds: Double(pos) / Double(sampleRate),
                    endSeconds: Double(cut) / Double(sampleRate),
                    pcm16Data: pcm16Data(from: slice)
                )
            )
            pos = cut
        }
        return chunks
    }

    final class PauseEndpointDetector {
        private let sampleRate: Int
        private let pauseMs: Double
        private let threshold: Int32
        private(set) var hasSpeech = false
        private(set) var silentMs = 0.0

        init(
            sampleRate: Int = VoiceActivityDetector.defaultSampleRate,
            pauseMs: Double = VoiceActivityDetector.defaultPauseMs,
            threshold: Int32 = VoiceActivityDetector.defaultSilenceThreshold
        ) {
            self.sampleRate = max(1, sampleRate)
            self.pauseMs = pauseMs
            self.threshold = threshold
        }

        func feed(_ samples: [Int16]) -> Bool {
            guard !samples.isEmpty else { return false }
            let chunkMs = (Double(samples.count) / Double(sampleRate)) * 1000.0
            if VoiceActivityDetector.isSilent(samples, threshold: threshold) {
                if hasSpeech { silentMs += chunkMs }
            } else {
                hasSpeech = true
                silentMs = 0.0
            }
            return hasSpeech && silentMs >= pauseMs
        }

        func reset() {
            hasSpeech = false
            silentMs = 0.0
        }
    }
}
