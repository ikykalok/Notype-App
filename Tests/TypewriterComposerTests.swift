import Foundation

enum TypewriterComposerTests {
    static func run() {
        // Pieces come back in order: title, text, table, diagram.
        let json = """
        Sure! {"pieces":[
          {"type":"title","text":"Weekly plan"},
          {"type":"text","text":"Ship the onboarding first."},
          {"type":"table","columns":["Day","Task"],"rows":[["Mon","Design","extra"],["Tue"]]},
          {"type":"diagram","title":"Signup flow","nodes":[
             {"id":"a","label":"Open app","shape":"ellipse"},
             {"id":"b","label":"Sign in","shape":"box"},
             {"id":"a","label":"Duplicate id"}],
           "edges":[{"from":"a","to":"b","label":""},{"from":"b","to":"zz"},{"from":"b","to":"b"}]}
        ]}
        """
        guard let composed = TypewriterComposer.parse(json) else {
            TestSupport.expectEqual("parse failed", "parsed")
            return
        }
        TestSupport.expectEqual(composed.pieces.count, 4)

        if case .block(let title) = composed.pieces[0] {
            TestSupport.expectEqual(title.kind, .title)
            TestSupport.expectEqual(title.text, "Weekly plan")
        } else { TestSupport.expectEqual("piece 0", "title") }

        if case .text(let text) = composed.pieces[1] {
            TestSupport.expectEqual(text, "Ship the onboarding first.")
        } else { TestSupport.expectEqual("piece 1", "text") }

        // Rows are trimmed or padded to one cell per column.
        if case .block(let table) = composed.pieces[2] {
            TestSupport.expectEqual(table.rows, [["Mon", "Design"], ["Tue", ""]])
        } else { TestSupport.expectEqual("piece 2", "table") }

        // Duplicate nodes, dangling edges, self-loops and empty labels are dropped.
        if case .block(let diagram) = composed.pieces[3] {
            TestSupport.expectEqual(diagram.nodes.map(\.id), ["a", "b"])
            TestSupport.expectEqual(diagram.edges, [DiagramEdge(from: "a", to: "b", label: nil)])
            TestSupport.expectEqual(diagram.text, "Signup flow")
            TestSupport.expectEqual(diagram.plainText, "Signup flow\nOpen app → Sign in")
        } else { TestSupport.expectEqual("piece 3", "diagram") }

        // Numeric ids, "source"/"target" keys, a missing label and one broken piece still work.
        let loose = """
        {"pieces":[{"type":"diagram","nodes":[{"id":1,"label":"Sign up"},{"id":2,"text":"Is admin?","shape":"Diamond"},
          {"id":3,"label":"Admin page"},{"id":4}],"edges":[{"source":1,"target":2},{"from":2,"to":3,"label":"yes"}]},
          {"type":"table","columns":"not an array"},
          {"type":"table","columns":["A","B"],"rows":[["",""],[1,true]]}]}
        """
        if let parsed = TypewriterComposer.parse(loose), case .block(let d) = parsed.pieces.first {
            TestSupport.expectEqual(d.nodes.map(\.label), ["Sign up", "Is admin?", "Admin page", "4"])
            TestSupport.expectEqual(d.nodes[1].shape, "diamond")
            TestSupport.expectEqual(d.edges.count, 2)
            TestSupport.expectEqual(parsed.pieces.count, 2)
            if case .block(let t) = parsed.pieces[1] { TestSupport.expectEqual(t.rows, [["1", "Yes"]]) }
        } else { TestSupport.expectEqual("loose parse", "diagram") }

        // Devanagari never reaches the page: it is spelled in Latin letters as a last guard.
        TestSupport.expectEqual(TypewriterComposer.hasDevanagari("कल मिलते हैं"), true)
        TestSupport.expectEqual(TypewriterComposer.hasDevanagari("kal milte hain"), false)
        TestSupport.expectEqual(TypewriterComposer.hasDevanagari(TypewriterComposer.latinized("कल मिलते हैं")), false)
        TestSupport.expectEqual(TypewriterComposer.latinized("Launch on Friday"), "Launch on Friday")
        let mixed = ComposedLetter(pieces: [.text("नमस्ते"), .block(LetterBlock(kind: .table, columns: ["नाम"], rows: [["राम"]]))])
        TestSupport.expectEqual(TypewriterComposer.hasDevanagari(mixed.latinized().plainText), false)

        // Garbage gives nil so the caller falls back to the spoken words.
        TestSupport.expectEqual(TypewriterComposer.parse("no json here") == nil, true)
        TestSupport.expectEqual(TypewriterComposer.parse("{\"pieces\":[]}")?.isEmpty, true)

        // A block sits on its own line and typing resumes on a fresh one.
        var glyphs: [TypedGlyph] = []
        TypewriterCore.type("hi", into: &glyphs)
        let id = UUID()
        glyphs.append(TypedGlyph(text: TypedGlyph.blockPlaceholder, block: id))
        let lines = TypewriterCore.layoutLines(glyphs, columns: 20)
        TestSupport.expectEqual(lines.count, 3)
        TestSupport.expectEqual(lines[1].first?.block, id)
        TestSupport.expectEqual(lines[2].count, 0)

        // Backspace takes a block away in one go, even in strike mode.
        TestSupport.expectEqual(TypewriterCore.backspace(&glyphs, mode: .strike), true)
        TestSupport.expectEqual(glyphs.contains { $0.isBlock }, false)
        TestSupport.expectEqual(TypewriterCore.plainText(glyphs), "hi")
    }
}
