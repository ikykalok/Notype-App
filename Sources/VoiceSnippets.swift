import AppKit
import Foundation

struct VoiceSnippet: Codable, Identifiable, Equatable {
    var id: UUID = UUID()
    var trigger: String
    var replacement: String
}

/// Unicode word-boundary snippet expansion with Turkish İ/ı folding and
/// built-in template variables (`{{date}}`, `{{time}}`, `{{clipboard}}`, etc.).
enum VoiceSnippetsEngine {
    static func foldCapitalIDot(_ value: String) -> String {
        value.replacingOccurrences(of: "İ", with: "i")
    }

    static func resolveVariables(
        _ template: String,
        date: Date = Date(),
        clipboard: String? = nil
    ) -> String {
        guard template.contains("{{") else { return template }
        let isoDateFormatter = DateFormatter()
        isoDateFormatter.locale = Locale(identifier: "en_US_POSIX")
        isoDateFormatter.dateFormat = "yyyy-MM-dd"

        let longDateFormatter = DateFormatter()
        longDateFormatter.locale = Locale(identifier: "en_US_POSIX")
        longDateFormatter.dateFormat = "MMMM d, yyyy"

        let timeFormatter = DateFormatter()
        timeFormatter.locale = Locale(identifier: "en_US_POSIX")
        timeFormatter.dateFormat = "h:mm a"

        let datetimeFormatter = DateFormatter()
        datetimeFormatter.locale = Locale(identifier: "en_US_POSIX")
        datetimeFormatter.dateFormat = "yyyy-MM-dd HH:mm"

        let weekdayFormatter = DateFormatter()
        weekdayFormatter.locale = Locale(identifier: "en_US_POSIX")
        weekdayFormatter.dateFormat = "EEEE"

        var values: [String: String] = [
            "date": isoDateFormatter.string(from: date),
            "date_iso": isoDateFormatter.string(from: date),
            "date_long": longDateFormatter.string(from: date),
            "time": timeFormatter.string(from: date),
            "datetime": datetimeFormatter.string(from: date),
            "weekday": weekdayFormatter.string(from: date),
            "timezone": TimeZone.current.abbreviation(for: date) ?? TimeZone.current.identifier
        ]
        if let clipboard {
            values["clipboard"] = clipboard
        }

        let pattern = #"\{\{([A-Za-z][A-Za-z0-9_]*)\}\}"#
        guard let regex = try? NSRegularExpression(pattern: pattern) else { return template }
        let ns = template as NSString
        let matches = regex.matches(in: template, range: NSRange(location: 0, length: ns.length))
        var out = template
        for match in matches.reversed() {
            guard match.numberOfRanges > 1 else { continue }
            let key = ns.substring(with: match.range(at: 1))
            if let value = values[key], let swiftRange = Range(match.range, in: out) {
                out.replaceSubrange(swiftRange, with: value)
            }
        }
        return out
    }

    static func expand(
        _ text: String,
        snippets: [VoiceSnippet],
        date: Date = Date(),
        clipboard: String? = nil
    ) -> String {
        guard !text.isEmpty, !snippets.isEmpty else { return text }

        var lookup: [String: String] = [:]
        for snippet in snippets {
            let trimmed = snippet.trigger.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty else { continue }
            let folded = foldCapitalIDot(trimmed.precomposedStringWithCanonicalMapping)
            let key = folded.lowercased()
            lookup[key] = snippet.replacement
            let dotless = folded.replacingOccurrences(of: "I", with: "ı").lowercased()
            if lookup[dotless] == nil {
                lookup[dotless] = snippet.replacement
            }
        }
        guard !lookup.isEmpty else { return text }

        let parts = lookup.keys
            .sorted { $0.count > $1.count }
            .map { key in
                NSRegularExpression.escapedPattern(for: key)
                    .replacingOccurrences(of: "i", with: "[iİ]")
                    .replacingOccurrences(of: "ı", with: "[ıI]")
            }

        let regexPattern = #"(?<!\w)(?:"# + parts.joined(separator: "|") + #")(?!\w)"#
        guard let regex = try? NSRegularExpression(pattern: regexPattern, options: [.caseInsensitive]) else {
            return text
        }

        let normalized = text.precomposedStringWithCanonicalMapping
        let ns = normalized as NSString
        let matches = regex.matches(in: normalized, range: NSRange(location: 0, length: ns.length))
        guard !matches.isEmpty else { return text }

        var result = normalized
        for match in matches.reversed() {
            let raw = foldCapitalIDot(ns.substring(with: match.range))
            let rep = lookup[raw.lowercased()]
                ?? lookup[raw.replacingOccurrences(of: "I", with: "ı").lowercased()]
            if let rep, let swiftRange = Range(match.range, in: result) {
                result.replaceSubrange(swiftRange, with: resolveVariables(rep, date: date, clipboard: clipboard))
            }
        }
        return result
    }
}

final class VoiceSnippetStore: ObservableObject {
    static let shared = VoiceSnippetStore()
    private let defaultsKey = "notype_voice_snippets_v1"

    @Published var snippets: [VoiceSnippet] = []

    init() {
        load()
    }

    func load() {
        guard let data = UserDefaults.standard.data(forKey: defaultsKey),
              let decoded = try? JSONDecoder().decode([VoiceSnippet].self, from: data) else {
            snippets = []
            return
        }
        snippets = decoded
    }

    func saveNow() {
        if let data = try? JSONEncoder().encode(snippets) {
            UserDefaults.standard.set(data, forKey: defaultsKey)
        }
    }

    func upsert(trigger: String, replacement: String, id: UUID? = nil) {
        let clean = trigger.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty, !replacement.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        if let id, let idx = snippets.firstIndex(where: { $0.id == id }) {
            snippets[idx].trigger = clean
            snippets[idx].replacement = replacement
        } else {
            snippets.append(VoiceSnippet(trigger: clean, replacement: replacement))
        }
        saveNow()
    }

    func delete(id: UUID) {
        snippets.removeAll { $0.id == id }
        saveNow()
    }
}
