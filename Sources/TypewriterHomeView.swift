import AppKit
import SwiftUI

/// Letters (the list of letters) and Desk (settings), with the tab bar at the bottom.
/// The rail and capsule rest across the middle of both, as on the machine itself.
struct HomeView: View {
    @ObservedObject var store = TypewriterStore.shared
    @Binding var screen: TypewriterScreen
    @Binding var showHistory: Bool
    /// Opens a letter (nil = new), optionally typing text onto it.
    let openLetter: (UUID?, String?) -> Void

    @State private var query = ""
    @State private var studioPage: StudioPage?

    var body: some View {
        GeometryReader { geo in
            ZStack(alignment: .topLeading) {
                PaperTexture(tone: .cream)

                ScrollView {
                    VStack(alignment: .leading, spacing: 0) {
                        if screen == .studio {
                            StudioView(page: $studioPage, showHistory: $showHistory)
                        } else {
                            boxList
                        }
                    }
                    .padding(.horizontal, max(32, geo.size.width * 0.12))
                    .padding(.top, 56)
                    .padding(.bottom, 120)
                    .frame(maxWidth: .infinity, alignment: .leading)
                }

                if store.showMachine {
                    ZStack {
                        Rail(width: geo.size.width)
                            .position(x: geo.size.width / 2, y: geo.size.height * 0.56)
                        CapsuleHead(typing: false, showCursor: false, tick: 0)
                            .position(x: geo.size.width * 0.3, y: geo.size.height * 0.56)
                    }
                    .allowsHitTesting(false)
                    .opacity(0.97)
                }

                tabBar
                    .frame(width: geo.size.width)
                    .position(x: geo.size.width / 2, y: geo.size.height - 40)

                // Typing anywhere on Home starts a letter.
                if screen == .home {
                    KeyCatcher { event in
                        switch event {
                        case .text(let text): openLetter(nil, text)
                        case .paste: openLetter(nil, NSPasteboard.general.string(forType: .string))
                        default: break
                        }
                    }
                    .frame(width: 1, height: 1)
                    .opacity(0.01)
                }
            }
        }
    }

    // MARK: Box

    private var letters: [TypewriterNote] {
        let all = store.active
        guard !query.isEmpty else { return all }
        return all.filter { $0.plainText.localizedCaseInsensitiveContains(query) }
    }

    private var byMonth: [(month: Date, notes: [TypewriterNote])] {
        let calendar = Calendar.current
        let groups = Dictionary(grouping: letters) {
            calendar.date(from: calendar.dateComponents([.year, .month], from: $0.updatedAt)) ?? $0.updatedAt
        }
        return groups.keys.sorted(by: >).map { ($0, groups[$0]!.sorted { $0.updatedAt > $1.updatedAt }) }
    }

    private var boxList: some View {
        VStack(alignment: .leading, spacing: 0) {
            BrandHeadline()
            TextField("Search letters…", text: $query)
                .textFieldStyle(.plain)
                .font(.custom(Ink.uiFont, size: 13))
                .padding(.vertical, 8)
                .overlay(alignment: .bottom) { Rectangle().fill(Ink.text.opacity(0.2)).frame(height: 1) }
                .padding(.bottom, 24)

            if letters.isEmpty {
                VStack(alignment: .leading, spacing: 8) {
                    Text(query.isEmpty ? "No letters yet." : "No letter has that in it.")
                        .font(.custom(Ink.typeFont, size: 17))
                    Text(query.isEmpty ? "Press + or just start typing to write a letter." : "Try another word.")
                        .font(.custom(Ink.uiFont, size: 12))
                        .foregroundStyle(Ink.text.opacity(0.6))
                }
                .padding(.top, 10)
            } else {
                ForEach(byMonth, id: \.month) { group in
                    SectionHeader(title: group.month.formatted(.dateTime.month(.wide).year()))
                    ForEach(group.notes) { note in
                        Button { openLetter(note.id, nil) } label: { letterRow(note) }
                            .buttonStyle(.plain)
                            .contextMenu {
                                Button("Delete Letter", role: .destructive) { store.delete(note.id) }
                            }
                        RowDivider()
                    }
                    .padding(.bottom, 4)
                }
            }
        }
        .foregroundStyle(Ink.text)
    }

