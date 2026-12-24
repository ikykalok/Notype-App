import AppKit
import Combine
import Foundation

/// Keeps typewriter letters on disk at ~/Library/Application Support/Notype/Typewriter/pages.json.
@MainActor
final class TypewriterStore: ObservableObject {
    static let shared = TypewriterStore()

    @Published private(set) var notes: [TypewriterNote] = []
    @Published var selectedID: UUID?
    /// The launch animation plays once per app launch.
    var hasShownSplash = false
    /// True while a letter is open in the typewriter window.
    @Published var letterOpen = false

    /// Which Notype surface is in front: the typewriter window or the floating mini typewriter.
    enum Surface { case window, widget, none }
    @Published var activeSurface: Surface = .none

    /// The floating mini typewriter is shown on the desktop.
    @Published var showWidget: Bool {
        didSet { defaults.set(showWidget, forKey: Keys.widget) }
    }

    /// Dictation goes to a letter (shaped into text, titles, tables and diagrams) when Notype
    /// is in front with a letter open, or with the mini typewriter in front.
    var acceptsDictation: Bool {
        switch activeSurface {
        // The typewriter window counts only while Notype is the app in front.
        case .window: return letterOpen && NSApp.isActive
        // The mini typewriter is a non-activating panel: it counts while it holds focus.
        case .widget: return true
        case .none: return false
        }
    }

    /// The letter the mini typewriter writes on, created on first use.
    var quickLetterID: UUID {
        if let raw = defaults.string(forKey: Keys.quickLetter), let id = UUID(uuidString: raw),
           notes.contains(where: { $0.id == id && $0.deletedAt == nil }) {
            return id
        }
        var note = TypewriterNote(style: defaultStyle)
        note.flower = .yellow
        notes.insert(note, at: 0)
        defaults.set(note.id.uuidString, forKey: Keys.quickLetter)
        scheduleSave()
        return note.id
    }

    func letter(_ id: UUID) -> TypewriterNote? {
        notes.first { $0.id == id && $0.deletedAt == nil }
    }

    /// Changes one letter by id, keeping the most recently edited letter on top.
    func updateLetter(_ id: UUID, _ change: (inout TypewriterNote) -> Void) {
        guard let index = notes.firstIndex(where: { $0.id == id }) else { return }
        change(&notes[index])
        notes[index].updatedAt = Date()
        if index != 0 {
            let note = notes.remove(at: index)
            notes.insert(note, at: 0)
        }
        scheduleSave()
    }

    @Published var correctionMode: CorrectionMode {
        didSet { defaults.set(correctionMode.rawValue, forKey: Keys.correction) }
    }
    @Published var soundEnabled: Bool {
        didSet {
            defaults.set(soundEnabled, forKey: Keys.sound)
        }
    }
    @Published var bellEnabled: Bool {
        didSet { defaults.set(bellEnabled, forKey: Keys.bell) }
    }
    /// The sheet curls over the platen while you type.
    @Published var curvedPaper: Bool {
        didSet { defaults.set(curvedPaper, forKey: Keys.curved) }
    }
    /// The rail and capsule also sit across Home and Studio.
    @Published var showMachine: Bool {
        didSet { defaults.set(showMachine, forKey: Keys.machine) }
    }
    @Published var lampOn: Bool {
        didSet { defaults.set(lampOn, forKey: Keys.lamp) }
    }
    /// 0 = cool white, 1 = deep amber.
    @Published var lampWarmth: Double {
        didSet { defaults.set(lampWarmth, forKey: Keys.warmth) }
    }
    /// How dark the room gets around the beam.
    @Published var lampIntensity: Double {
        didSet { defaults.set(lampIntensity, forKey: Keys.intensity) }
    }
    /// How wide and tall the beam is.
    @Published var lampBeam: Double {
        didSet { defaults.set(lampBeam, forKey: Keys.beam) }
    }
    @Published var capsuleFinish: CapsuleFinish {
        didSet { defaults.set(capsuleFinish.rawValue, forKey: Keys.capsule) }
    }
    @Published var railFinish: RailFinish {
        didSet { defaults.set(railFinish.rawValue, forKey: Keys.rail) }
    }
    /// Paper and ink that new letters start with.
    @Published var defaultStyle: LetterStyle {
        didSet {
            if let data = try? JSONEncoder().encode(defaultStyle) { defaults.set(data, forKey: Keys.style) }
        }
    }

    private enum Keys {
        static let correction = "typewriter_correction_mode"
        static let widget = "typewriter_show_widget"
        static let quickLetter = "typewriter_quick_letter_id"
        static let correctionMigrated = "typewriter_correction_mode_migrated_to_erase"
        static let sound = "typewriter_sound_enabled"
        static let bell = "typewriter_bell_enabled"
        static let curved = "typewriter_curved_paper"
        static let machine = "typewriter_show_machine"
        static let lamp = "typewriter_lamp_on"
        static let warmth = "typewriter_lamp_warmth"
        static let intensity = "typewriter_lamp_intensity"
        static let beam = "typewriter_lamp_beam"
        static let style = "typewriter_default_style"
        static let capsule = "typewriter_capsule_finish"
        static let rail = "typewriter_rail_finish"
    }

