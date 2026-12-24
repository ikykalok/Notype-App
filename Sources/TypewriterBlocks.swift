import AppKit
import SwiftUI

/// Draws a title, table or diagram on its own line of a letter. A fresh block animates
/// in: a title types itself, a table rules itself row by row, a diagram sketches itself.
struct BlockView: View {
    let block: LetterBlock
    let style: LetterStyle
    let fontSize: CGFloat
    let width: CGFloat
    /// True when the block has just arrived and should animate in.
    var animate = false
    /// The paper visible above the type guide. A diagram takes all of it and is drawn
    /// centred in it, shrunk to fit, so it never runs off the top of the page.
    var room: CGFloat = 420

    static func height(of block: LetterBlock, fontSize: CGFloat, width: CGFloat, room: CGFloat = 420) -> CGFloat {
        switch block.kind {
        case .title:
            return fontSize * 3.1
        case .table:
            return CGFloat(block.rows.count + 1) * fontSize * 1.9 + 18
        case .diagram:
            return max(160, room)
        }
    }

    /// How long the arrival animation takes, so typing waits for it.
    static func revealDuration(of block: LetterBlock) -> Double {
        switch block.kind {
        case .title: return Double(block.text.count) * 0.05 + 0.35
        case .table: return Double(block.rows.count + 1) * 0.14 + 0.3
        case .diagram: return 1.6
        }
    }

    var body: some View {
        switch block.kind {
        case .title:
            TitleBlock(text: block.text, style: style, fontSize: fontSize, width: width, animate: animate)
        case .table:
            TableBlock(block: block, style: style, fontSize: fontSize, width: width, animate: animate)
        case .diagram:
            DiagramBlock(block: block, style: style, fontSize: fontSize, width: width,
                         height: Self.height(of: block, fontSize: fontSize, width: width, room: room), animate: animate)
        }
    }
}

// MARK: - Title

/// A centred, letter-spaced, underlined heading that types itself in.
private struct TitleBlock: View {
    let text: String
    let style: LetterStyle
    let fontSize: CGFloat
    let width: CGFloat
    let animate: Bool
    @State private var shown = 0

    var body: some View {
        let ink = Ink.ink(style.ink)
        let visible = animate ? String(text.uppercased().prefix(shown)) : text.uppercased()
        VStack(spacing: 6) {
            Text(visible.isEmpty ? " " : visible)
                .font(.custom(Ink.typeFont, size: fontSize * 1.45))
                .kerning(fontSize * 0.18)
                .foregroundStyle(ink.opacity(0.9))
                .shadow(color: ink.opacity(0.3), radius: 0.6)
                .lineLimit(1)
                .minimumScaleFactor(0.5)
            // A typed underline of dashes, as on a real machine.
            Text(String(repeating: "–", count: max(4, min(text.count + 2, 40))))
                .font(.custom(Ink.typeFont, size: fontSize * 0.9))
                .foregroundStyle(ink.opacity(0.55))
                .lineLimit(1)
                .opacity(!animate || shown >= text.count ? 1 : 0)
        }
        .frame(width: width)
        .onAppear {
            guard animate else { return }
            for index in 0..<text.count {
                DispatchQueue.main.asyncAfter(deadline: .now() + Double(index) * 0.05) {
                    shown = index + 1
                    // A soft key every other letter keeps it smooth.
                    if index % 2 == 0 { TypewriterSoundPlayer.shared.play(.key) }
                }
            }
        }
    }
}

// MARK: - Table

/// A ruled table typed in the letter's ink. Rows rule themselves in one after another.
private struct TableBlock: View {
    let block: LetterBlock
    let style: LetterStyle
    let fontSize: CGFloat
    let width: CGFloat
    let animate: Bool
    @State private var rowsShown = 0

