import Foundation

/// Conservative, global FocusRegistration from Photographer. Estimates
/// translation and focus breathing relative to the first image in the stack.
public struct FocusRegistration: Sendable {
    public struct Mapping: Equatable, Sendable {
        public let scale: Double
        public let dx: Double
        public let dy: Double

        public static let identity = Mapping(scale: 1, dx: 0, dy: 0)

        func sourceX(_ x: Int, _ width: Int) -> Double {
            scale * Double(x) + (1 - scale) * Double(width - 1) * 0.5 + dx
        }

        func sourceY(_ y: Int, _ height: Int) -> Double {
            scale * Double(y) + (1 - scale) * Double(height - 1) * 0.5 + dy
        }

        func shifted(by factor: Double) -> Mapping {
            Mapping(scale: scale, dx: dx * factor, dy: dy * factor)
        }
    }

    private let width, height: Int
    private let reference: [Level]

    public init(reference image: RGB16Image) {
        width = image.width
        height = image.height
        let levels = Level.pyramid(image)
        if let base = levels.first, base.correlation(base, .identity, samples: 91) >= 0 {
            reference = levels
        } else {
            reference = []
        }
    }

    /// The mapping transforms coordinates on the reference canvas into
    /// source coordinates. Ambiguous matches and small shifts return identity.
    public func estimate(_ image: RGB16Image) throws -> Mapping {
        guard image.width == width && image.height == height else { throw PhotographyError.invalidDimensions }
        guard let full = reference.first else { return .identity }
        let current = Level.pyramid(image)
        var last = reference.count - 1
        while last > 0 && (reference[last].flat || current[last].flat) { last -= 1 }

        // Try both a wide search and one close to the optical axis.
        let a = reference[last], b = current[last]
        var guess = a.search(b, rx: min(7, a.width / 16), ry: min(7, a.height / 16), step: 1, scales: 5, zoom: 0.04)
        var center = a.search(b, rx: 2, ry: 2, step: 0.25, scales: 6, zoom: 0.01)
        for i in (0...last).reversed() {
            if i < last {
                guess = guess.shifted(by: 2)
                center = center.shifted(by: 2)
            }
            let previous = guess
            guess = reference[i].refine(current[i], around: guess)
            center = previous == center ? guess : reference[i].refine(current[i], around: center)
        }
        let moving = current[0]
        let before = full.correlation(moving, .identity, samples: 91)
        var after = full.correlation(moving, guess, samples: 91)
        let alternative = full.correlation(moving, center, samples: 91)
        if alternative > after {
            guess = center
            after = alternative
        }
        // Avoid interpolating away detail when an integer translation ties.
        let integral = Mapping(scale: 1, dx: guess.dx.rounded(.toNearestOrEven), dy: guess.dy.rounded(.toNearestOrEven))
        let translated = full.correlation(moving, integral, samples: 91)
        if translated >= after - 1e-8 {
            guess = integral
            after = translated
        }
        let small = guess.shifted(by: 1 / Double(1 << last))
        let consistent = after >= 0.90 || (after >= 0.65 && a.correlation(b, small, samples: 64) >= 0.90)
        let variance = ((Double(width) * Double(width)) + (Double(height) * Double(height)) - 2) / 12
        let zoom = guess.scale - 1
        let motion = guess.dx * guess.dx + guess.dy * guess.dy + zoom * zoom * variance
        guard consistent, motion >= 2.25, abs(zoom) < 0.199,
              after - before >= max(0.0002, (1 - before) * 0.05)
        else { return .identity }

        for i in 0...last {
            let fit = guess.shifted(by: 1 / Double(1 << i))
            let edges = reference[i].edgeCorrelation(current[i], fit)
            if edges > 0.45 && edges > reference[i].edgeCorrelation(current[i], .identity) + 0.001 {
                return full.contradictsBroadEdges(moving, guess) ? .identity : guess
            }
        }
        return .identity
    }

    /// Only the registration pyramid uses an 8-bit proxy. Alignment is
    /// applied to full 16-bit samples exactly once, in the focus row buffer.
    private struct Level: Sendable {
        let width, height: Int
        let grey: [UInt8]

        static func pyramid(_ image: RGB16Image) -> [Level] {
            var w = image.width, h = image.height
            guard min(w, h) >= 32 else { return [] }
            var grey = [UInt8](repeating: 0, count: w * h)
            for i in grey.indices {
                let red = (Int(image.samples[i * 3]) + 128) / 257
                let green = (Int(image.samples[i * 3 + 1]) + 128) / 257
                let blue = (Int(image.samples[i * 3 + 2]) + 128) / 257
                grey[i] = UInt8((54 * red + 183 * green + 19 * blue + 128) >> 8)
            }
            var result = [Level(width: w, height: h, grey: grey)]
            while max(w, h) >= 112 && min(w, h) >= 64 {
                let stride = w
                w /= 2
                h /= 2
                var next = [UInt8](repeating: 0, count: w * h)
                for y in 0..<h {
                    for x in 0..<w {
                        let i = 2 * (y * stride + x)
                        let top = Int(grey[i]) + Int(grey[i + 1])
                        let bottom = Int(grey[i + stride]) + Int(grey[i + stride + 1])
                        next[y * w + x] = UInt8((top + bottom + 2) >> 2)
                    }
                }
                grey = next
                result.append(Level(width: w, height: h, grey: grey))
            }
            return result
        }

        private func sample(_ x: Double, _ y: Double) -> Double {
            let i = Int(y) * width + Int(x)
            let u = x - Double(Int(x)), v = y - Double(Int(y))
            let a = (1 - u) * Double(grey[i]) + u * Double(grey[i + 1])
            let b = (1 - u) * Double(grey[i + width]) + u * Double(grey[i + width + 1])
            return (1 - v) * a + v * b
        }

