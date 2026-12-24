import Foundation

// Voice-routed typing: "type in Terminal, git status" or
// "search best biryani near me on Google". Pure parsing and app matching,
// with no AppKit, so it can be unit tested. AppState supplies the list of
// running apps and performs the activation and paste.

/// An app that is currently running, as seen by the router.
struct VoiceRouteApp: Equatable {
    let name: String
    let bundleIdentifier: String
}

/// Where a routed dictation should go.
enum VoiceRouteDestination: Equatable {
    /// Bring this running app to the front and paste into its focused field.
    case app(VoiceRouteApp)
    /// Open a Google search for the text in the default browser.
    case googleSearch
}

/// A resolved routing decision: the destination and the text to deliver.
struct VoiceRoute: Equatable {
    let destination: VoiceRouteDestination
    let text: String
}

enum VoiceRouting {
    // MARK: Public entry point

    /// Returns a route when the transcript is a routing command whose target
    /// matches a running app (or Google). Returns nil for ordinary dictation,
    /// so "let's discuss this in Slack" without a verb is never routed.
    static func route(_ transcript: String, runningApps: [VoiceRouteApp]) -> VoiceRoute? {
        for candidate in candidates(in: transcript) {
            let text = cleanText(candidate.text)
            guard !text.isEmpty,
                  let destination = resolve(candidate.target, runningApps: runningApps) else { continue }
            return VoiceRoute(destination: destination, text: text)
        }
        return nil
    }

    // MARK: Parsing

    struct Candidate: Equatable {
        let target: String
        let text: String
    }

    private static let filler = #"(?:(?:ok(?:ay)?|hey|so|alright|now)[,.]?\s+)?(?:please\s+)?(?:can you\s+)?"#
    private static let verb = #"(?:type|write|paste|put|send|enter|search(?:\s+for)?|google)"#
    private static let pronoun = #"(?:\s+(?:this|that|it|the following))?(?:\s+(?:thing|text|message|one))?"#
    private static let preposition = #"(?:in|into|on|to|inside)"#
    private static let target = #"([\p{L}\p{N}][\p{L}\p{N} .+&'-]{0,40}?)"#

    // "type in terminal, git status"  /  "type in terminal: git status"
    private static let leadingWithDelimiter = regex(
        "^" + filler + verb + pronoun + #"\s+"# + preposition + #"\s+(?:the\s+)?"# + target + #"\s*[,:;.\-–—]+\s*(.+)$"#
    )
    // "type in terminal git status" (no delimiter): split decided by resolution
    private static let leadingNoDelimiter = regex(
        "^" + filler + verb + pronoun + #"\s+"# + preposition + #"\s+(?:the\s+)?(.+)$"#
    )
    // "type hello world in terminal"  /  "search best biryani near me on google"
    private static let wrapped = regex(
        "^" + filler + verb + #"\s+(.+?)\s+"# + preposition + #"\s+(?:the\s+)?"# + target + #"[\s.!?]*$"#
    )
    // "hello world, type it in terminal". The command must start its own
    // clause, after punctuation or "then"; otherwise "I'll send it to Slack"
    // or "Please don't paste this in Slack" would send "I'll" or
    // "Please don't" to Slack.
    private static let trailing = regex(
        #"^(.+?)(?:\s*[,.;:]+\s*|(?<=[!?])\s+|\s+(?=(?:and\s+)?then\s))(?:and\s+)?(?:then\s+)?"# + verb + pronoun + #"\s+"# + preposition + #"\s+(?:the\s+)?"# + target + #"[\s.!?]*$"#
    )

    static func candidates(in transcript: String) -> [Candidate] {
        let input = transcript.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !input.isEmpty else { return [] }
        var found: [Candidate] = []

        if let m = match(leadingWithDelimiter, input), m.count == 2 {
            found.append(Candidate(target: m[0], text: m[1]))
        }
        if let m = match(leadingNoDelimiter, input), m.count == 1 {
            // Try the longest app name first: "visual studio code fix the bug".
            let words = m[0].split(separator: " ", omittingEmptySubsequences: true).map(String.init)
            if words.count >= 2 {
                for n in stride(from: min(3, words.count - 1), through: 1, by: -1) {
                    found.append(Candidate(
                        target: words[0..<n].joined(separator: " "),
                        text: words[n...].joined(separator: " ")
                    ))
                }
            }
        }
        if let m = match(wrapped, input), m.count == 2 {
            found.append(Candidate(target: m[1], text: m[0]))
        }
        if let m = match(trailing, input), m.count == 2 {
            found.append(Candidate(target: m[1], text: m[0]))
        }
        return found
    }

    // MARK: Resolution

    private static let googleNames: Set<String> = ["google", "google search", "google com", "google.com"]

