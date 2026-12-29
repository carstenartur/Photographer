import Foundation

/// Streaming RGB16 focus fusion following Photographer's FocusPlanes.
/// Feed 2...48 equally sized sRGB16 frames in capture order. The accumulator
/// retains the winning samples and statistics, never the input series.
public struct FocusStack: Sendable {
    private let register, smooth: Bool
    private let maximumPixels: Int
    private let metal: MetalProcessor?
    private var width = 0, height = 0
    private var count = 0, adjusted = 0
    private var registration: FocusRegistration?
    private var sharp = [UInt16]()
    private var winners = [UInt8]()
    private var peak = [Float]()
    private var runner = [Float]()

    /// The default per-frame limit matches the Java SeriesProcessor.
    public init(
        register: Bool = true, smooth: Bool = false, maximumPixels: Int = 32_000_000, metal: MetalProcessor? = nil
    ) {
        self.metal = metal
        self.register = register
        self.smooth = smooth
        self.maximumPixels = maximumPixels
    }

    /// The returned mapping describes any global alignment applied to this frame.
    /// A failed or cancelled GPU pass resets the stack to discard partial strips.
    @discardableResult
    public mutating func add(_ image: RGB16Image) throws -> FocusRegistration.Mapping {
        guard count < 48 else { throw PhotographyError.unsupported("At most 48 focus frames") }
        guard image.width * image.height <= maximumPixels else {
            throw PhotographyError.unsupported("Focus image exceeds the configured pixel limit")
        }
        let mapping: FocusRegistration.Mapping
        if count == 0 {
            width = image.width
            height = image.height
            let pixels = width * height
            sharp = image.samples
            winners = [UInt8](repeating: 1, count: pixels)
            peak = [Float](repeating: 0, count: pixels)
            runner = [Float](repeating: 0, count: pixels)
            if register { registration = FocusRegistration(reference: image) }
            mapping = .identity
        } else {
            guard image.width == width && image.height == height else { throw PhotographyError.invalidDimensions }
            mapping = try registration?.estimate(image) ?? .identity
            if mapping != .identity { adjusted += 1 }
        }
        count += 1
        var rows = FocusRows(image: image, map: mapping)
        #if canImport(Metal)
        if let metal {
            do {
                try metal.fuse(
                    image, rows: &rows, plane: UInt8(count), sharp: &sharp,
                    winners: &winners, peak: &peak, runner: &runner)
            } catch {
                self = FocusStack(register: register, smooth: smooth, maximumPixels: maximumPixels, metal: metal)
                throw error
            }
            return mapping
        }
        #endif
        for y in 0..<height {
            rows.update(for: y)
            guard rows.validY.contains(y) else { continue }
            for x in rows.validX {
                let p = y * width + x
                let score = rows.score(x, y)
                if count == 1 {
                    peak[p] = score
                } else if score > peak[p] {
                    runner[p] = peak[p]
                    peak[p] = score
                    winners[p] = UInt8(count)
                    rows.copyPixel(x, y, into: &sharp)
                } else {
                    runner[p] = max(runner[p], score)
                }
            }
        }
        return mapping
    }

    public func result() throws -> FocusResult {
        guard count >= 2 else { throw PhotographyError.unsupported("A focus stack needs at least two frames") }
        let image = try RGB16Image(width: width, height: height, samples: sharp)
        var depth = winners.map { Float($0) }
        var confidence = [Float](repeating: 0, count: peak.count)
        for p in peak.indices where peak[p] >= 1 {
            confidence[p] = min(1, max(0, (peak[p] - runner[p]) / peak[p]))
        }
        if smooth {
            for _ in 0..<2 { depth = smoothed(depth, confidence: confidence) }
        }
        return FocusResult(
            sharp: image, depth: depth, confidence: confidence, frameCount: count, adjustedFrames: adjusted)
    }

    private static let rangeWeights: [Float] = (0..<1024).map { i in
        let distance = Double(i) / 64
        return Float(exp(-distance * distance / 2))
    }

