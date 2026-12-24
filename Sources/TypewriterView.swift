import AppKit
import SwiftUI
import UniformTypeIdentifiers

extension Notification.Name {
    static let showTypewriter = Notification.Name("showTypewriter")
    /// Object: String. Types it onto the open letter with the typewriter animation.
    static let typewriterTypeText = Notification.Name("typewriterTypeText")
    /// Object: ComposedLetter. A dictation shaped into text, titles, tables and diagrams.
    static let typewriterCompose = Notification.Name("typewriterCompose")
}

// MARK: - Look

enum Ink {
    /// Interface text: a light typewriter face.
    static let uiFont = "Courier New"
    /// Headlines: a thin typewriter face.
    static let headFont = NSFont(name: "AmericanTypewriter-Light", size: 12) != nil ? "AmericanTypewriter-Light" : "Courier New"
    /// Typed letters: Special Elite (Apache 2.0, bundled), a worn manual-typewriter face.
    static let typeFont = NSFont(name: "SpecialElite-Regular", size: 12) != nil ? "SpecialElite-Regular" : "Courier New"

    static let text = Color(red: 0x2A / 255, green: 0x28 / 255, blue: 0x25 / 255)
    static let faint = Color(red: 0x2A / 255, green: 0x28 / 255, blue: 0x25 / 255).opacity(0.45)
    static let capsule = Color(red: 0xEC / 255, green: 0xE6 / 255, blue: 0xDA / 255)
    /// Notype green: the cursor, active tabs and the capsule's power light.
    static let cursor = Color(red: 0x03 / 255, green: 0x4F / 255, blue: 0x46 / 255)
    static let brandLight = Color(red: 0.31, green: 0.7, blue: 0.62)

    static func paper(_ tone: PaperTone) -> Color {
        switch tone {
        case .cream: return Color(red: 0xEC / 255, green: 0xE7 / 255, blue: 0xDC / 255)
        case .ivory: return Color(red: 0xF5 / 255, green: 0xF2 / 255, blue: 0xE8 / 255)
        case .grey: return Color(red: 0xDD / 255, green: 0xDB / 255, blue: 0xD5 / 255)
        case .kraft: return Color(red: 0.78, green: 0.66, blue: 0.5)
        case .airmail: return Color(red: 0.88, green: 0.91, blue: 0.94)
        }
    }

    static func ink(_ color: InkColor) -> Color {
        switch color {
        case .black: return Color(red: 0x1E / 255, green: 0x1C / 255, blue: 0x1A / 255)
        case .blueBlack: return Color(red: 0x1C / 255, green: 0x26 / 255, blue: 0x42 / 255)
        case .brown: return Color(red: 0x4A / 255, green: 0x2E / 255, blue: 0x20 / 255)
        case .red: return Color(red: 0x9C / 255, green: 0x24 / 255, blue: 0x1E / 255)
        }
    }

    static func flower(_ flower: Flower) -> Color {
        switch flower {
        case .none: return .clear
        case .orange: return Color(red: 0.93, green: 0.48, blue: 0.16)
        case .red: return Color(red: 0.8, green: 0.13, blue: 0.16)
        case .yellow: return Color(red: 0.93, green: 0.72, blue: 0.13)
        case .blue: return Color(red: 0.3, green: 0.5, blue: 0.88)
        case .purple: return Color(red: 0.58, green: 0.4, blue: 0.82)
        case .pink: return Color(red: 0.9, green: 0.47, blue: 0.6)
        }
    }

    /// Average letter width of the typed face at `size`, used to decide where lines wrap.
    /// Special Elite is proportional, so this is an average, not a fixed cell.
    static func advance(at size: CGFloat) -> CGFloat {
        guard let font = NSFont(name: typeFont, size: size) else { return size * 0.6 }
        let sample = "the quick brown fox jumps over the lazy dog THE QUICK BROWN FOX"
        return (sample as NSString).size(withAttributes: [.font: font]).width / CGFloat(sample.count)
    }

    /// Exact rendered width of `text` in the typed face, so the type guide sits right
    /// after the last letter.
    static func width(of text: String, size: CGFloat) -> CGFloat {
        guard !text.isEmpty, let font = NSFont(name: typeFont, size: size) else { return 0 }
        return (text as NSString).size(withAttributes: [.font: font]).width
    }
}

/// Suggestions behind "Need a first line?".
enum FirstLines {
    static let all = [
        "Dear future me,",
        "It started with a sound.",
        "Here is what I know so far:",
        "If you are reading this,",
        "Things I want to remember about today:",
        "It was raining when",
        "I keep thinking about",
        "A short list of small wins:",
        "Hello from my desk.",
        "Note to self:",
        "Before I forget,",
        "The idea is simple.",
        "This morning the light was",
        "I never said this out loud, but",
        "What I would tell my younger self:",
    ]
}

// MARK: - Window content

enum TypewriterScreen: Equatable {
    case splash, home, studio, letter
}

/// The Notype typewriter window: a launch animation, Home (the Box of letters),
/// Studio (settings) and the letter itself.
struct TypewriterRootView: View {
    @EnvironmentObject var appState: AppState
    @ObservedObject var store = TypewriterStore.shared
    @State private var screen: TypewriterScreen = TypewriterStore.shared.hasShownSplash ? .home : .splash
    @State private var showHistory = false

    var body: some View {
        ZStack {
            switch screen {
            case .splash:
                SplashView {
                    store.hasShownSplash = true
                    screen = .home
                }
                .transition(.opacity)
            case .home, .studio:
                HomeView(screen: $screen, showHistory: $showHistory, openLetter: open)
                    .transition(.opacity)
            case .letter:
                LetterView(showHistory: $showHistory) { screen = .home }
                    .transition(.opacity)
            }
        }
        .animation(.easeInOut(duration: 0.35), value: screen)
        .sheet(isPresented: $showHistory) {
            HistoryView(isPresented: $showHistory) { text in
                showHistory = false
                if store.selected == nil { store.newLetter() }
                screen = .letter
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.45) {
                    NotificationCenter.default.post(name: .typewriterTypeText, object: text)
                }
            }
            .environmentObject(appState)
        }
        .frame(minWidth: 720, minHeight: 600)
        .ignoresSafeArea()
    }

    /// Opens a letter; nil starts a new one. Optional text is typed onto it once it is open.
    private func open(_ id: UUID?, _ text: String?) {
        if let id { store.selectedID = id } else { store.newLetter() }
        screen = .letter
        if let text {
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.4) {
                NotificationCenter.default.post(name: .typewriterTypeText, object: text)
            }
        }
    }
}

// MARK: - Launch

/// Paper, the rail slides in, and the capsule types a greeting by itself.
struct SplashView: View {
    let onDone: () -> Void
    @State private var railIn = false
    @State private var typed = ""
    @State private var tick = 0

    private let greeting = "notype."

    var body: some View {
        GeometryReader { geo in
            let railY = geo.size.height * 0.56
            let fontSize: CGFloat = 22
            let advance = Ink.advance(at: fontSize)
            let startX = geo.size.width * 0.38
            let guideX = startX + Ink.width(of: typed, size: fontSize) + advance * 0.45

            ZStack(alignment: .topLeading) {
                PaperTexture(tone: .cream)

                Text(typed.isEmpty ? " " : typed)
                    .font(.custom(Ink.typeFont, size: fontSize))
                    .foregroundStyle(Ink.ink(.black).opacity(0.88))
                    .shadow(color: Ink.ink(.black).opacity(0.3), radius: 0.6)
                    .fixedSize()
                    .position(x: startX + max(Ink.width(of: typed, size: fontSize), 1) / 2, y: railY - 52)

                Rail(width: geo.size.width)
                    .position(x: geo.size.width / 2, y: railY)
                    .offset(x: railIn ? 0 : -geo.size.width)

                CapsuleHead(typing: !typed.isEmpty, showCursor: false, tick: tick)
                    .position(x: guideX, y: railY)
                    .offset(x: railIn ? 0 : -geo.size.width)
                    .animation(.interpolatingSpring(stiffness: 240, damping: 22), value: typed.count)

                // An embossed maker's mark, pressed into the paper.
                Text("notype")
                    .font(.custom("EB Garamond", size: 40).weight(.medium))
                    .foregroundStyle(Ink.text.opacity(0.07))
                    .shadow(color: .white.opacity(0.7), radius: 0, x: 0, y: 1)
                    .position(x: geo.size.width / 2, y: geo.size.height - 70)
            }
        }
        .onAppear(perform: run)
    }