    private let defaults = UserDefaults.standard
    private let fileURL: URL?
    private var saveWork: DispatchWorkItem?

    private init() {
        let defaults = UserDefaults.standard
        // Backspace erases by default. Early builds defaulted to strike-through, so a saved
        // "strike" from before the choice was offered is moved to erase once.
        if !defaults.bool(forKey: Keys.correctionMigrated) {
            defaults.set(CorrectionMode.erase.rawValue, forKey: Keys.correction)
            defaults.set(true, forKey: Keys.correctionMigrated)
        }
        correctionMode = CorrectionMode(rawValue: defaults.string(forKey: Keys.correction) ?? "") ?? .erase
        soundEnabled = defaults.object(forKey: Keys.sound) as? Bool ?? true
        bellEnabled = defaults.object(forKey: Keys.bell) as? Bool ?? true
        curvedPaper = defaults.object(forKey: Keys.curved) as? Bool ?? true
        showMachine = defaults.object(forKey: Keys.machine) as? Bool ?? true
        lampOn = defaults.bool(forKey: Keys.lamp)
        showWidget = defaults.bool(forKey: Keys.widget)
        lampWarmth = defaults.object(forKey: Keys.warmth) as? Double ?? 0.6
        lampIntensity = defaults.object(forKey: Keys.intensity) as? Double ?? 0.7
        lampBeam = defaults.object(forKey: Keys.beam) as? Double ?? 0.55
        capsuleFinish = CapsuleFinish(rawValue: defaults.string(forKey: Keys.capsule) ?? "") ?? .walnut
        railFinish = RailFinish(rawValue: defaults.string(forKey: Keys.rail) ?? "") ?? .chrome
        if let data = defaults.data(forKey: Keys.style),
           let style = try? JSONDecoder().decode(LetterStyle.self, from: data) {
            defaultStyle = style
        } else {
            defaultStyle = LetterStyle()
        }

        if let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first {
            let folder = support
                .appendingPathComponent(AppName.displayName, isDirectory: true)
                .appendingPathComponent("Typewriter", isDirectory: true)
            try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            fileURL = folder.appendingPathComponent("pages.json")
        } else {
            fileURL = nil
        }

        load()
        purgeOldDeleted()
        selectedID = active.first?.id
    }

    /// Letters in the Box, most recently edited first.
    var active: [TypewriterNote] { notes.filter { $0.deletedAt == nil } }
    /// Letters in Recently Deleted, newest deletion first.
    var deleted: [TypewriterNote] {
        notes.filter { $0.deletedAt != nil }.sorted { ($0.deletedAt ?? .distantPast) > ($1.deletedAt ?? .distantPast) }
    }

    var selected: TypewriterNote? {
        notes.first { $0.id == selectedID && $0.deletedAt == nil }
    }

    @discardableResult
    func newLetter() -> UUID {
        let note = TypewriterNote(style: defaultStyle)
        notes.insert(note, at: 0)
        selectedID = note.id
        scheduleSave()
        return note.id
    }

    /// Moves a letter to Recently Deleted.
    func delete(_ id: UUID) {
        guard let index = notes.firstIndex(where: { $0.id == id }) else { return }
        notes[index].deletedAt = Date()
        if selectedID == id { selectedID = active.first?.id }
        scheduleSave()
    }

    func restore(_ id: UUID) {
        guard let index = notes.firstIndex(where: { $0.id == id }) else { return }
        notes[index].deletedAt = nil
        scheduleSave()
    }

    func deleteForever(_ id: UUID) {
        notes.removeAll { $0.id == id }
        scheduleSave()
    }

    /// Recently Deleted keeps letters for 30 days.
    private func purgeOldDeleted() {
        let cutoff = Date().addingTimeInterval(-30 * 24 * 3600)
        let before = notes.count
        notes.removeAll { ($0.deletedAt ?? .distantFuture) < cutoff }
        if notes.count != before { scheduleSave() }
    }

    /// Changes the selected letter and keeps the most recently edited letter on top.
    func updateSelected(_ change: (inout TypewriterNote) -> Void) {
        guard let index = notes.firstIndex(where: { $0.id == selectedID }) else { return }
        change(&notes[index])
        notes[index].updatedAt = Date()
        if index != 0 {
            let note = notes.remove(at: index)
            notes.insert(note, at: 0)
        }
        scheduleSave()
    }

    // MARK: - Disk

    private func load() {
        guard let fileURL, let data = try? Data(contentsOf: fileURL) else { return }
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        notes = (try? decoder.decode([TypewriterNote].self, from: data)) ?? []
    }

    private func scheduleSave() {
        saveWork?.cancel()
        let snapshot = notes
        let url = fileURL
        let work = DispatchWorkItem {
            guard let url else { return }
            let encoder = JSONEncoder()
            encoder.dateEncodingStrategy = .iso8601
            guard let data = try? encoder.encode(snapshot) else { return }
            try? data.write(to: url, options: .atomic)
        }
        saveWork = work
        DispatchQueue.global(qos: .utility).asyncAfter(deadline: .now() + 0.4, execute: work)
    }

    /// Writes immediately; called when the window closes or the app quits.
    func saveNow() {
        saveWork?.perform()
        saveWork = nil
    }
}
