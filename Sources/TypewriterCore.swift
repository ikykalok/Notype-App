import Foundation

/// One struck key on the page. `struck` letters stay visible but crossed out.
/// `jitter` is a small fixed ink offset so each letter sits slightly differently,
/// like a real typebar hitting the paper.
struct TypedGlyph: Codable, Equatable {
    var text: String
    var struck: Bool = false
    var jitter: Int8 = 0
    /// Set when this glyph stands for a title, table or diagram block on its own line.
    var block: UUID?

    var isNewline: Bool { text == "\n" }
    var isBlock: Bool { block != nil }

    static let blockPlaceholder = "\u{FFFC}"
}

/// A diagram box: a step, an idea or a thing.
struct DiagramNode: Codable, Equatable {
    var id: String
    var label: String
    /// "box", "ellipse" or "diamond".
    var shape: String?
}

/// An arrow between two diagram boxes, optionally labelled.
struct DiagramEdge: Codable, Equatable {
    var from: String
    var to: String
    var label: String?
}

/// Something set on its own line of a letter: a title, a typed table or a hand-drawn diagram.
struct LetterBlock: Codable, Equatable, Identifiable {
    enum Kind: String, Codable { case title, table, diagram }

    var id = UUID()
    var kind: Kind
    var text = ""
    var columns: [String] = []
    var rows: [[String]] = []
    var nodes: [DiagramNode] = []
    var edges: [DiagramEdge] = []

    /// A plain-text version for copying and backups.
    var plainText: String {
        switch kind {
        case .title:
            return text.uppercased()
        case .table:
            let lines = [columns] + rows
            return lines.map { $0.joined(separator: " | ") }.joined(separator: "\n")
        case .diagram:
            let names = Dictionary(nodes.map { ($0.id, $0.label) }, uniquingKeysWith: { a, _ in a })
            var lines = text.isEmpty ? [] : [text]
            lines += edges.map { edge in
                let label = edge.label.map { " (\($0))" } ?? ""
                return "\(names[edge.from] ?? edge.from) → \(names[edge.to] ?? edge.to)\(label)"
            }
            let connected = Set(edges.flatMap { [$0.from, $0.to] })
            lines += nodes.filter { !connected.contains($0.id) }.map(\.label)
            return lines.joined(separator: "\n")
        }
    }
}

enum PaperFormat: String, Codable, CaseIterable, Identifiable {
    case a4, letter, a5

    var id: String { rawValue }

    var label: String {
        switch self {
        case .a4: return "A4"
        case .letter: return "US Letter"
        case .a5: return "A5"
        }
    }

    /// Page size in points (1/72 inch).
    var size: CGSize {
        switch self {
        case .a4: return CGSize(width: 595, height: 842)
        case .letter: return CGSize(width: 612, height: 792)
        case .a5: return CGSize(width: 420, height: 595)
        }
    }
}

/// How Backspace treats a mistake.
enum CorrectionMode: String, Codable, CaseIterable, Identifiable {
    /// The letter stays on the page, crossed out.
    case strike
    /// The letter is removed cleanly.
    case erase

    var id: String { rawValue }
    var label: String { self == .strike ? "Strike through" : "Erase" }
}

/// The sheet a letter is typed on.
enum PaperTone: String, Codable, CaseIterable, Identifiable {
    case cream, ivory, grey, kraft, airmail
    var id: String { rawValue }
    var label: String { rawValue.capitalized }
}

/// A postage-style mark pressed onto the corner of a letter.
enum LetterStamp: String, Codable, CaseIterable, Identifiable {
    case none, postmark, airMail, waxSeal, received, firstClass
    var id: String { rawValue }
    var label: String {
        switch self {
        case .none: return "No stamp"
        case .postmark: return "Postmark"
        case .airMail: return "Air mail"
        case .waxSeal: return "Wax seal"
        case .received: return "Received"
        case .firstClass: return "First class"
        }
    }
}

/// What the capsule is made of.
enum CapsuleFinish: String, Codable, CaseIterable, Identifiable {
    case walnut, cherry, ebony, cream, seaGlass, brass
    var id: String { rawValue }
    var label: String {
        switch self {
        case .walnut: return "Walnut"
        case .cherry: return "Cherry"
        case .ebony: return "Ebony"
        case .cream: return "Cream enamel"
        case .seaGlass: return "Sea glass"
        case .brass: return "Brass"
        }
    }
    var isWood: Bool { self == .walnut || self == .cherry || self == .ebony }
}

/// What the rod is made of.
enum RailFinish: String, Codable, CaseIterable, Identifiable {
    case chrome, gunmetal, brass
    var id: String { rawValue }
    var label: String { rawValue.capitalized }
}

enum InkColor: String, Codable, CaseIterable, Identifiable {
    case black, blueBlack, brown, red
    var id: String { rawValue }
    var label: String {
        switch self {
        case .black: return "Black"
        case .blueBlack: return "Blue-black"
        case .brown: return "Brown"
        case .red: return "Red"
        }
    }
}