    private func run() {
        withAnimation(.spring(response: 0.7, dampingFraction: 0.86)) { railIn = true }
        for (index, character) in greeting.enumerated() {
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.9 + Double(index) * 0.16) {
                typed.append(character)
                tick += 1
                TypewriterSoundPlayer.shared.play(character == " " ? .space : .key)
            }
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.9 + Double(greeting.count) * 0.16 + 0.8) {
            onDone()
        }
    }
}

// MARK: - The letter

/// Sizes for a letter in a window of `size`.
struct LetterMetrics {
    let size: CGSize
    let style: LetterStyle

    var fontSize: CGFloat { min(18, max(13, size.width / 58)) * style.scale.factor }
    var charWidth: CGFloat { Ink.advance(at: fontSize) }
    var lineHeight: CGFloat { fontSize * 1.5 }
    var margin: CGFloat { max(40, size.width * style.margin.share) }
    var columns: Int { max(10, Int((size.width - margin * 2) / charWidth)) }
    var railY: CGFloat { size.height * 0.6 }
    /// Baseline area of the line being typed, just above the type guide.
    var textBottom: CGFloat { railY - 36 }
}

/// One step of typing: a letter (quiet ones skip the key sound so long dictations sound
/// smooth), a block that animates in, or a pause.
private enum FeedItem {
    case char(Character, quiet: Bool)
    case block(LetterBlock)
    case pause(Double)
}

struct LetterView: View {
    @ObservedObject var store = TypewriterStore.shared
    @EnvironmentObject private var appState: AppState
    @Binding var showHistory: Bool
    let onBack: () -> Void

    @State private var feed: [FeedItem] = []
    @State private var feeding = false
    @State private var freshBlock: UUID?
    @State private var tick = 0
    @State private var curled = false
    @State private var lastStrike = Date.distantPast
    @State private var secondToolbar = false
    @State private var showSettings = false
    @State private var flash: String?

    var body: some View {
        let note = store.selected ?? TypewriterNote()
        GeometryReader { geo in
            let metrics = LetterMetrics(size: geo.size, style: note.style)
            let lines = TypewriterCore.layoutLines(note.glyphs, columns: metrics.columns)
            let column = lines.last?.count ?? 0
            let lastLine = lines.last.map { $0.map(\.text).joined() } ?? ""
            let guideX = metrics.margin + Ink.width(of: lastLine, size: metrics.fontSize) + metrics.charWidth * 0.45
            let sheetTop = curled ? geo.size.height * 0.15 : 0

            ZStack(alignment: .topLeading) {
                // The machine behind the sheet, seen when the paper curls.
                LinearGradient(
                    stops: [
                        .init(color: Color(white: 0.72), location: 0),
                        .init(color: Color(white: 0.06), location: 0.16),
                        .init(color: .black, location: 1),
                    ],
                    startPoint: .top, endPoint: .bottom
                )

                SheetDecor(note: note, top: sheetTop, margin: metrics.margin)
                    .clipShape(CurledSheet(top: sheetTop, curl: curled ? 1 : 0))


                if note.glyphs.isEmpty {
                    emptyPrompts(metrics: metrics, geo: geo)
                }

                typedLines(lines, note: note, metrics: metrics, top: sheetTop)

                if listening {
                    ListeningMark(composing: appState.isTranscribing, onNight: store.lampOn)
                        .position(x: min(guideX + 70, geo.size.width - 90), y: metrics.textBottom - metrics.lineHeight * 0.5)
                        .transition(.opacity)
                        .allowsHitTesting(false)
                }

                if store.lampOn {
                    LampLight(
                        apex: CGPoint(x: guideX, y: metrics.railY - 28),
                        warmth: store.lampWarmth,
                        intensity: store.lampIntensity,
                        beam: store.lampBeam
                    )
                    .allowsHitTesting(false)
                }

                // The stamp sits above the lamp's shade so it stays visible at night.
                if note.stamp != .none {
                    StampMark(stamp: note.stamp, date: note.createdAt)
                        .rotationEffect(.degrees(-7))
                        .position(x: geo.size.width - 150, y: sheetTop + 130)
                        .opacity(store.lampOn ? 0.8 : 1)
                        .allowsHitTesting(false)
                }

                Rail(width: geo.size.width)
                    .position(x: geo.size.width / 2, y: metrics.railY)

                // The hold gesture sits on the capsule itself, before it is positioned,
                // so it covers only the capsule and never swallows clicks elsewhere.
                CapsuleHead(typing: curled || listening, showCursor: true, tick: tick)
                    .onLongPressGesture(minimumDuration: 0.5) {
                        store.lampOn.toggle()
                        showFlash(store.lampOn ? "Desk lamp on" : "Desk lamp off")
                    }
                    .help("Hold the capsule to switch the night light")
                    .position(x: min(max(guideX, 60), geo.size.width - 60), y: metrics.railY)
                    .animation(.interpolatingSpring(stiffness: 260, damping: 24), value: column)

                topBar(note)
                    .opacity(curled ? 0.25 : 1)
                    .frame(width: geo.size.width)

                toolbar(note)
                    .position(x: geo.size.width / 2, y: geo.size.height - 44)

                if let flash {
                    Text(flash)
                        .font(.custom(Ink.uiFont, size: 12))
                        .foregroundStyle(store.lampOn ? Color.white.opacity(0.8) : Ink.faint)
                        .position(x: geo.size.width / 2, y: geo.size.height - 92)
                        .transition(.opacity)
                }

                KeyCatcher(onKey: handleKey)
                    .frame(width: 1, height: 1)
                    .opacity(0.01)
            }
            .clipped()
            .animation(.spring(response: 0.45, dampingFraction: 0.88), value: curled)
        }
        .sheet(isPresented: $showSettings) {
            LetterSettingsSheet(isPresented: $showSettings, export: { stories in
                if let note = store.selected { export(note, stories: stories) }
            }, copyText: {
                copy(store.selected?.plainText ?? "")
            }, deleteLetter: {
                if let id = store.selected?.id {
                    showSettings = false
                    store.delete(id)
                    onBack()
                }
            })
        }
        .onReceive(NotificationCenter.default.publisher(for: .typewriterTypeText)) { notification in
            if let text = notification.object as? String { enqueue(text) }
        }
        .onReceive(NotificationCenter.default.publisher(for: .typewriterCompose)) { notification in
            // The mini typewriter takes dictation when it is the one in front.
            guard store.activeSurface != .widget else { return }
            if let composed = notification.object as? ComposedLetter { receive(composed) }
        }
        .animation(.easeInOut(duration: 0.25), value: listening)
        .onAppear { store.letterOpen = true }
        .onDisappear {
            store.letterOpen = false
            flushQueue()
            store.saveNow()
        }
    }

    /// True while Notype is listening to, or writing up, a dictation for this letter.
    private var listening: Bool {
        store.letterOpen && store.activeSurface == .window && NSApp.isActive
            && (appState.isRecording || appState.isTranscribing)
    }

    // MARK: Paper

    private func emptyPrompts(metrics: LetterMetrics, geo: GeometryProxy) -> some View {
        ZStack(alignment: .topLeading) {
            Button {
                enqueue(FirstLines.all.randomElement() ?? "Dear future me,")
            } label: {
                Text("Stuck? Borrow a first line")
                    .font(.custom(Ink.uiFont, size: 12))
                    .foregroundStyle(Ink.text.opacity(0.7))
            }
            .buttonStyle(.plain)
            .position(x: geo.size.width / 2, y: metrics.railY - 150)

            Text("Speak or type…")
                .font(.custom(Ink.uiFont, size: metrics.fontSize * 1.05))
                .foregroundStyle(Ink.text.opacity(0.42))
                .fixedSize()
                .position(
                    x: metrics.margin + Ink.advance(at: metrics.fontSize) * 5.5,
                    y: metrics.textBottom - metrics.lineHeight / 2
                )
        }
    }

