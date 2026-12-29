import CPhotographerSIMD
import XCTest

final class CR3SIMDTests: XCTestCase {
    // Both sides of the vector boundaries, short tails and a full G5 X II tile.
    private let widths = Array(1...35) + [63, 64, 65, 257, 1408]

    private func coefficients(_ count: Int, limit: Int, phase: Int) -> [Int32] {
        let edge = Int32(limit << 20)
        let cycle: [Int32] = [-edge, -7, 4, edge, 0, -3, 11, -1, 2, edge - 1, 1, 5, 6]
        return (0..<count).map { cycle[($0 + phase) % cycle.count] }
    }

    func testHorizontalLiftingIncludingBothTileEdges() {
        // A single tile, first of two tiles, and last of two tiles.
        for (origin, right) in [(0, false), (0, true), (1, false)] {
            for n in widths where n >= 2 {
                let lowCount = right ? n / 2 + 1 : (n + 1) / 2
                let highCount = n / 2 + origin + (right ? 1 : 0)
                // Some Y bands physically store an extra column. It must not
                // replace the repeated boundary when lowCount is exhausted.
                let low = coefficients(lowCount, limit: 391, phase: n) + [Int32(42)]
                let high = coefficients(highCount, limit: 102, phase: n + 4)
                let context = "width \(n), left ghost \(origin), right ghost \(right)"

                // Independent two-pass reference in wide signed arithmetic.
                var even = [Int64]()
                for i in 0..<lowCount {
                    let a = Int64(high[max(0, origin + i - 1)])
                    let b = Int64(high[min(highCount - 1, origin + i)])
                    even.append(Int64(low[i]) - ((a + b + 2) >> 2))
                }
                var expected = [Int32]()
                for x in 0..<n {
                    let i = x / 2
                    if x % 2 == 0 {
                        expected.append(Int32(even[i]))
                    } else {
                        let neighbor = even[min(i + 1, lowCount - 1)]
                        let odd = Int64(high[origin + i]) + ((even[i] + neighbor) >> 1)
                        expected.append(Int32(odd))
                    }
                }

                // Offset destinations by one element and preserve a canary at each end.
                var output = [Int32](repeating: .min, count: n + 2)
                output.withUnsafeMutableBufferPointer { dst in
                    photo_horizontal(low, lowCount, high, highCount, origin, dst.baseAddress! + 1, n)
                }
                XCTAssertEqual(output, [Int32.min] + expected + [Int32.min], context)
            }
        }
    }

    func testVerticalLiftingUpdatesBothRowsAndRepeatsLastDetail() {
        for n in widths {
            let even = coefficients(n, limit: 748, phase: n)
            let low = coefficients(n, limit: 544, phase: n + 5)
            let detail = coefficients(n, limit: 408, phase: n + 7)
            for below in [coefficients(n, limit: 408, phase: n + 1), detail] {
                var expectedEven = [Int32]()
                var expectedOdd = [Int32]()
                for x in 0..<n {
                    let d = Int64(detail[x])
                    let updated = Int64(low[x]) - ((d + Int64(below[x]) + 2) >> 2)
                    expectedEven.append(Int32(updated))
                    expectedOdd.append(Int32(d + ((Int64(even[x]) + updated) >> 1)))
                }
                var next = [Int32.min] + low + [Int32.min]
                var output = [Int32](repeating: .min, count: n + 2)
                next.withUnsafeMutableBufferPointer { mutable in
                    output.withUnsafeMutableBufferPointer { dst in
                        photo_vertical(even, mutable.baseAddress! + 1, detail, below, dst.baseAddress! + 1, n)
                    }
                }
                XCTAssertEqual(next, [Int32.min] + expectedEven + [Int32.min], "width \(n)")
                XCTAssertEqual(output, [Int32.min] + expectedOdd + [Int32.min], "width \(n)")
            }
        }
    }

    func testInterleaveClampsBeforeNarrowingAndPreservesBayerPhase() {
        let values: [Int32] = [.min, -65_537, -1, 0, 1, 8192, 16382, 16383, 16384, 32768, 65536, .max]
        for n in widths {
            let left = (0..<n).map { values[$0 % values.count] }
            let right = (0..<n).map { values[values.count - 1 - $0 % values.count] }
            var expected = [UInt16.max]
            for x in 0..<n {
                expected.append(UInt16(min(16383, max(0, left[x]))))
                expected.append(UInt16(min(16383, max(0, right[x]))))
            }
            expected.append(UInt16.max)
            var output = [UInt16](repeating: .max, count: 2 * n + 2)
            output.withUnsafeMutableBufferPointer { dst in
                photo_interleave(left, right, dst.baseAddress! + 1, n)
            }
            XCTAssertEqual(output, expected, "pairs \(n)")
            // The parallel path narrows each plane before the join.
            var a = [UInt16](repeating: .max, count: n)
            var b = [UInt16](repeating: .max, count: n)
            photo_pack(left, &a, n)
            photo_pack(right, &b, n)
            var joined = [UInt16](repeating: .max, count: 2 * n + 2)
            joined.withUnsafeMutableBufferPointer { dst in
                photo_weave(a, b, dst.baseAddress! + 1, n)
            }
            XCTAssertEqual(joined, expected, "prefetched pairs \(n)")
        }
    }
}
