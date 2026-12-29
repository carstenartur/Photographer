import XCTest
@testable import Photographer

final class CR3Tests: XCTestCase {
    private func fixture(_ path: String) throws -> Data {
        var root = URL(fileURLWithPath: #filePath)
        for _ in 0..<4 { root.deleteLastPathComponent() }
        return try Data(contentsOf: root.appendingPathComponent(path), options: .mappedIfSafe)
    }

    private func tiny() throws -> Data {
        try fixture("canon-cr3-benchmark/src/test/resources/four-sites.cr3")
    }

    private let samples = "canon-cr3-imageio/src/test/resources/samples/"

    func testJavaFixtureAndSlicedInput() throws {
        let data = try tiny()
        let raw = try CR3Decoder.decode((Data([1, 2]) + data).dropFirst(2))
        XCTAssertEqual(raw.width, 2)
        XCTAssertEqual(raw.height, 2)
        XCTAssertEqual(raw.bitsPerSample, 14)
        XCTAssertEqual(raw.pattern, .rggb)
        XCTAssertEqual(raw.samples, [8192, 8193, 8191, 8194])
        XCTAssertEqual(try RawDecoder.develop(data), try raw.develop())
        var rows: [[UInt16]] = []
        try CR3Decoder.decodeRows(data) { _, y, row in
            XCTAssertEqual(y, rows.count)
            rows.append(row)
        }
        XCTAssertEqual(rows, [[8192, 8193], [8191, 8194]])
    }

    func testWorkersOrderAndFailure() throws {
        var data = try tiny()
        let offset = try XCTUnwrap(data.range(of: Data("mdat".utf8))).upperBound
        // Pair by descriptor ID rather than raw file order.
        data.swapAt(offset + 20, offset + 92)
        for limit in [1, 2, 3, 4, 9] {
            let raw = try CR3Decoder.decode(data, maxWorkers: limit)
            XCTAssertEqual(raw.samples, [8194, 8193, 8191, 8192])
            var seen = [Int]()
            try CR3Decoder.decodeRows(data, maxWorkers: limit) { _, y, row in
                seen.append(y)
                XCTAssertEqual(row, Array(raw.samples[2*y..<(2*y+2)]))
            }
            XCTAssertEqual(seen, [0, 1])
        }
        XCTAssertThrowsError(try CR3Decoder.decode(data, maxWorkers: 0))
        data[offset + 108 + 8] = 1
        XCTAssertThrowsError(try CR3Decoder.decodeRows(data, maxWorkers: 4) { _, _, _ in
            XCTFail("No rows from a failed batch may escape")
        })
    }

    func testParallelRowConsumerStopsAndReleasesWorkers() throws {
        let data = try tiny()
        var delivered = 0
        XCTAssertThrowsError(try CR3Decoder.decodeRows(data, maxWorkers: 3) { _, _, _ in
            delivered += 1
            throw CancellationError()
        }) { XCTAssertTrue($0 is CancellationError) }
        XCTAssertEqual(delivered, 1)
        XCTAssertEqual(try RawDecoder.develop(data, options: Development(maxWorkers: 4)), try RawDecoder.develop(data))
    }

    func testRejectsTruncationAndCorruptTables() throws {
        let original = try tiny()
        for length in 0..<original.count {
            XCTAssertThrowsError(try CR3Decoder.decode(original.prefix(length)))
        }
        let cmp = try XCTUnwrap(original.range(of: Data("CMP1".utf8))).upperBound
        let stco = try XCTUnwrap(original.range(of: Data("stco".utf8))).upperBound
        let start = try XCTUnwrap(original.range(of: Data("mdat".utf8))).upperBound
        for (index, badByte) in [(0, 0xff), (cmp + 8, 0xff), (cmp + 24, 10), (cmp + 28, 0xff),
                                 (stco + 11, 0), (start + 3, 0), (start + 44, 8),
                                 (start + 28, 0xff), (start + 108, 1)] {
            var broken = original
            broken[index] = UInt8(badByte)
            XCTAssertThrowsError(try CR3Decoder.decode(broken), "byte \(index)")
        }
    }

    func testG5XMetadataTrackSelectionAndEarlyStop() throws {
        let data = try fixture(samples + "sample.cr3")
        var count = 0
        XCTAssertThrowsError(try CR3Decoder.decodeRows(data) { info, y, row in
            XCTAssertEqual(y, 0)
            XCTAssertEqual(info.width, 5632)
            XCTAssertEqual(info.height, 3710)
            XCTAssertEqual(info.activeArea, PixelRect(x: 120, y: 28, width: 5496, height: 3668))
            XCTAssertEqual(info.gains, RGBGains(red: 2533.0/1024, green: 1, blue: 1827.0/1024))
            XCTAssertEqual(info.blackLevel, 2048)
            XCTAssertEqual(info.whiteLevel, 14335)
            XCTAssertEqual(Array(row.prefix(4)), [2060, 2052, 2052, 2044])
            count += 1
            throw CancellationError()
        }) { XCTAssertTrue($0 is CancellationError) }
        XCTAssertEqual(count, 1)
    }

    func testWaveletSeamAndSignedCoefficientReconstruction() throws {
        let file = "research/g5xm2-detail-iso1600-ss0p4s-ff1p6-iq3-20260511-201012-02.cr3"
        var count = 0
        XCTAssertThrowsError(try CR3Decoder.decodeRows(fixture(samples + file)) { _, _, row in
            XCTAssertEqual(Array(row.prefix(6)), [2034, 2041, 2066, 2043, 2029, 2021])
            XCTAssertEqual(Array(row[2813...2819]), [2028, 2071, 2023, 2031, 2042, 2023, 2066])
            count += 1
            throw CancellationError()
        }) { XCTAssertTrue($0 is CancellationError) }
        XCTAssertEqual(count, 1)
    }

    func testAdaptiveGridWithPartialFinalPair() throws {
        // One cell across, five rows. First QP = 150, then four zero residuals.
        try Data([0, 0, 1, 44, 0x96]).withUnsafeBytes { bytes in
            let map = try CR3Quantization(CR3Bytes(raw: bytes), 16, 18)
            var middle: [Int32] = [2, -2]
            try map.apply(4, 2, to: &middle)
            XCTAssertEqual(middle, [12, -12])
            XCTAssertThrowsError(try map.apply(4, 3, to: &middle))
            var fine: [Int32] = [2, -2]
            try map.apply(9, 4, to: &fine)
            XCTAssertEqual(fine, [48, -48])
            XCTAssertThrowsError(try map.apply(9, 5, to: &fine))
        }
    }

    func testAdaptiveColumnsAndShortTail() throws {
        // QPs 150, 151, 150 have quantizer steps 12, 14, 12. The last two deltas are Rice codes 110 and 101.
        try Data([0, 0, 1, 44, 0b11010100]).withUnsafeBytes { bytes in
            let map = try CR3Quantization(CR3Bytes(raw: bytes), 48, 4)
            for n in 1...12 {
                var fine = [Int32](repeating: -2, count: n)
                try map.apply(9, 0, to: &fine)
                XCTAssertEqual(fine, (0..<n).map { (4..<8).contains($0) ? -56 : -48 })
                var middle = [Int32](repeating: 2, count: (n + 1) / 2)
                try map.apply(4, 0, to: &middle)
                XCTAssertEqual(middle, middle.indices.map { (2..<4).contains($0) ? 14 : 12 })
            }
        }
    }

    func testTruncatedAndOverlongRiceCodes() throws {
        for bytes in [Data(), Data(repeating: 0, count: 8), Data([0, 0, 0, 0, 0, 0x40])] {
            try bytes.withUnsafeBytes { bytes in
                var bits = CR3Bits(CR3Bytes(raw: bytes))
                XCTAssertThrowsError(try bits.rice(0))
            }
        }
    }

    #if !DEBUG
    // Full-frame fingerprints validated against the references in swift/Reference/CR3.md.
    private func check(_ input: Data, _ expected: UInt64, _ name: String) throws {
        var hash: UInt64 = 0xcbf29ce484222325
        try CR3Decoder.decodeRows(input) { _, _, row in
            for sample in row { hash = (hash ^ UInt64(sample)) &* 0x100000001b3 }
        }
        XCTAssertEqual(hash, expected, name)
        let full = try CR3Decoder.decode(input, maxWorkers: 4)
        let digest = full.samples.reduce(UInt64(0xcbf29ce484222325)) { ($0 ^ UInt64($1)) &* 0x100000001b3 }
        XCTAssertEqual(digest, expected, "Parallel " + name)
    }

    func testParallelTailAndSerialRaster() throws {
        let data = try fixture(samples + "sample.cr3")
        let raw = try CR3Decoder.decode(data, maxWorkers: 1)
        var delivered = 0
        try CR3Decoder.decodeRows(data, maxWorkers: 3) { info, y, row in
            XCTAssertEqual(y, delivered)
            let start = y * info.width
            XCTAssertTrue(row.elementsEqual(raw.samples[start..<(start + info.width)]))
            delivered += 1
        }
        XCTAssertEqual(delivered, raw.height)
    }

    func testFullSensors() throws {
        let references: [(String, UInt64)] = [
            ("sample", 0xcf6ddb011218e0cb),
            ("sample-iso-high", 0x2af744c57acd8eb5),
            ("sample-tele", 0x183514537798a9d9),
            ("sample-wb-tungsten", 0x465b832b70cc60d9),
            ("sample-wide", 0x7126fecf21110bfa),
            ("eosr-iso-high", 0xa4032bf839a6e4ad),
            ("eosr-iso-low", 0x0d3ab743565a74f0),
            ("eosr-iso-mid", 0x5f798ec7cae68a1e),
            ("research/g5xm2-asis-iso200-ss130-ff2p5-01", 0xe4331f2f4a64c176),
            ("research/g5xm2-dark-iso125-ss160-ff7p1-20260504-192532-02", 0x292e9fef906ff33d),
            ("research/g5xm2-flat-iso1600-ss0p4s-ff1p6-20260504-193022-02", 0xb334dcbfbe489cd0),
            ("research/g5xm2-detail-iso1600-ss0p4s-ff1p6-iq3-20260511-201012-02", 0x10eaaac0dfa62e5e),
            ("research/g5xm2-detail-iso1600-ss0p4s-ff1p6-iq3-20260511-201012-03", 0xc30b1d0ad26df870),
        ]
        for (name, expected) in references {
            try check(fixture(samples + name + ".cr3"), expected, name)
        }
        if let directory = ProcessInfo.processInfo.environment["PHOTOGRAPHER_ADAPTIVE_CR3"] {
            let folder = URL(fileURLWithPath: directory)
            for (id, hash) in [("6587", UInt64(0xded418e82cfb059f)), ("4696", UInt64(0x75038bcfcaec1139))] {
                try check(Data(contentsOf: folder.appendingPathComponent(id + ".cr3"), options: .mappedIfSafe), hash, id)
            }
        }
    }
    #endif
}
