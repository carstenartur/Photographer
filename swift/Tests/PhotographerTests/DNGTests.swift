import Foundation
import XCTest
@testable import Photographer

final class DNGTests: XCTestCase {
    private let matrix: [Double] = [1, -0.1, 0, 0, 1, 0, 0, 0, 1]

    func testAllBayerPhasesAndActiveOffsetRoundTrip() throws {
        for phase in BayerPattern.allCases where phase != .linearRGB {
            let image = try RawImage(
                width: 4, height: 2, bitsPerSample: 16,
                samples: [64, 65, 16382, 16383, 65535, 32768, 0, 128], pattern: phase,
                blackLevel: 64, whiteLevel: 16383, activeArea: PixelRect(x: 1, y: 0, width: 3, height: 2),
                gains: RGBGains(red: 2, green: 1, blue: 1.5))
            let file = try DNGEncoder.encode(image, cameraModel: "Test", colorMatrix1: matrix)
            XCTAssertEqual(try DNGDecoder.decode(file), image)
            XCTAssertThrowsError(try DNGDecoder.decode(file.dropLast()))
            XCTAssertThrowsError(try DNGEncoder.encode(image, cameraModel: "Test", colorMatrix1: [.nan]))
            XCTAssertThrowsError(try DNGEncoder.encode(image, cameraModel: "", colorMatrix1: matrix))
        }
    }

    // Independent hand-built big-endian fixture with padded packed rows.
    private func bigEndian(_ depth: UInt8, _ payload: [UInt8], linear: Bool = false) -> Data {
        let bands: UInt8 = linear ? 3 : 1
        var bytes: [UInt8] = [77, 77, 0, 42, 0, 0, 0, 8, 0, linear ? 8 : 10]
        func field(_ tag: UInt16, _ type: UInt8, _ count: UInt8, _ value: [UInt8]) {
            bytes += [UInt8(tag >> 8), UInt8(tag & 255), 0, type, 0, 0, 0, count] + value
        }
        field(256, 3, 1, [0, 2, 0, 0])
        field(257, 3, 1, [0, 2, 0, 0])
        field(258, 3, bands, linear ? [0, 0, 0, 110] : [0, depth, 0, 0])
        field(262, 3, 1, linear ? [136, 76, 0, 0] : [128, 35, 0, 0])
        field(273, 4, 1, [0, 0, 0, linear ? 116 : 134])
        field(277, 3, 1, [0, bands, 0, 0])
        field(279, 4, 1, [0, 0, 0, UInt8(payload.count)])
        if !linear {
            field(33421, 3, 2, [0, 2, 0, 2])
            field(33422, 1, 4, [1, 0, 2, 1])
        }
        field(50706, 1, 4, [1, 1, 0, 0])
        bytes += [0, 0, 0, 0]
        if linear { bytes += [0, depth, 0, depth, 0, depth] }
        return Data(bytes + payload)
    }

    func testPackedRowsAndLinearRGB() throws {
        let packed = bigEndian(10, [0xff, 0xc0, 0x1f, 0, 0x3f, 0xef])
        let image = try DNGDecoder.decode(packed)
        XCTAssertEqual(image.pattern, .grbg)
        XCTAssertEqual(image.samples, [1023, 1, 0, 1022])
        let rgb = bigEndian(16, (0..<12).flatMap { [0, UInt8($0)] }, linear: true)
        let linear = try DNGDecoder.decode(rgb)
        XCTAssertEqual(linear.pattern, .linearRGB)
        XCTAssertEqual(linear.samples, Array(0..<12))
        XCTAssertThrowsError(try DNGEncoder.encode(linear, cameraModel: "Test", colorMatrix1: matrix))
    }

    func testMalformedIFDAndCompressionBounds() throws {
        let data = bigEndian(12, [0, 0, 1, 0, 0, 2])
        XCTAssertEqual(try DNGDecoder.decode(data).samples, [0, 1, 0, 2])
        for length in 0..<data.count { XCTAssertThrowsError(try DNGDecoder.decode(data.prefix(length))) }
        var cycle = data
        cycle[54] = 0
        cycle[55] = 1 // ordinary TIFF photometric, then reference the same directory
        cycle[133] = 8
        XCTAssertThrowsError(try DNGDecoder.decode(cycle))
        var invalid = data
        invalid[22] = 1
        invalid[23] = 0 // duplicate width
        XCTAssertThrowsError(try DNGDecoder.decode(invalid))
        XCTAssertThrowsError(try DNGDecoder.decode(bigEndian(8, [0, 0, 1, 2])))
    }
}
