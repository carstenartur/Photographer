import XCTest
@testable import Photographer

final class FocusTests: XCTestCase {
    // Match swift/Reference/FocusReference.java. Recalculate the expected
    // values with swift/Reference/check-focus.sh from the repository root.
    private func frame(_ index: Int, dx: Int = 0, dy: Int = 0) throws -> RGB16Image {
        var samples = [UInt16](repeating: 0, count: 97 * 59 * 3)
        for j in 0..<59 {
            for i in 0..<97 {
                let x = i - dx
                let y = j - dy
                guard (0..<97).contains(x), (0..<59).contains(y) else { continue }
                let factor: Int = x * 3 / 97 == index ? 301 : 37
                let seed: Int = x * x + 47 * y + x * 53 * y
                let detail: Int = (seed % 161) * factor
                let p = (j * 97 + i) * 3
                samples[p] = UInt16(1001 + detail)
                samples[p + 1] = UInt16(7422 + detail)
                samples[p + 2] = UInt16(58001 - detail)
            }
        }
        return try RGB16Image(width: 97, height: 59, samples: samples)
    }

    private func checksum(_ image: RGB16Image) -> Int32 {
        image.samples.reduce(Int32(1)) { ($0 &* 31) &+ Int32($1) }
    }

    private func checksum(_ values: [Float]) -> Int32 {
        values.reduce(Int32(1)) { ($0 &* 31) &+ Int32(($1 * 1000).rounded()) }
    }

    func testJavaReference() throws {
        for smooth in [false, true] {
            var stack = FocusStack(register: false, smooth: smooth)
            for i in 0..<3 { try stack.add(frame(i)) }
            let result = try stack.result()
            XCTAssertEqual(result.frameCount, 3)
            XCTAssertEqual(checksum(result.sharp), -2_135_601_700)
            XCTAssertEqual(checksum(result.depth), smooth ? 1_514_137_009 : 276_232_167)
            XCTAssertEqual(checksum(result.confidence), 490_332_026)
            XCTAssertEqual(try checksum(result.refocused(plane: 2)), smooth ? 1_917_899_562 : 1_903_773_284)
        }
    }

    func testRegistrationAndMissingBorderMatchJava() throws {
        var stack = FocusStack()
        let first = try frame(0)
        try stack.add(first)
        try stack.add(frame(0, dx: 3, dy: -2))
        let result = try stack.result()
        XCTAssertEqual(result.adjustedFrames, 1)
        XCTAssertEqual(checksum(result.sharp), -385_027_004)
        XCTAssertEqual(checksum(result.depth), 759_757_383)
        XCTAssertEqual(checksum(result.confidence), -467_698_634)
        XCTAssertEqual(result.sharp, first)
    }

    func testBreathingAndTranslationMatchJavaAcrossPyramidLevels() throws {
        var stack = FocusStack()
        for zoom in [false, true] {
            var samples = [UInt16]()
            for j in 0..<145 {
                for i in 0..<191 {
                    let x = (zoom ? ((i - 98) * 25 + 95 * 26 + 13) / 26 : i) / 5
                    let y = (zoom ? ((j - 70) * 25 + 72 * 26 + 13) / 26 : j) / 5
                    let seed = 17 * x + 37 * y + x * 53 * y
                    let value = UInt16((seed % 211) * 257)
                    samples.append(contentsOf: [value, value, value])
                }
            }
            let image = try RGB16Image(width: 191, height: 145, samples: samples)
            let mapping = try stack.add(image)
            XCTAssertEqual(mapping.scale, zoom ? 1.04 : 1, accuracy: 0.01)
        }
        let result = try stack.result()
        XCTAssertEqual(result.adjustedFrames, 1)
        XCTAssertEqual(checksum(result.sharp), -791_793_180)
        XCTAssertEqual(checksum(result.depth), -513_736_689)
        XCTAssertEqual(checksum(result.confidence), 121_897_224)
    }

    func testTileScoreAndInteriorLaplacian() throws {
        // Nine grayscale pixels. Only the center is 10 on the 0...255 scale.
        var samples = [UInt16](repeating: 0, count: 27)
        for c in 12...14 { samples[c] = 2570 }
        let image = try RGB16Image(width: 3, height: 3, samples: samples)
        XCTAssertEqual(FocusAnalysis.sharpness(image), 1600 / 16256.25, accuracy: 1e-12)
        let map = try FocusAnalysis.tiles(image, blockSize: Int.max)
        XCTAssertEqual(map.scores, [250 / 16256.25])
        XCTAssertEqual(map.overall, map.scores[0])
        XCTAssertThrowsError(try FocusAnalysis.tiles(image, blockSize: 0))
        let grid = try FocusAnalysis.tiles(frame(0), blockSize: 32)
        XCTAssertEqual(grid.columns, 4)
        XCTAssertEqual(grid.rows, 2)
        XCTAssertEqual(grid.scores[3], 0)
        XCTAssertEqual(grid.scores[7], 0)
        XCTAssertEqual(grid.overall, grid.scores.reduce(0, +) / 6)
        XCTAssertGreaterThan(grid.scores[0], grid.scores[2])
    }

    func testTiesAndFrameValidation() throws {
        let tiny = try RGB16Image(width: 1, height: 1, samples: [8193, 3002, 65003])
        var stack = FocusStack(smooth: true)
        XCTAssertThrowsError(try stack.result())
        try stack.add(tiny)
        XCTAssertThrowsError(try stack.result())
        XCTAssertThrowsError(try stack.add(frame(0)))
        for _ in 1..<48 { try stack.add(tiny) }
        XCTAssertThrowsError(try stack.add(tiny))
        let result = try stack.result()
        XCTAssertEqual(result.adjustedFrames, 0)
        XCTAssertEqual(result.confidence, [0])
        XCTAssertEqual(result.depth, [1])
        XCTAssertEqual(try result.refocused(plane: 48), tiny)
        XCTAssertThrowsError(try result.refocused(plane: 0))
        XCTAssertThrowsError(try result.refocused(plane: 49))
    }
}
