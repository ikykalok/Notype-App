import AppKit

/// Generates a seamless sheet of paper texture: mottled colour (warm and cool patches),
/// fine grain, coloured fibres and dark specks, so the paper never reads as flat colour.
/// Each tone is made once and cached.
enum PaperGrain {
    /// Tile size in pixels; drawn at half that in points so it is sharp on Retina.
    private static let pixels = 768
    private static var cache: [PaperTone: NSImage] = [:]
    private static let lock = NSLock()

    static func image(for tone: PaperTone) -> NSImage {
        lock.lock()
        defer { lock.unlock() }
        if let cached = cache[tone] { return cached }
        let made = make(tone: tone)
        cache[tone] = made
        return made
    }

    /// Builds the default cream sheet off the main thread so the first window opens
    /// without a pause; other papers are made the first time they are used.
    static func warmUp() {
        DispatchQueue.global(qos: .userInitiated).async { _ = image(for: .cream) }
    }

    private static func base(_ tone: PaperTone) -> (Float, Float, Float) {
        switch tone {
        case .cream: return (0.918, 0.894, 0.846)
        case .ivory: return (0.955, 0.940, 0.905)
        case .grey: return (0.862, 0.855, 0.835)
        case .kraft: return (0.78, 0.66, 0.5)
        case .airmail: return (0.88, 0.91, 0.94)
        }
    }

    private static func make(tone: PaperTone) -> NSImage {
        // Fast even in unoptimised builds: colour patches come from tiny noise grids that
        // Core Graphics scales up smoothly, so only the fine grain is drawn per pixel.
        let size = pixels
        var rng = SeededGenerator(seed: 7 + UInt64(PaperTone.allCases.firstIndex(of: tone) ?? 0))
        let (r0, g0, b0) = base(tone)
        let space = CGColorSpaceCreateDeviceRGB()
        guard let context = CGContext(
            data: nil, width: size, height: size, bitsPerComponent: 8, bytesPerRow: size * 4,
            space: space, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
        ) else { return NSImage(size: NSSize(width: size / 2, height: size / 2)) }
        context.setFillColor(red: CGFloat(r0), green: CGFloat(g0), blue: CGFloat(b0), alpha: 1)
        context.fill(CGRect(x: 0, y: 0, width: size, height: size))

        /// A small tileable grid of soft patches, scaled up over the whole tile.
        /// One pixel of wrapped border on each side keeps the smoothing seamless.
        func patches(grid: Int, alpha: CGFloat, warmth: Bool) {
            let padded = grid + 2
            var bytes = [UInt8](repeating: 0, count: padded * padded * 4)
            var cells = [(UInt8, UInt8, UInt8, UInt8)](repeating: (0, 0, 0, 0), count: grid * grid)
            for index in 0..<cells.count {
                let light = Double.random(in: 0...1, using: &rng)
                if warmth {
                    // Warm (amber) or cool (grey-blue) drift.
                    cells[index] = light > 0.5 ? (200, 150, 80, UInt8(light * 255)) : (90, 110, 140, UInt8((1 - light) * 255))
                } else {
                    // Lighter or darker patches.
                    cells[index] = light > 0.5 ? (255, 255, 250, UInt8((light - 0.5) * 2 * 255)) : (60, 45, 30, UInt8((0.5 - light) * 2 * 255))
                }
            }
            for y in 0..<padded {
                for x in 0..<padded {
                    let cell = cells[((y + grid - 1) % grid) * grid + (x + grid - 1) % grid]
                    let i = (y * padded + x) * 4
                    let a = Int(cell.3)
                    bytes[i] = UInt8(Int(cell.0) * a / 255)
                    bytes[i + 1] = UInt8(Int(cell.1) * a / 255)
                    bytes[i + 2] = UInt8(Int(cell.2) * a / 255)
                    bytes[i + 3] = cell.3
                }
            }
            guard let provider = CGDataProvider(data: Data(bytes) as CFData),
                  let image = CGImage(width: padded, height: padded, bitsPerComponent: 8, bitsPerPixel: 32,
                                      bytesPerRow: padded * 4, space: space,
                                      bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.premultipliedLast.rawValue),
                                      provider: provider, decode: nil, shouldInterpolate: true, intent: .defaultIntent)
            else { return }
            let cell = CGFloat(size) / CGFloat(grid)
            context.saveGState()
            context.interpolationQuality = .high
            context.setAlpha(alpha)
            context.draw(image, in: CGRect(x: -cell, y: -cell, width: cell * CGFloat(padded), height: cell * CGFloat(padded)))
            context.restoreGState()
        }
        patches(grid: 3, alpha: 0.05, warmth: true)
        patches(grid: 4, alpha: 0.07, warmth: false)
        patches(grid: 9, alpha: 0.05, warmth: false)
        patches(grid: 22, alpha: 0.035, warmth: false)

