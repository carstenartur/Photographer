import XCTest
@testable import Photographer

final class AstroTests: XCTestCase {
    private func pixels(_ values: [UInt16]) throws -> [AstroStack.Frame] {
        try values.map {
            AstroStack.Frame(try RGB16Image(width: 1, height: 1, samples: [$0, $0, $0]))
        }
    }

    func testJavaAstroStackingServiceReference() throws {
        let frames = try pixels([40001, 40002, 40003, 40004, 65535])
        XCTAssertEqual(try AstroStack.stack(frames).samples, [45109, 45109, 45109])
        XCTAssertEqual(try AstroStack.stack(frames, mode: .median).samples[0], 40003)
        let sigma = AstroStack.Mode.sigmaClippedMean(threshold: 1.5, maxIterations: 3, minimumSamples: 3)
        XCTAssertEqual(try AstroStack.stack(frames, mode: sigma).samples[0], 40002)
        XCTAssertEqual(try AstroStack.stack(pixels([10, 20, 201, 250]), mode: .median).samples[0], 110)
        let multi = AstroStack.Mode.sigmaClippedMean(threshold: 1, maxIterations: 4, minimumSamples: 3)
        XCTAssertEqual(try AstroStack.stack(pixels([10, 10, 10, 30, 255]), mode: multi).samples[0], 10)
        XCTAssertEqual(try AstroStack.stack(pixels([0, 255]), mode: multi).samples[0], 127)
    }

    func testWholeTripletRejectionAndMinimumSurvivors() throws {
        var frames = try pixels([10, 10, 10, 10])
        frames.append(.init(try RGB16Image(width: 1, height: 1, samples: [65535, 40, 100])))
        let mode = AstroStack.Mode.sigmaClippedMean(threshold: 1.5)
        XCTAssertEqual(try AstroStack.stack(frames, mode: mode).samples, [10, 10, 10])
        let strict = AstroStack.Mode.sigmaClippedMean(threshold: 1.5, minimumSamples: 5)
        XCTAssertEqual(try AstroStack.stack(frames, mode: strict).samples, [13115, 16, 28])
        XCTAssertThrowsError(try AstroStack.stack(frames, mode: .sigmaClippedMean(threshold: .nan)))
        XCTAssertThrowsError(try AstroStack.stack([]))
    }

    func testHalfPixelTieAndMissingEdges() throws {
        let rgb = try RGB16Image(width: 2, height: 1, samples: [40001, 40002, 40003, 100, 101, 102])
        let shifted = try AstroStack.stack([.init(rgb, dx: 0.5)])
        XCTAssertEqual(shifted.samples, [0, 0, 0, 40001, 40002, 40003])
        XCTAssertEqual(try AstroStack.stack([.init(rgb, dx: -0.5)]), rgb)
        XCTAssertThrowsError(try AstroStack.stack([.init(rgb, dx: .infinity)]))
    }

    private func sky(dx: Int, dy: Int) throws -> RGB16Image {
        var samples = [UInt16](repeating: 0, count: 100 * 90 * 3)
        for (x, y) in [(25, 16), (74, 26), (31, 56), (70, 72)] {
            for j in -1...1 {
                for i in -1...1 {
                    let p = ((y + j + dy) * 100 + x + dx + i) * 3
                    for c in 0..<3 { samples[p + c] = UInt16(65535 - (i * i + j * j) * 11000) }
                }
            }
        }
        return try RGB16Image(width: 100, height: 90, samples: samples)
    }

    func testDetectMeasureRegisterAndCombine() throws {
        let first = try sky(dx: 0, dy: 0), second = try sky(dx: -5, dy: -3)
        let stars = try AstroStack.stars(in: first)
        XCTAssertEqual(stars.count, 4)
        XCTAssertEqual(try XCTUnwrap(stars.first).x, 25, accuracy: 1e-8)
        XCTAssertGreaterThan(AstroStack.focusScore(stars), 0)
        let registration = try AstroStack.register(reference: stars, frame: AstroStack.stars(in: second))
        XCTAssertTrue(registration.accepted)
        XCTAssertEqual(registration.matchedStars, 4)
        XCTAssertEqual(registration.dx, 5, accuracy: 1e-8)
        XCTAssertEqual(registration.dy, 3, accuracy: 1e-8)
        let result = try AstroStack.stack([.init(first), .init(second, dx: registration.dx, dy: registration.dy)])
        XCTAssertEqual(result, first)
        XCTAssertFalse(try AstroStack.register(reference: stars, frame: []).accepted)
        XCTAssertFalse(try AstroStack.register(reference: stars, frame: Array(stars.prefix(2))).accepted)
    }

    func testFlatImageAndInvalidBlur() throws {
        let image = try RGB16Image(width: 4, height: 4, samples: .init(repeating: 12345, count: 48))
        XCTAssertEqual(try AstroStack.stars(in: image, blurRadius: 9, brightnessThreshold: 0), [])
        XCTAssertEqual(AstroStack.focusScore([]), 0)
        XCTAssertThrowsError(try AstroStack.stars(in: image, blurRadius: -1))
    }
}