    /// The last lines of the letter, the newest resting just above the type guide.
    /// Older lines roll up and fade off the top, as paper feeds through a machine.
    /// Titles, tables and diagrams take a line of their own, as tall as they need.
    private func typedLines(_ lines: [[TypedGlyph]], note: TypewriterNote, metrics: LetterMetrics, top: CGFloat) -> some View {
        let style = note.style
        let room = metrics.textBottom - max(top, 70)
        let textWidth = metrics.size.width - metrics.margin * 2
        // A diagram gets the paper between the top bar and the line being typed.
        let blockRoom = metrics.textBottom - metrics.lineHeight - max(top, 64)
        func height(_ line: [TypedGlyph]) -> CGFloat {
            if line.count == 1, let block = note.block(line[0].block) {
                return BlockView.height(of: block, fontSize: metrics.fontSize, width: textWidth, room: blockRoom)
            }
            return metrics.lineHeight
        }
        // Walk back from the newest line until the room is used up.
        var used: CGFloat = 0
        var count = 0
        for line in lines.reversed() {
            used += height(line)
            count += 1
            if used > room + metrics.lineHeight { break }
        }
        let shown = Array(lines.suffix(max(1, count)))
        let offset = lines.count - shown.count
        return VStack(alignment: .leading, spacing: 0) {
            ForEach(Array(shown.enumerated()), id: \.offset) { index, line in
                if line.count == 1, let block = note.block(line[0].block) {
                    BlockView(block: block, style: style, fontSize: metrics.fontSize, width: textWidth,
                              animate: block.id == freshBlock, room: blockRoom)
                        .frame(height: height(line), alignment: .center)
                        .id(block.id)
                } else {
                    Text(TypedText.attributed(line, style: style, lineIndex: offset + index))
                        .font(.custom(Ink.typeFont, size: metrics.fontSize))
                        .lineLimit(1)
                        .fixedSize()
                        // Ink soaking into the fibres.
                        .shadow(color: Ink.ink(style.ink).opacity(style.ribbon == .clean ? 0 : 0.35), radius: 0.6)
                        .frame(height: metrics.lineHeight, alignment: .bottomLeading)
                }
            }
        }
        .padding(.leading, metrics.margin)
        .frame(width: metrics.size.width, height: metrics.textBottom, alignment: .bottomLeading)
        .mask(
            LinearGradient(
                stops: [
                    .init(color: .clear, location: 0),
                    .init(color: .clear, location: max(0, (top - 10) / max(metrics.textBottom, 1))),
                    .init(color: .black, location: min(1, (max(top, 60) + 70) / max(metrics.textBottom, 1))),
                ],
                startPoint: .top, endPoint: .bottom
            )
        )
        .textSelection(.enabled)
    }

    // MARK: Chrome

    private var chrome: Color { store.lampOn ? Color.white.opacity(0.85) : Ink.text }

    private func topBar(_ note: TypewriterNote) -> some View {
        HStack(spacing: 16) {
            Button(action: back) {
                Image(systemName: "arrow.left").font(.system(size: 16, weight: .light))
            }
            .buttonStyle(.plain)
            .help("Back to Home")
            Spacer()
            Text("\(note.characterCount.formatted()) / \(TypewriterCore.characterLimit.formatted())")
                .font(.custom(Ink.uiFont, size: 12))
                .monospacedDigit()
                .opacity(note.characterCount >= TypewriterCore.characterLimit ? 1 : 0.75)
            shareMenu(note)
        }
        .foregroundStyle(chrome)
        .padding(.leading, 88)
        .padding(.trailing, 22)
        .padding(.top, 14)
    }

    private func shareMenu(_ note: TypewriterNote) -> some View {
        Menu {
            Button("Save as Image…") { export(note, stories: false) }
            Button("Save for Stories (1080 × 1920)…") { export(note, stories: true) }
            Button("Copy Text") { copy(note.plainText) }
        } label: {
            Image(systemName: "square.and.arrow.up").font(.system(size: 15, weight: .light))
        }
        .menuStyle(.borderlessButton)
        .menuIndicator(.hidden)
        .fixedSize()
        .help("Save or share this letter")
    }

    /// The floating glass bar under the machine. ">" swaps between its two sets of tools.
    private func toolbar(_ note: TypewriterNote) -> some View {
        HStack(spacing: 22) {
            Button {
                withAnimation(.easeInOut(duration: 0.2)) { secondToolbar.toggle() }
            } label: {
                Image(systemName: secondToolbar ? "chevron.left" : "chevron.right")
            }
            .buttonStyle(.plain)
            .help("More tools")

            if secondToolbar {
                pickerMenu("Ribbon", icon: "scribble", options: Ribbon.allCases,
                           current: note.style.ribbon, label: \.label) { r in store.updateSelected { $0.style.ribbon = r } }
                toolButton(note.style.printedMargin ? "text.alignleft" : "text.justify.left", help: "Printed margin") {
                    store.updateSelected { $0.style.printedMargin.toggle() }
                }
                pickerMenu("Margin", icon: "arrow.left.and.right.text.vertical", options: PageMargin.allCases,
                           current: note.style.margin, label: \.label) { m in store.updateSelected { $0.style.margin = m } }
                pickerMenu("Type size", icon: "textformat.size", options: TypeScale.allCases,
                           current: note.style.scale, label: \.label) { s in store.updateSelected { $0.style.scale = s } }
                toolButton(note.soundOn ? "bell.fill" : "bell.slash", help: "Typing sound for this letter") {
                    store.updateSelected { $0.soundOn.toggle() }
                }
            } else {
                toolButton("envelope", help: "Letters") { back() }
                pickerMenu("Pressed flower", icon: "camera.macro", options: Flower.allCases,
                           current: note.flower, label: \.label) { f in store.updateSelected { $0.flower = f } }
                pickerMenu("Stamp", icon: "envelope", options: LetterStamp.allCases,
                           current: note.stamp, label: \.label) { st in store.updateSelected { $0.stamp = st } }
                pickerMenu("Paper", icon: "doc", options: PaperTone.allCases,
                           current: note.style.paper, label: \.label) { p in store.updateSelected { $0.style.paper = p } }
                pickerMenu("Ink", icon: "drop", options: InkColor.allCases,
                           current: note.style.ink, label: \.label) { i in store.updateSelected { $0.style.ink = i } }
            }

            Rectangle().fill((store.lampOn ? Color.white : Ink.text).opacity(0.2)).frame(width: 1, height: 18)
            toolButton(store.lampOn ? "lamp.desk.fill" : "lamp.desk", help: store.lampOn ? "Turn the night light off" : "Turn the night light on") {
                store.lampOn.toggle()
            }
            toolButton("slider.horizontal.3", help: "This letter's settings") { showSettings = true }
        }
        .font(.system(size: 15, weight: .regular))
        .foregroundStyle(store.lampOn ? Color.white.opacity(0.85) : Ink.text)
        .padding(.horizontal, 22)
        .padding(.vertical, 12)
        .background(
            Capsule().fill(store.lampOn ? Color.white.opacity(0.08) : Color.white.opacity(0.55))
        )
        .overlay(Capsule().stroke((store.lampOn ? Color.white : Ink.text).opacity(0.1)))
        .shadow(color: .black.opacity(0.08), radius: 10, y: 4)
    }

    private func toolButton(_ icon: String, help: String, action: @escaping () -> Void) -> some View {
        Button(action: action) { Image(systemName: icon) }
            .buttonStyle(.plain)
            .help(help)
    }

    private func pickerMenu<Option: Identifiable & Equatable>(
        _ title: String, icon: String, options: [Option], current: Option,
        label: KeyPath<Option, String>, choose: @escaping (Option) -> Void
    ) -> some View {
        Menu {
            Section(title) {
                ForEach(options) { option in
                    Button {
                        choose(option)
                    } label: {
                        if option == current {
                            Label(option[keyPath: label], systemImage: "checkmark")
                        } else {
                            Text(option[keyPath: label])
                        }
                    }
                }
            }
        } label: {
            Image(systemName: icon)
        }
        .menuStyle(.borderlessButton)
        .menuIndicator(.hidden)
        .fixedSize()
        .help(title)
    }

    private func back() {
        flushQueue()
        store.saveNow()
        onBack()
    }

    // MARK: Typing

