import Foundation

enum TypewriterCoreTests {
    static func run() {
        // Typing appends letters; newlines are carriage returns and use no ink.
        var glyphs: [TypedGlyph] = []
        let typed = TypewriterCore.type("hi\nyo", into: &glyphs, jitter: { 0 })
        TestSupport.expectEqual(String(typed), "hi\nyo")
        TestSupport.expectEqual(TypewriterCore.characterCount(glyphs), 4)
        TestSupport.expectEqual(TypewriterCore.plainText(glyphs), "hi\nyo")

        // Strike mode keeps the letter on the page, crossed out, and drops it from the text.
        TestSupport.expectEqual(TypewriterCore.backspace(&glyphs, mode: .strike), true)
        TestSupport.expectEqual(glyphs.last?.struck, true)
        TestSupport.expectEqual(TypewriterCore.plainText(glyphs), "hi\ny")
        TestSupport.expectEqual(TypewriterCore.characterCount(glyphs), 4)

        // The next strike skips what is already crossed out.
        TypewriterCore.backspace(&glyphs, mode: .strike)
        TestSupport.expectEqual(TypewriterCore.plainText(glyphs), "hi\n")
        // A carriage return is undone, not crossed out.
        TypewriterCore.backspace(&glyphs, mode: .strike)
        TestSupport.expectEqual(TypewriterCore.plainText(glyphs), "hi")
        TestSupport.expectEqual(glyphs.count, 4)

        // Erase removes cleanly.
        var erased: [TypedGlyph] = []
        TypewriterCore.type("ab", into: &erased)
        TypewriterCore.backspace(&erased, mode: .erase)
        TestSupport.expectEqual(TypewriterCore.plainText(erased), "a")
        TestSupport.expectEqual(erased.count, 1)

        // Nothing to correct on a blank page.
        var blank: [TypedGlyph] = []
        TestSupport.expectEqual(TypewriterCore.backspace(&blank, mode: .strike), false)
        TestSupport.expectEqual(TypewriterCore.backspace(&blank, mode: .erase), false)

        // The page stops at the character limit; returns still fit.
        var full: [TypedGlyph] = []
        let long = String(repeating: "x", count: TypewriterCore.characterLimit + 50)
        let fitted = TypewriterCore.type(long, into: &full)
        TestSupport.expectEqual(fitted.count, TypewriterCore.characterLimit)
        TestSupport.expectEqual(TypewriterCore.remaining(full), 0)
        TestSupport.expectEqual(TypewriterCore.type("y", into: &full).count, 0)
        TestSupport.expectEqual(TypewriterCore.type("\n", into: &full).count, 1)

        // Line endings and tabs are normalized.
        TestSupport.expectEqual(TypewriterCore.normalized("a\r\nb\rc\td"), "a\nb\nc    d")

        // A paste lands whole in one call (issue #21), normalized, and reports overflow.
        var pasted: [TypedGlyph] = []
        let pasteResult = TypewriterCore.paste("Dear Sam,\r\nsee you\tsoon", into: &pasted, jitter: { 0 })
        TestSupport.expectEqual(pasteResult.typed, 25)
        TestSupport.expectEqual(pasteResult.overflow, false)
        TestSupport.expectEqual(TypewriterCore.plainText(pasted), "Dear Sam,\nsee you    soon")
        var nearlyFull: [TypedGlyph] = []
        TypewriterCore.type(String(repeating: "x", count: TypewriterCore.characterLimit - 3), into: &nearlyFull)
        let overflowing = TypewriterCore.paste("abcdef", into: &nearlyFull)
        TestSupport.expectEqual(overflowing.typed, 3)
        TestSupport.expectEqual(overflowing.overflow, true)

        // Titles come from the first non-empty line of live text.
        var note = TypewriterNote()
        TestSupport.expectEqual(note.title, "Blank page")
        TypewriterCore.type("\n  Dear Sam,\nhello", into: &note.glyphs)
        TestSupport.expectEqual(note.title, "Dear Sam,")

        // Lines wrap at whole words; the capsule column is the last line's length.
        var wrap: [TypedGlyph] = []
        TypewriterCore.type("the quick brown fox", into: &wrap)
        let lines = TypewriterCore.layoutLines(wrap, columns: 10).map { $0.map(\.text).joined() }
        TestSupport.expectEqual(lines, ["the quick", "brown fox"])
        // A word longer than the line is broken at the margin.
        var longWord: [TypedGlyph] = []
        TypewriterCore.type("abcdefghijkl", into: &longWord)
        TestSupport.expectEqual(TypewriterCore.layoutLines(longWord, columns: 5).map { $0.count }, [5, 5, 2])
        // A carriage return starts an empty line, so the carriage sits at column 0.
        var returned: [TypedGlyph] = []
        TypewriterCore.type("hi\n", into: &returned)
        TestSupport.expectEqual(TypewriterCore.layoutLines(returned, columns: 10).last?.count, 0)
    }
}