/// How fresh the ribbon is: how dark and how even the ink lands.
enum Ribbon: String, Codable, CaseIterable, Identifiable {
    case fresh, seasoned, worn, clean
    var id: String { rawValue }
    var label: String { rawValue.capitalized + " ribbon" }
    /// Base ink opacity and how much it varies letter to letter.
    var ink: (base: Double, variation: Double) {
        switch self {
        case .fresh: return (0.93, 0.07)
        case .seasoned: return (0.84, 0.16)
        case .worn: return (0.66, 0.24)
        case .clean: return (0.96, 0)
        }
    }
}

enum TypeScale: Int, Codable, CaseIterable, Identifiable {
    case regular = 100, large = 125, larger = 150
    var id: Int { rawValue }
    var label: String { "\(rawValue)%" }
    var factor: Double { Double(rawValue) / 100 }
}

enum PageMargin: String, Codable, CaseIterable, Identifiable {
    case narrow, normal, wide
    var id: String { rawValue }
    var label: String { rawValue.capitalized }
    var share: Double {
        switch self {
        case .narrow: return 0.09
        case .normal: return 0.16
        case .wide: return 0.24
        }
    }
}

/// A pressed flower that marks a letter in the Box.
enum Flower: String, Codable, CaseIterable, Identifiable {
    case none, orange, red, yellow, blue, purple, pink
    var id: String { rawValue }
    var label: String { self == .none ? "No flower" : rawValue.capitalized }
}

/// Paper and ink for one letter.
struct LetterStyle: Codable, Equatable {
    var paper: PaperTone = .cream
    var ink: InkColor = .black
    var ribbon: Ribbon = .seasoned
    var scale: TypeScale = .large
    var margin: PageMargin = .normal
    /// A thin printed rule down the left margin.
    var printedMargin = true

    var summary: String { "\(paper.label) · \(ink.label) · \(ribbon.label) · \(scale.label)" }

    init(paper: PaperTone = .cream, ink: InkColor = .black, ribbon: Ribbon = .seasoned,
         scale: TypeScale = .large, margin: PageMargin = .normal, printedMargin: Bool = true) {
        self.paper = paper
        self.ink = ink
        self.ribbon = ribbon
        self.scale = scale
        self.margin = margin
        self.printedMargin = printedMargin
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        paper = try c.decodeIfPresent(PaperTone.self, forKey: .paper) ?? .cream
        ink = try c.decodeIfPresent(InkColor.self, forKey: .ink) ?? .black
        ribbon = try c.decodeIfPresent(Ribbon.self, forKey: .ribbon) ?? .seasoned
        scale = try c.decodeIfPresent(TypeScale.self, forKey: .scale) ?? .large
        margin = try c.decodeIfPresent(PageMargin.self, forKey: .margin) ?? .normal
        printedMargin = try c.decodeIfPresent(Bool.self, forKey: .printedMargin) ?? true
    }
}

struct TypewriterNote: Codable, Identifiable, Equatable {
    var id = UUID()
    var createdAt = Date()
    var updatedAt = Date()
    var glyphs: [TypedGlyph] = []
    var format: PaperFormat = .a4
    var style = LetterStyle()
    var flower: Flower = .none
    var stamp: LetterStamp = .none
    var blocks: [LetterBlock] = []
    var soundOn = true
    var folder: String = ""
    var pinned: Bool = false
    /// Set when the letter is in Recently Deleted.
    var deletedAt: Date?

    enum CodingKeys: String, CodingKey {
        case id, createdAt, updatedAt, glyphs, format, style, flower, stamp, blocks, soundOn, folder, pinned, deletedAt
    }

    init(style: LetterStyle = LetterStyle()) {
        self.style = style
    }

    /// Pages saved by older builds lack the newer fields; they get defaults.
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(UUID.self, forKey: .id) ?? UUID()
        createdAt = try c.decodeIfPresent(Date.self, forKey: .createdAt) ?? Date()
        updatedAt = try c.decodeIfPresent(Date.self, forKey: .updatedAt) ?? createdAt
        glyphs = try c.decodeIfPresent([TypedGlyph].self, forKey: .glyphs) ?? []
        format = try c.decodeIfPresent(PaperFormat.self, forKey: .format) ?? .a4
        style = try c.decodeIfPresent(LetterStyle.self, forKey: .style) ?? LetterStyle()
        flower = try c.decodeIfPresent(Flower.self, forKey: .flower) ?? .none
        stamp = try c.decodeIfPresent(LetterStamp.self, forKey: .stamp) ?? .none
        blocks = try c.decodeIfPresent([LetterBlock].self, forKey: .blocks) ?? []
        soundOn = try c.decodeIfPresent(Bool.self, forKey: .soundOn) ?? true
        folder = try c.decodeIfPresent(String.self, forKey: .folder) ?? ""
        pinned = try c.decodeIfPresent(Bool.self, forKey: .pinned) ?? false
        deletedAt = try c.decodeIfPresent(Date.self, forKey: .deletedAt)
    }

    /// Text without crossed-out letters; blocks become their plain-text versions.
    var plainText: String {
        let byID = Dictionary(blocks.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        return glyphs.filter { !$0.struck }.map { glyph in
            if let id = glyph.block { return "\n" + (byID[id]?.plainText ?? "") + "\n" }
            return glyph.text
        }.joined()
    }

    func block(_ id: UUID?) -> LetterBlock? {
        guard let id else { return nil }
        return blocks.first { $0.id == id }
    }

    var title: String {
        if let first = glyphs.first, let block = block(first.block), block.kind == .title, !block.text.isEmpty {
            return String(block.text.prefix(40))
        }
        let firstLine = TypewriterCore.plainText(glyphs.filter { !$0.isBlock })
            .split(separator: "\n", omittingEmptySubsequences: true)
            .first.map(String.init)?
            .trimmingCharacters(in: .whitespaces) ?? ""
        return firstLine.isEmpty ? "Blank page" : String(firstLine.prefix(40))
    }

    var characterCount: Int { TypewriterCore.characterCount(glyphs) }
}

