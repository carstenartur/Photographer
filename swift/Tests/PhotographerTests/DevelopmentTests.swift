import XCTest
@testable import Photographer

final class DevelopmentTests: XCTestCase {
    func testJavaReferenceForOddCropAllLayoutsAndBothTransfers() throws {
        // Generated from BayerDemosaicer.develop16 by swift/Reference/check-development.sh.
        var sites = [UInt16]()
        for i in 0..<117 { sites.append(UInt16((i * 3317 + 203) & 16383)) }
        var hash: UInt64 = 0xcbf29ce484222325
        for pattern in [BayerPattern.rggb, .grbg, .gbrg, .bggr] {
            let raw = try RawImage(
                width: 13, height: 9, bitsPerSample: 14, samples: sites, pattern: pattern, whiteLevel: 15360,
                activeArea: PixelRect(x: 1, y: 1, width: 12, height: 8),
                gains: RGBGains(red: 1.9, green: 1, blue: 1.4))
            for transfer in [TransferFunction.linear, .sRGB] {
                let rgb = try raw.develop(Development(transfer: transfer, matrix: .canonCompact))
                for code in rgb.samples { hash = (hash ^ UInt64(code)) &* 0x100000001b3 }
            }
        }
        XCTAssertEqual(hash, 0xf6b08af2d84d0b5f)
    }

    func testSingleSiteAndSingleRowMatchJava() throws {
        let single = try RawImage(width: 1, height: 1, bitsPerSample: 16, samples: [1], pattern: .bggr)
        XCTAssertEqual(try single.develop().samples, [0, 0, 13])
        let row = try RawImage(width: 3, height: 1, bitsPerSample: 16, samples: [13, 31, 23], pattern: .grbg)
        XCTAssertEqual(try row.develop(.init(transfer: .linear)).samples, [31, 13, 0, 31, 18, 0, 31, 23, 0])
    }

    func testLinearRGBLevelsAndCancellation() throws {
        let raw = try RawImage(
            width: 1, height: 2, bitsPerSample: 16, samples: [400, 900, 9999, 0, 0, 0], pattern: .linearRGB,
            blackLevel: 500, whiteLevel: 1300)
        XCTAssertEqual(try raw.develop(.init(transfer: .linear)).samples, [0, 32768, 65535, 0, 0, 0])
        var calls = 0
        XCTAssertThrowsError(try raw.developRows { _, _ in
            calls += 1
            throw CancellationError()
        })
        XCTAssertEqual(calls, 1)
    }

    func testPreviewEqualsSubsampledFullRowsAcrossEdges() throws {
        let sites = (0..<(19 * 13)).map { UInt16($0 * 253) }
        let raw = try RawImage(width: 19, height: 13, bitsPerSample: 16, samples: sites, blackLevel: 1024)
        let full = try raw.develop()
        for limit in 1...19 {
            let step = 1 + 18 / limit
            var expected = [UInt16]()
            for y in stride(from: 0, to: 13, by: step) {
                for x in stride(from: 0, to: 19, by: step) {
                    let i = (y * 19 + x) * 3
                    expected.append(contentsOf: full.samples[i..<(i + 3)])
                }
            }
            XCTAssertEqual(try raw.develop(.init(maxDimension: limit)).samples, expected)
        }
    }

    func testInvalidSizesAndCalibrationThrow() throws {
        XCTAssertThrowsError(try RGB16Image(width: Int.max, height: 2, samples: []))
        XCTAssertThrowsError(try RawImage(width: 1, height: 1, bitsPerSample: 17, samples: [0]))
        XCTAssertThrowsError(try RawImage(width: 1, height: 1, bitsPerSample: 8, samples: [0], blackLevel: 255))
        let raw = try RawImage(width: 1, height: 1, bitsPerSample: 16, samples: [0])
        XCTAssertThrowsError(try raw.develop(.init(gains: .init(red: .nan, green: 1, blue: 1))))
        XCTAssertThrowsError(try raw.develop(.init(region: .init(x: Int.max, y: 0, width: 1, height: 1))))
        XCTAssertThrowsError(try raw.develop(.init(maxDimension: 0)))
    }
}