    private func letterRow(_ note: TypewriterNote) -> some View {
        HStack(spacing: 14) {
            Group {
                if note.flower != .none {
                    FlowerMark(flower: note.flower, size: 16)
                } else {
                    Image(systemName: note.stamp != .none ? "envelope.open" : "doc.text")
                        .font(.system(size: 15, weight: .light))
                        .foregroundStyle(Ink.text.opacity(0.7))
                }
            }
            .frame(width: 22)
            VStack(alignment: .leading, spacing: 4) {
                Text(note.glyphs.isEmpty ? "A blank letter" : note.title)
                    .font(.custom(Ink.typeFont, size: 16))
                    .foregroundStyle(Ink.ink(note.style.ink).opacity(0.9))
                    .lineLimit(1)
                Text("\(note.characterCount.formatted()) / \(TypewriterCore.characterLimit.formatted()) · \(note.updatedAt.formatted(.relative(presentation: .named)))")
                    .font(.custom(Ink.uiFont, size: 11))
                    .foregroundStyle(Ink.text.opacity(0.6))
            }
            Spacer()
            Image(systemName: "chevron.right").font(.system(size: 12))
        }
        .padding(.vertical, 12)
        .contentShape(Rectangle())
    }

    // MARK: Tab bar

    private var tabBar: some View {
        HStack(spacing: 0) {
            Spacer()
            tab("Letters", icon: "envelope", active: screen == .home) {
                if screen != .home { TypewriterSoundPlayer.shared.play(.page) }
                studioPage = nil
                screen = .home
            }
            Spacer().frame(width: 70)
            tab("Desk", icon: "slider.horizontal.3", active: screen == .studio) {
                if screen != .studio { TypewriterSoundPlayer.shared.play(.page) }
                screen = .studio
            }
            Spacer().frame(width: 70)
            Button { openLetter(nil, nil) } label: {
                Image(systemName: "plus")
                    .font(.system(size: 18, weight: .light))
                    .frame(width: 46, height: 46)
                    .background(Circle().fill(Color.white.opacity(0.7)))
                    .overlay(Circle().stroke(Ink.text.opacity(0.12)))
                    .shadow(color: .black.opacity(0.1), radius: 6, y: 3)
            }
            .buttonStyle(.plain)
            .help("New letter (⌘N)")
            .keyboardShortcut("n", modifiers: .command)
            Spacer()
        }
        .foregroundStyle(Ink.text)
        .padding(.vertical, 12)
        .background(PaperTexture(tone: .cream).overlay(alignment: .top) { RowDivider() })
    }

