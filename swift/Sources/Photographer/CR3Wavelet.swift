// Port of CrxWaveletDetail and CrxWaveletTile. Synthesis pulls only the rows
// needed for the next sensor row, including coded overlap at a horizontal seam.
extension CR3Rows {
    private static func detail(
        _ band: CR3Band, _ index: Int, _ width: Int, _ height: Int, _ map: CR3Quantization?
    ) -> Self {
        var bits = CR3Bits(band.data)
        var k = 0, y = 0
        // Low four bits are the width, the next bit marks a nonzero quantized coefficient.
        var history = [Int](repeating: 0, count: width)
        return Self(width: width) { output in
            var x = 0
            while x < width {
                let left = x > 0 ? history[x - 1] : 0
                let guarded = x + 1 < width && ((left | history[x] | history[x + 1]) & 16) == 0
                if guarded, try bits.read(1) == 1 {
                    let end = x + (try bits.run(width - x))
                    while x < end { history[x] = 0; output[x] = 0; x += 1 }
                    if x == width { break }
                }
                // A zero-run interruption is still biased, without another flag bit.
                let value = try bits.rice(k)
                k = CR3Bits.adapt(k, value)
                if x + 1 < width && k + 1 < (history[x + 1] & 15) { k += 1 }
                let symbol = value + (guarded ? 1 : 0)
                output[x] = CR3Bits.unfold(symbol) * band.factor
                history[x] = k | (symbol == 0 ? 0 : 16)
                x += 1
            }
            try map?.apply(index, y, to: &output)
            y += 1
            if y == height { try bits.finish() }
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

    // All supported gains and 21-bit coefficients fit in 64-bit Swift Int
    // through three horizontal and vertical inverse 5/3 lifts.
    private static func horizontal(_ low: Self, _ high: Self, _ used: Int, _ width: Int, _ left: Bool) -> Self {
        var ll = [Int](repeating: 0, count: low.width)
        var hh = [Int](repeating: 0, count: high.width)
        return Self(width: width) { output in
            try low.read(&ll)
            try high.read(&hh)
            var index = left ? 1 : 0
            var right = hh[index]
            var even = ll[0] - ((hh[0] + right + 2) >> 2)
            output[0] = even
            for odd in stride(from: 1, to: width, by: 2) {
                index = min(index + 1, high.width - 1)
                let i = (odd + 1) / 2
                let next = i < used ? ll[i] - ((right + hh[index] + 2) >> 2) : even
                output[odd] = right + ((even + next) >> 1)
                if odd + 1 < width { output[odd + 1] = next }
                even = next
                right = hh[index]
            }
        }
    }

    private static func vertical(_ low: Self, _ high: Self, _ width: Int, _ height: Int) -> Self {
        var even = [Int](repeating: 0, count: width)
        var next = [Int](repeating: 0, count: width)
        var detail = [Int](repeating: 0, count: width)
        var below = [Int](repeating: 0, count: width)
        var y = 0
        return Self(width: width) { output in
            if y == 0 {
                try low.read(&even)
                try high.read(&detail)
                for x in 0..<width { even[x] -= (2 * detail[x] + 2) >> 2 }
            }
            if y % 2 == 0 {
                for x in 0..<width { output[x] = even[x] }
            } else if y + 1 == height {
                for x in 0..<width { output[x] = detail[x] + even[x] }
            } else {
                try low.read(&next)
                if y + 2 < height { try high.read(&below) }
                for x in 0..<width {
                    let right = y + 2 < height ? below[x] : detail[x]
                    next[x] -= (detail[x] + right + 2) >> 2
                    output[x] = detail[x] + ((even[x] + next[x]) >> 1)
                }
                swap(&even, &next)
                swap(&detail, &below)
            }
            y += 1
        }
    }
}