    private func handleKey(_ event: KeyCatcher.Event) {
        switch event {
        case .text(let text):
            enqueue(text, immediate: text.count == 1)
        case .backspace:
            flushQueue()
            var changed = false
            store.updateSelected { note in
                let removedBlock = note.glyphs.last?.block
                changed = TypewriterCore.backspace(&note.glyphs, mode: store.correctionMode)
                if let removedBlock { note.blocks.removeAll { $0.id == removedBlock } }
            }
            if changed {
                play(.backspace)
                markStrike()
            }
        case .paste:
            if let text = NSPasteboard.general.string(forType: .string) { pasteNow(text) }
        case .copy:
            copy(store.selected?.plainText ?? "")
        case .escape:
            back()
        }
    }

    /// Pasted text lands at once with a single soft key, never letter by letter.
    private func pasteNow(_ text: String) {
        flushQueue()
        guard store.selected != nil, !text.isEmpty else { return }
        var result = (typed: 0, overflow: false)
        store.updateSelected { result = TypewriterCore.paste(text, into: &$0.glyphs) }
        if result.typed > 0 {
            markStrike()
            play(.key)
        }
        if result.overflow {
            showFlash("This letter is full. Start a new one from Letters.")
            NSSound.beep()
        }
    }

    /// Single key presses land at once; longer text is typed out letter by letter.
    private func enqueue(_ text: String, immediate: Bool = false) {
        if immediate && feed.isEmpty && !feeding, let character = text.first {
            strike(character, quiet: false)
            return
        }
        feed.append(contentsOf: TypewriterCore.normalized(text).map { FeedItem.char($0, quiet: false) })
        pump()
    }

    /// A dictation arrives shaped: paragraphs type out smoothly (a soft key every third
    /// letter), and titles, tables and diagrams animate in on lines of their own.
    private func receive(_ composed: ComposedLetter) {
        guard !composed.isEmpty, store.selected != nil else { return }
        var items: [FeedItem] = [.pause(0.25)]
        var lastLineHasText = !(store.selected?.glyphs.last.map { $0.isNewline || $0.isBlock } ?? true)
        for piece in composed.pieces {
            switch piece {
            case .text(let text):
                if lastLineHasText { items.append(.char(" ", quiet: true)) }
                let characters = Array(TypewriterCore.normalized(text))
                items += characters.enumerated().map { .char($1, quiet: $0 % 3 != 0) }
                lastLineHasText = !(characters.last == "\n")
            case .block(let block):
                items.append(.block(block))
                items.append(.pause(0.2))
                lastLineHasText = false
            }
        }
        feed += items
        pump()
    }

    /// Plays the queue one step at a time.
    private func pump() {
        guard !feeding else { return }
        feeding = true
        step()
    }

    private func step() {
        guard !feed.isEmpty else {
            feeding = false
            return
        }
        let item = feed.removeFirst()
        var delay = 0.032
        switch item {
        case .char(let character, let quiet):
            strike(character, quiet: quiet)
            delay = quiet ? 0.016 : 0.032
        case .block(let block):
            insert(block)
            delay = BlockView.revealDuration(of: block)
        case .pause(let seconds):
            delay = seconds
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + delay) { step() }
    }

    /// Lands everything still waiting at once, without animation.
    private func flushQueue() {
        let rest = feed
        feed.removeAll()
        feeding = false
        guard !rest.isEmpty else { return }
        store.updateSelected { note in
            for item in rest {
                switch item {
                case .char(let character, _): TypewriterCore.type(String(character), into: &note.glyphs)
                case .block(let block):
                    note.blocks.append(block)
                    note.glyphs.append(TypedGlyph(text: TypedGlyph.blockPlaceholder, block: block.id))
                case .pause: break
                }
            }
        }
    }

    private func insert(_ block: LetterBlock) {
        freshBlock = block.id
        store.updateSelected { note in
            note.blocks.append(block)
            note.glyphs.append(TypedGlyph(text: TypedGlyph.blockPlaceholder, block: block.id))
        }
        markStrike()
    }

    private func strike(_ character: Character, quiet: Bool = false) {
        guard let note = store.selected else { return }
        if character != "\n", note.characterCount >= TypewriterCore.characterLimit {
            feed.removeAll()
            showFlash("This letter is full. Start a new one from Letters.")
            NSSound.beep()
            return
        }
        store.updateSelected { TypewriterCore.type(String(character), into: &$0.glyphs) }
        markStrike()

        switch character {
        case "\n": play(.return)
        case " ": if !quiet { play(.space) }
        default: if !quiet { play(.key) }
        }
        // A real machine rings a few letters before the right margin.
        if character != "\n", !quiet, store.bellEnabled, let size = NSApp.keyWindow?.contentView?.bounds.size,
           let updated = store.selected {
            let columns = LetterMetrics(size: size, style: updated.style).columns
            if TypewriterCore.layoutLines(updated.glyphs, columns: columns).last?.count == columns - 7 {
                play(.bell)
            }
        }
    }

    private func play(_ sound: TypewriterSound) {
        guard store.selected?.soundOn ?? true else { return }
        TypewriterSoundPlayer.shared.play(sound)
    }

    /// Curls the sheet while typing and lets it relax a moment after the last key.
    private func markStrike() {
        tick += 1
        let now = Date()
        lastStrike = now
        if store.curvedPaper, !curled {
            curled = true
            play(.feed)
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + 2.4) {
            if lastStrike == now, feed.isEmpty, curled {
                curled = false
                play(.feed)
            }
        }
    }

    private func copy(_ text: String) {
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(text, forType: .string)
        showFlash("Copied")
    }

    private func showFlash(_ text: String) {
        withAnimation { flash = text }
        DispatchQueue.main.asyncAfter(deadline: .now() + 2.2) {
            if flash == text { withAnimation { flash = nil } }
        }
    }

    // MARK: Export

    @MainActor
    private func export(_ note: TypewriterNote, stories: Bool) {
        let sheet = SheetExportView(note: note)
        let content: AnyView
        if stories {
            content = AnyView(
                ZStack {
                    Color(white: 0.12)
                    sheet.scaleEffect(1080 * 0.84 / note.format.size.width)
                }
                .frame(width: 1080, height: 1920)
            )
        } else {
            content = AnyView(sheet)
        }
        let renderer = ImageRenderer(content: content)
        renderer.scale = stories ? 1 : 3
        guard let image = renderer.nsImage,
              let tiff = image.tiffRepresentation,
              let bitmap = NSBitmapImageRep(data: tiff),
              let png = bitmap.representation(using: .png, properties: [:]) else {
            showFlash("Could not render the letter")
            return
        }
        let panel = NSSavePanel()
        panel.allowedContentTypes = [.png]
        panel.nameFieldStringValue = "\(note.title.replacingOccurrences(of: "/", with: "-"))\(stories ? " story" : "").png"
        if panel.runModal() == .OK, let url = panel.url {
            do {
                try png.write(to: url)
                showFlash("Saved")
            } catch {
                showFlash("Could not save: \(error.localizedDescription)")
            }
        }
    }
}

/// Builds the styled run of one typed line.
enum TypedText {
    static func attributed(_ line: [TypedGlyph], style: LetterStyle, lineIndex: Int) -> AttributedString {
        let ink = Ink.ink(style.ink)
        let (base, variation) = style.ribbon.ink
        var result = AttributedString()
        for (index, glyph) in line.enumerated() {
            var piece = AttributedString(glyph.text)
            if style.ribbon != .clean {
                piece.baselineOffset = CGFloat(glyph.jitter) * 0.3
            }
            // Each letter takes a little more or less ink, the same every time it is drawn.
            let noise = abs(sin(Double(lineIndex * 131 + index) * 12.9898) * 43758.5453).truncatingRemainder(dividingBy: 1)
            piece.foregroundColor = ink.opacity(base - variation * noise)
            if glyph.struck {
                piece.strikethroughStyle = Text.LineStyle(pattern: .solid, color: ink.opacity(0.85))
            }
            result.append(piece)
        }
        if result.characters.isEmpty { result = AttributedString(" ") }
        return result
    }
}

// MARK: - Machine parts

/// Paper: a generated sheet with mottled colour, fibres, grain and specks
/// (see PaperGrain), with soft shading toward the edges.
struct PaperTexture: View {
    let tone: PaperTone

