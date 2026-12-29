import Foundation

/// Registration and high-precision RGB combination from Photographer's astro-core.
/// All images should use the same linear color space. No transfer curve is applied.
public enum AstroStack {
    public enum Mode: Sendable {
        case mean
        case median
        case sigmaClippedMean(threshold: Double = 2.5, maxIterations: Int = 3, minimumSamples: Int = 4)
    }

    /// The translation maps a source point onto the reference raster.
    public struct Frame: Sendable {
        public let image: RGB16Image
        public let dx, dy: Double

        public init(_ image: RGB16Image, dx: Double = 0, dy: Double = 0) {
            self.image = image
            self.dx = dx
            self.dy = dy
        }
    }

    /// Inverse of Java's round(source + translation), including its half-pixel tie rule.
    private static func source(_ dest: Int, _ translation: Double, _ limit: Int) -> Int? {
        let p = ceil(Double(dest) - translation - 0.5)
        guard p >= 0, p < Double(limit), floor(p + translation + 0.5) == Double(dest) else { return nil }
        return Int(p)
    }

    /// Stacks registered frames onto the first frame's raster. Non-overlapping
    /// regions use the available samples only. Empty pixels are black.
    public static func stack(_ frames: [Frame], mode: Mode = .mean) throws -> RGB16Image {
        guard let first = frames.first, frames.allSatisfy({ $0.dx.isFinite && $0.dy.isFinite }) else {
            throw PhotographyError.invalidSamples
        }
        if case let .sigmaClippedMean(threshold, iterations, minimum) = mode {
            guard threshold.isFinite, threshold >= 0.1, iterations >= 1, minimum >= 3 else {
                throw PhotographyError.invalidSamples
            }
        }
        try Task.checkCancellation()
        let w = first.image.width, h = first.image.height
        var output = [UInt16](repeating: 0, count: first.image.samples.count)
        // No image-sized scratch planes. Reuse these buffers for each pixel.
        var samples = [SIMD3<Double>]()
        var kept = [SIMD3<Double>]()
        var channel = [Double]()
        var rows = [Int?](repeating: nil, count: frames.count)
        samples.reserveCapacity(frames.count)
        for y in 0..<h {
            try Task.checkCancellation()
            for (i, f) in frames.enumerated() {
                rows[i] = source(y, f.dy, f.image.height)
            }
            for x in 0..<w {
                samples.removeAll(keepingCapacity: true)
                for (i, f) in frames.enumerated() {
                    guard let row = rows[i], let col = source(x, f.dx, f.image.width) else { continue }
                    let p = (row * f.image.width + col) * 3
                    let a = f.image.samples
                    samples.append(SIMD3(Double(a[p]), Double(a[p + 1]), Double(a[p + 2])))
                }
                guard !samples.isEmpty else { continue }
                let p = (y * w + x) * 3
                if case .median = mode {
                    for c in 0..<3 {
                        channel.removeAll(keepingCapacity: true)
                        for s in samples { channel.append(s[c]) }
                        channel.sort()
                        let n = channel.count
                        output[p + c] = UInt16((channel[(n - 1) / 2] + channel[n / 2]) / 2)
                    }
                } else {
                    if case let .sigmaClippedMean(threshold, iterations, minimum) = mode, samples.count >= minimum {
                        clip(&samples, scratch: &kept, threshold: threshold, iterations: iterations, minimum: minimum)
                    }
                    let mean = samples.reduce(.zero, +) / Double(samples.count)
                    for c in 0..<3 { output[p + c] = UInt16(mean[c]) }
                }
            }
        }
        return try RGB16Image(width: w, height: h, samples: output)
    }

    /// Population sigma, rejecting the entire RGB triplet when any component
    /// is outside its bound. Commit a pass only if enough survivors remain.
    private static func clip(_ samples: inout [SIMD3<Double>], scratch: inout [SIMD3<Double>],
                             threshold: Double, iterations: Int, minimum: Int) {
        for _ in 0..<iterations {
            let mean = samples.reduce(.zero, +) / Double(samples.count)
            var squared = SIMD3<Double>.zero
            for sample in samples {
                let delta = sample - mean
                squared += delta * delta
            }
            let bound = (squared / Double(samples.count)).squareRoot() * threshold
            scratch.removeAll(keepingCapacity: true)
            for sample in samples {
                let delta = sample - mean
                if abs(delta.x) <= bound.x, abs(delta.y) <= bound.y, abs(delta.z) <= bound.z {
                    scratch.append(sample)
                }
            }
            guard scratch.count >= minimum, scratch.count < samples.count else { break }
            swap(&samples, &scratch)
        }
    }
}
