import Foundation

extension AstroStack {
    public struct Star: Equatable, Sendable {
        public let x, y, brightness: Double
        public let radius: Double?
    }

    public struct Registration: Equatable, Sendable {
        public let dx, dy, meanError: Double
        public let matchedStars: Int
        public let accepted: Bool
    }

    // Same clipped box filter as StarDetectionService, using linear RGB16
    // luminance directly. Integer weights avoid false peaks on flat fields.
    private struct Rows {
        let image: RGB16Image
        let radius: Int
        var columns: [Int]
        var y = 0

        init(_ image: RGB16Image, radius: Int) {
            self.image = image
            self.radius = radius
            columns = [Int](repeating: 0, count: image.width)
            for i in 0..<min(radius, image.height) { accumulate(i, sign: 1) }
        }

        mutating func accumulate(_ row: Int, sign: Int) {
            for x in 0..<image.width {
                let p = (row * image.width + x) * 3
                let r = Int(image.samples[p]), g = Int(image.samples[p + 1]), b = Int(image.samples[p + 2])
                columns[x] += sign * (2126 * r + 7152 * g + 722 * b)
            }
        }

        mutating func next(into row: inout [Double]) throws {
            try Task.checkCancellation()
            if y + radius < image.height { accumulate(y + radius, sign: 1) }
            if y > radius { accumulate(y - radius - 1, sign: -1) }
            let height = min(image.height, y + radius + 1) - max(0, y - radius)
            var sum = columns.prefix(radius).reduce(0, +)
            for x in 0..<image.width {
                if x + radius < image.width { sum += columns[x + radius] }
                if x > radius { sum -= columns[x - radius - 1] }
                let width = min(image.width, x + radius + 1) - max(0, x - radius)
                row[x] = Double(sum) / (65535.0 * 10000.0 * Double(width * height))
            }
            y += 1
        }
    }

    /// Detect strict local peaks, then measure their threshold-weighted
    /// centroids in an 11×11 window. Two passes need only 11 luminance rows.
    public static func stars(in image: RGB16Image, blurRadius: Int = 1,
                             brightnessThreshold: Double = 0.3) throws -> [Star] {
        guard (0...32).contains(blurRadius), (0...1).contains(brightnessThreshold) else {
            throw PhotographyError.invalidSamples
        }
        let w = image.width, h = image.height
        guard w >= 3, h >= 3 else { return [] }
        var rows = Rows(image, radius: blurRadius)
        var row = [Double](repeating: 0, count: w)
        var sum = 0.0
        for _ in 0..<h {
            try rows.next(into: &row)
            sum += row.reduce(0, +)
        }
        let background = sum / Double(w * h)
        let threshold = background + brightnessThreshold * (1 - background)
        var ring = [[Double]](repeating: row, count: 11)
        rows = Rows(image, radius: blurRadius)
        var stars = [Star]()
        for y in 1..<(h - 1) {
            while rows.y < min(h, y + 6) {
                let index = rows.y % 11
                try rows.next(into: &ring[index])
            }
            peaks: for x in 1..<(w - 1) {
                let value = ring[y % 11][x]
                guard value >= threshold else { continue }
                for j in (y - 1)...(y + 1) {
                    for i in (x - 1)...(x + 1) where i != x || j != y {
                        if ring[j % 11][i] >= value { continue peaks }
                    }
                }
                var sx = 0.0, sy = 0.0, total = 0.0
                var count = 0, radiusSquared = 0
                for j in max(0, y - 5)...min(h - 1, y + 5) {
                    for i in max(0, x - 5)...min(w - 1, x + 5) {
                        let weight = ring[j % 11][i] - threshold
                        guard weight >= 0 else { continue }
                        total += weight
                        sx += Double(i) * weight
                        sy += Double(j) * weight
                        radiusSquared = max(radiusSquared, (i - x) * (i - x) + (j - y) * (j - y))
                        count += 1
                    }
                }
                if total > 0, count <= 50 {
                    stars.append(Star(x: sx / total, y: sy / total, brightness: value,
                                      radius: radiusSquared == 0 ? nil : sqrt(Double(radiusSquared))))
                }
            }
        }
        return stars
    }

    public static func focusScore(_ stars: [Star]) -> Double {
        let radii = stars.compactMap(\.radius)
        let radius = radii.isEmpty ? 5 : radii.reduce(0, +) / Double(radii.count)
        return stars.reduce(0) { $0 + $1.brightness } / radius
    }

    /// Test translations of the 20 brightest peaks. In contrast to the
    /// original first-hit match, a measured star can support only one pair.
    /// Fewer than three distinct pairs cannot establish registration.
    public static func register(reference: [Star], frame: [Star], matchRadius: Double = 10,
                                maximumError: Double = 20) throws -> Registration {
        guard matchRadius.isFinite, matchRadius > 0, maximumError.isFinite, maximumError > 0 else {
            throw PhotographyError.invalidSamples
        }
        let n = min(reference.count, frame.count, 20)
        let anchors = reference.sorted { $0.brightness > $1.brightness }.prefix(n)
        let points = frame.sorted { $0.brightness > $1.brightness }.prefix(n)
        var best = Registration(dx: 0, dy: 0, meanError: .infinity, matchedStars: 0, accepted: false)
        for a in anchors {
            for b in points {
                let dx = a.x - b.x, dy = a.y - b.y
                var used = 0, count = 0
                var total = 0.0
                for ref in anchors {
                    var nearest = matchRadius
                    var bit = 0
                    for (i, p) in points.enumerated() where used & (1 << i) == 0 {
                        let distance = hypot(p.x + dx - ref.x, p.y + dy - ref.y)
                        if distance < nearest {
                            nearest = distance
                            bit = 1 << i
                        }
                    }
                    if bit != 0 {
                        total += nearest
                        used |= bit
                        count += 1
                    }
                }
                guard count > 0 else { continue }
                let error = total / Double(count)
                if count > best.matchedStars || (count == best.matchedStars && error < best.meanError) {
                    best = Registration(dx: dx, dy: dy, meanError: error, matchedStars: count,
                                        accepted: count >= 3 && error < maximumError)
                }
            }
        }
        return best
    }
}
