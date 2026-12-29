import XCTest
@testable import Photographer
#if canImport(Metal)
import Metal
#endif

final class MetalProcessorTests: XCTestCase {
    #if canImport(Metal)
    private func processor() throws -> MetalProcessor {
        guard MTLCreateSystemDefaultDevice() != nil else {
            XCTAssertThrowsError(try MetalProcessor())
            throw XCTSkip("No Metal device")
        }
        // A compiler or pipeline error on an available device must fail the test.
        return try MetalProcessor()
    }

    private func compare(
        _ raw: RawImage, _ metal: MetalProcessor, _ transfer: TransferFunction, _ limit: Int?
    ) throws {
        func options(_ processor: MetalProcessor?) -> Development {
            Development(transfer: transfer, matrix: .canonCompact, maxDimension: limit, metal: processor)
        }
        let expected = try raw.develop(options(nil))
        let actual = try raw.develop(options(metal))
        XCTAssertEqual(actual.width, expected.width)
        XCTAssertEqual(actual.height, expected.height)
        let differences = zip(actual.samples, expected.samples).map { abs(Int($0) - Int($1)) }
        XCTAssertLessThanOrEqual(differences.max() ?? 0, 2)
    }

    func testBayerAndLinearRGBIncludingStripEdgesAndSampling() throws {
        let gpu = try processor()
        for pattern in BayerPattern.allCases {
            let count = 37 * 257 * (pattern == .linearRGB ? 3 : 1)
            let codes = (0..<count).map { UInt16(($0 * 3317 + 203) & 16383) }
            let raw = try RawImage(
                width: 37, height: 257, bitsPerSample: 14, samples: codes, pattern: pattern,
                blackLevel: 512, whiteLevel: 15360, activeArea: PixelRect(x: 1, y: 1, width: 36, height: 256),
                gains: RGBGains(red: 1.9, green: 1, blue: 1.4))
            try compare(raw, gpu, .linear, nil)
            try compare(raw, gpu, .sRGB, 79)
        }
        for height in [1, 129] {
            let single = try RawImage(
                width: 1, height: height, bitsPerSample: 16,
                samples: (0..<height).map { UInt16($0 * 157 + 1) }, pattern: .bggr)
            try compare(single, gpu, .sRGB, nil)
        }
    }

    func testConsumerCanStopInsideAMetalStrip() throws {
        let gpu = try processor()
        let raw = try RawImage(width: 8, height: 129, bitsPerSample: 12, samples: .init(repeating: 2048, count: 8*129))
        var seen = [Int]()
        XCTAssertThrowsError(try raw.developRows(.init(metal: gpu)) { y, _ in
            seen.append(y)
            if y == 1 { throw CancellationError() }
        }) { XCTAssertTrue($0 is CancellationError) }
        XCTAssertEqual(seen, [0, 1])
        XCTAssertThrowsError(try raw.develop(.init(maxDimension: 0, metal: gpu)))
    }

    func testFusionAcrossStripsAndTies() throws {
        let gpu = try processor()
        let w = 61, h = 271
        var cpu = FocusStack(register: false)
        var accelerated = FocusStack(register: false, metal: gpu)
        for i in [0, 1, 2, 2] {
            var samples = [UInt16]()
            for y in 0..<h {
                for x in 0..<w {
                    let active = (i == 1 && x < 30) || (i == 2 && x >= 30)
                    let amplitude = i == 1 ? 23000 : 13000
                    let value = 22000 + (active && (x+y).isMultiple(of: 2) ? amplitude : 0)
                    samples.append(contentsOf: [UInt16(value), UInt16(value), UInt16(value)])
                }
            }
            let frame = try RGB16Image(width: w, height: h, samples: samples)
            try cpu.add(frame)
            try accelerated.add(frame)
        }
        let expected = try cpu.result(), actual = try accelerated.result()
        XCTAssertEqual(actual.sharp, expected.sharp)
        XCTAssertEqual(actual.depth, expected.depth)
        XCTAssertEqual(actual.depth[135*w+53], 3)
        let error = zip(actual.confidence, expected.confidence).map { abs($0 - $1) }
        XCTAssertLessThan(error.max() ?? 0, 0.0001)
    }

    func testRegistrationDoesNotInventEdgesOutsideOverlap() throws {
        let gpu = try processor()
        var stack = FocusStack(smooth: true, metal: gpu)
        let w = 97, h = 159
        func frame(_ dx: Int, _ dy: Int) throws -> RGB16Image {
            var samples = [UInt16](repeating: 0, count: w*h*3)
            for y in 0..<h {
                for x in 0..<w {
                    let i = x-dx, j = y-dy
                    guard (0..<w).contains(i), (0..<h).contains(j) else { continue }
                    let value = UInt16(((i*i + 47*j + i*53*j) % 161) * 301)
                    for c in 0..<3 { samples[(y*w+x)*3+c] = value }
                }
            }
            return try RGB16Image(width: w, height: h, samples: samples)
        }
        let first = try frame(0, 0)
        try stack.add(first)
        let mapping = try stack.add(frame(3, -2))
        XCTAssertEqual(mapping.dx, 3, accuracy: 0.001)
        XCTAssertEqual(mapping.dy, -2, accuracy: 0.001)
        let result = try stack.result()
        XCTAssertEqual(result.sharp, first)
        XCTAssertEqual(result.adjustedFrames, 1)
        XCTAssertEqual(result.depth.last, 1)
    }
    #else
    func testUnavailableDeviceLeavesPortableAPIUsable() throws {
        XCTAssertThrowsError(try MetalProcessor())
        let raw = try RawImage(width: 1, height: 1, bitsPerSample: 16, samples: [1])
        let preview = try raw.develop(Development(metal: try? MetalProcessor()))
        XCTAssertEqual(preview, try raw.develop())
    }
    #endif
}