    var body: some View {
        ZStack {
            Ink.paper(tone)
            Image(nsImage: PaperGrain.image(for: tone))
                .resizable(resizingMode: .tile)
            LinearGradient(
                stops: [
                    .init(color: .black.opacity(0.06), location: 0),
                    .init(color: .clear, location: 0.12),
                    .init(color: .clear, location: 0.88),
                    .init(color: .black.opacity(0.06), location: 1),
                ],
                startPoint: .leading, endPoint: .trailing
            )
        }
    }
}

/// The sheet's outline: flat, or curling over the platen with rounded shoulders at the top.
struct CurledSheet: Shape {
    var top: CGFloat
    var curl: CGFloat

    var animatableData: AnimatablePair<CGFloat, CGFloat> {
        get { AnimatablePair(top, curl) }
        set { top = newValue.first; curl = newValue.second }
    }

    func path(in rect: CGRect) -> Path {
        let rx = rect.width * 0.13 * curl
        let ry = rect.height * 0.24 * curl
        var path = Path()
        path.move(to: CGPoint(x: rect.minX, y: rect.maxY))
        path.addLine(to: CGPoint(x: rect.minX, y: top + ry))
        path.addCurve(
            to: CGPoint(x: rect.minX + rx, y: top),
            control1: CGPoint(x: rect.minX, y: top + ry * 0.35),
            control2: CGPoint(x: rect.minX + rx * 0.35, y: top)
        )
        path.addLine(to: CGPoint(x: rect.maxX - rx, y: top))
        path.addCurve(
            to: CGPoint(x: rect.maxX, y: top + ry),
            control1: CGPoint(x: rect.maxX - rx * 0.35, y: top),
            control2: CGPoint(x: rect.maxX, y: top + ry * 0.35)
        )
        path.addLine(to: CGPoint(x: rect.maxX, y: rect.maxY))
        path.closeSubpath()
        return path
    }
}

/// The rod the capsule rides on: chrome by default, with polished end caps.
struct Rail: View {
    let width: CGFloat
    @ObservedObject private var store = TypewriterStore.shared

    init(width: CGFloat) { self.width = width }

    private var stops: [Gradient.Stop] {
        switch store.railFinish {
        case .chrome:
            return [
                .init(color: Color(white: 0.28), location: 0),
                .init(color: Color(white: 0.97), location: 0.22),
                .init(color: Color(white: 0.72), location: 0.42),
                .init(color: Color(white: 0.35), location: 0.6),
                .init(color: Color(white: 0.78), location: 0.84),
                .init(color: Color(white: 0.3), location: 1),
            ]
        case .gunmetal:
            return [
                .init(color: Color(red: 0.16, green: 0.17, blue: 0.19), location: 0),
                .init(color: Color(red: 0.55, green: 0.57, blue: 0.62), location: 0.25),
                .init(color: Color(red: 0.25, green: 0.27, blue: 0.3), location: 0.6),
                .init(color: Color(red: 0.4, green: 0.42, blue: 0.46), location: 0.85),
                .init(color: Color(red: 0.12, green: 0.13, blue: 0.15), location: 1),
            ]
        case .brass:
            return [
                .init(color: Color(red: 0.42, green: 0.3, blue: 0.1), location: 0),
                .init(color: Color(red: 1, green: 0.93, blue: 0.68), location: 0.22),
                .init(color: Color(red: 0.8, green: 0.62, blue: 0.28), location: 0.45),
                .init(color: Color(red: 0.5, green: 0.36, blue: 0.12), location: 0.65),
                .init(color: Color(red: 0.86, green: 0.7, blue: 0.38), location: 0.86),
                .init(color: Color(red: 0.36, green: 0.25, blue: 0.08), location: 1),
            ]
        }
    }

    var body: some View {
        ZStack {
            Capsule()
                .fill(LinearGradient(stops: stops, startPoint: .top, endPoint: .bottom))
                .frame(width: width, height: 13)
            // A long soft reflection running along the rod.
            Capsule()
                .fill(LinearGradient(colors: [.clear, .white.opacity(0.55), .clear], startPoint: .leading, endPoint: .trailing))
                .frame(width: width * 0.6, height: 2)
                .offset(y: -3)
                .blendMode(.screen)
            HStack {
                endCap
                Spacer()
                endCap
            }
            .frame(width: width)
        }
        .shadow(color: .black.opacity(0.3), radius: 4, y: 3)
    }

    private var endCap: some View {
        RoundedRectangle(cornerRadius: 4)
            .fill(LinearGradient(stops: stops, startPoint: .leading, endPoint: .trailing))
            .overlay(RoundedRectangle(cornerRadius: 4).stroke(Color.black.opacity(0.35), lineWidth: 1))
            .frame(width: 16, height: 28)
    }
}

/// The capsule's body: polished wood with real grain, enamel, sea glass or brass,
/// always with a glossy highlight on top.
struct CapsuleBody: View {
    let finish: CapsuleFinish

    private var woodColours: (light: Color, dark: Color, grain: Color) {
        switch finish {
        case .cherry: return (Color(red: 0.72, green: 0.36, blue: 0.22), Color(red: 0.46, green: 0.18, blue: 0.1), Color(red: 0.32, green: 0.1, blue: 0.05))
        case .ebony: return (Color(red: 0.25, green: 0.2, blue: 0.17), Color(red: 0.1, green: 0.08, blue: 0.07), Color(red: 0.04, green: 0.03, blue: 0.03))
        default: return (Color(red: 0.6, green: 0.4, blue: 0.24), Color(red: 0.36, green: 0.22, blue: 0.12), Color(red: 0.2, green: 0.11, blue: 0.05))
        }
    }

    var body: some View {
        ZStack {
            if finish.isWood {
                let colours = woodColours
                Capsule().fill(LinearGradient(colors: [colours.light, colours.dark], startPoint: .top, endPoint: .bottom))
                // Grain: long wavy lines running the length of the capsule.
                Canvas { context, size in
                    var rng = SeededGenerator(seed: 11)
                    for line in 0..<22 {
                        let baseY = size.height * CGFloat(line) / 21
                        let amp = CGFloat.random(in: 1...3.5, using: &rng)
                        let freq = CGFloat.random(in: 0.04...0.09, using: &rng)
                        let phase = CGFloat.random(in: 0...6, using: &rng)
                        var path = Path()
                        path.move(to: CGPoint(x: 0, y: baseY))
                        for x in stride(from: 0, through: size.width, by: 3) {
                            path.addLine(to: CGPoint(x: x, y: baseY + sin(x * freq + phase) * amp))
                        }
                        context.stroke(path, with: .color(colours.grain.opacity(Double.random(in: 0.15...0.45, using: &rng))),
                                       lineWidth: CGFloat.random(in: 0.5...1.6, using: &rng))
                    }
                }
                .clipShape(Capsule())
            } else {
                Capsule().fill(LinearGradient(colors: enamel, startPoint: .top, endPoint: .bottom))
            }
            // Varnish: a glossy band on top and a faint rim light below.
            Capsule()
                .fill(LinearGradient(colors: [.white.opacity(finish == .ebony ? 0.35 : 0.5), .white.opacity(0)], startPoint: .top, endPoint: .center))
                .padding(.horizontal, 8)
                .padding(.top, 2)
                .padding(.bottom, 18)
            Capsule()
                .stroke(LinearGradient(colors: [.white.opacity(0.35), .black.opacity(0.35)], startPoint: .top, endPoint: .bottom), lineWidth: 1)
        }
    }

    private var enamel: [Color] {
        switch finish {
        case .seaGlass: return [Color(red: 0.7, green: 0.82, blue: 0.78), Color(red: 0.45, green: 0.6, blue: 0.56)]
        case .brass: return [Color(red: 0.95, green: 0.82, blue: 0.5), Color(red: 0.62, green: 0.45, blue: 0.16)]
        default: return [Color(red: 0.97, green: 0.95, blue: 0.91), Color(red: 0.82, green: 0.79, blue: 0.73)]
        }
    }
}

/// The typing head: a cream capsule with three lights and a type guide above it that
/// marks where the next letter lands. The first light turns amber while typing, and the
/// guide kicks on every strike.
struct CapsuleHead: View {
    let typing: Bool
    let showCursor: Bool
    let tick: Int
    @ObservedObject private var store = TypewriterStore.shared
    @State private var kick = false
    @State private var blink = true

    private let blinkTimer = Timer.publish(every: 0.6, on: .main, in: .common).autoconnect()

