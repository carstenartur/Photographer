import XCTest
@testable import Photographer

final class CR3EntropyTests: XCTestCase {
    // Independent MSB-first oracle. The production reader uses a bit reservoir
    // and prefix tables. This one advances a single bit at a time.
    private struct Scalar {
        let bytes: [UInt8]
        var index = 0

        mutating func take(_ count: Int) -> Int {
            var value = 0
            for _ in 0..<count {
                value = 2 * value + Int((bytes[index / 8] >> (7 - index % 8)) & 1)
                index += 1
            }
            return value
        }

        mutating func rice(_ k: Int) -> Int {
            var quotient = 0
            while take(1) == 0 { quotient += 1 }
            return quotient == 41 ? take(21) : (quotient << k) + take(k)
        }

        static func next(_ k: Int, _ value: Int, aboveRight: Int) -> Int {
            let unit = 1 << k
            var width = k
            if value * 2 < unit { width -= 1 }
            if value >= 3 * unit { width += 1 }
            if value >= 6 * unit { width += 1 }
            width = max(0, min(15, width))
            return width + (width + 1 < aboveRight ? 1 : 0)
        }
    }

    private func check(_ bytes: [UInt8], _ body: (inout CR3Bits) throws -> Void) throws {
        try bytes.withUnsafeBytes { raw in
            var bits = CR3Bits(CR3Bytes(raw: raw))
            try body(&bits)
        }
    }

    func testPredictionPrefixesAndFallback() throws {
        for width in 0...15 {
            for prefix in UInt8.min...UInt8.max {
                let bytes = [prefix] + [UInt8](repeating: 0xa5, count: 15)
                var scalar = Scalar(bytes: bytes)
                let symbol = scalar.rice(width)
                let following = scalar.take(16)
                try check(bytes) { bits in
                    XCTAssertEqual(try bits.predictionResidual(width), symbol)
                    XCTAssertEqual(try bits.read(16), following)
                }
            }
        }
    }

    func testAllDetailPrefixesAgainstScalarAdaptation() throws {
        for guarded in [false, true] {
            for prefix in 0..<64 {
                // A zero guard precedes the six coded bits. A one after the
                // prefix terminates even an all-zero quotient prefix.
                let first = UInt8((2 * prefix + 1) << (guarded ? 0 : 1))
                let bytes = [first] + [UInt8](repeating: 0xa5, count: 15)
                for width in 0...15 {
                    var scalar = Scalar(bytes: bytes, index: guarded ? 1 : 0)
                    let value = scalar.rice(width)
                    let following = scalar.take(16)
                    // The nonzero flag in bit 4 does not participate in width correction.
                    for above in 0...31 {
                        try check([0xff] + bytes) { bits in
                            // Fill the reservoir before invoking the six-bit fast path.
                            _ = try bits.read(8)
                            var k = width
                            let decoded = try bits.detail(&k, guarded: guarded, aboveRight: above)
                            XCTAssertEqual(decoded, value + (guarded ? 1 : 0))
                            XCTAssertEqual(k, Scalar.next(width, value, aboveRight: above & 15))
                            XCTAssertEqual(try bits.read(16), following)
                        }
                    }
                }
            }
        }
    }

    func testPredictionAdaptationIgnoresSignAndSaturates() {
        for width in 0...15 {
            let unit = 1 << width
            for value in [0, unit / 2, 3 * unit, 6 * unit, 1_048_575] {
                for gradient in [0, 1, unit - 1, 2_097_151] {
                    for sign in 0...1 {
                        let k = CR3Bits.predictionWidth(width, 2 * value + sign, gradient)
                        XCTAssertEqual(k, Scalar.next(width, value + gradient, aboveRight: 0))
                    }
                }
            }
        }
    }

    func testPositiveRunConsumesOnlyFlagAndLeavesWidthAlone() throws {
        // Flag 1, run extension 0, unguarded interruption 1|01, sentinel 101.
        try check([0x00, 0b1010_1101]) { bits in
            _ = try bits.read(8)
            var k = 2
            XCTAssertNil(try bits.detail(&k, guarded: true, aboveRight: 12))
            XCTAssertEqual(k, 2)
            XCTAssertEqual(try bits.run(4), 1)
            // The caller adds the interruption bias after reading this code.
            XCTAssertEqual(try bits.detail(&k, guarded: false, aboveRight: 0), 1)
            XCTAssertEqual(k, 1)
            XCTAssertEqual(try bits.read(3), 5)
            try bits.finish()
        }
    }

    func testEscapeWidthsAndLiteralBasedAdaptation() throws {
        // Forty-one zeros, terminator and a 21-bit literal. A guarded code
        // uses exactly 64 bits and must never wrap the reservoir shift.
        for guarded in [false, true] {
            for literal in [0, 1, 7, 24, 48, 0x1f_ffff] {
                let code = (UInt64(1 << 21) | UInt64(literal)) << (guarded ? 0 : 1)
                let bytes = (0..<8).map { UInt8(truncatingIfNeeded: code >> (56 - $0 * 8)) }
                try check(bytes) { bits in
                    var k = 3
                    let symbol = try bits.detail(&k, guarded: guarded, aboveRight: 0)
                    XCTAssertEqual(symbol, literal + (guarded ? 1 : 0))
                    XCTAssertEqual(k, Scalar.next(3, literal, aboveRight: 0))
                    try bits.finish()
                }
                try check(bytes) { bits in
                    if guarded { XCTAssertEqual(try bits.read(1), 0) }
                    XCTAssertEqual(try bits.predictionResidual(3), literal)
                    try bits.finish()
                }
            }
        }
        // The adaptive quantization map uses a different escape and literal.
        try check([0, 0, 1, 0xf3]) { bits in
            XCTAssertEqual(try bits.rice(4, escape: 23, literal: 8), 0xf3)
            try bits.finish()
        }
    }

    func testTruncationExcessUnaryAndUnreadBytes() throws {
        let escape: [UInt8] = [0, 0, 0, 0, 0, 0x40, 0, 0]
        for count in 0..<escape.count {
            try check(Array(escape.prefix(count))) { bits in
                XCTAssertThrowsError(try bits.predictionResidual(4))
            }
            try check(Array(escape.prefix(count))) { bits in
                var k = 4
                XCTAssertThrowsError(try bits.detail(&k, guarded: false, aboveRight: 0))
            }
        }
        // A 42-zero prefix exceeds the 41-zero escape, even with ample input.
        let tooLong: [UInt8] = [0, 0, 0, 0, 0, 0x20, 0, 0, 0, 0]
        try check(tooLong) { bits in XCTAssertThrowsError(try bits.predictionResidual(0)) }
        try check(tooLong) { bits in
            var k = 0
            XCTAssertThrowsError(try bits.detail(&k, guarded: false, aboveRight: 0))
        }
        try check([0x80, 0]) { bits in
            XCTAssertEqual(try bits.predictionResidual(0), 0)
            XCTAssertThrowsError(try bits.finish())
        }
    }
}
