import CPhotographerSIMD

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
        // Merge whole bytes. The unread part of an overlapping 64-bit load
        // is masked out so a later prefix lookup never sees future bits.
        if data.count - next >= 8 && available < 32 {
            let bytes = (64 - available) >> 3
            let raw = data.raw.loadUnaligned(fromByteOffset: next, as: UInt64.self)
            let incoming = UInt64(bigEndian: raw) & (UInt64.max << (64 - bytes * 8))
            word |= incoming &>> available
            available += bytes * 8
            next += bytes
        } else if data.count - next >= 4 {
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

    @inline(__always)
    mutating func read(_ count: Int) throws -> Int {
        while available < count { try refill() }
        let value = Int(word >> (64 - count))
        available -= count
        word <<= count
        return value
    }

    // The top byte encodes the complete symbol for short first/last-column
    // residuals. A zero entry means more bits are needed.
    private static let prefixes: [UInt16] = (0..<2048).map { i in
        let k = i >> 8, prefix = i & 255
        let q = UInt8(prefix).leadingZeroBitCount
        let size = q + 1 + k
        guard size <= 8 else { return 0 }
        let value = ((q - 1) << k) + (prefix >> (8 - size))
        return UInt16(value << 4 | size)
    }

    static let widths: [UInt8] = (0..<256).map { i in
        let k = i >> 4, u = i & 15
        return UInt8(min(15, max(0, k + (u >= 12 ? 2 : u >= 6 ? 1 : u == 0 ? -1 : 0))))
    }

    // CrxWaveletDetail.NEXT_WIDTH. The top six bits distinguish the two
    // increase thresholds and the high remainder bit for a quotient of zero.
    static let detailWidths: [UInt8] = (0..<16384).map { i in
        let prefix = i & 63, k = (i >> 6) & 15, above = i >> 10
        let delta = prefix == 0 ? 2 : prefix < 8 ? 1 : prefix >> 4 == 2 ? -1 : 0
        let base = max(0, min(15, k + delta))
        return UInt8(base + (base + 1 < above ? 1 : 0))
    }

    mutating func predictionResidual(_ k: Int) throws -> Int {
        if available < 8 && next < data.count { try refill() }
        if k < 8 && available >= 8 {
            let entry = Int(Self.prefixes[(k << 8) | Int(word >> 56)])
            if entry != 0 {
                let n = entry & 15
                word &<<= n
                available -= n
                return entry >> 4
            }
        }
        return try rice(k)
    }

    // For ordinary residuals consume the unary terminator and remainder
    // together. The bounded fallback also handles escapes and split words.
    @inline(__always)
    mutating func rice(_ k: Int, escape: Int = 41, literal: Int = 21) throws -> Int {
        let q = word.leadingZeroBitCount
        let n = q &+ 1 &+ k
        if n <= available && q < escape {
            // k <= 15 and q <= 40, so the complete code is at most 56 bits.
            let value = ((q &- 1) &<< k) &+ Int(truncatingIfNeeded: word &>> (64 &- n))
            word &<<= n
            available &-= n
            return value
        }
        return try slowRice(k, escape, literal)
    }

    /// A nil result consumes just the positive run flag. Its interruption
    /// keeps the bias and has no second flag.
    @inline(__always)
    mutating func detail(_ k: inout Int, guarded: Bool, aboveRight: Int, table: [UInt8] = detailWidths) throws -> Int? {
        let bias = guarded ? 1 : 0
        let zeros = word.leadingZeroBitCount
        let q = zeros &- bias
        let n = zeros &+ 1 &+ k
        if n <= available && UInt(bitPattern: q) < 41 {
            let prefix = Int(word &>> (58 - bias)) & 63
            let code = ((q &- 1) &<< k) &+ Int(truncatingIfNeeded: word &>> (64 &- n))
            k = Int(table[((aboveRight & 15) << 10) | (k << 6) | prefix])
            word &<<= n
            available &-= n
            return code &+ bias
        }
        // A negative quotient means the leading bit is the run flag.
        // Consume only that bit. The Rice width is unchanged.
        if q < 0 {
            word &<<= 1
            available &-= 1
            return nil
        }
        return try slowDetail(&k, guarded, aboveRight)
    }

    @inline(never)
    private mutating func slowDetail(_ k: inout Int, _ guarded: Bool, _ above: Int) throws -> Int? {
        if guarded, try read(1) == 1 { return nil }
        let value = try rice(k)
        k = Self.adapt(k, value)
        if k + 1 < (above & 15) { k += 1 }
        return value + (guarded ? 1 : 0)
    }

    @inline(never)
    private mutating func slowRice(_ k: Int, _ escape: Int, _ literal: Int) throws -> Int {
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

    @inline(__always)
    static func predictionWidth(_ k: Int, _ symbol: Int, _ gradient: Int, table: [UInt8] = widths) -> Int {
        let stat = ((symbol & ~1) &+ (gradient &<< 1)) &>> k
        return Int(table[(k << 4) | min(12, stat)])
    }

    @inline(__always)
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
    let read: (inout [Int32]) throws -> Void

    static func prediction(_ data: CR3Bytes, _ width: Int, _ height: Int, sensor: Bool) -> Self {
        var stream = CR3Bits(data)
        var widthState = 2
        var y = 0
        var previous = [Int32](repeating: 0, count: width)
        let bounds = sensor ? 0..<16384 : -(1 << 20)..<(1 << 20)

        func reconstruct(_ prediction: Int, _ symbol: Int) throws -> Int {
            let value = prediction + CR3Bits.unfold(symbol)
            guard bounds.contains(value) else { throw PhotographyError.malformed("CRX coefficient out of range") }
            return value
        }

        return Self(width: width) { output in
            // The previous output is still intact on entry. Exchange buffers
            // before decoding so no per-site writeback is needed after a row.
            if y > 0 { swap(&previous, &output) }
            try previous.withUnsafeBufferPointer { previous in
                try output.withUnsafeMutableBufferPointer { output in
                    // Work on local state until the row is complete. The captured
                    // state otherwise requires dynamic exclusivity checks per symbol.
                    var bits = stream, k = widthState
                    let table = CR3Bits.widths
                    if y == 0 {
                        let literal = sensor ? 14 : 21
                        guard try bits.read(32) == 0, try bits.read(32 - literal) == (sensor ? 128 : 1) else {
                            throw PhotographyError.malformed("Invalid CRX plane opening")
                        }
                        output[0] = Int32(try reconstruct(8192, bits.read(literal)))
                        for x in 1..<width {
                            let symbol = try bits.predictionResidual(k)
                            output[x] = Int32(try reconstruct(Int(output[x - 1]), symbol))
                            k = CR3Bits.adapt(k, symbol)
                        }
                    } else {
                        var x = 0
                        var above = Int(previous[0]), left = above, corner = above
                        let last = width - 1
                        while x < last {
                            var right = Int(previous[x + 1])
                            let prediction: Int
                            if left == above && above == right {
                                if try bits.read(1) == 1 {
                                    let end = x + (try bits.run(width - x))
                                    while x < end { output[x] = Int32(left); x += 1 }
                                    if x == width { break }
                                    above = Int(previous[x])
                                    if x == last { corner = left; break }
                                    right = Int(previous[x + 1])
                                }
                                prediction = above
                            } else {
                                prediction = CR3Bits.med(left, above, corner)
                            }
                            let symbol = try bits.rice(k)
                            left = try reconstruct(prediction, symbol)
                            output[x] = Int32(left)
                            k = CR3Bits.predictionWidth(k, symbol, abs(right - above), table: table)
                            corner = above
                            above = right
                            x += 1
                        }
                        if x == last {
                            let symbol = try bits.predictionResidual(k)
                            output[x] = Int32(try reconstruct(CR3Bits.med(left, above, corner), symbol))
                            k = CR3Bits.adapt(k, symbol)
                        }
                    }
                    stream = bits
                    widthState = k
                }
            }
            y += 1
            if !sensor && y == height { try stream.finish() }
        }
    }
}

final class CR3Plane {
    let parity: Int
    let x: Int
    private let rows: CR3Rows
    private var buffer: [Int32]

    init(x: Int, parity: Int, rows: CR3Rows) {
        self.x = x
        self.parity = parity
        self.rows = rows
        buffer = [Int32](repeating: 0, count: rows.width)
    }

    func read() throws {
        try rows.read(&buffer)
    }

    // These are final sites, never wavelet intermediates. Saturate once
    // on each producer before handing its rows to the caller.
    private var batch = [UInt16]()

    func prefetch(_ count: Int) throws {
        let width = rows.width
        if batch.isEmpty { batch = Array(repeating: 0, count: count * width) }
        try batch.withUnsafeMutableBufferPointer { dest in
            for i in 0..<count {
                try rows.read(&buffer)
                buffer.withUnsafeBufferPointer { src in
                    photo_pack(src.baseAddress!, dest.baseAddress! + i * width, width)
                }
            }
        }
    }

    func merge(with other: CR3Plane, offset: Int?, into row: UnsafeMutableBufferPointer<UInt16>) {
        precondition(x & 1 == 0 && other.x == x + 1 && other.parity == parity)
        precondition(buffer.count == other.buffer.count && x + 2 * buffer.count <= row.count)
        if let offset {
            let start = offset * buffer.count
            precondition(start + buffer.count <= batch.count && batch.count == other.batch.count)
            batch.withUnsafeBufferPointer { a in
                other.batch.withUnsafeBufferPointer { b in
                    photo_weave(a.baseAddress! + start, b.baseAddress! + start, row.baseAddress! + x, buffer.count)
                }
            }
        } else {
            buffer.withUnsafeBufferPointer { a in
                other.buffer.withUnsafeBufferPointer { b in
                    photo_interleave(a.baseAddress!, b.baseAddress!, row.baseAddress! + x, buffer.count)
                }
            }
        }
    }
}
