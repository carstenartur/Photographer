import Foundation

extension TransferFunction {
    /// Linear-light lookup shared by depth rendering and bracket fusion.
    static let linearSRGB: [Double] = (0...65535).map {
        let v = Double($0) / 65535
        return v <= 0.04045 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4)
    }
}

/// Relative, one-based capture indices on the canvas of the first frame.
/// A confidence below 0.1 means the relative depth is unknown. A plane
/// index does not establish a physical distance or a near-to-far order.
public struct FocusResult: Sendable {
    public let sharp: RGB16Image
    public let depth: [Float]
    public let confidence: [Float]
    public let frameCount: Int
    public let adjustedFrames: Int

    // DepthRefocus stores linear samples at single precision.
    private static let linearTable = TransferFunction.linearSRGB.map { Float($0) }
    private static let maximumRadius = 8
    private static let maximumSigma = 3.2
    private static let steps = 32
    private static let side = maximumRadius * 2 + 1
    private static let kernels: [[Float]] = {
        var table = [[Float]]()
        for step in 0...steps {
            var weights = [Float](repeating: 0, count: side * side)
            if step == 0 {
                weights[maximumRadius * side + maximumRadius] = 1
            } else {
                let sigma = Double(step) * maximumSigma / Double(steps)
                let radius = min(maximumRadius, Int(ceil(2.5 * sigma)))
                for y in -radius...radius {
                    for x in -radius...radius {
                        let d = Double(x * x + y * y)
                        weights[(y + maximumRadius) * side + x + maximumRadius] = Float(exp(-d / (2 * sigma * sigma)))
                    }
                }
            }
            table.append(weights)
        }
        return table
    }()

    private func confidenceBlend(_ p: Int) -> Double {
        let c = confidence[p]
        if c <= 0.1 { return 0 }
        if c >= 0.5 { return 1 }
        let t = Double(c - 0.1) / Double(Float(0.4))
        return t * t * (3 - 2 * t)
    }

    /// DepthRefocus performs a confidence-weighted Gaussian gather in linear
    /// light. Keep uncertain pixels intact and never mix unrelated surfaces.
    public func refocused(plane: Int) throws -> RGB16Image {
        guard plane >= 1 && plane <= frameCount else { throw PhotographyError.invalidSamples }
        let width = sharp.width, height = sharp.height
        let rgb = sharp.samples, linear = Self.linearTable
        var output = rgb
        for y in 0..<height {
            for x in 0..<width {
                let p = y * width + x
                let distance = Double(abs(depth[p] - Float(plane)))
                let blend = confidenceBlend(p)
                guard distance > 0, blend > 0 else { continue }
                let sigma = min(Self.maximumSigma, 0.85 * distance)
                let position = sigma * Double(Self.steps) / Self.maximumSigma
                let lower = Int(position), upper = min(Self.steps, lower + 1)
                let fraction = position - Double(lower)
                let a = Self.kernels[lower], b = Self.kernels[upper]
                let bound = 2.5 * Double(upper) * Self.maximumSigma / Double(Self.steps)
                let radius = min(Self.maximumRadius, Int(ceil(bound)))
                var sum = SIMD3<Double>.zero
                var total = 0.0
                for v in max(-radius, -y)...min(radius, height - 1 - y) {
                    let kernelRow = (v + Self.maximumRadius) * Self.side + Self.maximumRadius
                    for u in max(-radius, -x)...min(radius, width - 1 - x) {
                        let q = (y + v) * width + x + u
                        let difference = Double(depth[q] - depth[p])
                        guard abs(difference) < 1, confidence[q] > 0.1 else { continue }
                        let surface = 1 - difference * difference
                        let k = kernelRow + u
                        let weight = (Double(a[k]) + fraction * Double(b[k] - a[k]))
                            * surface * surface * confidenceBlend(q)
                        let i = 3 * q
                        let value = SIMD3(
                            Double(linear[Int(rgb[i])]),
                            Double(linear[Int(rgb[i + 1])]),
                            Double(linear[Int(rgb[i + 2])]))
                        sum += value * weight
                        total += weight
                    }
                }
                // The center always supplies positive weight.
                for c in 0..<3 {
                    let i = 3 * p + c
                    let value = (1 - blend) * Double(linear[Int(rgb[i])]) + blend * sum[c] / total
                    output[i] = TransferFunction.sRGB.encode(value)
                }
            }
        }
        return try RGB16Image(width: width, height: height, samples: output)
    }
}
