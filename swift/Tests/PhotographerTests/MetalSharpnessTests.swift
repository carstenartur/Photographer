#if canImport(Metal)
import Metal
import XCTest
@testable import Photographer

final class MetalSharpnessTests: XCTestCase {
    private func processor() throws -> MetalSharpness {
        guard MTLCreateSystemDefaultDevice() != nil else {
            XCTAssertNil(MetalSharpness())
            throw XCTSkip("No Metal device")
        }
        return try XCTUnwrap(MetalSharpness(), "Metal pipeline initialization failed")
    }

    func testMatchesCPUOnBoundariesAndIncompleteGroups() throws {
        let gpu = try processor()
        for (width, height) in [(1, 1), (3, 3), (18, 18), (259, 3), (97, 59), (641, 359)] {
            var samples = [UInt16]()
            for i in 0..<(width * height) {
                samples.append(UInt16((i * 331) % 30379))
                samples.append(UInt16(28900 + (i * 197) % 10291))
                samples.append(UInt16(64400 - (i * 293) % 22501))
            }
            let image = try RGB16Image(width: width, height: height, samples: samples)
            XCTAssertEqual(try gpu.sharpness(image), FocusAnalysis.sharpness(image), accuracy: 2e-6)
        }
    }

    func testUniformImpulseClippingAndSizeLimit() throws {
        let gpu = try processor()
        for value in [UInt16(0), 2570, .max] {
            var samples = [UInt16](repeating: 0, count: 27)
            for c in 12...14 { samples[c] = value }
            let image = try RGB16Image(width: 3, height: 3, samples: samples)
            XCTAssertEqual(try gpu.sharpness(image), FocusAnalysis.sharpness(image), accuracy: 2e-6)
        }
        let oversized = try RGB16Image(width: 4097, height: 3, samples: .init(repeating: 0, count: 4097 * 9))
        XCTAssertThrowsError(try gpu.sharpness(oversized))
    }
}
#endif
