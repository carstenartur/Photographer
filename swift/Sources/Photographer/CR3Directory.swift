// Port of the native CRX V1 and adaptive V2 directories. Validate all extents
// before emitting any rows. Offsets are measured from the start of the sample.
extension CR3Still {
    func planes() throws -> [CR3Plane] {
        let header = try sample.slice(0, headerSize)
        var recordOffset = 0
        var position = headerSize
        let marker = adaptive ? 0xff10 : 0xff00
        func record(_ type: Int, _ size: Int) throws -> CR3Bytes {
            let bytes = try header.slice(recordOffset, size)
            guard bytes.u16(0) == marker + type, bytes.u16(2) == size - 4 else {
                throw PhotographyError.malformed("Invalid CRX directory record")
            }
            recordOffset += size
            return bytes
        }
        let count = (metadata.width + tileWidth - 1) / tileWidth
        var result: [CR3Plane] = []
        for tile in 0..<count {
            let tileHeader = try record(1, adaptive ? 20 : 12)
            let tileEnd = position + tileHeader.u32(4)
            let columns = min(tileWidth, metadata.width - tile * tileWidth) / 2
            let rows = metadata.height / 2
            var map: CR3Quantization?
            if adaptive {
                let length = tileHeader.u32(12), padding = tileHeader.u16(16)
                guard length >= 4, padding <= 7, tileHeader.u32(8) == 0x4000, tileHeader.u16(18) == 0 else {
                    throw PhotographyError.malformed("Invalid CRX quantization map")
                }
                map = try CR3Quantization(sample.slice(position, length), metadata.width, metadata.height)
                position += length + padding
            }
            var seen = 0
            for _ in 0..<4 {
                let plane = try record(2, 12)
                let end = position + plane.u32(4)
                let index = plane.u32(8) >> 28
                guard index < 4, seen & (1 << index) == 0, plane.raw[8] & 6 == 0,
                      wavelet || plane.raw[8] & 8 == 8,
                      !adaptive || plane.u32(8) & 0x0fff_ffff == 0x0800_0000 else {
                    throw PhotographyError.malformed("Unsupported or duplicate CRX plane")
                }
                seen |= 1 << index
                var bands: [CR3Band] = []
                for i in 0..<(wavelet ? 10 : 1) {
                    let band = try record(3, adaptive ? 20 : 12)
                    let length = band.u32(4)
                    let padding = band.u16(adaptive ? 16 : 10)
                    guard Int(band.raw[8] >> 4) == i, length > padding,
                          i != 0 || length - padding >= 8 else {
                        throw PhotographyError.malformed("Invalid CRX subband extent")
                    }
                    var factor = 1
                    if adaptive {
                        let gain = CR3Quantization.gains[i]
                        guard band.u16(8) == i << 12, band.u16(10) == gain, padding <= 7,
                              band.u32(12) == (gain == 0 ? 1 : 0), band.u16(18) == 0 else {
                            throw PhotographyError.unsupported("Adaptive CRX subband")
                        }
                    } else if wavelet {
                        let q = (band.u16(8) >> 3) & 255
                        guard band.raw[8] & 8 == 0, q < CR3Quantization.steps.count else {
                            throw PhotographyError.unsupported("CRX quantizer")
                        }
                        factor = CR3Quantization.steps[q]
                        if i == 0 && factor != 1 { throw PhotographyError.unsupported("CRX approximation quantizer") }
                    }
                    let data = try sample.slice(position, length - padding)
                    bands.append(CR3Band(data: data, factor: factor))
                    position += length
                }
                guard position == end else { throw PhotographyError.malformed("Invalid CRX plane length") }
                let reader = wavelet
                    ? try CR3Rows.synthesize(bands, columns, rows, left: tile > 0, right: tile + 1 < count, map: map)
                    : CR3Rows.prediction(bands[0].data, columns, rows, sensor: true)
                result.append(CR3Plane(x: tile * tileWidth + index % 2, parity: index / 2, rows: reader))
            }
            guard position == tileEnd else { throw PhotographyError.malformed("Invalid CRX tile length") }
        }
        if recordOffset == headerSize - 4, header.u32(recordOffset) == 0 { recordOffset += 4 }
        guard position == sample.count, recordOffset == headerSize else {
            throw PhotographyError.malformed("Inconsistent CRX directory")
        }
        // Each validated tile contains exactly one of each plane ID. File
        // order is arbitrary. Pair adjacent columns of the same row parity.
        return result.sorted { ($0.parity, $0.x) < ($1.parity, $1.x) }
    }
}

