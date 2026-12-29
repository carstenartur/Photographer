import XCTest
@testable import Photographer

final class HDRTests: XCTestCase {
    func testClippingRejectionAndShadowRecovery() throws {
        let base = try RGB16Image(width: 2, height: 1, samples: [0, 0, 0, 40001, 30005, 20007])
        let bright = try RGB16Image(width: 2, height: 1, samples: [20000, 20000, 20000, 65535, 65535, 65535])
        let normal = try HDRFusion.merge([base, base], evOffsets: [0, 0])
        let hdr = try HDRFusion.merge([base, bright], evOffsets: [0, 1])
        XCTAssertGreaterThan(hdr.samples[0], 0)
        XCTAssertEqual(hdr.samples[0], hdr.samples[2])
        XCTAssertEqual(hdr.samples[3...], normal.samples[3...])
        var streamed = HDRFusion()
        try streamed.add(base, evOffset: 0)
        XCTAssertThrowsError(try streamed.result())
        XCTAssertThrowsError(try streamed.add(bright, evOffset: .nan))
        try streamed.add(bright, evOffset: 1)
        XCTAssertEqual(try streamed.result(), hdr)
        XCTAssertThrowsError(try HDRFusion.merge([base, bright], evOffsets: [0]))
    }
}
