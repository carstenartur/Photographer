#if canImport(Metal)
import Metal

/// The rolling input includes both neighbouring sensor rows. Dispatch before
/// the oldest one can be overwritten, also when the preview skips many rows.
final class MetalDevelopmentRows {
    private let metal: MetalProcessor
    private let input, output: any MTLBuffer
    private let sensor, layout: SIMD4<UInt32>
    private let color: [SIMD4<Float>]
    private let inputRows, outputWidth, outputHeight, batch: Int
    private let x0, y0, step, height: Int
    private var next = 0

    init(
        metal: MetalProcessor, width: Int, height: Int, pattern: BayerPattern, black: UInt16,
        white: UInt16, gains: SIMD3<Double>, region: PixelRect, step: Int, options: Development
    ) throws {
        guard width <= 65536, height <= 65536 else {
            throw PhotographyError.unsupported("Metal development supports up to 65536 sites per axis")
        }
        self.metal = metal
        self.height = height
        self.step = step
        x0 = region.x
        y0 = region.y
        let channels = pattern == .linearRGB ? 3 : 1
        let span = min(height, min(128, 524_288 / width))
        inputRows = min(height, span + 2)
        outputWidth = 1 + (region.width - 1) / step
        outputHeight = 1 + (region.height - 1) / step
        batch = min(outputHeight, 1 + (span - 1) / step)
        input = try metal.buffer(inputRows * width * channels * 2)
        output = try metal.buffer(batch * outputWidth * 6)
        sensor = [UInt32(width), UInt32(height), UInt32(inputRows), UInt32(black)]
        layout = [
            pattern == .grbg || pattern == .bggr ? 1 : 0,
            pattern == .gbrg || pattern == .bggr ? 1 : 0,
            UInt32(channels), options.transfer == .sRGB ? 1 : 0,
        ]
        func vector(_ value: SIMD3<Double>) -> SIMD4<Float> {
            SIMD4(Float(value.x), Float(value.y), Float(value.z), 0)
        }
        color = [
            vector(gains / Double(white - black)),
            vector(options.matrix?.red ?? [1, 0, 0]),
            vector(options.matrix?.green ?? [0, 1, 0]),
            vector(options.matrix?.blue ?? [0, 0, 1]),
        ]
    }

    func push(_ y: Int, _ codes: ArraySlice<UInt16>, _ consume: (Int, [UInt16]) throws -> Void) throws {
        guard next < outputHeight, y >= y0 - 1 else { return }
        codes.withUnsafeBytes { bytes in
            let destination = input.contents().advanced(by: (y % inputRows) * bytes.count)
            destination.copyMemory(from: bytes.baseAddress!, byteCount: bytes.count)
        }
        while next < outputHeight {
            let count = min(batch, outputHeight - next)
            let firstY = y0 + next * step
            let lastY = firstY + (count - 1) * step
            guard y >= min(height - 1, lastY + 1) else { break }
            let crop: SIMD4<UInt32> = [UInt32(x0), UInt32(firstY), UInt32(step), UInt32(outputWidth)]
            try metal.submit { command in
                try metal.encode(
                    metal.develop, on: command, width: outputWidth, height: count,
                    buffers: [input, output], shape: [sensor, layout, crop, [UInt32(count), 0, 0, 0]], color: color)
            }
            let rgb = output.contents().assumingMemoryBound(to: UInt16.self)
            let stride = outputWidth * 3
            for row in 0..<count {
                try Task.checkCancellation()
                let line = UnsafeBufferPointer(start: rgb + row * stride, count: stride)
                try consume(next + row, Array(line))
            }
            next += count
        }
    }
}

extension MetalProcessor {
    /// A 7-site averaging radius plus a 4-site Laplacian radius needs an
    /// 11-row halo. The temporary GPU allocation is independent of frame count.
    func fuse(
        _ image: RGB16Image, rows: inout FocusRows, plane: UInt8, sharp: inout [UInt16],
        winners: inout [UInt8], peak: inout [Float], runner: inout [Float]
    ) throws {
        let w = image.width, h = image.height
        guard w <= 65536, h <= 65536 else {
            throw PhotographyError.unsupported("Metal fusion supports up to 65536 pixels per axis")
        }
        let batch = min(h, min(128, 524_288 / w))
        let input = try buffer(w * min(h, batch + 22) * 6)
        let responses = try buffer(w * min(h, batch + 14) * 4)
        let sums = try buffer(w * min(h, batch + 14) * 16)
        let best = try buffer(w * batch * 4)
        let second = try buffer(w * batch * 4)
        let changed = try buffer(w * batch)
        let rgb = input.contents().assumingMemoryBound(to: UInt16.self)
        let valid: SIMD4<UInt32> = [
            UInt32(rows.validX.lowerBound), UInt32(rows.validX.upperBound),
            UInt32(rows.validY.lowerBound), UInt32(rows.validY.upperBound),
        ]
        for y in stride(from: 0, to: h, by: batch) {
            try Task.checkCancellation()
            let end = min(y + batch, h)
            let source = max(0, y - 11)..<min(h, end + 11)
            let response = max(0, y - 7)..<min(h, end + 7)
            rows.copyAligned(source, to: rgb)
            let shape: [SIMD4<UInt32>] = [
                [UInt32(w), UInt32(h), UInt32(source.lowerBound), UInt32(response.lowerBound)], valid,
                [UInt32(y), UInt32(end - y), UInt32(response.count), UInt32(plane)],
            ]
            let start = y * w, pixels = (end - y) * w
            func upload(_ array: [Float], to target: any MTLBuffer) {
                array.withUnsafeBufferPointer {
                    target.contents().copyMemory(from: $0.baseAddress! + start, byteCount: pixels * 4)
                }
            }
            if plane > 1 {
                upload(peak, to: best)
                upload(runner, to: second)
            }
            try submit { command in
                try encode(
                    detail, on: command, width: w, height: response.count,
                    buffers: [input, responses], shape: shape)
                try encode(
                    horizontal, on: command, width: w, height: response.count,
                    buffers: [responses, sums], shape: shape)
                try encode(
                    merge, on: command, width: w, height: end - y,
                    buffers: [sums, best, second, changed], shape: shape)
            }
            func download(_ source: any MTLBuffer, to array: inout [Float]) {
                array.withUnsafeMutableBufferPointer {
                    ($0.baseAddress! + start).update(
                        from: source.contents().assumingMemoryBound(to: Float.self), count: pixels)
                }
            }
            download(best, to: &peak)
            guard plane > 1 else { continue }
            download(second, to: &runner)
            let mask = changed.contents().assumingMemoryBound(to: UInt8.self)
            // Share the CPU stack's persistent RGB and depth buffers. Only the
            // winning pixels need to move out of the aligned input strip.
            let first = (y - source.lowerBound) * w
            sharp.withUnsafeMutableBufferPointer { output in
                winners.withUnsafeMutableBufferPointer { indices in
                    for pixel in 0..<pixels where mask[pixel] != 0 {
                        indices[start + pixel] = plane
                        let dst = 3 * (start + pixel), src = 3 * (first + pixel)
                        output[dst] = rgb[src]
                        output[dst + 1] = rgb[src + 1]
                        output[dst + 2] = rgb[src + 2]
                    }
                }
            }
        }
    }
}
#endif
