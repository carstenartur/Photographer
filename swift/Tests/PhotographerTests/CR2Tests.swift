import Foundation
import XCTest
@testable import Photographer

final class CR2Tests: XCTestCase {
    // Reuse Java Cr2ImageReaderTest's generated 4×2 image and expected codes.
    private func fixture() throws -> Data {
        let path = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("canon-cr3-imageio/src/test/resources/tiny-cr2.hex")
        let hex = try String(contentsOf: path, encoding: .utf8).trimmingCharacters(in: .whitespacesAndNewlines)
        var data = Data()
        var i = hex.startIndex
        while i < hex.endIndex {
            let end = try XCTUnwrap(hex.index(i, offsetBy: 2, limitedBy: hex.endIndex))
            data.append(try XCTUnwrap(UInt8(hex[i..<end], radix: 16)))
            i = end
        }
        return data
    }

    func testJavaFixtureAndSlicedInput() throws {
        let bytes = try fixture()
        let offset = Data([18, 19, 20]) + bytes
        let image = try CR2Decoder.decode(offset.dropFirst(3))
        XCTAssertEqual(image.samples, [8193, 8193, 8194, 8194, 8194, 8194, 8195, 8195])
        XCTAssertEqual(image.pattern, .rggb)
        XCTAssertEqual(image.blackLevel, 2048)
        XCTAssertEqual(image.whiteLevel, 16383)
        XCTAssertEqual(image.visibleArea, PixelRect(x: 0, y: 0, width: 4, height: 2))
        XCTAssertEqual(image.gains, RGBGains(red: 1, green: 1, blue: 1))
    }

    func testSliceBoundariesCrossJPEGRows() throws {
        var file = try fixture()
        let flat: [UInt16] = [8193, 8193, 8194, 8194, 8194, 8194, 8195, 8195]
        for (count, span, tail) in [(0, 4, 4), (1, 1, 3), (1, 3, 1), (3, 1, 1), (1, 2, 2)] {
            file[400] = UInt8(count)
            file[402] = UInt8(span)
            file[404] = UInt8(tail)
            var expected = [UInt16](repeating: 0, count: 8)
            var index = 0
            for slice in 0...count {
                for row in 0..<2 {
                    for col in 0..<(slice == count ? tail : span) {
                        expected[row * 4 + slice * span + col] = flat[index]
                        index += 1
                    }
                }
            }
            XCTAssertEqual(try CR2Decoder.decode(file).samples, expected)
        }
    }

    func testSpatialPredictorsAndNegativeDeltas() throws {
        var file = try fixture()
        for (index, last) in [8195, 8195, 8194, 8196, 8195, 8195, 8195].enumerated() {
            file[849] = UInt8(index + 1)
            XCTAssertEqual(try CR2Decoder.decode(file).samples.last, UInt16(last))
        }
        file[852] = 0
        file[853] = 0
        XCTAssertEqual(try CR2Decoder.decode(file).samples.first, 8191)
    }

    func testHorizontalFastPathResetsPredictionAtJPEGRows() throws {
        // Enlarge the Java test scan to the 4096-site prefix-table threshold.
        // Each two-bit symbol encodes +1 for one of the two components.
        var bytes = Array(try fixture()[800..<852])
        bytes[30] = 64
        bytes[32] = 32
        bytes += Array(repeating: 0x55, count: 1024) + [0xff, 0xd9]
        try bytes.withUnsafeBytes { block in
            var jpeg = LosslessJPEG(block)
            var seen = 0
            try jpeg.decode(width: 64, height: 64, precision: 14, canon: true) { y, row in
                let expected = (0..<64).map { UInt16(8193 + y + $0 / 2) }
                XCTAssertEqual(row, expected)
                seen += 1
            }
            XCTAssertEqual(seen, 64)
        }
    }

    func testMalformedInputFailsClosed() throws {
        let file = try fixture()
        for length in [0, 4, 12, 97, 512, 850, 899] {
            XCTAssertThrowsError(try CR2Decoder.decode(file.prefix(length)))
        }
        for index in [8, 15, 300, 402, 500, 807, 829, 849, 855] {
            var damaged = file
            damaged[index] = 255
            XCTAssertThrowsError(try CR2Decoder.decode(damaged), "Corruption at offset \(index)")
        }
    }
}
