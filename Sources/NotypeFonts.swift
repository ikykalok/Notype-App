import AppKit
import CoreText
import SwiftUI

/// Notype's two typefaces, bundled under Resources/Fonts (SIL OFL 1.1):
/// EB Garamond for headings, Figtree for everything else.
enum NotypeFonts {
    static func register() {
        guard let dir = Bundle.main.resourceURL?.appendingPathComponent("Fonts", isDirectory: true),
              let files = try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil) else {
            return
        }
        for url in files where url.pathExtension.lowercased() == "ttf" {
            CTFontManagerRegisterFontsForURL(url as CFURL, .process, nil)
        }
    }

    fileprivate static func available(_ postScriptName: String) -> Bool {
        NSFont(name: postScriptName, size: 12) != nil
    }
}

extension Font {
    /// Figtree at the given size and weight, falling back to the system font.
    static func notypeSans(_ size: CGFloat, _ weight: Font.Weight = .regular) -> Font {
        let name: String
        switch weight {
        case .medium: name = "Figtree-Medium"
        case .semibold: name = "Figtree-SemiBold"
        case .bold, .heavy, .black: name = "Figtree-Bold"
        case .light, .thin, .ultraLight: name = "Figtree-Light"
        default: name = "Figtree-Regular"
        }
        return NotypeFonts.available(name) ? .custom(name, size: size) : .system(size: size, weight: weight)
    }

    /// EB Garamond at the given size, optionally italic, falling back to the system serif.
    static func notypeSerif(_ size: CGFloat, italic: Bool = false, weight: Font.Weight = .regular) -> Font {
        let base = italic ? "EBGaramond-" : "EBGaramond-"
        let style: String
        switch (weight, italic) {
        case (.medium, false): style = "Medium"
        case (.medium, true): style = "MediumItalic"
        case (.semibold, false), (.bold, false): style = "SemiBold"
        case (.semibold, true), (.bold, true): style = "SemiBoldItalic"
        case (_, true): style = "Italic"
        default: style = "Regular"
        }
        let name = base + style
        if NotypeFonts.available(name) { return .custom(name, size: size) }
        let fallback = Font.system(size: size, weight: weight, design: .serif)
        return italic ? fallback.italic() : fallback
    }
}
