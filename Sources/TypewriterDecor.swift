import SwiftUI

/// Everything printed on or attached to a sheet besides the typing: the paper itself,
/// a printed margin rule, an airmail border and a stamp.
struct SheetDecor: View {
    let note: TypewriterNote
    /// Where the sheet's top edge is (it moves down when the paper curls).
    var top: CGFloat = 0
    /// The left text margin, so the printed rule sits just outside it.
    var margin: CGFloat

    var body: some View {
        GeometryReader { geo in
            ZStack(alignment: .topLeading) {
                PaperTexture(tone: note.style.paper)
                if note.style.paper == .airmail {
                    AirmailBorder()
                }
                if note.style.printedMargin {
                    MarginRule()
                        .frame(width: 5)
                        .offset(x: max(14, margin - 22))
                }
            }
            .frame(width: geo.size.width, height: geo.size.height)
        }
    }
}

/// A thin double rule down the left margin, printed in faded red.
struct MarginRule: View {
    var body: some View {
        HStack(spacing: 2.5) {
            Rectangle().fill(Color(red: 0.75, green: 0.3, blue: 0.3).opacity(0.38)).frame(width: 1)
            Rectangle().fill(Color(red: 0.75, green: 0.3, blue: 0.3).opacity(0.22)).frame(width: 0.6)
        }
    }
}

/// The red and blue diagonal stripes round the edge of airmail paper.
struct AirmailBorder: View {
    var body: some View {
        Canvas { context, size in
            let band: CGFloat = 9
            let step: CGFloat = 26
            let colours = [Color(red: 0.78, green: 0.2, blue: 0.2), Color(red: 0.18, green: 0.3, blue: 0.62)]
            func stripe(_ index: Int, _ points: [CGPoint]) {
                var path = Path()
                path.addLines(points)
                path.closeSubpath()
                context.fill(path, with: .color(colours[index % 2].opacity(0.75)))
            }
            var i = 0
            var x: CGFloat = 0
            while x < size.width {
                stripe(i, [CGPoint(x: x, y: 0), CGPoint(x: x + 10, y: 0), CGPoint(x: x + 10 + band, y: band), CGPoint(x: x + band, y: band)])
                stripe(i + 1, [CGPoint(x: x, y: size.height), CGPoint(x: x + 10, y: size.height),
                               CGPoint(x: x + 10 + band, y: size.height - band), CGPoint(x: x + band, y: size.height - band)])
                x += step
                i += 1
            }
            var y: CGFloat = 0
            while y < size.height {
                stripe(i, [CGPoint(x: 0, y: y), CGPoint(x: 0, y: y + 10), CGPoint(x: band, y: y + 10 + band), CGPoint(x: band, y: y + band)])
                stripe(i + 1, [CGPoint(x: size.width, y: y), CGPoint(x: size.width, y: y + 10),
                               CGPoint(x: size.width - band, y: y + 10 + band), CGPoint(x: size.width - band, y: y + band)])
                y += step
                i += 1
            }
        }
        .allowsHitTesting(false)
    }
}

/// A stamp pressed onto the corner of a letter.
struct StampMark: View {
    let stamp: LetterStamp
    var date: Date = Date()

    private var dateText: String {
        date.formatted(.dateTime.day(.twoDigits).month(.abbreviated).year()).uppercased()
    }

    var body: some View {
        switch stamp {
        case .none:
            EmptyView()
        case .postmark:
            postmark
        case .airMail:
            airMail
        case .waxSeal:
            waxSeal
        case .received:
            rubber("RECEIVED", colour: Color(red: 0.7, green: 0.14, blue: 0.14))
        case .firstClass:
            postage
        }
    }

    /// Two rings round the date, with wavy cancellation lines trailing off to the left.
    private var postmark: some View {
        let ink = Color(red: 0.15, green: 0.2, blue: 0.38).opacity(0.62)
        return HStack(spacing: -6) {
            Canvas { context, size in
                for i in 0..<4 {
                    var path = Path()
                    let y = size.height * (0.28 + CGFloat(i) * 0.15)
                    path.move(to: CGPoint(x: 0, y: y))
                    for x in stride(from: 0, through: size.width, by: 2) {
                        path.addLine(to: CGPoint(x: x, y: y + sin(x * 0.22) * 2.6))
                    }
                    context.stroke(path, with: .color(ink), lineWidth: 1.4)
                }
            }
            .frame(width: 70, height: 72)
            ZStack {
                Circle().stroke(ink, lineWidth: 1.8)
                Circle().stroke(ink, lineWidth: 0.8).padding(7)
                VStack(spacing: 2) {
                    Text("NOTYPE").font(.custom(Ink.uiFont, size: 8).weight(.bold)).kerning(1.5)
                    Text(dateText).font(.custom(Ink.uiFont, size: 9).weight(.bold))
                    Text("★").font(.system(size: 7))
                }
                .foregroundStyle(ink)
            }
            .frame(width: 76, height: 76)
        }
    }

