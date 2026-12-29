import XCTest
@testable import Photographer

final class JPEGFastPathTests: XCTestCase {
    // SOF3 with two independent components and 4096 samples. Table 0
    // alternates direct values, long magnitudes and a 16-bit Huffman code.
    // Table 1 assigns a different category to the same one-bit prefix.
    private func scan(mode: UInt8 = 1) -> [UInt8] {
        var jpeg: [UInt8] = [0xff, 0xd8, 0xff, 0xc4, 0, 41]
        jpeg += [0, 1, 1, 1] + Array(repeating: 0, count: 12) + [1, 0, 15, 16, 1]
        jpeg += [1, 1] + Array(repeating: 0, count: 15) + [1]
        jpeg += [0xff, 0xc3, 0, 14, 16, 0, 64, 0, 32, 2, 1, 17, 0, 2, 17, 0]
        jpeg += [0xff, 0xda, 0, 10, 2, 1, 0, 2, 16, mode, 0, 0]
        var byte: UInt8 = 0
        var filled = 0
        func put(_ code: Int, _ count: Int) {
            for shift in (0..<count).reversed() {
                byte = byte << 1 | UInt8((code >> shift) & 1)
                filled += 1
                if filled == 8 {
                    jpeg.append(byte)
                    if byte == 255 { jpeg.append(0) }
                    filled = 0
                }
            }
        }
        for i in 0..<2048 {
            switch i % 5 {
            case 0: put(0, 1)                       // zero
            case 1: put(2, 2); put(32767, 15)       // +32767, including stuffed FF
            case 2: put(2, 2); put(0, 15)           // -32767
            case 3: put(6, 3)                       // -32768, no magnitude
            default: put(0xe000, 16); put(1, 1)      // +1
            }
            put(1, 2)  // +1, table 1
        }
        if filled > 0 { put(255, 8 - filled) }
        return jpeg + [0xff, 0xd9]
    }

    private func decode(_ jpeg: [UInt8]) throws -> [[UInt16]] {
        try jpeg.withUnsafeBytes { bytes in
            var decoder = LosslessJPEG(bytes)
            var rows = [[UInt16]]()
            try decoder.decode(width: 64, height: 64, precision: 16) { _, row in rows.append(row) }
            return rows
        }
    }

    func testMixedTablesLongMagnitudeAndMarkerLookahead() throws {
        for mode: UInt8 in [1, 2] {
            let actual = try decode(scan(mode: mode))
            var expected = [[UInt16]]()
            let delta = [0, 32767, -32767, -32768, 1]
            for y in 0..<64 {
                var line = [UInt16]()
                for x in 0..<64 {
                    let prediction: UInt16
                    if x >= 2 && (mode == 1 || y == 0) { prediction = line[x - 2] }
                    else { prediction = y == 0 ? 32768 : expected[y - 1][x] }
                    let residual = x % 2 == 0 ? delta[(y * 32 + x / 2) % 5] : 1
                    line.append(UInt16(truncatingIfNeeded: Int(prediction) + residual))
                }
                expected.append(line)
            }
            XCTAssertEqual(actual, expected)
        }
    }

    func testIncompleteAndUnexpectedEntropyBytesFail() throws {
        let bytes = scan()
        for missing in 1...8 {
            XCTAssertThrowsError(try decode(Array(bytes.dropLast(missing + 2)) + [0xff, 0xd9]))
        }
        XCTAssertThrowsError(try decode(Array(bytes.dropLast(2)) + [0, 0xff, 0xd9]))
        var interrupted = bytes
        let stuffed = try XCTUnwrap(interrupted.indices.dropFirst(75).first { interrupted[$0] == 255 })
        XCTAssertEqual(interrupted[stuffed + 1], 0)
        interrupted[stuffed + 1] = 0xd0
        XCTAssertThrowsError(try decode(interrupted))
    }
}
