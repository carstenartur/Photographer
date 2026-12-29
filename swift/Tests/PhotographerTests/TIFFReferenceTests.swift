#if !DEBUG
import Foundation
import XCTest
@testable import Photographer

final class TIFFReferenceTests: XCTestCase {
    // Same 64-bit rolling fingerprint convention as CR3Tests. The references
    // are computed from Java Cr2Decoder.mosaic() and DngLayout.read().
    func testFullSensors() throws {
        guard let directory = ProcessInfo.processInfo.environment["PHOTOGRAPHER_TIFF_SAMPLES"] else {
            throw XCTSkip("Set PHOTOGRAPHER_TIFF_SAMPLES to the folder containing the five raw.pixls.us originals")
        }
        let folder = URL(fileURLWithPath: directory)
        let cases: [(String, Int, Int, BayerPattern, UInt64)] = [
            ("131.cr2", 5360, 3516, .gbrg, 0x68aa9eb56260f3a7),
            ("771.cr2", 5920, 3950, .rggb, 0x946e6b5e58a2f2b9),
            ("799.cr2", 5568, 3708, .rggb, 0x316b76261c4258e2),
            ("1294.cr2", 6288, 4056, .rggb, 0x3920407151b16fc1),
            ("3496.dng", 4032, 3024, .bggr, 0xa6f7351413eed3c0),
        ]
        for (name, width, height, phase, hash) in cases {
            let input = try Data(contentsOf: folder.appendingPathComponent(name), options: .mappedIfSafe)
            let raw = try RawDecoder.decode(input)
            XCTAssertEqual(raw.width, width, name)
            XCTAssertEqual(raw.height, height, name)
            XCTAssertEqual(raw.pattern, phase, name)
            let actual = raw.samples.reduce(UInt64(0xcbf29ce484222325)) { ($0 ^ UInt64($1)) &* 0x100000001b3 }
            XCTAssertEqual(actual, hash, name)
        }
    }
}
#endif