    var body: some View {
        VStack(spacing: 0) {
            ZStack(alignment: .top) {
                VStack(spacing: 0) {
                    RoundedRectangle(cornerRadius: 1.5)
                        .fill(Color(red: 0.24, green: 0.25, blue: 0.27))
                        .frame(width: 22, height: 4)
                    Rectangle()
                        .fill(LinearGradient(colors: [Color(white: 0.55), Color(white: 0.3)], startPoint: .leading, endPoint: .trailing))
                        .frame(width: 3.5, height: 22)
                    RoundedRectangle(cornerRadius: 1)
                        .fill(Color(red: 0.24, green: 0.25, blue: 0.27))
                        .frame(width: 26, height: 3)
                }
                if showCursor {
                    // Red underline where the next letter lands.
                    Rectangle()
                        .fill(Ink.cursor)
                        .frame(width: 16, height: 2)
                        .offset(y: -5)
                        .opacity(typing || blink ? 1 : 0)
                }
            }
            .offset(y: kick ? -3 : 0)

            ZStack {
                CapsuleBody(finish: store.capsuleFinish)
                HStack(spacing: 7) {
                    light(typing ? Color(red: 0.96, green: 0.62, blue: 0.2) : Ink.brandLight)
                    // The maker's name, engraved into the capsule.
                    Text("notype")
                        .font(.custom("EB Garamond", size: 13).weight(.medium))
                        .foregroundStyle(store.capsuleFinish.isWood || store.capsuleFinish == .brass
                                         ? Color(red: 1, green: 0.95, blue: 0.84).opacity(0.78)
                                         : Ink.text.opacity(0.55))
                        .shadow(color: .black.opacity(0.45), radius: 0, x: 0, y: -0.6)
                }
            }
            .frame(width: 104, height: 42)
            .shadow(color: .black.opacity(0.25), radius: 7, y: 5)
        }
        .offset(y: -15)
        .contentShape(Rectangle())
        .onReceive(blinkTimer) { _ in blink.toggle() }
        .onChange(of: tick) { _ in
            withAnimation(.easeOut(duration: 0.04)) { kick = true }
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.05) {
                withAnimation(.easeIn(duration: 0.08)) { kick = false }
            }
        }
    }

    private func light(_ color: Color) -> some View {
        Circle()
            .fill(color)
            .frame(width: 6, height: 6)
            .shadow(color: color.opacity(0.6), radius: 1.5)
    }
}

/// Night light: the paper stays as it is and the room around it goes dark, except for
/// one soft beam rising from the capsule over the lines being written. Drawn on a Canvas
/// so the beam sits exactly at `apex`, in window coordinates.
struct LampLight: View {
    let apex: CGPoint
    let warmth: Double
    let intensity: Double
    let beam: Double

    /// White with a faint green cast, like a banker's lamp; warmth adds a little gold.
    private var lightColor: Color {
        Color(red: 0.9 + warmth * 0.08, green: 1, blue: 0.86 - warmth * 0.3)
    }

    var body: some View {
        Canvas { context, size in
            // A fan of light from the bulb: brightest on the line being typed,
            // fading as it spreads up the page.
            let reach = 170 + beam * 230
            let spread = reach * (0.9 + beam * 0.5)
            let shape = beamShape(reach: reach, spread: spread)
            let falloff = Gradient(stops: [
                .init(color: .white, location: 0),
                .init(color: .white.opacity(0.85), location: 0.35),
                .init(color: .white.opacity(0), location: 1),
            ])
            let full = Path(CGRect(origin: .zero, size: size))

            // Darkness, with the beam cut out of it softly.
            context.drawLayer { dark in
                dark.fill(full, with: .color(.black.opacity(0.78 + intensity * 0.2)))
                dark.blendMode = .destinationOut
                dark.drawLayer { cut in
                    cut.addFilter(.blur(radius: 22))
                    cut.fill(shape, with: .radialGradient(falloff, center: apex, startRadius: 0, endRadius: reach * 1.1))
                }
            }
            // Warm tint inside the beam.
            context.drawLayer { tint in
                tint.blendMode = .multiply
                tint.addFilter(.blur(radius: 30))
                tint.fill(shape, with: .radialGradient(
                    Gradient(colors: [lightColor.opacity(0.55), lightColor.opacity(0)]),
                    center: apex, startRadius: 0, endRadius: reach * 1.1))
            }
            // The bulb, tucked into the type guide.
            context.drawLayer { bulb in
                bulb.addFilter(.blur(radius: 6))
                bulb.fill(Path(ellipseIn: CGRect(x: apex.x - 8, y: apex.y - 8, width: 16, height: 16)),
                          with: .color(lightColor))
            }
        }
    }

    /// A wide fan opening upward from the bulb, with a pool along the line being typed.
    private func beamShape(reach: CGFloat, spread: CGFloat) -> Path {
        var path = Path()
        path.move(to: CGPoint(x: apex.x - 10, y: apex.y + 6))
        path.addLine(to: CGPoint(x: apex.x - spread, y: apex.y - reach * 0.75))
        path.addQuadCurve(
            to: CGPoint(x: apex.x + spread, y: apex.y - reach * 0.75),
            control: CGPoint(x: apex.x, y: apex.y - reach * 1.35)
        )
        path.addLine(to: CGPoint(x: apex.x + 10, y: apex.y + 6))
        path.closeSubpath()
        path.addEllipse(in: CGRect(x: apex.x - spread * 0.75, y: apex.y - 55, width: spread * 1.5, height: 75))
        return path
    }
}

/// A small pressed flower: five petals around a centre.
struct FlowerMark: View {
    let flower: Flower
    var size: CGFloat = 14

    var body: some View {
        ZStack {
            if flower == .none {
                Circle().stroke(Ink.text.opacity(0.6), lineWidth: 1)
                Path { p in
                    p.move(to: CGPoint(x: size * 0.25, y: size * 0.75))
                    p.addLine(to: CGPoint(x: size * 0.75, y: size * 0.25))
                }
                .stroke(Ink.text.opacity(0.6), lineWidth: 1)
            } else {
                ForEach(0..<5) { i in
                    Ellipse()
                        .fill(Ink.flower(flower))
                        .frame(width: size * 0.42, height: size * 0.5)
                        .offset(y: -size * 0.25)
                        .rotationEffect(.degrees(Double(i) * 72))
                }
                Circle()
                    .fill(Color(red: 0.95, green: 0.8, blue: 0.3))
                    .frame(width: size * 0.3, height: size * 0.3)
            }
        }
        .frame(width: size, height: size)
    }
}

/// A typewriter-style checkbox: [x] or [ ].
struct TypedCheck: View {
    let isOn: Bool

    var body: some View {
        Text(isOn ? "[x]" : "[ ]")
            .font(.custom(Ink.uiFont, size: 14).weight(.semibold))
            .foregroundStyle(isOn ? Color(red: 0.12, green: 0.2, blue: 0.55) : Ink.text.opacity(0.6))
    }
}

// MARK: - Letter settings

/// "Settings" for the open letter: paper and ink, flower bookmark, typing sound, sharing.
struct LetterSettingsSheet: View {
    @ObservedObject var store = TypewriterStore.shared
    @Binding var isPresented: Bool
    let export: (Bool) -> Void
    let copyText: () -> Void
    let deleteLetter: () -> Void
    @State private var query = ""

    private func shows(_ title: String) -> Bool {
        query.isEmpty || title.localizedCaseInsensitiveContains(query)
    }