    private static let aliasBundles: [String: [String]] = [
        "terminal": ["com.apple.Terminal", "com.googlecode.iterm2", "dev.warp.Warp-Stable", "com.mitchellh.ghostty",
                     "net.kovidgoyal.kitty", "io.alacritty", "co.zeit.hyper"],
        "command line": ["com.apple.Terminal", "com.googlecode.iterm2", "dev.warp.Warp-Stable", "com.mitchellh.ghostty"],
        "shell": ["com.apple.Terminal", "com.googlecode.iterm2", "dev.warp.Warp-Stable", "com.mitchellh.ghostty"],
        "iterm": ["com.googlecode.iterm2"],
        "warp": ["dev.warp.Warp-Stable"],
        "browser": ["company.thebrowser.dia", "company.thebrowser.Browser", "com.google.Chrome", "com.apple.Safari",
                    "com.brave.Browser", "org.mozilla.firefox", "com.microsoft.edgemac"],
        "chrome": ["com.google.Chrome"],
        "whatsapp": ["net.whatsapp.WhatsApp", "desktop.WhatsApp"],
        "vs code": ["com.microsoft.VSCode"],
        "vscode": ["com.microsoft.VSCode"],
        "visual studio code": ["com.microsoft.VSCode"],
        "code": ["com.microsoft.VSCode"],
        "cursor": ["com.todesktop.230313mzl4w4u92"],
        "messages": ["com.apple.MobileSMS"],
        "imessage": ["com.apple.MobileSMS"],
        "mail": ["com.apple.mail"],
        "notes": ["com.apple.Notes"],
    ]

    static func resolve(_ spoken: String, runningApps: [VoiceRouteApp]) -> VoiceRouteDestination? {
        // Try "whats app" as spoken before stripping a trailing "app".
        let full = normalize(spoken, stripSuffix: false)
        if full != normalize(spoken), let hit = resolveKey(full, runningApps: runningApps) { return hit }
        return resolveKey(normalize(spoken), runningApps: runningApps)
    }

    private static func resolveKey(_ key: String, runningApps: [VoiceRouteApp]) -> VoiceRouteDestination? {
        guard !key.isEmpty else { return nil }
        if googleNames.contains(key) { return .googleSearch }

        if let bundles = aliasBundles[key] {
            for bundle in bundles {
                if let app = runningApps.first(where: { $0.bundleIdentifier == bundle }) { return .app(app) }
            }
        }

        let apps = runningApps.map { ($0, normalize($0.name)) }
        if let exact = apps.first(where: { $0.1 == key }) { return .app(exact.0) }
        if key.count >= 3 {
            // "whatsapp" ↔ "WhatsApp Desktop", "figma" ↔ "Figma Beta"
            if let prefix = apps.first(where: { $0.1.hasPrefix(key + " ") || $0.1.hasPrefix(key) && $0.1.count - key.count <= 2 }) {
                return .app(prefix.0)
            }
            if let squashed = apps.first(where: { $0.1.replacingOccurrences(of: " ", with: "") == key.replacingOccurrences(of: " ", with: "") }) {
                return .app(squashed.0)
            }
        }
        return nil
    }

    // MARK: Helpers

    /// Terminal apps receive the spoken words verbatim (no cleanup).
    static func isTerminal(_ bundleIdentifier: String) -> Bool {
        (aliasBundles["terminal"] ?? []).contains(bundleIdentifier)
    }

    static func normalize(_ s: String, stripSuffix: Bool = true) -> String {
        var t = s.lowercased()
        t = t.replacingOccurrences(of: #"[^\p{L}\p{N}. +&']"#, with: " ", options: .regularExpression)
        t = t.replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
        t = t.trimmingCharacters(in: CharacterSet(charactersIn: " ."))
        for suffix in [" app", " application", " window", " tab"] where stripSuffix && t.hasSuffix(suffix) {
            t = String(t.dropLast(suffix.count))
        }
        if t.hasPrefix("the ") { t = String(t.dropFirst(4)) }
        return t
    }

    static func cleanText(_ s: String) -> String {
        var t = s.trimmingCharacters(in: .whitespacesAndNewlines)
        t = t.trimmingCharacters(in: CharacterSet(charactersIn: "\"“”'‘’ ,;:"))
        return t.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static func regex(_ pattern: String) -> NSRegularExpression {
        // Patterns are compile-time constants; a failure here is a programming error.
        try! NSRegularExpression(pattern: pattern, options: [.caseInsensitive])
    }

    private static func match(_ re: NSRegularExpression, _ s: String) -> [String]? {
        let range = NSRange(s.startIndex..<s.endIndex, in: s)
        guard let m = re.firstMatch(in: s, range: range) else { return nil }
        var groups: [String] = []
        for i in 1..<m.numberOfRanges {
            guard let r = Range(m.range(at: i), in: s) else { return nil }
            groups.append(String(s[r]).trimmingCharacters(in: .whitespacesAndNewlines))
        }
        return groups
    }
}