    var body: some View {
        let ink = Ink.ink(style.ink)
        let rowHeight = fontSize * 1.9
        let columns = max(1, block.columns.count)
        let cellWidth = width / CGFloat(columns)
        let allRows = [block.columns] + block.rows
        let visibleRows = animate ? min(rowsShown, allRows.count) : allRows.count

        VStack(alignment: .leading, spacing: 0) {
            ForEach(Array(allRows.prefix(visibleRows).enumerated()), id: \.offset) { index, row in
                HStack(spacing: 0) {
                    ForEach(0..<columns, id: \.self) { column in
                        let cell = column < row.count ? row[column] : ""
                        Text(index == 0 ? cell.uppercased() : cell)
                            .font(.custom(Ink.typeFont, size: index == 0 ? fontSize * 0.78 : fontSize * 0.88))
                            .kerning(index == 0 ? 1.2 : 0)
                            .foregroundStyle(ink.opacity(index == 0 ? 0.95 : 0.85))
                            .lineLimit(1)
                            .minimumScaleFactor(0.6)
                            .padding(.horizontal, 8)
                            .frame(width: cellWidth, height: rowHeight, alignment: .leading)
                            .overlay(alignment: .leading) {
                                if column > 0 { InkRule(vertical: true).stroke(ink.opacity(0.35), lineWidth: 0.8).frame(width: 1) }
                            }
                    }
                }
                .overlay(alignment: .bottom) {
                    InkRule(vertical: false)
                        .stroke(ink.opacity(index == 0 ? 0.7 : 0.3), lineWidth: index == 0 ? 1.3 : 0.7)
                        .frame(height: 1)
                }
                .transition(.opacity.combined(with: .move(edge: .top)))
            }
        }
        .overlay(alignment: .top) {
            InkRule(vertical: false).stroke(ink.opacity(0.7), lineWidth: 1.3).frame(height: 1)
        }
        .shadow(color: ink.opacity(0.25), radius: 0.5)
        .frame(width: width, alignment: .leading)
        .padding(.vertical, 9)
        .onAppear {
            guard animate else { return }
            TypewriterSoundPlayer.shared.play(.feed)
            for index in 0..<allRows.count {
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.1 + Double(index) * 0.14) {
                    withAnimation(.easeOut(duration: 0.2)) { rowsShown = index + 1 }
                }
            }
        }
    }
}

/// A ruled line with the slightest wobble, as if drawn with a ruler and a pen.
private struct InkRule: Shape {
    let vertical: Bool

    func path(in rect: CGRect) -> Path {
        var path = Path()
        if vertical {
            path.move(to: CGPoint(x: rect.midX, y: rect.minY))
            path.addQuadCurve(to: CGPoint(x: rect.midX, y: rect.maxY), control: CGPoint(x: rect.midX + 0.6, y: rect.midY))
        } else {
            path.move(to: CGPoint(x: rect.minX, y: rect.midY))
            path.addQuadCurve(to: CGPoint(x: rect.maxX, y: rect.midY), control: CGPoint(x: rect.midX, y: rect.midY + 0.7))
        }
        return path
    }
}

// MARK: - Diagram

/// Where each box of a diagram goes: steps flow left to right in columns, branches stack.
struct DiagramLayout {
    struct Placed {
        var node: DiagramNode
        var frame: CGRect
        var lines: [String]
    }

    let placed: [Placed]
    let size: CGSize