    var body: some View {
        let note = store.selected ?? TypewriterNote()
        VStack(alignment: .leading, spacing: 0) {
            ZStack {
                Text("This letter").font(.custom(Ink.headFont, size: 20)).kerning(2)
                HStack {
                    Spacer()
                    Button("Done") { isPresented = false }
                        .buttonStyle(.plain)
                        .font(.custom(Ink.uiFont, size: 14))
                        .keyboardShortcut(.cancelAction)
                }
            }
            .padding(.bottom, 18)

            TextField("Search…", text: $query)
                .textFieldStyle(.plain)
                .font(.custom(Ink.uiFont, size: 13))
                .padding(.vertical, 8)
                .overlay(alignment: .bottom) { Rectangle().fill(Ink.text.opacity(0.2)).frame(height: 1) }
                .padding(.bottom, 18)

            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    SectionHeader(title: "Paper, ink & marks")

                    if shows("Paper & ink") {
                        SettingRow(title: "Paper & ink", subtitle: note.style.summary)
                        VStack(alignment: .leading, spacing: 10) {
                            choice("Paper", PaperTone.allCases, note.style.paper, \.label) { v in store.updateSelected { $0.style.paper = v } }
                            choice("Ink", InkColor.allCases, note.style.ink, \.label) { v in store.updateSelected { $0.style.ink = v } }
                            choice("Ribbon", Ribbon.allCases, note.style.ribbon, \.label) { v in store.updateSelected { $0.style.ribbon = v } }
                            choice("Size", TypeScale.allCases, note.style.scale, \.label) { v in store.updateSelected { $0.style.scale = v } }
                            choice("Margin", PageMargin.allCases, note.style.margin, \.label) { v in store.updateSelected { $0.style.margin = v } }
                        }
                        .padding(.bottom, 14)
                        RowDivider()
                    }

                    if shows("Pressed flower") {
                        SettingRow(title: "Pressed flower", subtitle: "Marks this letter in your Notype list", trailing: nil)
                        HStack(spacing: 16) {
                            ForEach(Flower.allCases) { flower in
                                Button {
                                    store.updateSelected { $0.flower = flower }
                                } label: {
                                    FlowerMark(flower: flower, size: 22)
                                        .padding(6)
                                        .overlay(Circle().stroke(Ink.text.opacity(note.flower == flower ? 0.7 : 0), lineWidth: 1.2))
                                }
                                .buttonStyle(.plain)
                                .help(flower.label)
                            }
                        }
                        .padding(.bottom, 14)
                        RowDivider()
                    }

                    if shows("Stamp") {
                        SettingRow(title: "Stamp", subtitle: "Pressed onto the corner of this letter", trailing: nil)
                        HStack(spacing: 12) {
                            ForEach(LetterStamp.allCases) { stamp in
                                Button { store.updateSelected { $0.stamp = stamp } } label: {
                                    Text(stamp.label)
                                        .font(.custom(Ink.uiFont, size: 12).weight(note.stamp == stamp ? .bold : .regular))
                                        .underline(note.stamp == stamp)
                                }
                                .buttonStyle(.plain)
                            }
                        }
                        .padding(.bottom, 14)
                        RowDivider()
                    }

                    if shows("Printed margin") {
                        Button { store.updateSelected { $0.style.printedMargin.toggle() } } label: {
                            SettingRow(title: "Printed margin", subtitle: "A thin red rule down the left of the sheet",
                                       trailing: AnyView(TypedCheck(isOn: note.style.printedMargin)))
                        }
                        .buttonStyle(.plain)
                        RowDivider()
                    }

                    if shows("Typing sound") {
                        Button { store.updateSelected { $0.soundOn.toggle() } } label: {
                            SettingRow(title: "Typing sound", subtitle: note.soundOn ? "On for this letter" : "Off for this letter",
                                       trailing: AnyView(TypedCheck(isOn: note.soundOn)))
                        }
                        .buttonStyle(.plain)
                        RowDivider()
                    }

                    if shows("Save or share this letter") {
                        Menu {
                            Button("Save as Image…") { export(false) }
                            Button("Save for Stories (1080 × 1920)…") { export(true) }
                            Button("Copy Text") { copyText() }
                        } label: {
                            SettingRow(title: "Save or share this letter", subtitle: "This letter as a page to save or share",
                                       trailing: AnyView(Image(systemName: "arrow.right")))
                        }
                        .menuStyle(.borderlessButton)
                        .menuIndicator(.hidden)
                        RowDivider()
                    }

                    if shows("Delete this letter") {
                        Button(action: deleteLetter) {
                            SettingRow(title: "Delete this letter", subtitle: "It waits in Recently Deleted for 30 days")
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
        }
        .foregroundStyle(Ink.text)
        .padding(28)
        .frame(width: 520, height: 600)
        .background(PaperTexture(tone: .cream))
    }

    private func choice<Option: Identifiable & Equatable>(
        _ title: String, _ options: [Option], _ current: Option,
        _ label: KeyPath<Option, String>, choose: @escaping (Option) -> Void
    ) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 10) {
            Text(title)
                .font(.custom(Ink.uiFont, size: 11))
                .foregroundStyle(Ink.text.opacity(0.6))
                .frame(width: 54, alignment: .leading)
            ForEach(options) { option in
                Button {
                    choose(option)
                } label: {
                    Text(option[keyPath: label].replacingOccurrences(of: " ribbon", with: ""))
                        .font(.custom(Ink.uiFont, size: 12).weight(option == current ? .bold : .regular))
                        .underline(option == current)
                }
                .buttonStyle(.plain)
            }
        }
    }
}

struct SectionHeader: View {
    let title: String
    var subtitle: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(title.uppercased())
                .font(.custom(Ink.uiFont, size: 12))
                .kerning(2.2)
                .foregroundStyle(Ink.text.opacity(0.75))
            if let subtitle {
                Text(subtitle).font(.custom(Ink.uiFont, size: 11)).foregroundStyle(Ink.text.opacity(0.6))
            }
        }
        .padding(.top, 8)
        .padding(.bottom, 10)
    }
}

struct SettingRow: View {
    let title: String
    var subtitle: String?
    var trailing: AnyView? = AnyView(Image(systemName: "chevron.right").font(.system(size: 12)))
    var icon: String?

    var body: some View {
        HStack(alignment: .center, spacing: 14) {
            if let icon {
                Image(systemName: icon)
                    .font(.system(size: 15, weight: .light))
                    .frame(width: 22)
                    .foregroundStyle(Ink.text.opacity(0.75))
            }
            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(.custom(Ink.uiFont, size: 16)).kerning(0.6)
                if let subtitle {
                    Text(subtitle)
                        .font(.custom(Ink.uiFont, size: 11))
                        .foregroundStyle(Ink.text.opacity(0.62))
                        .multilineTextAlignment(.leading)
                }
            }
            Spacer(minLength: 12)
            trailing
        }
        .padding(.vertical, 11)
        .contentShape(Rectangle())
    }
}

struct RowDivider: View {
    var body: some View {
        Rectangle().fill(Ink.text.opacity(0.13)).frame(height: 1)
    }
}

// MARK: - Export sheet

/// One printable sheet (A4) with the letter's text, in its paper and ink.
struct SheetExportView: View {
    let note: TypewriterNote

    var body: some View {
        let size = note.format.size
        let fontSize: CGFloat = 11 * note.style.scale.factor
        let margin = size.width * 0.12
        let columns = Int((size.width - margin * 2) / Ink.advance(at: fontSize))
        let lines = TypewriterCore.layoutLines(note.glyphs, columns: columns)
        ZStack(alignment: .topLeading) {
            SheetDecor(note: note, margin: margin)
            if note.stamp != .none {
                StampMark(stamp: note.stamp, date: note.createdAt)
                    .scaleEffect(0.8)
                    .rotationEffect(.degrees(-7))
                    .position(x: size.width - 100, y: 80)
            }
            VStack(alignment: .leading, spacing: 0) {
                ForEach(Array(lines.enumerated()), id: \.offset) { index, line in
                    if line.count == 1, let block = note.block(line[0].block) {
                        let width = size.width - margin * 2
                        BlockView(block: block, style: note.style, fontSize: fontSize, width: width, room: size.height * 0.42)
                            .frame(height: BlockView.height(of: block, fontSize: fontSize, width: width, room: size.height * 0.42))
                    } else {
                        Text(TypedText.attributed(line, style: note.style, lineIndex: index))
                            .font(.custom(Ink.typeFont, size: fontSize))
                            .lineLimit(1)
                            .fixedSize()
                            .shadow(color: Ink.ink(note.style.ink).opacity(0.3), radius: 0.4)
                            .frame(height: fontSize * 1.5, alignment: .bottomLeading)
                    }
                }
            }
            .padding(.leading, margin)
            .padding(.top, margin)
        }
        .frame(width: size.width, height: size.height)
        .clipped()
    }
}

// MARK: - Keyboard

/// A focusable view that turns key presses into typewriter strikes.
struct KeyCatcher: NSViewRepresentable {
    enum Event {
        case text(String)
        case backspace
        case paste
        case copy
        case escape
    }

    let onKey: (Event) -> Void

