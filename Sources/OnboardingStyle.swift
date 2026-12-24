import AppKit
import SwiftUI

// Visual building blocks for the Notype onboarding window.
// Retro look, matching the typewriter: textured paper, warm ink, typewriter type,
// Notype green for the main action. Purely presentational; no setup logic lives here.

enum Onboarding {
    /// Paper, as on a letter.
    static let bg = Color(red: 0xEC / 255, green: 0xE7 / 255, blue: 0xDC / 255)
    /// The checklist column: the same paper a shade deeper.
    static let panel = Color(red: 0xE2 / 255, green: 0xDC / 255, blue: 0xCF / 255)
    static let card = Color(red: 0x2A / 255, green: 0x28 / 255, blue: 0x25 / 255).opacity(0.04)
    static let cardActive = Color(red: 0x2A / 255, green: 0x28 / 255, blue: 0x25 / 255).opacity(0.08)
    static let line = Color(red: 0x2A / 255, green: 0x28 / 255, blue: 0x25 / 255).opacity(0.14)
    /// Warm typewriter ink.
    static let ink = Color(red: 0x2A / 255, green: 0x28 / 255, blue: 0x25 / 255)
    static let soft = Color(red: 0x6B / 255, green: 0x64 / 255, blue: 0x58 / 255)
    static let faint = Color(red: 0x2A / 255, green: 0x28 / 255, blue: 0x25 / 255).opacity(0.42)
    /// Notype green.
    static let accent = Color(red: 0x03 / 255, green: 0x4F / 255, blue: 0x46 / 255)

    static let nsBackground = NSColor(srgbRed: 0xEC / 255, green: 0xE7 / 255, blue: 0xDC / 255, alpha: 1)
}

extension Font {
    /// Onboarding body text: a typewriter face, bold for strong weights.
    static func retroUI(_ size: CGFloat, _ weight: Font.Weight = .regular) -> Font {
        let bold: Set<Font.Weight> = [.semibold, .bold, .heavy, .black]
        return bold.contains(weight)
            ? .custom("Courier New", size: size).weight(.bold)
            : .custom("Courier New", size: size)
    }

    /// Onboarding headings: Special Elite, the typewriter face used on letters.
    static func retroTitle(_ size: CGFloat, italic: Bool = false) -> Font {
        .custom(Ink.typeFont, size: size)
    }
}

// MARK: - Welcome

/// The rod slides in and the walnut capsule types a word, with the notype wordmark below.
struct WelcomeTypewriter: View {
    let word: String
    @State private var railIn = false
    @State private var typed = ""
    @State private var tick = 0

    var body: some View {
        GeometryReader { geo in
            let fontSize: CGFloat = 64
            let width = Ink.width(of: word, size: fontSize)
            let startX = (geo.size.width - width) / 2
            let railY = geo.size.height * 0.62
            ZStack(alignment: .topLeading) {
                Text(typed.isEmpty ? " " : typed)
                    .font(.custom(Ink.typeFont, size: fontSize))
                    .foregroundStyle(Onboarding.ink.opacity(0.9))
                    .shadow(color: Onboarding.ink.opacity(0.3), radius: 0.8)
                    .fixedSize()
                    .position(x: startX + max(Ink.width(of: typed, size: fontSize), 1) / 2, y: railY - 74)
                Rail(width: geo.size.width)
                    .position(x: geo.size.width / 2, y: railY)
                    .offset(x: railIn ? 0 : -geo.size.width)
                CapsuleHead(typing: !typed.isEmpty && typed.count < word.count, showCursor: false, tick: tick)
                    .position(x: startX + Ink.width(of: typed, size: fontSize) + 10, y: railY)
                    .offset(x: railIn ? 0 : -geo.size.width)
                    .animation(.interpolatingSpring(stiffness: 240, damping: 22), value: typed.count)
            }
        }
        .onAppear {
            withAnimation(.spring(response: 0.7, dampingFraction: 0.86)) { railIn = true }
            for (index, character) in word.enumerated() {
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.8 + Double(index) * 0.15) {
                    typed.append(character)
                    tick += 1
                    TypewriterSoundPlayer.shared.play(.key)
                }
            }
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.8 + Double(word.count) * 0.15 + 0.1) {
                TypewriterSoundPlayer.shared.play(.bell)
            }
        }
    }
}

// MARK: - Accent environment

private struct BrandAccentKey: EnvironmentKey {
    static let defaultValue: Color = .notype
}

extension EnvironmentValues {
    /// Accent used by shared components (shortcut rows). Settings keeps the
    /// coral default; onboarding sets white.
    var brandAccent: Color {
        get { self[BrandAccentKey.self] }
        set { self[BrandAccentKey.self] = newValue }
    }
}

// MARK: - Mascot

/// The Notype mascot. Drop a transparent PNG at `Resources/Mascot.png`
/// (bundled as `Mascot.png`); until then the app icon stands in.
struct MascotView: View {
    var size: CGFloat = 96
    var bobbing = true
    @State private var up = false

    private static let image: NSImage = {
        if let url = Bundle.main.url(forResource: "Mascot", withExtension: "png"),
           let image = NSImage(contentsOf: url) {
            return image
        }
        return NSApp.applicationIconImage
    }()

    var body: some View {
        Image(nsImage: Self.image)
            .resizable()
            .interpolation(.high)
            .aspectRatio(contentMode: .fit)
            .frame(width: size, height: size)
            .offset(y: bobbing && up ? -5 : 0)
            .onAppear {
                guard bobbing else { return }
                withAnimation(.easeInOut(duration: 2.2).repeatForever(autoreverses: true)) { up = true }
            }
    }
}

