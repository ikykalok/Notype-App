import AVFoundation
import Foundation

/// Plays typewriter sounds. Every sound is synthesized so the app works out of the box.
/// To use recorded sounds instead, drop WAV/AIFF/M4A files named after `TypewriterSound`
/// cases (key.wav, space.wav, backspace.wav, return.wav, bell.wav) into
/// Resources/TypewriterSounds; they replace the synthesized ones.
enum TypewriterSound: String, CaseIterable {
    case key, space, backspace, `return`, bell
    /// The platen knob turning as the sheet feeds in or settles.
    case feed
    /// A thick page turning, for moving between Home and Studio.
    case page
}

final class TypewriterSoundPlayer {
    static let shared = TypewriterSoundPlayer()

    /// Read from settings each time, so nothing has to start the audio engine early.
    var isEnabled: Bool {
        get { UserDefaults.standard.object(forKey: "typewriter_sound_enabled") as? Bool ?? true }
        set { UserDefaults.standard.set(newValue, forKey: "typewriter_sound_enabled") }
    }

    private let engine = AVAudioEngine()
    private let format = AVAudioFormat(standardFormatWithSampleRate: 44_100, channels: 1)!
    private var players: [AVAudioPlayerNode] = []
    private var nextPlayer = 0
    /// A few takes per sound so fast typing doesn't sound like a loop.
    private var buffers: [TypewriterSound: [AVAudioPCMBuffer]] = [:]
    private var started = false

    private init() {
        for _ in 0..<8 {
            let player = AVAudioPlayerNode()
            engine.attach(player)
            engine.connect(player, to: engine.mainMixerNode, format: format)
            players.append(player)
        }
        for sound in TypewriterSound.allCases {
            if let recorded = Self.loadRecorded(sound, format: format) {
                buffers[sound] = [recorded]
            } else {
                buffers[sound] = (0..<4).map { take in Self.synthesize(sound, take: take, format: format) }
            }
        }
    }

    func play(_ sound: TypewriterSound) {
        guard isEnabled, let takes = buffers[sound], let buffer = takes.randomElement() else { return }
        if !started {
            do {
                try engine.start()
                started = true
            } catch {
                return
            }
        }
        let player = players[nextPlayer]
        nextPlayer = (nextPlayer + 1) % players.count
        player.stop()
        player.volume = sound == .bell ? 0.22 : sound == .feed ? 0.32 : sound == .page ? 0.5 : Float.random(in: 0.2...0.25)
        player.scheduleBuffer(buffer, at: nil, options: [], completionHandler: nil)
        player.play()
    }

    // MARK: - Recorded sounds

    private static func loadRecorded(_ sound: TypewriterSound, format: AVAudioFormat) -> AVAudioPCMBuffer? {
        guard let folder = Bundle.main.resourceURL?.appendingPathComponent("TypewriterSounds") else { return nil }
        for ext in ["wav", "aiff", "aif", "m4a", "caf", "mp3"] {
            let url = folder.appendingPathComponent("\(sound.rawValue).\(ext)")
            guard FileManager.default.fileExists(atPath: url.path),
                  let file = try? AVAudioFile(forReading: url) else { continue }
            return convert(file, to: format)
        }
        return nil
    }

