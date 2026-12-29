import CPhotographerSIMD

// Port of CrxWaveletDetail and CrxWaveletTile. Synthesis pulls only the rows
// needed for the next sensor row, including coded overlap at a horizontal seam.
extension CR3Rows {
    private static func detail(
        _ band: CR3Band, _ index: Int, _ width: Int, _ height: Int, _ map: CR3Quantization?
    ) -> Self {
        var stream = CR3Bits(band.data)
        var widthState = 0, y = 0
        // Low four bits are the width, the next bit marks a nonzero quantized coefficient.
        var history = [UInt8](repeating: 0, count: width)
        return Self(width: width) { output in
            try history.withUnsafeMutableBufferPointer { history in
                try output.withUnsafeMutableBufferPointer { output in
                    var bits = stream, k = widthState
                    let table = CR3Bits.detailWidths
                    var x = 0, left = 0, above = Int(history[0])
                    while x < width {
                        var right = x + 1 < width ? Int(history[x + 1]) : 0
                        let guarded = x + 1 < width && ((left | above | right) & 16) == 0
                        let symbol: Int
                        if let value = try bits.detail(&k, guarded: guarded, aboveRight: right, table: table) {
                            symbol = value
                        } else {
                            let end = x + (try bits.run(width - x))
                            while x < end { history[x] = 0; output[x] = 0; x += 1 }
                            if x == width { break }
                            right = x + 1 < width ? Int(history[x + 1]) : 0
                            let value = try bits.rice(k)
                            k = CR3Bits.adapt(k, value)
                            if k + 1 < (right & 15) { k += 1 }
                            symbol = value + 1
                        }
                        output[x] = Int32(CR3Bits.unfold(symbol) * band.factor)
                        left = k | (symbol == 0 ? 0 : 16)
                        history[x] = UInt8(left)
                        above = right
                        x += 1
                    }
                    stream = bits
                    widthState = k
                }
            }
            try map?.apply(index, y, to: &output)
            y += 1
            if y == height { try stream.finish() }
        }
    }

    static func synthesize(
        _ bands: [CR3Band], _ columns: Int, _ rows: Int, left: Bool, right: Bool, map: CR3Quantization?
    ) throws -> Self {
        var shapes: [(Int, Int)] = []
        var w = columns, h = rows
        for _ in 0..<3 {
            shapes.append((w, h))
            w = right ? w / 2 + 1 : (w + 1) / 2
            h = (h + 1) / 2
        }
        var result = prediction(bands[0].data, w, h, sensor: false)
        var physicalY = w
        for (level, shape) in shapes.reversed().enumerated() {
            let (width, height) = shape
            let i = 1 + level * 3
            let highWidth = width / 2 + (left ? 1 : 0) + (right ? 1 : 0)
            let lowWidth = result.width
            guard physicalY >= lowWidth else { throw PhotographyError.malformed("Invalid CRX seam geometry") }
            let x = detail(bands[i], i, highWidth, (height + 1) / 2, map)
            let y = detail(bands[i + 1], i + 1, physicalY, height / 2, map)
            let xy = detail(bands[i + 2], i + 2, highWidth, height / 2, map)
            let lower = horizontal(result, x, lowWidth, width, left)
            let higher = horizontal(y, xy, lowWidth, width, left)
            result = vertical(lower, higher, width, height)
            physicalY = right ? 2 * lowWidth - 1 : width
        }
        return result
    }

    // With C = 2^20, the largest V1 detail is 64C and three lifts
    // are bounded by (1 + 3 * (96 + 240))C. Even doubled even-site
    // predictors fit Int32. V2 peaks at 1496C in the predictor sum
    // (docs/cr3/adaptive-decoding-performance.md).
    private static func horizontal(_ low: Self, _ high: Self, _ used: Int, _ width: Int, _ left: Bool) -> Self {
        var ll = [Int32](repeating: 0, count: low.width)
        var hh = [Int32](repeating: 0, count: high.width)
        return Self(width: width) { output in
            try low.read(&ll)
            try high.read(&hh)
            photo_horizontal(ll, used, hh, high.width, left ? 1 : 0, &output, width)
        }
    }

    private static func vertical(_ low: Self, _ high: Self, _ width: Int, _ height: Int) -> Self {
        var even = [Int32](repeating: 0, count: width)
        var next = [Int32](repeating: 0, count: width)
        var detail = [Int32](repeating: 0, count: width)
        var below = [Int32](repeating: 0, count: width)
        var y = 0
        return Self(width: width) { output in
            if y == 0 {
                try low.read(&even)
                try high.read(&detail)
                even.withUnsafeMutableBufferPointer { even in
                    for x in 0..<width { even[x] -= (2 * detail[x] + 2) >> 2 }
                }
            }
            if y % 2 == 0 {
                output.withUnsafeMutableBufferPointer { dst in
                    even.withUnsafeBufferPointer { src in
                        dst.baseAddress!.update(from: src.baseAddress!, count: width)
                    }
                }
            } else if y + 1 == height {
                for x in 0..<width { output[x] = detail[x] + even[x] }
            } else {
                try low.read(&next)
                if y + 2 < height { try high.read(&below) }
                photo_vertical(even, &next, detail, y + 2 < height ? below : detail, &output, width)
                swap(&even, &next)
                swap(&detail, &below)
            }
            y += 1
        }
    }
}