enum TypewriterCore {
    /// A page holds this many characters, struck ones included: ink is ink.
    static let characterLimit = 3000

    /// Counts every glyph that used up paper (newlines are carriage returns, not ink).
    static func characterCount(_ glyphs: [TypedGlyph]) -> Int {
        glyphs.reduce(0) { $0 + ($1.isNewline ? 0 : 1) }
    }

    static func remaining(_ glyphs: [TypedGlyph]) -> Int {
        max(0, characterLimit - characterCount(glyphs))
    }

    static func plainText(_ glyphs: [TypedGlyph]) -> String {
        glyphs.filter { !$0.struck }.map(\.text).joined()
    }

    /// Types `text` onto the page until the page is full.
    /// Returns the characters that made it onto the paper, in order.
    @discardableResult
    static func type(
        _ text: String,
        into glyphs: inout [TypedGlyph],
        jitter: () -> Int8 = { Int8.random(in: -1...1) }
    ) -> [Character] {
        var typed: [Character] = []
        var count = characterCount(glyphs)
        for character in normalized(text) {
            let isNewline = character == "\n"
            if !isNewline {
                guard count < characterLimit else { break }
                count += 1
            }
            glyphs.append(TypedGlyph(text: String(character), jitter: isNewline ? 0 : jitter()))
            typed.append(character)
        }
        return typed
    }

    /// Pastes `text` onto the page in one go, never letter by letter.
    /// Returns how many characters landed and whether some did not fit.
    @discardableResult
    static func paste(
        _ text: String,
        into glyphs: inout [TypedGlyph],
        jitter: () -> Int8 = { Int8.random(in: -1...1) }
    ) -> (typed: Int, overflow: Bool) {
        let incoming = normalized(text)
        let typed = type(incoming, into: &glyphs, jitter: jitter).count
        return (typed, typed < incoming.count)
    }

    /// Strike mode crosses out the last live letter (a carriage return is simply undone).
    /// Erase mode removes it. Returns false when there is nothing to correct.
    @discardableResult
    static func backspace(_ glyphs: inout [TypedGlyph], mode: CorrectionMode) -> Bool {
        // A block goes in one keystroke, whatever the correction mode.
        if let last = glyphs.last, last.isBlock {
            glyphs.removeLast()
            return true
        }
        switch mode {
        case .erase:
            guard !glyphs.isEmpty else { return false }
            glyphs.removeLast()
            return true
        case .strike:
            guard let index = glyphs.lastIndex(where: { !$0.struck }) else { return false }
            if glyphs[index].isNewline || glyphs[index].text == " " {
                glyphs.remove(at: index)
            } else {
                glyphs[index].struck = true
            }
            return true
        }
    }

    /// Breaks the page into the lines a typewriter would print, wrapping whole words
    /// at `columns`. A trailing carriage return yields an empty last line, so the
    /// carriage (and the capsule) always sits at the end of the last line.
    static func layoutLines(_ glyphs: [TypedGlyph], columns: Int) -> [[TypedGlyph]] {
        let columns = max(1, columns)
        var lines: [[TypedGlyph]] = [[]]
        for glyph in glyphs {
            if glyph.isNewline {
                lines.append([])
                continue
            }
            if glyph.isBlock {
                // A block takes a line of its own; typing resumes on a fresh line after it.
                if !(lines.last?.isEmpty ?? true) { lines.append([]) }
                lines[lines.count - 1] = [glyph]
                lines.append([])
                continue
            }
            lines[lines.count - 1].append(glyph)
            guard lines[lines.count - 1].count > columns else { continue }
            var current = lines.removeLast()
            if let space = current.lastIndex(where: { $0.text == " " && !$0.struck }), space > 0 {
                let rest = Array(current[(space + 1)...])
                current = Array(current[..<space])
                lines.append(current)
                lines.append(rest)
            } else {
                let overflow = current.removeLast()
                lines.append(current)
                lines.append([overflow])
            }
        }
        return lines
    }

    /// Tabs become spaces and Windows line endings become carriage returns.
    static func normalized(_ text: String) -> String {
        text.replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")
            .replacingOccurrences(of: "\t", with: "    ")
    }
}