    init(block: LetterBlock, fontSize: CGFloat) {
        let nodes = block.nodes
        let ids = nodes.map(\.id)
        var incoming: [String: Int] = Dictionary(uniqueKeysWithValues: ids.map { ($0, 0) })
        var outgoing: [String: [String]] = [:]
        for edge in block.edges {
            incoming[edge.to, default: 0] += 1
            outgoing[edge.from, default: []].append(edge.to)
        }

        // Longest-path layering from the roots, so arrows point forward.
        var level: [String: Int] = [:]
        var queue = ids.filter { incoming[$0] == 0 }
        if queue.isEmpty, let first = ids.first { queue = [first] }
        for root in queue { level[root] = 0 }
        var guardCount = 0
        while !queue.isEmpty, guardCount < 400 {
            guardCount += 1
            let current = queue.removeFirst()
            for next in outgoing[current] ?? [] where (level[next] ?? -1) < (level[current] ?? 0) + 1 {
                level[next] = min((level[current] ?? 0) + 1, ids.count)
                queue.append(next)
            }
        }
        for id in ids where level[id] == nil { level[id] = 0 }

        // Too many columns read badly on a page: fold long chains into rows of four.
        let maxLevel = level.values.max() ?? 0
        let perRow = maxLevel >= 5 ? 4 : maxLevel + 1
        let font = NSFont(name: Ink.typeFont, size: fontSize) ?? .systemFont(ofSize: fontSize)
        let boxHeight = fontSize * 3.2
        let columnGap = fontSize * 4.2
        let rowGap = fontSize * 1.8

        func wrap(_ label: String) -> [String] {
            let words = label.split(separator: " ").map(String.init)
            var lines: [String] = []
            var current = ""
            for word in words {
                let candidate = current.isEmpty ? word : current + " " + word
                if (candidate as NSString).size(withAttributes: [.font: font]).width > fontSize * 9, !current.isEmpty {
                    lines.append(current)
                    current = word
                } else {
                    current = candidate
                }
            }
            if !current.isEmpty { lines.append(current) }
            return Array(lines.prefix(2))
        }

        var columnsOfNodes: [Int: [DiagramNode]] = [:]
        for node in nodes { columnsOfNodes[level[node.id] ?? 0, default: []].append(node) }
        let boxWidth = fontSize * 10.5

        var placed: [Placed] = []
        var bandTop: CGFloat = 0
        var width: CGFloat = 0
        for band in 0...(maxLevel / max(perRow, 1)) {
            let bandLevels = (band * perRow)..<min((band + 1) * perRow, maxLevel + 1)
            let tallest = bandLevels.map { columnsOfNodes[$0]?.count ?? 0 }.max() ?? 1
            let bandHeight = CGFloat(tallest) * boxHeight + CGFloat(max(0, tallest - 1)) * rowGap
            for levelIndex in bandLevels {
                let column = levelIndex - band * perRow
                let group = columnsOfNodes[levelIndex] ?? []
                let groupHeight = CGFloat(group.count) * boxHeight + CGFloat(max(0, group.count - 1)) * rowGap
                for (index, node) in group.enumerated() {
                    let x = CGFloat(column) * (boxWidth + columnGap)
                    let y = bandTop + (bandHeight - groupHeight) / 2 + CGFloat(index) * (boxHeight + rowGap)
                    placed.append(Placed(node: node, frame: CGRect(x: x, y: y, width: boxWidth, height: boxHeight), lines: wrap(node.label)))
                    width = max(width, x + boxWidth)
                }
            }
            bandTop += bandHeight + rowGap * 2.2
        }
        // Keep the original node order so drawing follows the speaker.
        let order = Dictionary(uniqueKeysWithValues: ids.enumerated().map { ($1, $0) })
        self.placed = placed.sorted { (order[$0.node.id] ?? 0) < (order[$1.node.id] ?? 0) }
        self.size = CGSize(width: max(width, 1) + 8, height: max(bandTop - rowGap * 2.2, boxHeight) + 8)
    }
}

/// A diagram drawn on the letter like a quick pen sketch: wobbly double-stroked boxes,
/// ellipses and diamonds, curved arrows and handwritten-looking labels.
private struct DiagramBlock: View {
    let block: LetterBlock
    let style: LetterStyle
    let fontSize: CGFloat
    let width: CGFloat
    let height: CGFloat
    let animate: Bool
    @State private var progress: Double = 0

    var body: some View {
        let layout = DiagramLayout(block: block, fontSize: fontSize * 0.8)
        let titleRoom: CGFloat = block.text.isEmpty ? 0 : fontSize * 2.2
        // Fit inside the slot both ways, never enlarge, and keep a little air around it.
        let scale = min(1, width / max(layout.size.width, 1), (height - titleRoom - 24) / max(layout.size.height, 1))
        VStack(alignment: .center, spacing: 6) {
            if !block.text.isEmpty {
                Text(block.text)
                    .font(.custom(Ink.typeFont, size: fontSize))
                    .foregroundStyle(Ink.ink(style.ink).opacity(0.85))
                    .underline(color: Ink.ink(style.ink).opacity(0.4))
            }
            SketchCanvas(block: block, layout: layout, ink: Ink.ink(style.ink), fontSize: fontSize * 0.8,
                         progress: animate ? progress : 1)
                .frame(width: layout.size.width, height: layout.size.height)
                .scaleEffect(scale, anchor: .top)
                .frame(width: layout.size.width * scale, height: layout.size.height * scale, alignment: .top)
        }
        .frame(width: width, height: height, alignment: .center)
        .onAppear {
            guard animate else { return }
            // One soft sound for the whole drawing, never a burst of key clicks.
            TypewriterSoundPlayer.shared.play(.page)
            withAnimation(.easeInOut(duration: 1.5)) { progress = 1 }
        }
    }
}