    private func tab(_ title: String, icon: String, active: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack(spacing: 4) {
                Image(systemName: icon).font(.system(size: 16))
                Text(title).font(.custom(Ink.uiFont, size: 12))
            }
            .foregroundStyle(active ? Ink.cursor : Ink.text.opacity(0.55))
            .frame(width: 70)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}

// MARK: - Studio

enum StudioPage: String, Identifiable {
    case machine, layout, sound, night, paperDefaults, deleted, about
    var id: String { rawValue }
}

/// Studio: the app's settings, typed out like a list on paper.
struct StudioView: View {
    @ObservedObject var store = TypewriterStore.shared
    @Binding var page: StudioPage?
    @Binding var showHistory: Bool
    @State private var query = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if let page {
                Button { self.page = nil } label: {
                    HStack(spacing: 8) {
                        Image(systemName: "arrow.left").font(.system(size: 14, weight: .light))
                        Text("Desk").font(.custom(Ink.uiFont, size: 13))
                    }
                }
                .buttonStyle(.plain)
                .padding(.bottom, 20)
                subpage(page)
            } else {
                Headline(text: "Desk", icon: "slider.horizontal.3")
                TextField("Search the desk…", text: $query)
                    .textFieldStyle(.plain)
                    .font(.custom(Ink.uiFont, size: 13))
                    .padding(.vertical, 8)
                    .overlay(alignment: .bottom) { Rectangle().fill(Ink.text.opacity(0.2)).frame(height: 1) }
                    .padding(.bottom, 24)
                mainList
            }
        }
        .foregroundStyle(Ink.text)
    }

    private func shows(_ title: String) -> Bool {
        query.isEmpty || title.localizedCaseInsensitiveContains(query)
    }

    @ViewBuilder
    private var mainList: some View {
        SectionHeader(title: "The machine", subtitle: "How your typewriter looks and sounds")
        if shows("Capsule & rod") {
            link("Capsule & rod", "\(store.capsuleFinish.label) capsule · \(store.railFinish.label) rod", .machine, icon: "capsule")
        }
        if shows("Page layout & typing") {
            link("Page layout & typing",
                 "\(store.curvedPaper ? "Curved paper" : "Flat paper") · \(store.correctionMode == .strike ? "Strike through" : "Clean erase")",
                 .layout, icon: "doc.plaintext")
        }
        if shows("Sound & touch") {
            link("Sound & touch", "\(store.soundEnabled ? "Mechanical" : "Silent") · \(store.bellEnabled ? "soft bell" : "no bell")", .sound, icon: "speaker.wave.2")
        }
        if shows("Desk lamp") {
            link("Desk lamp", "\(store.lampOn ? "On" : "Off") · or hold the capsule", .night, icon: "lamp.desk")
        }
        if shows("Mini typewriter") {
            toggle("Mini typewriter", "A small floating card on your desktop · \(store.showWidget ? "On" : "Off")", $store.showWidget, icon: "rectangle.on.rectangle")
        }
        if shows("Show the capsule") {
            toggle("Show the capsule", "On Letters & Desk · \(store.showMachine ? "On" : "Off")", $store.showMachine, icon: "eye")
        }

        SectionHeader(title: "New letters", subtitle: "What a fresh sheet starts with").padding(.top, 18)
        if shows("New letter defaults") {
            link("New letter defaults", store.defaultStyle.summary, .paperDefaults, icon: "paintpalette")
        }

        SectionHeader(title: "Archive").padding(.top, 18)
        if shows("Dictation history") {
            action("Dictation history", "Everything you have said with Notype", icon: "waveform") { showHistory = true }
        }
        if shows("Back up letters") {
            action("Back up letters", "Save every letter as one text file", icon: "archivebox", backUp)
        }
        if shows("Recently Deleted") {
            link("Recently Deleted", store.deleted.isEmpty ? "Empty" : "\(store.deleted.count) waiting · kept for 30 days", .deleted, icon: "trash")
        }

        SectionHeader(title: "Notype").padding(.top, 18)
        if shows("About Notype") {
            link("About Notype", "A little typewriter for your Mac", .about, icon: "info.circle")
        }
    }

    // MARK: Subpages

    @ViewBuilder
    private func subpage(_ page: StudioPage) -> some View {
        switch page {
        case .machine:
            title("Capsule & rod")
            HStack {
                Spacer()
                ZStack {
                    Rail(width: 320)
                    CapsuleHead(typing: false, showCursor: false, tick: 0)
                }
                .frame(height: 90)
                Spacer()
            }
            .padding(.bottom, 16)
            defaultsPicker("Capsule", CapsuleFinish.allCases, store.capsuleFinish, \.label) { store.capsuleFinish = $0 }
            defaultsPicker("Rod", RailFinish.allCases, store.railFinish, \.label) { store.railFinish = $0 }
        case .layout:
            title("Page layout & typing")
            toggle("Curved paper", "The sheet curls over the platen while you type", $store.curvedPaper)
            SectionHeader(title: "Mistakes").padding(.top, 18)
            radio("Strike through", "The letter stays, crossed out", store.correctionMode == .strike) { store.correctionMode = .strike }
            radio("Clean erase", "Backspace lifts the letter off the page", store.correctionMode == .erase) { store.correctionMode = .erase }
        case .sound:
            title("Sound & touch")
            toggle("Typing sound", "Keys, space and carriage return", $store.soundEnabled)
            toggle("Margin bell", "Rings a few letters before the end of a line", $store.bellEnabled)
        case .night:
            title("Desk lamp")
            toggle("Desk lamp", "Or hold the capsule on a letter to switch", $store.lampOn)
            slider("Warmth", $store.lampWarmth)
            slider("Intensity", $store.lampIntensity)
            slider("Beam", $store.lampBeam)
        case .paperDefaults:
            title("New letter defaults")
            defaultsPicker("Paper", PaperTone.allCases, store.defaultStyle.paper, \.label) { store.defaultStyle.paper = $0 }
            defaultsPicker("Ink", InkColor.allCases, store.defaultStyle.ink, \.label) { store.defaultStyle.ink = $0 }
            defaultsPicker("Ribbon", Ribbon.allCases, store.defaultStyle.ribbon, \.label) { store.defaultStyle.ribbon = $0 }
            defaultsPicker("Type size", TypeScale.allCases, store.defaultStyle.scale, \.label) { store.defaultStyle.scale = $0 }
            defaultsPicker("Margin", PageMargin.allCases, store.defaultStyle.margin, \.label) { store.defaultStyle.margin = $0 }
            toggle("Printed margin", "A thin red rule down the left of new letters", $store.defaultStyle.printedMargin)
        case .deleted:
            title("Recently Deleted")
            if store.deleted.isEmpty {
                Text("Nothing here.").font(.custom(Ink.uiFont, size: 13)).foregroundStyle(Ink.text.opacity(0.6))
            }
            ForEach(store.deleted) { note in
                HStack {
                    VStack(alignment: .leading, spacing: 3) {
                        Text(note.glyphs.isEmpty ? "A blank letter" : note.title).font(.custom(Ink.typeFont, size: 15))
                        Text("Deleted \(note.deletedAt?.formatted(.relative(presentation: .named)) ?? "")")
                            .font(.custom(Ink.uiFont, size: 11)).foregroundStyle(Ink.text.opacity(0.6))
                    }
                    Spacer()
                    Button("Restore") { store.restore(note.id) }.buttonStyle(.plain).font(.custom(Ink.uiFont, size: 12)).underline()
                    Button("Delete forever") { store.deleteForever(note.id) }.buttonStyle(.plain).font(.custom(Ink.uiFont, size: 12))
                        .foregroundStyle(Ink.cursor)
                }
                .padding(.vertical, 10)
                RowDivider()
            }
        case .about:
            title("About Notype")
            Text("Notype turns your voice into text anywhere on your Mac, and keeps a little typewriter for the words you want to keep.\n\nEvery letter stays on this Mac, in ~/Library/Application Support/Notype/Typewriter.")
                .font(.custom(Ink.uiFont, size: 13))
                .lineSpacing(4)
            Text("Typed in Special Elite by Astigmatic, under the Apache License 2.0.")
                .font(.custom(Ink.uiFont, size: 11))
                .foregroundStyle(Ink.text.opacity(0.6))
                .padding(.top, 14)
        }
    }

    // MARK: Rows

    private func title(_ text: String) -> some View {
        Headline(text: text, icon: nil)
    }

    private func link(_ title: String, _ subtitle: String, _ target: StudioPage, icon: String? = nil) -> some View {
        VStack(spacing: 0) {
            Button {
                TypewriterSoundPlayer.shared.play(.page)
                page = target
            } label: { SettingRow(title: title, subtitle: subtitle, icon: icon) }
                .buttonStyle(.plain)
            RowDivider()
        }
    }

    private func action(_ title: String, _ subtitle: String, icon: String? = nil, _ run: @escaping () -> Void) -> some View {
        VStack(spacing: 0) {
            Button(action: run) { SettingRow(title: title, subtitle: subtitle, icon: icon) }
                .buttonStyle(.plain)
            RowDivider()
        }
    }

    private func toggle(_ title: String, _ subtitle: String, _ isOn: Binding<Bool>, icon: String? = nil) -> some View {
        VStack(spacing: 0) {
            Button { isOn.wrappedValue.toggle() } label: {
                SettingRow(title: title, subtitle: subtitle, trailing: AnyView(TypedCheck(isOn: isOn.wrappedValue)), icon: icon)
            }
            .buttonStyle(.plain)
            RowDivider()
        }
    }

    private func radio(_ title: String, _ subtitle: String, _ selected: Bool, _ choose: @escaping () -> Void) -> some View {
        VStack(spacing: 0) {
            Button(action: choose) {
                SettingRow(title: title, subtitle: subtitle, trailing: AnyView(TypedCheck(isOn: selected)))
            }
            .buttonStyle(.plain)
            RowDivider()
        }
    }

    private func slider(_ title: String, _ value: Binding<Double>) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(title).font(.custom(Ink.uiFont, size: 14))
            Slider(value: value, in: 0...1)
                .tint(Ink.text)
        }
        .padding(.vertical, 10)
    }

    private func defaultsPicker<Option: Identifiable & Equatable>(
        _ title: String, _ options: [Option], _ current: Option,
        _ label: KeyPath<Option, String>, choose: @escaping (Option) -> Void
    ) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(title).font(.custom(Ink.uiFont, size: 14))
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 130), alignment: .leading)], alignment: .leading, spacing: 8) {
                ForEach(options) { option in
                    Button { choose(option) } label: {
                        HStack(spacing: 6) {
                            TypedCheck(isOn: option == current)
                            Text(option[keyPath: label].replacingOccurrences(of: " ribbon", with: ""))
                                .font(.custom(Ink.uiFont, size: 13))
                        }
                    }
                    .buttonStyle(.plain)
                }
            }
            RowDivider().padding(.top, 8)
        }
        .padding(.vertical, 8)
    }

    private func backUp() {
        let text = store.active.map { note in
            "\(note.updatedAt.formatted(date: .long, time: .shortened))\n\n\(note.plainText)"
        }.joined(separator: "\n\n— — —\n\n")
        let panel = NSSavePanel()
        panel.allowedContentTypes = [.plainText]
        panel.nameFieldStringValue = "Notype letters.txt"
        if panel.runModal() == .OK, let url = panel.url {
            try? text.write(to: url, atomically: true, encoding: .utf8)
        }
    }
}


