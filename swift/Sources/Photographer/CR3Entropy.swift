// Port of Photographer's CrxEntropyState and CrxNativeLosslessPlane.
// Each subband keeps its own bounded bit reservoir, predictor context and run state.
struct CR3Bits {
    private let data: CR3Bytes
    private var next = 0
    private var word: UInt64 = 0
    private var available = 0
    private var runIndex = 0
    private static let remainderBits = [
        0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3,
        4, 4, 5, 5, 6, 6, 7, 7, 8, 9, 10, 11, 12, 13, 14, 15,
    ]

    init(_ data: CR3Bytes) { self.data = data }

    func finish() throws {
        guard next - available / 8 == data.count else {
            throw PhotographyError.malformed("Unconsumed CRX subband bytes")
        }
    }

    private mutating func refill() throws {
        if data.count - next >= 4 {
            word |= UInt64(data.u32(next)) << (32 - available)
            next += 4
            available += 32
        } else if next < data.count {
            word |= UInt64(data.raw[next]) << (56 - available)
            next += 1
            available += 8
        } else {
            throw PhotographyError.malformed("Truncated CRX bits")
        }
    }

    mutating func read(_ count: Int) throws -> Int {
        while available < count { try refill() }
        let value = Int(word >> (64 - count))
        available -= count
        word <<= count
        return value
    }

    mutating func rice(_ k: Int, escape: Int = 41, literal: Int = 21) throws -> Int {
        if available < 32 && next < data.count { try refill() }
        var zeros = 0
        while true {
            let leading = min(word.leadingZeroBitCount, available)
            zeros += leading
            guard zeros <= escape else { throw PhotographyError.malformed("Invalid CRX Rice quotient") }
            if leading < available {
                available -= leading + 1
                word <<= leading + 1
                return zeros == escape ? try read(literal) : (zeros << k) | (try read(k))
            }
            available = 0
            word = 0
            try refill()
        }
    }

    // The first copy has already been signalled by a positive run bit.
    mutating func run(_ remaining: Int) throws -> Int {
        var count = 1
        while count < remaining {
            let size = Self.remainderBits[runIndex]
            if try read(1) == 0 {
                count += try read(size)
                runIndex = max(0, runIndex - 1)
                break
            }
            count += 1 << size
            if count <= remaining { runIndex = min(31, runIndex + 1) }
        }
        return min(count, remaining)
    }

    static func adapt(_ k: Int, _ value: Int) -> Int {
        let halfUnits = (2 * value) >> k
        if halfUnits == 0 { return max(0, k - 1) }
        if halfUnits >= 6 { return min(15, k + (halfUnits >= 12 ? 2 : 1)) }
        return k
    }

    static func unfold(_ symbol: Int) -> Int { (symbol >> 1) ^ -(symbol & 1) }

    static func med(_ left: Int, _ above: Int, _ corner: Int) -> Int {
        left + above - min(max(left, above), max(min(left, above), corner))
    }
}

/// A sequential source of one signed subband or reconstructed plane. Its buffers
/// are owned by this decoder invocation, with no global cache or shared state.
struct CR3Rows {
    let width: Int
    let read: (inout [Int]) throws -> Void

    static func prediction(_ data: CR3Bytes, _ width: Int, _ height: Int, sensor: Bool) -> Self {
        var bits = CR3Bits(data)
        var k = 2
        var y = 0
        var previous = [Int](repeating: 0, count: width)
        let bounds = sensor ? 0..<16384 : -(1 << 20)..<(1 << 20)

        func reconstruct(_ prediction: Int, _ symbol: Int) throws -> Int {
            let value = prediction + CR3Bits.unfold(symbol)
            guard bounds.contains(value) else { throw PhotographyError.malformed("CRX coefficient out of range") }
            return value
        }

        return Self(width: width) { output in
            if y == 0 {
                let literal = sensor ? 14 : 21
                guard try bits.read(32) == 0, try bits.read(32 - literal) == (sensor ? 128 : 1) else {
                    throw PhotographyError.malformed("Invalid CRX plane opening")
                }
                output[0] = try reconstruct(8192, bits.read(literal))
                for x in 1..<width {
                    let symbol = try bits.rice(k)
                    output[x] = try reconstruct(output[x - 1], symbol)
                    k = CR3Bits.adapt(k, symbol)
                }
            } else {
                var x = 0
                var left = previous[0], corner = previous[0]
                while x < width {
                    var prediction = CR3Bits.med(left, previous[x], corner)
                    if x + 1 < width && left == previous[x] && left == previous[x + 1] {
                        if try bits.read(1) == 1 {
                            let end = x + (try bits.run(width - x))
                            while x < end { output[x] = left; x += 1 }
                            if x == width { break }
                        }
                        prediction = previous[x]
                    }
                    let symbol = try bits.rice(k)
                    left = try reconstruct(prediction, symbol)
                    output[x] = left
                    corner = previous[x]
                    let statistic = x + 1 == width ? symbol : (symbol >> 1) + abs(previous[x + 1] - corner)
                    k = CR3Bits.adapt(k, statistic)
                    x += 1
                }
            }
            for i in 0..<width { previous[i] = output[i] }
            y += 1
            if !sensor && y == height { try bits.finish() }
        }
    }
}

final class CR3Plane {
    let parity: Int
    private let x: Int
    private let rows: CR3Rows
    private var buffer: [Int]

    init(x: Int, parity: Int, rows: CR3Rows) {
        self.x = x
        self.parity = parity
        self.rows = rows
        buffer = [Int](repeating: 0, count: rows.width)
    }

    func write(to row: inout [UInt16]) throws {
        try rows.read(&buffer)
        for i in buffer.indices { row[x + 2 * i] = UInt16(min(16383, max(0, buffer[i]))) }
    }
}
