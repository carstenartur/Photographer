import XCTest
@testable import Photographer

final class ExportTests: XCTestCase {
    func testStreamedTIFFIsLosslessAndCannotReplaceAnOriginal() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: false)
        defer { try? FileManager.default.removeItem(at: directory) }
        let file = directory.appendingPathComponent("output.tif")
        let raw = try RawImage(width: 2, height: 2, bitsPerSample: 16, samples: [15, 500, 301, 65535])
        let data = try DNGEncoder.encode(raw, cameraModel: "Test", colorMatrix1: [1,0,0,0,1,0,0,0,1])
        try RGB16TIFF.develop(data, to: file, options: .init(transfer: .linear))
        let actual = try Data(contentsOf: file)
        XCTAssertEqual(actual.count, 140 + 24)
        XCTAssertEqual(Array(actual.suffix(24).prefix(6)), [15, 0, 145, 1, 255, 255])
        XCTAssertThrowsError(try RGB16TIFF.write(raw.develop(), to: file))
        XCTAssertEqual(try Data(contentsOf: file), actual)
        XCTAssertThrowsError(try RGB16TIFF.develop(data.dropLast(), to: directory.appendingPathComponent("bad.tif")))
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: directory.path), ["output.tif"])
    }
}