/// A thin, centred, letter-spaced headline with an icon above it.
struct Headline: View {
    let text: String
    let icon: String?

    var body: some View {
        VStack(spacing: 8) {
            if let icon {
                Image(systemName: icon)
                    .font(.system(size: 18, weight: .ultraLight))
                    .foregroundStyle(Ink.text.opacity(0.7))
            }
            Text(text.uppercased())
                .font(.custom(Ink.headFont, size: 26))
                .kerning(6)
                .foregroundStyle(Ink.text.opacity(0.85))
            Rectangle().fill(Ink.text.opacity(0.25)).frame(width: 40, height: 1)
        }
        .frame(maxWidth: .infinity)
        .padding(.bottom, 26)
    }
}


/// The Notype wordmark heading the list of letters.
struct BrandHeadline: View {
    var body: some View {
        VStack(spacing: 4) {
            Text("notype")
                .font(.custom("EB Garamond", size: 46).weight(.medium))
                .kerning(-0.9)
                .foregroundStyle(Ink.cursor)
            Text("YOUR LETTERS")
                .font(.custom(Ink.uiFont, size: 11))
                .kerning(4)
                .foregroundStyle(Ink.text.opacity(0.6))
            Rectangle().fill(Ink.cursor.opacity(0.5)).frame(width: 40, height: 1).padding(.top, 6)
        }
        .frame(maxWidth: .infinity)
        .padding(.bottom, 26)
    }
}
