import XCTest
@testable import Photographer

final class PortraitTests: XCTestCase {
    typealias Probe = PortraitPlanner.Probe
    typealias Reading = PortraitPlanner.Reading

    private let both = Reading(detail: 10, shadows: true, highlights: true)
    private let soft = Reading(detail: 1, shadows: true, highlights: true)
    private let short = Reading(detail: 10, shadows: false, highlights: true)
    private let long = Reading(detail: 10, shadows: true, highlights: false)

    private func probe(_ nose: Reading, _ neck: Reading, centerX: Double = 400) -> Probe {
        let areas = Dictionary(uniqueKeysWithValues: PortraitPlanner.Area.allCases.map { area in
            (area, area == .nose ? nose : area == .neck ? neck : both)
        })
        return Probe(areas: areas, eyeSpan: 120, centerX: centerX, centerY: 200, level: 125)
    }

    private var times: [PortraitPlanner.Timing] {
        (0..<6).map { .init(focusMillis: $0 % 2 == 0 ? 50 : 0, exposureMillis: 10, captureMillis: 100) }
    }

    func testJavaPlannerAccountsForSkippedPositionsAndBothExposures() throws {
        let planner = try PortraitPlanner(positions: 3, focusStep: 1, offsets: [0, 1], settleMillis: 10)
        let probes = [
            probe(short, soft), probe(long, soft), probe(soft, soft),
            probe(soft, soft), probe(soft, short), probe(soft, long),
        ]
        let plan = try planner.plan(probes: probes, timings: times, maxMillis: 470, maxFrames: 4)
        XCTAssertEqual(plan.status, .proposed)
        XCTAssertEqual(plan.shots.map(\.index), [0, 1, 4, 5])
        XCTAssertEqual(plan.shots.map(\.driveCommands), [0, 0, 2, 0])
        XCTAssertEqual(plan.estimatedMillis, 470)
        for (limit, frames) in [(469, 4), (2000, 3)] {
            let blocked = try planner.plan(probes: probes, timings: times, maxMillis: limit, maxFrames: frames)
            XCTAssertEqual(blocked.status, .exceedsLimits)
            XCTAssertTrue(blocked.shots.isEmpty)
        }
    }

    func testTrialCanRejectSubsetsAndCalibrationCanBlockPlanning() throws {
        let planner = try PortraitPlanner(positions: 3, focusStep: -2, offsets: [0, -1], settleMillis: 10)
        var probes = Array(repeating: probe(both, both), count: 6)
        var trials = Set<[Int]>()
        let plan = try planner.plan(probes: probes, timings: times, maxMillis: 500, maxFrames: 3) { indices in
            trials.insert(indices)
            return trials.count == 2
        }
        XCTAssertEqual(plan.status, .validated)
        XCTAssertEqual(plan.shots.count, 2)
        XCTAssertNotEqual(plan.shots.first?.evOffset, plan.shots.last?.evOffset)
        XCTAssertNotEqual(plan.shots.first?.position, plan.shots.last?.position)
        probes[3] = probe(both, both, centerX: 450)
        let changed = try planner.plan(probes: probes, timings: times, maxMillis: 500, maxFrames: 3)
        XCTAssertEqual(changed.status, .inconsistentScene)
        probes[3] = probe(Reading(detail: 20, shadows: false, highlights: true), both)
        let missing = try planner.plan(probes: probes, timings: times, maxMillis: 500, maxFrames: 3)
        XCTAssertEqual(missing.status, .missingDetail([.nose]))
        XCTAssertThrowsError(try planner.plan(probes: probes, timings: [], maxMillis: 500, maxFrames: 3))
        XCTAssertThrowsError(try PortraitPlanner(positions: 3, focusStep: 1, offsets: [0, 1e-7], settleMillis: 10))
    }

    func testPortraitExposureJavaReference() throws {
        var samples = [UInt16]()
        for i in 0..<40_000 {
            let value: UInt16 = i % 4 < 2 ? 80 * 257 : 160 * 257
            samples.append(contentsOf: [value, value, value])
        }
        let image = try RGB16Image(width: 200, height: 200, samples: samples)
        let landmarks = PortraitPlanner.Landmarks(
            leftEye: [80, 75], rightEye: [120, 75], nose: [100, 95], mouthLeft: [90, 105], mouthRight: [110, 105])
        let probe = try PortraitPlanner.measure(image, evOffset: -1, landmarks: landmarks)
        // Recreate with swift/Reference/check-focus.sh
        XCTAssertEqual(probe.areas.count, 9)
        XCTAssertEqual(probe.areas[.leftEye]?.detail, 94)
        XCTAssertEqual(probe.areas[.leftEye]?.shadows, true)
        XCTAssertEqual(probe.areas[.leftEye]?.highlights, true)
        XCTAssertEqual(probe.level, 215)
        let normalized = try HDRFusion.merge([image, image], evOffsets: [-1, -1])
        let checksum = normalized.samples.reduce(Int32(1)) { ($0 &* 31) &+ Int32($1) }
        XCTAssertEqual(checksum, 161_526_273)
    }
}