/// Animatable so `progress` interpolates: each box and arrow draws in turn.
private struct SketchCanvas: View, Animatable {
    let block: LetterBlock
    let layout: DiagramLayout
    let ink: Color
    let fontSize: CGFloat
    var progress: Double

    var animatableData: Double {
        get { progress }
        set { progress = newValue }
    }

    var body: some View {
        Canvas { context, _ in
            let frames = Dictionary(uniqueKeysWithValues: layout.placed.map { ($0.node.id, $0.frame) })
            let total = Double(layout.placed.count + block.edges.count)
            func share(_ index: Int) -> Double { max(0, min(1, progress * total - Double(index))) }

            // Boxes first, in the order they were spoken.
            for (index, placed) in layout.placed.enumerated() {
                let amount = share(index)
                guard amount > 0 else { continue }
                let seed = Self.seed(placed.node.id)
                let shape = placed.node.shape ?? "box"
                for pass in 0..<2 {
                    let outline = Self.sketch(shape: shape, in: placed.frame, seed: seed &+ UInt64(pass * 97))
                    context.stroke(outline.trimmedPath(from: 0, to: amount), with: .color(ink.opacity(pass == 0 ? 0.85 : 0.4)),
                                   style: StrokeStyle(lineWidth: pass == 0 ? 1.5 : 0.9, lineCap: .round, lineJoin: .round))
                }
                if amount > 0.6 {
                    let alpha = (amount - 0.6) / 0.4
                    for (lineIndex, line) in placed.lines.enumerated() {
                        let lineHeight = fontSize * 1.3
                        let top = placed.frame.midY - CGFloat(placed.lines.count) * lineHeight / 2 + lineHeight / 2
                        context.draw(
                            Text(line).font(.custom(Ink.typeFont, size: fontSize)).foregroundColor(ink.opacity(0.9 * alpha)),
                            at: CGPoint(x: placed.frame.midX, y: top + CGFloat(lineIndex) * lineHeight)
                        )
                    }
                }
            }

            // Then the arrows.
            for (index, edge) in block.edges.enumerated() {
                let amount = share(layout.placed.count + index)
                guard amount > 0, let from = frames[edge.from], let to = frames[edge.to] else { continue }
                let (start, end) = Self.anchors(from: from, to: to)
                let control = CGPoint(x: (start.x + end.x) / 2 + (end.y - start.y) * 0.12,
                                      y: (start.y + end.y) / 2 - (end.x - start.x) * 0.06)
                var line = Path()
                line.move(to: start)
                line.addQuadCurve(to: end, control: control)
                context.stroke(line.trimmedPath(from: 0, to: amount), with: .color(ink.opacity(0.8)),
                               style: StrokeStyle(lineWidth: 1.4, lineCap: .round))
                if amount >= 0.98 {
                    let angle = atan2(end.y - control.y, end.x - control.x)
                    var head = Path()
                    let length: CGFloat = 9
                    head.move(to: CGPoint(x: end.x - cos(angle - 0.45) * length, y: end.y - sin(angle - 0.45) * length))
                    head.addLine(to: end)
                    head.addLine(to: CGPoint(x: end.x - cos(angle + 0.45) * length, y: end.y - sin(angle + 0.45) * length))
                    context.stroke(head, with: .color(ink.opacity(0.85)), style: StrokeStyle(lineWidth: 1.4, lineCap: .round, lineJoin: .round))
                    if let label = edge.label {
                        let mid = CGPoint(x: (start.x + 2 * control.x + end.x) / 4, y: (start.y + 2 * control.y + end.y) / 4 - fontSize * 0.7)
                        context.draw(Text(label).font(.custom(Ink.uiFont, size: fontSize * 0.8)).foregroundColor(ink.opacity(0.7)), at: mid)
                    }
                }
            }
        }
    }

