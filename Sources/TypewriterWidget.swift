import AppKit
import Combine
import SwiftUI

/// A borderless floating panel that can take keyboard focus.
final class MiniTypewriterPanel: NSPanel {
    override var canBecomeKey: Bool { true }
    override var canBecomeMain: Bool { false }
}

/// Shows and hides the floating mini typewriter as the Desk setting changes, and keeps
/// track of whether it is the Notype surface in front.
@MainActor
final class MiniTypewriterController {
    private var panel: MiniTypewriterPanel?
    private var cancellables = Set<AnyCancellable>()
    private let appState: AppState

    init(appState: AppState) {
        self.appState = appState
        TypewriterStore.shared.$showWidget
            .removeDuplicates()
            .receive(on: DispatchQueue.main)
            .sink { [weak self] show in show ? self?.show() : self?.hide() }
            .store(in: &cancellables)
    }

    private func show() {
        if let panel {
            panel.orderFrontRegardless()
            return
        }
        _ = TypewriterStore.shared.quickLetterID // create the Quick letter before drawing it
        let size = NSSize(width: 380, height: 236)
        let panel = MiniTypewriterPanel(
            contentRect: NSRect(origin: .zero, size: size),
            // Non-activating: floats over full-screen apps and takes typing without
            // bringing the rest of Notype forward.
            styleMask: [.borderless, .resizable, .nonactivatingPanel],
            backing: .buffered,
            defer: false
        )
        panel.level = .floating
        panel.becomesKeyOnlyIfNeeded = false
        panel.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
        panel.isOpaque = false
        panel.backgroundColor = .clear
        panel.hasShadow = true
        panel.isMovableByWindowBackground = true
        panel.isReleasedWhenClosed = false
        // Panels hide when their app is in the background by default; this one stays on the desktop.
        panel.hidesOnDeactivate = false
        panel.minSize = NSSize(width: 300, height: 200)
        panel.contentView = NSHostingView(rootView: MiniTypewriterView().environmentObject(appState))
        panel.setFrameAutosaveName("NotypeMiniTypewriter")
        if !panel.setFrameUsingName("NotypeMiniTypewriter"), let screen = NSScreen.main {
            let visible = screen.visibleFrame
            panel.setFrameOrigin(NSPoint(x: visible.maxX - size.width - 28, y: visible.minY + 28))
        }

        NotificationCenter.default.addObserver(forName: NSWindow.didBecomeKeyNotification, object: panel, queue: .main) { _ in
            Task { @MainActor in TypewriterStore.shared.activeSurface = .widget }
        }
        NotificationCenter.default.addObserver(forName: NSWindow.didResignKeyNotification, object: panel, queue: .main) { _ in
            Task { @MainActor in
                if TypewriterStore.shared.activeSurface == .widget { TypewriterStore.shared.activeSurface = .none }
            }
        }
        panel.orderFrontRegardless()
        self.panel = panel
    }

    private func hide() {
        panel?.orderOut(nil)
        panel = nil
        if TypewriterStore.shared.activeSurface == .widget { TypewriterStore.shared.activeSurface = .none }
    }
}

/// The floating mini typewriter: a small card of paper with the rod and capsule. Click it and
/// type, or dictate while it is in front; the words land on the Quick letter.
struct MiniTypewriterView: View {
    @ObservedObject var store = TypewriterStore.shared
    @EnvironmentObject private var appState: AppState
    @State private var tick = 0
    @State private var hovering = false
    @State private var feed: [Character] = []
    @State private var feeding = false

    private var letterID: UUID { store.quickLetterID }