// MARK: - Handwritten "Welcome"

/// A script word that writes itself left to right, like a pen stroke.
struct HandwrittenWord: View {
    let text: String
    var size: CGFloat = 92
    var duration: Double = 1.6
    @State private var progress: CGFloat = 0

    private var font: Font { .retroTitle(size, italic: true) }

    var body: some View {
        Text(text)
            .font(font)
            .foregroundStyle(Onboarding.ink)
            .fixedSize()
            .mask(
                GeometryReader { proxy in
                    Rectangle()
                        .frame(width: proxy.size.width * progress)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            )
            .onAppear {
                progress = 0
                withAnimation(.easeInOut(duration: duration).delay(0.25)) { progress = 1 }
            }
    }
}

// MARK: - Step chrome

/// Monochrome icon tile shown at the top of each step.
struct StepIcon: View {
    let systemName: String
    var size: CGFloat = 52
    @State private var appeared = false

    var body: some View {
        Image(systemName: systemName)
            .font(.retroUI(size * 0.4, .medium))
            .foregroundStyle(Onboarding.ink)
            .frame(width: size, height: size)
            .background(
                RoundedRectangle(cornerRadius: size * 0.28, style: .continuous)
                    .fill(Onboarding.card)
            )
            .overlay(
                RoundedRectangle(cornerRadius: size * 0.28, style: .continuous)
                    .stroke(Onboarding.line, lineWidth: 1)
            )
            .scaleEffect(appeared ? 1 : 0.85)
            .opacity(appeared ? 1 : 0)
            .onAppear {
                withAnimation(.spring(response: 0.5, dampingFraction: 0.75)) { appeared = true }
            }
    }
}

extension View {
    /// Step heading: white, medium weight, slightly tight.
    func onboardingTitle() -> some View {
        self
            .font(.retroTitle(30))
            .tracking(-0.3)
            .foregroundStyle(Onboarding.ink)
            .multilineTextAlignment(.center)
    }

    /// Flat dark card with a hairline border.
    func onboardingCard(cornerRadius: CGFloat = 14) -> some View {
        self
            .background(
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .fill(Onboarding.card)
            )
            .overlay(
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .stroke(Onboarding.line, lineWidth: 1)
            )
    }
}

// MARK: - Checklist

enum ChecklistMark {
    case pending, active, done
}

/// One row of the left-hand checklist.
struct ChecklistRow: View {
    let icon: String
    let title: String
    let caption: String
    let mark: ChecklistMark

    var body: some View {
        HStack(spacing: 12) {
            ZStack {
                Circle()
                    .stroke(mark == .pending ? Onboarding.line : Onboarding.ink.opacity(mark == .done ? 0 : 0.9), lineWidth: 1.5)
                    .frame(width: 22, height: 22)
                if mark == .done {
                    Circle().fill(Onboarding.ink).frame(width: 22, height: 22)
                    Image(systemName: "checkmark")
                        .font(.retroUI(10, .bold))
                        .foregroundStyle(Onboarding.bg)
                        .transition(.scale.combined(with: .opacity))
                } else {
                    Image(systemName: icon)
                        .font(.retroUI(10, .semibold))
                        .foregroundStyle(mark == .active ? Onboarding.ink : Onboarding.faint)
                }
            }
            VStack(alignment: .leading, spacing: 1) {
                Text(title)
                    .font(.retroUI(13.5, .medium))
                    .foregroundStyle(mark == .pending ? Onboarding.soft : Onboarding.ink)
                Text(caption)
                    .font(.retroUI(11.5))
                    .foregroundStyle(mark == .done ? Onboarding.soft : Onboarding.faint)
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 12)
        .frame(height: 50)
        .background(
            RoundedRectangle(cornerRadius: 13, style: .continuous)
                .fill(mark == .active ? Onboarding.cardActive : Color.clear)
        )
        .overlay(
            RoundedRectangle(cornerRadius: 13, style: .continuous)
                .stroke(mark == .active ? Onboarding.line : Color.clear, lineWidth: 1)
        )
        .animation(.spring(response: 0.4, dampingFraction: 0.8), value: mark)
    }
}

// MARK: - Buttons

/// Notype green pill with paper-coloured text for the primary action.
struct NotypePrimaryButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        PrimaryBody(configuration: configuration)
    }

    private struct PrimaryBody: View {
        let configuration: ButtonStyle.Configuration
        @Environment(\.isEnabled) private var isEnabled

        var body: some View {
            configuration.label
                .font(.retroUI(13.5, .semibold))
                .foregroundStyle(isEnabled ? Onboarding.bg : Onboarding.faint)
                .padding(.horizontal, 20)
                .padding(.vertical, 9)
                .background(Capsule().fill(isEnabled ? Onboarding.accent : Onboarding.ink.opacity(0.08)))
                .shadow(color: .black.opacity(isEnabled ? 0.18 : 0), radius: 0, y: 2)
                .scaleEffect(configuration.isPressed ? 0.96 : 1)
                .animation(.spring(response: 0.3, dampingFraction: 0.7), value: configuration.isPressed)
                .contentShape(Capsule())
        }
    }
}

/// Quiet text button for Back / Skip.
struct NotypeGhostButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.retroUI(13.5, .medium))
            .foregroundStyle(Onboarding.soft.opacity(configuration.isPressed ? 0.6 : 1))
            .padding(.horizontal, 14)
            .padding(.vertical, 9)
            .background(Capsule().fill(Onboarding.ink.opacity(configuration.isPressed ? 0.1 : 0.05)))
            .contentShape(Capsule())
    }
}