    private var airMail: some View {
        let blue = Color(red: 0.16, green: 0.28, blue: 0.6)
        return VStack(spacing: 1) {
            Text("PAR AVION").font(.custom(Ink.uiFont, size: 10).weight(.bold)).kerning(1.5)
            Text("BY AIR MAIL").font(.custom(Ink.uiFont, size: 8).weight(.bold)).kerning(1)
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 12)
        .padding(.vertical, 7)
        .background(RoundedRectangle(cornerRadius: 2).fill(blue.opacity(0.88)))
        .overlay(RoundedRectangle(cornerRadius: 2).stroke(.white.opacity(0.7), lineWidth: 1).padding(2.5))
    }

    /// Red wax with uneven edges, an embossed initial and a glossy highlight.
    private var waxSeal: some View {
        let wax = Color(red: 0.62, green: 0.08, blue: 0.1)
        return ZStack {
            WaxBlob().fill(RadialGradient(colors: [Color(red: 0.8, green: 0.16, blue: 0.16), wax], center: .topLeading, startRadius: 4, endRadius: 50))
            Circle().stroke(Color.black.opacity(0.25), lineWidth: 2).padding(12)
            Text("N")
                .font(.custom("EB Garamond", size: 30).italic())
                .foregroundStyle(Color(red: 0.42, green: 0.04, blue: 0.06))
                .shadow(color: .white.opacity(0.25), radius: 0, x: -0.6, y: -0.6)
            Ellipse().fill(.white.opacity(0.22)).frame(width: 18, height: 8).offset(x: -10, y: -16).blur(radius: 1.5)
        }
        .frame(width: 66, height: 66)
        .shadow(color: .black.opacity(0.3), radius: 3, y: 2)
    }

    private func rubber(_ word: String, colour: Color) -> some View {
        VStack(spacing: 2) {
            Text(word).font(.custom(Ink.uiFont, size: 15).weight(.heavy)).kerning(2.5)
            Text(dateText).font(.custom(Ink.uiFont, size: 9).weight(.bold))
        }
        .foregroundStyle(colour.opacity(0.7))
        .padding(.horizontal, 12)
        .padding(.vertical, 6)
        .overlay(RoundedRectangle(cornerRadius: 3).stroke(colour.opacity(0.7), lineWidth: 2))
        .overlay(RoundedRectangle(cornerRadius: 2).stroke(colour.opacity(0.5), lineWidth: 0.8).padding(3))
    }

    /// A postage stamp with a perforated edge and a little rail-and-capsule picture.
    private var postage: some View {
        ZStack {
            Perforated().fill(Color(red: 0.97, green: 0.95, blue: 0.9))
            VStack(spacing: 4) {
                ZStack {
                    RoundedRectangle(cornerRadius: 1).fill(Color(red: 0.2, green: 0.35, blue: 0.3))
                    VStack(spacing: 2) {
                        Rectangle().fill(Color(white: 0.8)).frame(height: 2.5)
                        Capsule().fill(Color(red: 0.6, green: 0.4, blue: 0.24)).frame(width: 18, height: 8)
                    }
                    .padding(.horizontal, 4)
                    .offset(y: 2)
                }
                .frame(width: 46, height: 34)
                Text("FIRST CLASS").font(.custom(Ink.uiFont, size: 6).weight(.bold)).kerning(0.8)
                    .foregroundStyle(Color(red: 0.2, green: 0.35, blue: 0.3))
            }
        }
        .frame(width: 60, height: 70)
        .shadow(color: .black.opacity(0.18), radius: 2, y: 1)
    }
}

private struct WaxBlob: Shape {
    func path(in rect: CGRect) -> Path {
        var path = Path()
        let c = CGPoint(x: rect.midX, y: rect.midY)
        let r = min(rect.width, rect.height) / 2
        for i in 0...36 {
            let a = Double(i) / 36 * 2 * .pi
            let wobble = 1 + 0.06 * sin(a * 5) + 0.04 * cos(a * 9)
            let p = CGPoint(x: c.x + cos(a) * r * wobble * 0.96, y: c.y + sin(a) * r * wobble * 0.96)
            if i == 0 { path.move(to: p) } else { path.addLine(to: p) }
        }
        path.closeSubpath()
        return path
    }
}

private struct Perforated: Shape {
    func path(in rect: CGRect) -> Path {
        var path = Path(rect)
        let hole: CGFloat = 2.2
        for x in stride(from: rect.minX + 4, to: rect.maxX, by: 6) {
            path.addEllipse(in: CGRect(x: x - hole, y: rect.minY - hole, width: hole * 2, height: hole * 2))
            path.addEllipse(in: CGRect(x: x - hole, y: rect.maxY - hole, width: hole * 2, height: hole * 2))
        }
        for y in stride(from: rect.minY + 4, to: rect.maxY, by: 6) {
            path.addEllipse(in: CGRect(x: rect.minX - hole, y: y - hole, width: hole * 2, height: hole * 2))
            path.addEllipse(in: CGRect(x: rect.maxX - hole, y: y - hole, width: hole * 2, height: hole * 2))
        }
        return path
    }

    // Holes are cut out with the even-odd rule.
    func fill<S: ShapeStyle>(_ content: S) -> some View {
        Path { p in p.addPath(path(in: CGRect(x: 0, y: 0, width: 60, height: 70))) }
            .fill(content, style: FillStyle(eoFill: true))
    }
}