    var body: some View {
        let note = store.letter(letterID) ?? TypewriterNote()
        GeometryReader { geo in
            let fontSize: CGFloat = 14
            let margin: CGFloat = 26
            let columns = max(10, Int((geo.size.width - margin * 2) / Ink.advance(at: fontSize)))
            let lines = TypewriterCore.layoutLines(note.glyphs, columns: columns)
            let lastLine = lines.last.map { $0.map(\.text).joined() } ?? ""
            let railY = geo.size.height - 46
            let guideX = margin + Ink.width(of: lastLine, size: fontSize) + 4

            ZStack(alignment: .topLeading) {
                PaperTexture(tone: note.style.paper)

                // Header: wordmark, and buttons that appear on hover.
                HStack(spacing: 8) {
                    Text("notype")
                        .font(.custom("EB Garamond", size: 17).weight(.medium))
                        .foregroundStyle(Ink.cursor)
                    Text("QUICK LETTER")
                        .font(.custom(Ink.uiFont, size: 9))
                        .kerning(2)
                        .foregroundStyle(Ink.text.opacity(0.5))
                    Spacer()
                    if hovering {
                        Button {
                            NotificationCenter.default.post(name: .showTypewriter, object: nil)
                            store.selectedID = letterID
                        } label: { Image(systemName: "arrow.up.left.and.arrow.down.right") }
                            .buttonStyle(.plain)
                            .help("Open in the typewriter")
                        Button { store.showWidget = false } label: { Image(systemName: "xmark") }
                            .buttonStyle(.plain)
                            .help("Hide the mini typewriter")
                    }
                }
                .font(.system(size: 11, weight: .medium))
                .foregroundStyle(Ink.text.opacity(0.7))
                .padding(.horizontal, 16)
                .padding(.top, 12)

                // The last few lines, the newest just above the type guide.
                VStack(alignment: .leading, spacing: 0) {
                    ForEach(Array(lines.suffix(4).enumerated()), id: \.offset) { index, line in
                        if line.count == 1, let block = note.block(line[0].block) {
                            Text(block.kind == .diagram ? "✎ Diagram · open to view" : block.kind == .table ? "▦ Table · open to view" : block.text.uppercased())
                                .font(.custom(Ink.typeFont, size: fontSize * 0.9))
                                .foregroundStyle(Ink.ink(note.style.ink).opacity(0.7))
                                .frame(height: fontSize * 1.5, alignment: .bottomLeading)
                        } else {
                            Text(TypedText.attributed(line, style: note.style, lineIndex: index))
                                .font(.custom(Ink.typeFont, size: fontSize))
                                .lineLimit(1)
                                .fixedSize()
                                .shadow(color: Ink.ink(note.style.ink).opacity(0.3), radius: 0.5)
                                .frame(height: fontSize * 1.5, alignment: .bottomLeading)
                        }
                    }
                }
                .padding(.leading, margin)
                .frame(width: geo.size.width, height: railY - 22, alignment: .bottomLeading)

                if note.glyphs.isEmpty && !listening {
                    Text("Click here and type, or hold your key and speak…")
                        .font(.custom(Ink.uiFont, size: 12))
                        .foregroundStyle(Ink.text.opacity(0.45))
                        .position(x: geo.size.width / 2, y: railY - 40)
                }

                if listening {
                    ListeningMark(composing: appState.isTranscribing, onNight: false)
                        .position(x: min(guideX + 60, geo.size.width - 70), y: railY - 34)
                }

                Rail(width: geo.size.width)
                    .scaleEffect(y: 0.8)
                    .position(x: geo.size.width / 2, y: railY)
                CapsuleHead(typing: listening, showCursor: true, tick: tick)
                    .scaleEffect(0.62)
                    .position(x: min(max(guideX, 36), geo.size.width - 36), y: railY)
                    .animation(.interpolatingSpring(stiffness: 260, damping: 24), value: lastLine.count)

                KeyCatcher(onKey: handleKey)
                    .frame(width: 1, height: 1)
                    .opacity(0.01)
            }
            .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 18, style: .continuous).stroke(Color.black.opacity(0.12), lineWidth: 1))
        }
        .onHover { hovering = $0 }
        .onReceive(NotificationCenter.default.publisher(for: .typewriterCompose)) { notification in
            guard store.activeSurface == .widget, let composed = notification.object as? ComposedLetter else { return }
            receive(composed)
        }
    }

    private var listening: Bool {
        store.activeSurface == .widget && (appState.isRecording || appState.isTranscribing)
    }

    // MARK: Typing

    private func handleKey(_ event: KeyCatcher.Event) {
        switch event {
        case .text(let text):
            for character in TypewriterCore.normalized(text) { strike(character, quiet: text.count > 1) }
        case .backspace:
            store.updateLetter(letterID) { note in
                let removedBlock = note.glyphs.last?.block
                TypewriterCore.backspace(&note.glyphs, mode: store.correctionMode)
                if let removedBlock { note.blocks.removeAll { $0.id == removedBlock } }
            }
            TypewriterSoundPlayer.shared.play(.backspace)
            tick += 1
        case .paste:
            if let text = NSPasteboard.general.string(forType: .string) { pasteNow(text) }
        case .copy:
            if let note = store.letter(letterID) {
                NSPasteboard.general.clearContents()
                NSPasteboard.general.setString(note.plainText, forType: .string)
            }
        case .escape:
            NSApp.keyWindow?.resignKey()
        }
    }

    private func strike(_ character: Character, quiet: Bool) {
        guard let note = store.letter(letterID),
              character == "\n" || note.characterCount < TypewriterCore.characterLimit else { return }
        store.updateLetter(letterID) { TypewriterCore.type(String(character), into: &$0.glyphs) }
        tick += 1
        guard !quiet || character == "\n" else { return }
        switch character {
        case "\n": TypewriterSoundPlayer.shared.play(.return)
        case " ": TypewriterSoundPlayer.shared.play(.space)
        default: TypewriterSoundPlayer.shared.play(.key)
        }
    }

    /// Pasted text lands at once with a single soft key, never letter by letter.
    private func pasteNow(_ text: String) {
        guard !text.isEmpty else { return }
        var typed = 0
        store.updateLetter(letterID) { typed = TypewriterCore.paste(text, into: &$0.glyphs).typed }
        guard typed > 0 else { return }
        tick += 1
        TypewriterSoundPlayer.shared.play(.key)
    }

    /// Types text out letter by letter, a soft key every third letter.
    private func queue(_ text: String) {
        feed += Array(TypewriterCore.normalized(text))
        guard !feeding else { return }
        feeding = true
        step(0)
    }

    private func step(_ index: Int) {
        guard !feed.isEmpty else {
            feeding = false
            return
        }
        strike(feed.removeFirst(), quiet: index % 3 != 0)
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.018) { step(index + 1) }
    }

    /// A dictation lands on the Quick letter: text types out; titles, tables and diagrams
    /// are kept on the letter and shown in full in the typewriter.
    private func receive(_ composed: ComposedLetter) {
        let hasBlocks = composed.pieces.contains { if case .block = $0 { return true } else { return false } }
        guard hasBlocks else {
            for case .text(let text) in composed.pieces { queue(spaced(text)) }
            return
        }
        // With a table or diagram in the mix, everything lands at once, in spoken order.
        TypewriterSoundPlayer.shared.play(.feed)
        for piece in composed.pieces {
            switch piece {
            case .text(let text):
                for character in TypewriterCore.normalized(spaced(text)) { strike(character, quiet: true) }
            case .block(let block):
                store.updateLetter(letterID) { note in
                    note.blocks.append(block)
                    note.glyphs.append(TypedGlyph(text: TypedGlyph.blockPlaceholder, block: block.id))
                }
            }
        }
    }

    private func spaced(_ text: String) -> String {
        let last = store.letter(letterID)?.glyphs.last
        let needsSpace = last.map { !$0.isNewline && !$0.isBlock } ?? false
        return (needsSpace ? " " : "") + text
    }
}
