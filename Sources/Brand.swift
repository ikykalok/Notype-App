import AppKit
import SwiftUI

/// Notype brand palette: deep green accent, black ink, cream paper.
extension Color {
    /// Primary accent: buttons, links, selection.
    static let notype = Color(nsColor: NSColor(name: nil) { appearance in
        appearance.bestMatch(from: [.darkAqua, .aqua]) == .darkAqua
            ? NSColor(srgbRed: 0x4F / 255, green: 0xB3 / 255, blue: 0xA2 / 255, alpha: 1)
            : NSColor(srgbRed: 0x03 / 255, green: 0x4F / 255, blue: 0x46 / 255, alpha: 1)
    })
    /// Deep plum used for headings and strong UI.
    static let notypePlum = Color(red: 0x5E / 255, green: 0x22 / 255, blue: 0x4A / 255)
    /// Warm cream used for the waveform and soft fills.
    static let notypeCream = Color(red: 0xFF / 255, green: 0xFF / 255, blue: 0xEB / 255)
    /// Amber highlight.
    static let notypeAmber = Color(red: 0xF0 / 255, green: 0xAE / 255, blue: 0x39 / 255)
    /// Blush tint for subtle backgrounds.
    static let notypeBlush = Color(red: 0xF4 / 255, green: 0xDC / 255, blue: 0xE2 / 255)
}

extension LinearGradient {
    /// Waveform fill.
    /// Solid cream for the live waveform (kept as a gradient type for call sites).
    static let notypeWave = LinearGradient(
        colors: [Color(red: 1, green: 1, blue: 0xEB / 255), Color(red: 1, green: 1, blue: 0xEB / 255)],
        startPoint: .top,
        endPoint: .bottom
    )
}