struct CR3Band {
    let data: CR3Bytes
    let factor: Int
}

// The V2 tile's quantizer map is shared by the four planes.
struct CR3Quantization {
    static let gains = [0, 0, 0, 0, 4, 4, 8, 8, 8, 16]
    static let steps = [
        0, 0, 0, 0, 1, 1, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3,
        4, 4, 5, 5, 6, 7, 8, 9, 10, 11, 12, 14, 16, 18, 20, 22,
        25, 28, 32, 36, 40, 45, 51, 57, 64,
    ]
    private static let expansion: [[Int32]] = gains.map { gain in
        (150...168).map { value in
            let step = value <= 164 ? steps[value - 124] : 2 * steps[value - 130]
            return Int32(step * gain / 8)
        }
    }

    private let width: Int
    private let height: Int
    private let cells: [UInt8]

    init(_ data: CR3Bytes, _ sensorWidth: Int, _ sensorHeight: Int) throws {
        width = (sensorWidth + 15) / 16
        height = (sensorHeight + 3) / 4
        guard data.count * 8 >= 31 + width * height else {
            throw PhotographyError.malformed("Truncated CRX quantization map")
        }
        var values = [UInt8](repeating: 0, count: width * height)
        var bits = CR3Bits(data)
        var k = 2
        for i in values.indices {
            let x = i % width
            let symbol = i == 0 ? try bits.read(32) : try bits.rice(k, escape: 23, literal: 8)
            var estimate = 0, statistic = symbol
            if i >= width {
                let above = Int(values[i - width])
                estimate = x == 0 ? above : CR3Bits.med(Int(values[i - 1]), above, Int(values[i - width - 1]))
                if x + 1 < width {
                    statistic = (symbol >> 1) + abs(above - Int(values[i - width + 1]))
                }
            } else if i > 0 {
                estimate = Int(values[i - 1])
            }
            let value = estimate + CR3Bits.unfold(symbol)
            guard (150...168).contains(value) else { throw PhotographyError.unsupported("CRX adaptive quantizer") }
            values[i] = UInt8(value)
            if i > 0 { k = min(4, CR3Bits.adapt(k, statistic)) }
        }
        try bits.finish()
        cells = values
    }

    func apply(_ band: Int, _ y: Int, to row: inout [Int32]) throws {
        let gain = Self.gains[band]
        if gain == 0 { return }
        let pair = band <= 6
        // Even for a partial final group, the logical row must be covered by the map.
        // Only the second row in the last pair can legitimately be missing.
        guard y >= 0, y < (pair ? (height + 1) / 2 : height) else {
            throw PhotographyError.malformed("CRX coefficient row outside quantization map")
        }
        let rowIndex = pair ? y * 2 : y
        let next = min(height - 1, rowIndex + 1) * width
        let base = rowIndex * width
        let factors = Self.expansion[band]
        // Each cell scales two middle-band or four fine-band coefficients.
        // All products are bounded by 204 * 2^20 for this profile (CR3.md).
        row.withUnsafeMutableBufferPointer { out in
            var x = 0, col = 0
            if pair {
                while x + 2 <= out.count {
                    let value = (Int(cells[base + col]) + Int(cells[next + col])) >> 1
                    let factor = factors[value - 150]
                    out[x] &*= factor
                    out[x + 1] &*= factor
                    x += 2
                    col = min(width - 1, col + 1)
                }
            } else {
                while x + 4 <= out.count {
                    let factor = factors[Int(cells[base + col]) - 150]
                    out[x] &*= factor
                    out[x + 1] &*= factor
                    out[x + 2] &*= factor
                    out[x + 3] &*= factor
                    x += 4
                    col = min(width - 1, col + 1)
                }
            }
            if x < out.count {
                var value = Int(cells[base + col])
                if pair { value = (value + Int(cells[next + col])) >> 1 }
                let factor = factors[value - 150]
                for i in x..<out.count { out[i] &*= factor }
            }
        }
    }
}