    private static let spatialWeights: [Float] = (0..<49).map { i in
        let x = i % 7 - 3, y = i / 7 - 3
        return Float(exp(-Double(x * x + y * y) / 8))
    }

    /// Smooth only the relative plane map. Unknown pixels cannot lend
    /// arbitrary winners to other pixels or acquire invented confidence.
    private func smoothed(_ depth: [Float], confidence: [Float]) -> [Float] {
        var output = [Float](repeating: 0, count: depth.count)
        for y in 0..<height {
            for x in 0..<width {
                let p = y * width + x
                var sum = 0.0, total = 0.0
                for v in max(-3, -y)...min(3, height - 1 - y) {
                    for u in max(-3, -x)...min(3, width - 1 - x) {
                        let q = (y + v) * width + x + u
                        if q != p && confidence[q] == 0 { continue }
                        if confidence[p] >= 0.1 && abs(depth[p] - depth[q]) >= 1.5 { continue }
                        let dr = abs(Int(sharp[3 * p]) - Int(sharp[3 * q]))
                        let dg = abs(Int(sharp[3 * p + 1]) - Int(sharp[3 * q + 1]))
                        let db = abs(Int(sharp[3 * p + 2]) - Int(sharp[3 * q + 2]))
                        let color = Self.rangeWeights[(dr + 2 * dg + db) >> 8]
                        let spatial = Self.spatialWeights[(v + 3) * 7 + u + 3]
                        let certainty = q == p ? max(0.001, confidence[q]) : confidence[q]
                        let weight = Double(spatial * color * certainty)
                        sum += weight * Double(depth[q])
                        total += weight
                    }
                }
                output[p] = min(Float(count), max(1, Float(sum / total)))
            }
        }
        return output
    }
}

/// For a score on row y, the largest window ends at y+7 and its Laplacian
/// needs rows through y+11. Keep 12 aligned sample rows and 16 integral
/// rows, so even the 15-row average needs no full-frame temporary buffers.
struct FocusRows {
    private let image: RGB16Image
    private let map: FocusRegistration.Mapping
    private let width, height, sampleRows, integralRows: Int
    let validX, validY: Range<Int>
    private var rgb: [UInt16]
    private var luma: [Float]
    private var integral: [Double]
    private var nextSample = 0, nextIntegral = 0

    init(image: RGB16Image, map: FocusRegistration.Mapping) {
        self.image = image
        self.map = map
        width = image.width
        height = image.height
        sampleRows = min(12, height)
        integralRows = min(16, height + 1)
        rgb = map == .identity ? [] : [UInt16](repeating: 0, count: 3 * width * sampleRows)
        luma = [Float](repeating: 0, count: width * sampleRows)
        integral = [Double](repeating: 0, count: (width + 1) * integralRows)
        // The separable mapping has a rectangular valid region.
        validX = Self.extent(image.width, map.sourceX)
        validY = Self.extent(image.height, map.sourceY)
    }

    private static func extent(_ size: Int, _ source: (Int, Int) -> Double) -> Range<Int> {
        var lower = 0, upper = size
        while lower < upper && source(lower, size) < 0 { lower += 1 }
        while upper > lower && source(upper - 1, size) > Double(size - 1) { upper -= 1 }
        return lower..<upper
    }

    mutating func update(for y: Int) {
        while nextSample <= min(height - 1, y + 11) {
            if validY.contains(nextSample) { readRow(nextSample) }
            nextSample += 1
        }
        while nextIntegral <= min(height - 1, y + 7) {
            integrate(nextIntegral)
            nextIntegral += 1
        }
    }

    func copyPixel(_ x: Int, _ y: Int, into output: inout [UInt16]) {
        let target = 3 * (y * width + x)
        if rgb.isEmpty {
            for c in 0..<3 { output[target + c] = image.samples[target + c] }
        } else {
            let from = 3 * ((y % sampleRows) * width + x)
            for c in 0..<3 { output[target + c] = rgb[from + c] }
        }
    }