    /// A stable seed per node, so its wobble looks the same every time.
    static func seed(_ id: String) -> UInt64 {
        id.unicodeScalars.reduce(1469598103934665603) { ($0 ^ UInt64($1.value)) &* 1099511628211 }
    }

    /// An outline that wobbles slightly, like a shape drawn quickly by hand.
    static func sketch(shape: String, in rect: CGRect, seed: UInt64) -> Path {
        var rng = SeededGenerator(seed: seed)
        func jitter(_ point: CGPoint, _ amount: CGFloat = 1.8) -> CGPoint {
            CGPoint(x: point.x + CGFloat.random(in: -amount...amount, using: &rng),
                    y: point.y + CGFloat.random(in: -amount...amount, using: &rng))
        }
        var path = Path()
        switch shape {
        case "ellipse":
            let steps = 28
            for step in 0...steps {
                let angle = Double(step) / Double(steps) * 2 * .pi + 0.3
                let point = CGPoint(x: rect.midX + cos(angle) * rect.width / 2, y: rect.midY + sin(angle) * rect.height / 2)
                let p = jitter(point, 1.1)
                if step == 0 { path.move(to: p) } else { path.addLine(to: p) }
            }
        case "diamond":
            let points = [CGPoint(x: rect.midX, y: rect.minY - 4), CGPoint(x: rect.maxX + 6, y: rect.midY),
                          CGPoint(x: rect.midX, y: rect.maxY + 4), CGPoint(x: rect.minX - 6, y: rect.midY)]
            path.move(to: jitter(points[0]))
            for index in 1...4 {
                let target = points[index % 4]
                let previous = points[index - 1]
                path.addQuadCurve(to: jitter(target), control: jitter(CGPoint(x: (previous.x + target.x) / 2, y: (previous.y + target.y) / 2), 2.5))
            }
        default:
            let r: CGFloat = 6
            let corners = [CGPoint(x: rect.minX + r, y: rect.minY), CGPoint(x: rect.maxX - r, y: rect.minY),
                           CGPoint(x: rect.maxX, y: rect.minY + r), CGPoint(x: rect.maxX, y: rect.maxY - r),
                           CGPoint(x: rect.maxX - r, y: rect.maxY), CGPoint(x: rect.minX + r, y: rect.maxY),
                           CGPoint(x: rect.minX, y: rect.maxY - r), CGPoint(x: rect.minX, y: rect.minY + r)]
            path.move(to: jitter(corners[0]))
            for index in 1...8 {
                let target = corners[index % 8]
                if index % 2 == 1 {
                    let previous = corners[index - 1]
                    path.addQuadCurve(to: jitter(target), control: jitter(CGPoint(x: (previous.x + target.x) / 2, y: (previous.y + target.y) / 2), 2.2))
                } else {
                    let corner = CGPoint(x: index == 2 || index == 4 ? rect.maxX : rect.minX,
                                         y: index == 2 || index == 8 ? rect.minY : rect.maxY)
                    path.addQuadCurve(to: jitter(target, 1), control: corner)
                }
            }
        }
        return path
    }

    /// Where an arrow leaves one box and enters the next.
    static func anchors(from: CGRect, to: CGRect) -> (CGPoint, CGPoint) {
        let dx = to.midX - from.midX
        let dy = to.midY - from.midY
        if abs(dx) * 0.6 >= abs(dy) {
            return dx >= 0
                ? (CGPoint(x: from.maxX + 4, y: from.midY), CGPoint(x: to.minX - 6, y: to.midY))
                : (CGPoint(x: from.minX - 4, y: from.midY), CGPoint(x: to.maxX + 6, y: to.midY))
        }
        return dy >= 0
            ? (CGPoint(x: from.midX, y: from.maxY + 4), CGPoint(x: to.midX, y: to.minY - 6))
            : (CGPoint(x: from.midX, y: from.minY - 4), CGPoint(x: to.midX, y: to.maxY + 6))
    }
}