    private static func convert(_ file: AVAudioFile, to format: AVAudioFormat) -> AVAudioPCMBuffer? {
        let frames = AVAudioFrameCount(file.length)
        guard let source = AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: frames),
              (try? file.read(into: source)) != nil else { return nil }
        if file.processingFormat == format { return source }
        guard let converter = AVAudioConverter(from: file.processingFormat, to: format) else { return nil }
        let ratio = format.sampleRate / file.processingFormat.sampleRate
        let capacity = AVAudioFrameCount(Double(frames) * ratio) + 1024
        guard let output = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: capacity) else { return nil }
        var consumed = false
        let status = converter.convert(to: output, error: nil) { _, outStatus in
            if consumed {
                outStatus.pointee = .endOfStream
                return nil
            }
            consumed = true
            outStatus.pointee = .haveData
            return source
        }
        return status == .error ? nil : output
    }

    // MARK: - Synthesis

    /// Builds a mechanical sound from a few parts: a sharp click of filtered noise (the typebar
    /// hitting the platen), a short low thud (the body of the machine) and, for some sounds,
    /// a metallic ring or a ratchet.
    private static func synthesize(_ sound: TypewriterSound, take: Int, format: AVAudioFormat) -> AVAudioPCMBuffer {
        let rate = format.sampleRate
        let length: Double
        switch sound {
        case .key, .backspace: length = 0.09
        case .space: length = 0.12
        case .return: length = 0.55
        case .bell: length = 1.1
        case .feed: length = 0.42
        case .page: length = 0.5
        }
        let frameCount = AVAudioFrameCount(length * rate)
        let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: frameCount)!
        buffer.frameLength = frameCount
        let samples = buffer.floatChannelData![0]

        var generator = SeededGenerator(seed: UInt64(take * 977 + sound.rawValue.count * 131 + 7))
        func noise() -> Double { Double.random(in: -1...1, using: &generator) }

        let pitchShift = 1 + Double(take) * 0.035
        var lowPassed = 0.0
        var highPassed = 0.0
        var previousNoise = 0.0

        for frame in 0..<Int(frameCount) {
            let t = Double(frame) / rate
            var value = 0.0

            func click(at start: Double, brightness: Double, decay: Double, gain: Double) -> Double {
                guard t >= start else { return 0 }
                let local = t - start
                let raw = noise()
                // One-pole high-pass keeps the click crisp instead of hissy.
                highPassed = brightness * (highPassed + raw - previousNoise)
                previousNoise = raw
                return highPassed * exp(-local / decay) * gain
            }

            func thud(at start: Double, frequency: Double, decay: Double, gain: Double) -> Double {
                guard t >= start else { return 0 }
                let local = t - start
                return sin(2 * .pi * frequency * pitchShift * local) * exp(-local / decay) * gain
            }

            switch sound {
            case .key:
                // A muted, rounded tap: a soft click over a little warm body.
                value += click(at: 0, brightness: 0.55, decay: 0.004, gain: 0.32)
                value += thud(at: 0, frequency: 240, decay: 0.012, gain: 0.16)
            case .backspace:
                value += click(at: 0, brightness: 0.55, decay: 0.004, gain: 0.28)
                value += thud(at: 0, frequency: 200, decay: 0.012, gain: 0.14)
            case .space:
                value += click(at: 0, brightness: 0.5, decay: 0.006, gain: 0.26)
                value += thud(at: 0, frequency: 170, decay: 0.016, gain: 0.18)
            case .return:
                // A ratchet of small clicks while the carriage slides, then a solid stop.
                for step in 0..<9 {
                    value += click(at: Double(step) * 0.032, brightness: 0.8, decay: 0.003, gain: 0.35)
                }
                value += click(at: 0.33, brightness: 0.7, decay: 0.012, gain: 0.9)
                value += thud(at: 0.33, frequency: 95, decay: 0.06, gain: 0.8)
            case .page:
                // Air and paper rushing past, swelling then fading, with a soft landing.
                let swell = sin(.pi * min(1, t / 0.32))
                value += noise() * 0.16 * swell * swell
                value += thud(at: 0.3, frequency: 90, decay: 0.05, gain: 0.25)
                value += click(at: 0.3, brightness: 0.5, decay: 0.01, gain: 0.12)
            case .feed:
                // The knob's detents clicking past, over a soft rubbery rumble of the roller.
                for step in 0..<7 {
                    value += click(at: 0.02 + Double(step) * 0.045, brightness: 0.7, decay: 0.004, gain: 0.32)
                }
                value += noise() * 0.05 * sin(.pi * min(1, t / 0.38))
                value += thud(at: 0.0, frequency: 70, decay: 0.12, gain: 0.18)
            case .bell:
                let ring = sin(2 * .pi * 2093 * t) * 0.5
                    + sin(2 * .pi * 4186 * 1.003 * t) * 0.22
                    + sin(2 * .pi * 5422 * t) * 0.1
                value += ring * exp(-t / 0.35) * 0.6
                value += click(at: 0, brightness: 0.9, decay: 0.003, gain: 0.4)
            }

            // Gentle low-pass to soften harsh digital edges.
            lowPassed += (value - lowPassed) * 0.3
            samples[frame] = Float(max(-1, min(1, lowPassed)))
        }
        return buffer
    }
}

/// Deterministic noise so each synthesized take sounds the same every launch.
struct SeededGenerator: RandomNumberGenerator {
    private var state: UInt64
    init(seed: UInt64) { state = seed &+ 0x9E37_79B9_7F4A_7C15 }
    mutating func next() -> UInt64 {
        state &+= 0x9E37_79B9_7F4A_7C15
        var z = state
        z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
        z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
        return z ^ (z >> 31)
    }
}
