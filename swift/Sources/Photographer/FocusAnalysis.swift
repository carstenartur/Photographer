/// Scores are normalized to 0...1 and stored left-to-right, top-to-bottom.
/// Edge tiles smaller than 3 pixels along either axis have no usable score.
public struct FocusScoreMap: Equatable, Sendable {
    public let columns: Int
    public let rows: Int
    public let blockSize: Int
    public let scores: [Double]
    public let overall: Double
}

public enum FocusAnalysis {
    private static let normalization = 16_256.25

    /// Photographer's SharpnessAnalyzer mean squared Laplacian, using the
    /// actual dimensions and RGB16 luminance scaled to the original 0...255.
    public static func sharpness(_ image: RGB16Image) -> Double {
        guard image.width >= 3, image.height >= 3 else { return 0 }
        let energy = laplacianEnergy(image, x: 0..<image.width, y: 0..<image.height, replicateEdges: false)
        return min(1, energy / Double((image.width - 2) * (image.height - 2)) / normalization)
    }

    /// The blockwise ImageJProcessor convention uses a replicated border per
    /// tile, sample variance and an unweighted mean over usable tiles.
    public static func tiles(_ image: RGB16Image, blockSize: Int = 64) throws -> FocusScoreMap {
        guard blockSize >= 3 else { throw PhotographyError.invalidDimensions }
        let columns = 1 + (image.width - 1) / blockSize
        let rows = 1 + (image.height - 1) / blockSize
        guard columns * rows <= 16_384 else {
            throw PhotographyError.unsupported("Use a larger block size for at most 16384 focus tiles")
        }
        var scores = [Double](repeating: 0, count: columns * rows)
        var usable = 0
        for row in 0..<rows {
            let y = row * blockSize
            let h = min(blockSize, image.height - y)
            for column in 0..<columns {
                let x = column * blockSize
                let w = min(blockSize, image.width - x)
                guard w >= 3, h >= 3 else { continue }
                // The replicated-border Laplacian sums to zero.
                let energy = laplacianEnergy(image, x: x..<(x + w), y: y..<(y + h), replicateEdges: true)
                scores[row * columns + column] = min(1, energy / Double(w * h - 1) / normalization)
                usable += 1
            }
        }
        return FocusScoreMap(
            columns: columns, rows: rows, blockSize: blockSize,
            scores: scores, overall: scores.reduce(0, +) / Double(max(1, usable)))
    }

    private static func laplacianEnergy(
        _ image: RGB16Image, x: Range<Int>, y: Range<Int>, replicateEdges: Bool
    ) -> Double {
        let inset = replicateEdges ? 0 : 1
        let width = image.width
        let samples = image.samples
        // Cache three rows, including on a full-size camera original.
        var rows = [Double](repeating: 0, count: x.count * 3)
        var energy = 0.0
        var next = y.lowerBound
        for j in (y.lowerBound + inset)..<(y.upperBound - inset) {
            let below = min(y.upperBound - 1, j + 1)
            while next <= below {
                let base = (next % 3) * x.count
                for i in x {
                    let p = (next * width + i) * 3
                    let luma = 54 * Int(samples[p]) + 183 * Int(samples[p + 1]) + 19 * Int(samples[p + 2])
                    rows[base + (i - x.lowerBound)] = Double(luma) / (256 * 257)
                }
                next += 1
            }
            let top = (max(y.lowerBound, j - 1) % 3) * x.count
            let center = (j % 3) * x.count
            let bottom = (below % 3) * x.count
            for i in inset..<(x.count - inset) {
                let horizontal = rows[center + max(0, i - 1)] + rows[center + min(x.count - 1, i + 1)]
                let laplacian = rows[top + i] + rows[bottom + i] + horizontal - 4 * rows[center + i]
                energy += laplacian * laplacian
            }
        }
        return energy
    }
}