        // Fine grain: one random value per pixel, drawn as a faint dark wash.
        var grain = [UInt8](repeating: 0, count: size * size)
        var state: UInt32 = 2463534242
        for index in 0..<grain.count {
            state ^= state << 13
            state ^= state >> 17
            state ^= state << 5
            grain[index] = UInt8(truncatingIfNeeded: state)
        }
        if let provider = CGDataProvider(data: Data(grain) as CFData),
           let mask = CGImage(maskWidth: size, height: size, bitsPerComponent: 8, bitsPerPixel: 8, bytesPerRow: size,
                              provider: provider, decode: nil, shouldInterpolate: false) {
            context.saveGState()
            context.clip(to: CGRect(x: 0, y: 0, width: size, height: size), mask: mask)
            context.setFillColor(red: 0.3, green: 0.24, blue: 0.16, alpha: 0.05)
            context.fill(CGRect(x: 0, y: 0, width: size, height: size))
            context.restoreGState()
        }

        let S = CGFloat(size)
        /// Draws a mark at its place and, near an edge, again on the far side so the tile wraps.
        func wrapped(_ x: CGFloat, _ y: CGFloat, reach: CGFloat, draw: (CGFloat, CGFloat) -> Void) {
            for dx in [-S, 0, S] where x + dx > -reach && x + dx < S + reach {
                for dy in [-S, 0, S] where y + dy > -reach && y + dy < S + reach {
                    draw(x + dx, y + dy)
                }
            }
        }

        // Fibres: short curved hairs in brown, pale and the odd blue or red thread.
        let fibreColours: [(CGFloat, CGFloat, CGFloat, ClosedRange<CGFloat>)] = [
            (0.35, 0.27, 0.18, 0.06...0.16),
            (0.35, 0.27, 0.18, 0.06...0.16),
            (1, 1, 1, 0.18...0.35),
            (1, 1, 1, 0.18...0.35),
            (0.3, 0.38, 0.6, 0.06...0.12),
            (0.6, 0.3, 0.28, 0.05...0.1),
        ]
        context.setLineCap(.round)
        for _ in 0..<800 {
            let x = CGFloat.random(in: 0..<S, using: &rng), y = CGFloat.random(in: 0..<S, using: &rng)
            let length = CGFloat.random(in: 5...26, using: &rng)
            let angle = CGFloat.random(in: 0...(2 * .pi), using: &rng)
            let bend = CGFloat.random(in: -0.9...0.9, using: &rng)
            let colour = fibreColours[Int.random(in: 0..<fibreColours.count, using: &rng)]
            let alpha = CGFloat.random(in: colour.3, using: &rng)
            let width = CGFloat.random(in: 0.5...1.4, using: &rng)
            wrapped(x, y, reach: length) { ox, oy in
                context.setStrokeColor(red: colour.0, green: colour.1, blue: colour.2, alpha: alpha)
                context.setLineWidth(width)
                context.move(to: CGPoint(x: ox, y: oy))
                context.addQuadCurve(
                    to: CGPoint(x: ox + cos(angle) * length, y: oy + sin(angle) * length),
                    control: CGPoint(x: ox + cos(angle + bend) * length / 2, y: oy + sin(angle + bend) * length / 2)
                )
                context.strokePath()
            }
        }

        // Dark specks and a few pale inclusions.
        for _ in 0..<240 {
            let x = CGFloat.random(in: 0..<S, using: &rng), y = CGFloat.random(in: 0..<S, using: &rng)
            let dark = Double.random(in: 0...1, using: &rng) < 0.8
            let r = CGFloat.random(in: dark ? 0.8...2.6 : 1.5...4, using: &rng)
            let alpha = CGFloat.random(in: dark ? 0.25...0.75 : 0.25...0.5, using: &rng)
            let squash = CGFloat.random(in: 0.55...1, using: &rng)
            wrapped(x, y, reach: r * 2) { ox, oy in
                if dark {
                    context.setFillColor(red: 0.2, green: 0.16, blue: 0.12, alpha: alpha)
                } else {
                    context.setFillColor(red: 1, green: 0.99, blue: 0.96, alpha: alpha)
                }
                context.fillEllipse(in: CGRect(x: ox - r, y: oy - r * squash, width: r * 2, height: r * 2 * squash))
            }
        }

        guard let cgImage = context.makeImage() else { return NSImage() }
        return NSImage(cgImage: cgImage, size: NSSize(width: size / 2, height: size / 2))
    }
}