        var flat: Bool { correlation(self, .identity, samples: 32) < 0 }

        /// Jitter the fixed sampling grid to avoid aliasing with periodic detail.
        private func position(_ i: Int, _ stride: Int) -> Int {
            let phase = UInt32(truncatingIfNeeded: i) &* 0x9e3779b9
            return i * stride + Int((UInt64(phase) * UInt64(stride)) >> 32)
        }

        func correlation(_ moving: Level, _ map: Mapping, samples: Int) -> Double {
            guard abs(map.scale - 1) <= 0.20, abs(map.dx) <= 0.075 * Double(width),
                  abs(map.dy) <= 0.075 * Double(height)
            else { return -1 }
            let left = (width + 5) / 6, top = (height + 5) / 6
            let sx = max(1, width / samples), sy = max(1, height / samples)
            let rows = (height - 2 * top) / sy, columns = (width - 2 * left) / sx
            var a = 0.0, b = 0.0, aa = 0.0, bb = 0.0, ab = 0.0
            for j in 0..<rows {
                let y = top + position(j, sy)
                let v = map.sourceY(y, height)
                for k in 0..<columns {
                    let x = left + position(k, sx)
                    let r = Double(grey[y * width + x])
                    let s = moving.sample(map.sourceX(x, width), v)
                    a += r
                    b += s
                    aa += r * r
                    bb += s * s
                    ab += r * s
                }
            }
            let n = Double(rows * columns)
            let va = aa - a * a / n, vb = bb - b * b / n
            return min(va, vb) < 4 * n ? -1 : (ab - a * b / n) / sqrt(va * vb)
        }

        func search(_ moving: Level, rx: Int, ry: Int, step: Double, scales: Int, zoom: Double) -> Mapping {
            var best = Mapping.identity
            var high = correlation(moving, best, samples: 32)
            for y in -ry...ry {
                for x in -rx...rx {
                    for z in -scales...scales {
                        let candidate = Mapping(
                            scale: 1 + Double(z) * zoom, dx: Double(x) * step, dy: Double(y) * step)
                        let score = correlation(moving, candidate, samples: 32)
                        let closer = step * step * Double(x * x + y * y) < best.dx * best.dx + best.dy * best.dy
                        if score > high + 1e-8 || (abs(score - high) < 1e-8 && closer) {
                            best = candidate
                            high = score
                        }
                    }
                }
            }
            return best
        }

        func refine(_ moving: Level, around start: Mapping) -> Mapping {
            var best = start
            var high = correlation(moving, best, samples: 53)
            var step = 0.5
            while step >= 0.03125 {
                let zoom = 2 * step / Double(max(width, height))
                for axis in 0..<3 {
                    let origin = best
                    for sign in [-1.0, 1.0] {
                        let candidate = Mapping(
                            scale: origin.scale + (axis == 2 ? sign * zoom : 0),
                            dx: origin.dx + (axis == 0 ? sign * step : 0),
                            dy: origin.dy + (axis == 1 ? sign * step : 0))
                        let score = correlation(moving, candidate, samples: 53)
                        if score > high {
                            best = candidate
                            high = score
                        }
                    }
                }
                step *= 0.5
            }
            return best
        }

        func edgeCorrelation(_ moving: Level, _ map: Mapping) -> Double {
            var dot = 0.0, aa = 0.0, bb = 0.0, n = 0.0
            for y in stride(from: height / 5, to: height - height / 5 - 1, by: max(1, height / 96)) {
                let v = map.sourceY(y, height)
                for x in stride(from: width / 5, to: width - width / 5 - 1, by: max(1, width / 96)) {
                    let u = map.sourceX(x, width)
                    let p = y * width + x
                    let a = Double(grey[p])
                    let ax = a - Double(grey[p + 1]), ay = a - Double(grey[p + width])
                    let b = moving.sample(u, v)
                    let bx = b - moving.sample(u + map.scale, v), by = b - moving.sample(u, v + map.scale)
                    dot += ax * bx + ay * by
                    aa += ax * ax + ay * ay
                    bb += bx * bx + by * by
                    n += 1
                }
            }
            return min(aa, bb) < 4 * n ? -1 : dot / sqrt(aa * bb)
        }

        /// A phase match on fine lines must not contradict broad stationary edges.
        func contradictsBroadEdges(_ moving: Level, _ map: Mapping) -> Bool {
            var stationary = 0.0, shifted = 0.0, count = 0.0
            for y in stride(from: 0, through: height - 4, by: max(3, height / 40)) {
                let v = map.sourceY(y, height)
                guard v >= 0, v + 3 * map.scale < Double(height - 1) else { continue }
                for x in stride(from: 0, through: width - 4, by: max(3, width / 40)) {
                    let u = map.sourceX(x, width)
                    guard u >= 0, u + 3 * map.scale < Double(width - 1) else { continue }
                    var a = 0.0, b = 0.0, c = 0.0
                    for j in 0..<4 {
                        for i in 0..<4 {
                            let p = (y + j) * width + x + i
                            a += Double(grey[p])
                            b += Double(moving.grey[p])
                            c += moving.sample(u + Double(i) * map.scale, v + Double(j) * map.scale)
                        }
                    }
                    stationary += (a - b) * (a - b)
                    shifted += (a - c) * (a - c)
                    count += 1
                }
            }
            let unit = 256 * count
            return stationary < 64 * unit && shifted > 2 * stationary + unit
        }
    }
}