    func makeNSView(context: Context) -> CatcherView {
        let view = CatcherView()
        view.onKey = onKey
        DispatchQueue.main.async { view.window?.makeFirstResponder(view) }
        return view
    }

    func updateNSView(_ view: CatcherView, context: Context) {
        view.onKey = onKey
    }

    final class CatcherView: NSView {
        var onKey: ((Event) -> Void)?
        private var clickMonitor: Any?

        override var acceptsFirstResponder: Bool { true }

        override func viewDidMoveToWindow() {
            super.viewDidMoveToWindow()
            if let clickMonitor { NSEvent.removeMonitor(clickMonitor) }
            clickMonitor = nil
            guard window != nil else { return }
            window?.makeFirstResponder(self)
            // Clicking the paper returns focus to the typewriter,
            // unless the click lands on a control that wants it.
            clickMonitor = NSEvent.addLocalMonitorForEvents(matching: .leftMouseUp) { [weak self] event in
                guard let self, let window = self.window, event.window === window else { return event }
                let responder = window.firstResponder
                if responder == nil || responder === window || !(responder is NSTextView || responder is NSControl) {
                    DispatchQueue.main.async { window.makeFirstResponder(self) }
                }
                return event
            }
        }

        override func viewWillMove(toWindow newWindow: NSWindow?) {
            if newWindow == nil, let clickMonitor {
                NSEvent.removeMonitor(clickMonitor)
                self.clickMonitor = nil
            }
            super.viewWillMove(toWindow: newWindow)
        }

        override func performKeyEquivalent(with event: NSEvent) -> Bool {
            guard window?.firstResponder === self else { return super.performKeyEquivalent(with: event) }
            let flags = event.modifierFlags.intersection(.deviceIndependentFlagsMask)
            guard flags == .command, let key = event.charactersIgnoringModifiers?.lowercased() else {
                return super.performKeyEquivalent(with: event)
            }
            switch key {
            case "v": onKey?(.paste); return true
            case "c": onKey?(.copy); return true
            default: return super.performKeyEquivalent(with: event)
            }
        }

        override func keyDown(with event: NSEvent) {
            let flags = event.modifierFlags.intersection(.deviceIndependentFlagsMask)
            if flags.contains(.command) || flags.contains(.control) {
                if flags == .command, event.charactersIgnoringModifiers?.lowercased() == "v" { onKey?(.paste); return }
                super.keyDown(with: event)
                return
            }
            switch event.keyCode {
            case 51, 117: onKey?(.backspace)                  // Delete, Forward Delete
            case 36, 76: onKey?(.text("\n"))                  // Return, Enter
            case 48: onKey?(.text("    "))                    // Tab
            case 53: onKey?(.escape)                          // Escape
            case 123, 124, 125, 126: break                    // Arrows: a typewriter has none
            default:
                guard let characters = event.characters, !characters.isEmpty,
                      characters.unicodeScalars.allSatisfy({ !CharacterSet.controlCharacters.contains($0) })
                else { return }
                onKey?(.text(characters))
            }
        }
    }
}

// MARK: - History

/// Everything dictated with Notype, newest first.
struct HistoryView: View {
    @EnvironmentObject var appState: AppState
    @Binding var isPresented: Bool
    @State private var query = ""
    let putOnPage: (String) -> Void

    private var items: [PipelineHistoryItem] {
        let all = appState.pipelineHistory.filter { !$0.postProcessedTranscript.isEmpty || !$0.rawTranscript.isEmpty }
        guard !query.isEmpty else { return all }
        return all.filter {
            $0.postProcessedTranscript.localizedCaseInsensitiveContains(query)
                || $0.rawTranscript.localizedCaseInsensitiveContains(query)
                || ($0.contextAppName ?? "").localizedCaseInsensitiveContains(query)
        }
    }

    private var grouped: [(day: Date, items: [PipelineHistoryItem])] {
        let calendar = Calendar.current
        let groups = Dictionary(grouping: items) { calendar.startOfDay(for: $0.timestamp) }
        return groups.keys.sorted(by: >).map { day in
            (day, groups[day]!.sorted { $0.timestamp > $1.timestamp })
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            ZStack {
                Text("Dictation history").font(.custom(Ink.uiFont, size: 18))
                HStack {
                    Spacer()
                    Button("Done") { isPresented = false }
                        .buttonStyle(.plain)
                        .font(.custom(Ink.uiFont, size: 14))
                        .keyboardShortcut(.cancelAction)
                }
            }
            .padding(.bottom, 16)
            TextField("Find something you said…", text: $query)
                .textFieldStyle(.plain)
                .font(.custom(Ink.uiFont, size: 13))
                .padding(.vertical, 8)
                .overlay(alignment: .bottom) { Rectangle().fill(Ink.text.opacity(0.2)).frame(height: 1) }
                .padding(.bottom, 12)

            if items.isEmpty {
                VStack(spacing: 8) {
                    Text(query.isEmpty ? "Nothing dictated yet." : "No matches.")
                        .font(.custom(Ink.uiFont, size: 15))
                    Text("Everything you say with Notype shows up here.")
                        .font(.custom(Ink.uiFont, size: 11)).foregroundStyle(Ink.text.opacity(0.6))
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                ScrollView {
                    VStack(alignment: .leading, spacing: 0) {
                        ForEach(grouped, id: \.day) { group in
                            SectionHeader(title: dayTitle(group.day))
                            ForEach(group.items) { item in
                                row(item)
                                RowDivider()
                            }
                        }
                    }
                }
            }
        }
        .foregroundStyle(Ink.text)
        .padding(28)
        .frame(width: 640, height: 580)
        .background(PaperTexture(tone: .cream))
    }

    private func text(of item: PipelineHistoryItem) -> String {
        item.postProcessedTranscript.isEmpty ? item.rawTranscript : item.postProcessedTranscript
    }

    private func row(_ item: PipelineHistoryItem) -> some View {
        HStack(alignment: .top, spacing: 12) {
            Text(item.timestamp.formatted(date: .omitted, time: .shortened))
                .font(.custom(Ink.uiFont, size: 11))
                .foregroundStyle(Ink.text.opacity(0.6))
                .frame(width: 62, alignment: .leading)
            VStack(alignment: .leading, spacing: 4) {
                Text(text(of: item))
                    .font(.custom(Ink.uiFont, size: 13))
                    .textSelection(.enabled)
                if let app = item.contextAppName, !app.isEmpty {
                    Text(app).font(.custom(Ink.uiFont, size: 10)).foregroundStyle(Ink.text.opacity(0.55))
                }
            }
            Spacer(minLength: 8)
            Button {
                NSPasteboard.general.clearContents()
                NSPasteboard.general.setString(text(of: item), forType: .string)
            } label: { Image(systemName: "doc.on.doc") }
            .buttonStyle(.plain)
            .help("Copy")
            Button {
                putOnPage(text(of: item))
            } label: { Image(systemName: "text.badge.plus") }
            .buttonStyle(.plain)
            .help("Type it onto a letter")
        }
        .padding(.vertical, 10)
    }

    private func dayTitle(_ day: Date) -> String {
        let calendar = Calendar.current
        if calendar.isDateInToday(day) { return "Today" }
        if calendar.isDateInYesterday(day) { return "Yesterday" }
        return day.formatted(date: .complete, time: .omitted)
    }
}


/// "listening…" while you speak, "writing…" while Notype shapes it, with breathing dots.
struct ListeningMark: View {
    let composing: Bool
    let onNight: Bool
    @State private var phase = 0
    private let timer = Timer.publish(every: 0.35, on: .main, in: .common).autoconnect()

    var body: some View {
        HStack(spacing: 6) {
            Circle()
                .fill(composing ? Color(red: 0.96, green: 0.62, blue: 0.2) : Ink.brandLight)
                .frame(width: 7, height: 7)
                .scaleEffect(phase % 2 == 0 ? 1 : 0.6)
                .animation(.easeInOut(duration: 0.35), value: phase)
            Text((composing ? "writing" : "listening") + String(repeating: ".", count: phase % 4))
                .font(.custom(Ink.uiFont, size: 12))
                .foregroundStyle((onNight ? Color.white : Ink.text).opacity(0.6))
                .frame(width: 90, alignment: .leading)
        }
        .onReceive(timer) { _ in phase += 1 }
    }
}