    #if canImport(Metal)
    // Keep interpolation identical to the CPU path, including subpixel breathing.
    mutating func copyAligned(_ range: Range<Int>, to destination: UnsafeMutablePointer<UInt16>) {
        if rgb.isEmpty {
            image.samples.withUnsafeBufferPointer { source in
                destination.update(from: source.baseAddress! + 3 * range.lowerBound * width, count: 3 * width * range.count)
            }
        } else {
            for y in range where validY.contains(y) {
                readRow(y, calculateLuma: false)
                rgb.withUnsafeBufferPointer { source in
                    let line = destination + 3 * (y - range.lowerBound) * width
                    line.update(from: source.baseAddress! + 3 * (y % sampleRows) * width, count: 3 * width)
                }
            }
        }
    }
    #endif

    private mutating func readRow(_ y: Int, calculateLuma: Bool = true) {
        let offset = (y % sampleRows) * width
        if !rgb.isEmpty {
            let sy = map.sourceY(y, height)
            let y0 = Int(sy), y1 = min(height - 1, y0 + 1)
            let fy = sy - Double(y0)
            let source = image.samples
            for x in validX {
                let sx = map.sourceX(x, width)
                let x0 = Int(sx), x1 = min(width - 1, x0 + 1)
                let fx = sx - Double(x0)
                for c in 0..<3 {
                    let a = Double(source[3 * (y0 * width + x0) + c])
                    let b = Double(source[3 * (y0 * width + x1) + c])
                    let d = Double(source[3 * (y1 * width + x0) + c])
                    let e = Double(source[3 * (y1 * width + x1) + c])
                    let top = (1 - fx) * a + fx * b
                    let bottom = (1 - fx) * d + fx * e
                    rgb[3 * (offset + x) + c] = UInt16(((1 - fy) * top + fy * bottom).rounded())
                }
            }
        }
        guard calculateLuma else { return }
        let input = rgb.isEmpty ? image.samples : rgb
        let start = rgb.isEmpty ? y * width : offset
        for x in validX {
            let i = 3 * (start + x)
            let value = 54 * Int(input[i]) + 183 * Int(input[i + 1]) + 19 * Int(input[i + 2])
            luma[offset + x] = Float(value) / (256 * 257)
        }
    }

    private func response(_ x: Int, _ y: Int, step: Int) -> Float {
        let left = max(0, x - step), right = min(width - 1, x + step)
        let up = max(0, y - step), down = min(height - 1, y + step)
        // Never create artificial edges at a registration hole.
        guard validX.contains(left), validX.contains(right), validY.contains(up), validY.contains(down)
        else { return 0 }
        let offset = (y % sampleRows) * width
        let center = 2 * luma[offset + x]
        let dx = center - luma[offset + left] - luma[offset + right]
        let dy = center - luma[(up % sampleRows) * width + x] - luma[(down % sampleRows) * width + x]
        return abs(dx) + abs(dy)
    }

    private mutating func integrate(_ y: Int) {
        let top = (y % integralRows) * (width + 1)
        let bottom = ((y + 1) % integralRows) * (width + 1)
        var sum = 0.0
        for x in 0..<width {
            let fine = 0.65 * response(x, y, step: 1)
            let medium = 0.25 * response(x, y, step: 2) / 4
            let coarse = 0.1 * response(x, y, step: 4) / 16
            sum += Double(fine + medium + coarse)
            integral[bottom + x + 1] = integral[top + x + 1] + sum
        }
    }

    private func average(_ x: Int, _ y: Int, radius: Int) -> Float {
        let x0 = max(0, x - radius), y0 = max(0, y - radius)
        let x1 = min(width, x + radius + 1), y1 = min(height, y + radius + 1)
        let top = (y0 % integralRows) * (width + 1), bottom = (y1 % integralRows) * (width + 1)
        let sum = integral[bottom + x1] - integral[top + x1] - integral[bottom + x0] + integral[top + x0]
        return Float(sum / Double((x1 - x0) * (y1 - y0)))
    }

    func score(_ x: Int, _ y: Int) -> Float {
        0.6 * average(x, y, radius: 1) + 0.3 * average(x, y, radius: 3) + 0.1 * average(x, y, radius: 7)
    }
}
