import Foundation

/// Select a shorter one-direction focus and EV sweep from measured tests.
/// Geometry and timings refer to the calibration. The planner neither drives
/// a camera nor claims that the subject will hold still for the final shots.
public struct PortraitPlanner: Sendable {
    public enum Area: String, CaseIterable, Sendable {
        case nose, leftEye, rightEye, mouth, leftEar, rightEar, hair, chin, neck
    }

    public struct Reading: Sendable {
        public let detail: Double
        public let shadows, highlights: Bool

        public init(detail: Double, shadows: Bool, highlights: Bool) {
            self.detail = detail
            self.shadows = shadows
            self.highlights = highlights
        }
    }

    public struct Probe: Sendable {
        public let areas: [Area: Reading]
        public let eyeSpan, centerX, centerY, level: Double

        public init(areas: [Area: Reading], eyeSpan: Double, centerX: Double, centerY: Double, level: Double) {
            self.areas = areas
            self.eyeSpan = eyeSpan
            self.centerX = centerX
            self.centerY = centerY
            self.level = level
        }
    }

    public struct Timing: Sendable {
        public let focusMillis, exposureMillis, captureMillis: Int

        public init(focusMillis: Int, exposureMillis: Int, captureMillis: Int) {
            self.focusMillis = focusMillis
            self.exposureMillis = exposureMillis
            self.captureMillis = captureMillis
        }
    }

    public struct Shot: Equatable, Sendable {
        /// Zero-based index in the measured calibration, and lens position.
        public let index, position: Int
        public let evOffset: Double
        /// Repeat the original signed step this many times from the previous
        /// selected position, starting at calibration position zero.
        public let driveCommands: Int
    }

    public enum Status: Equatable, Sendable {
        case missingDetail([Area])
        case inconsistentScene
        case exceedsLimits
        case rejectedByTrial
        case proposed
        case validated
    }

    public struct Plan: Sendable {
        public let shots: [Shot]
        public let estimatedMillis: Int
        public let status: Status
    }

    public let positions, focusStep, settleMillis: Int
    public let offsets: [Double]

    public init(positions: Int, focusStep: Int, offsets: [Double], settleMillis: Int) throws {
        guard (2...8).contains(positions), (-3...3).contains(focusStep), focusStep != 0,
              (0...2000).contains(settleMillis), (2...4).contains(offsets.count), positions * offsets.count <= 24,
              offsets.contains(0), offsets.allSatisfy({ $0.isFinite && abs($0) <= 10 })
        else { throw PhotographyError.invalidSamples }
        for i in offsets.indices where offsets[..<i].contains(where: { abs($0 - offsets[i]) < 0.000001 }) {
            throw PhotographyError.invalidSamples
        }
        self.positions = positions
        self.focusStep = focusStep
        self.offsets = offsets
        self.settleMillis = settleMillis
    }

    /// Supply every EV in order at each focus position. Measured costs model
    /// the first-to-last shutter interval, including travel across skipped
    /// positions. Optional trial fusion can veto up to four candidate plans.
    public func plan(
        probes: [Probe], timings: [Timing], maxMillis: Int, maxFrames: Int,
        trial: (([Int]) throws -> Bool)? = nil
    ) throws -> Plan {
        let n = positions * offsets.count
        guard probes.count == n, timings.count == n, (100...60_000).contains(maxMillis),
              (2...24).contains(maxFrames)
        else { throw PhotographyError.invalidSamples }
        for time in timings {
            guard [time.focusMillis, time.exposureMillis, time.captureMillis].allSatisfy({ (0...86_400_000).contains($0) })
            else { throw PhotographyError.invalidSamples }
        }
        for probe in probes {
            guard probe.eyeSpan.isFinite, probe.eyeSpan > 0, probe.centerX.isFinite, probe.centerY.isFinite,
                  (0...255).contains(probe.level), probe.areas.values.allSatisfy({ $0.detail.isFinite && $0.detail >= 0 })
            else { throw PhotographyError.invalidSamples }
        }

        let all = (1 << (Area.allCases.count * 2)) - 1
        var cover = [Int](repeating: 0, count: n)
        for (index, area) in Area.allCases.enumerated() {
            let peak = probes.compactMap { $0.areas[area]?.detail }.max() ?? 0
            for i in probes.indices {
                guard let reading = probes[i].areas[area], reading.detail >= max(3, 0.85 * peak) else { continue }
                if reading.shadows { cover[i] |= 1 << (2 * index) }
                if reading.highlights { cover[i] |= 2 << (2 * index) }
            }
        }
        var remaining = [Int](repeating: 0, count: n + 1)
        for i in probes.indices.reversed() { remaining[i] = remaining[i + 1] | cover[i] }
        if remaining[0] != all {
            let missing = Area.allCases.enumerated().compactMap { i, area in
                (remaining[0] >> (2 * i)) & 3 == 3 ? nil : area
            }
            return Plan(shots: [], estimatedMillis: 0, status: .missingDetail(missing))
        }
        func median(_ get: (Probe) -> Double) -> Double {
            let values = probes.map(get).sorted()
            return 0.5 * (values[n / 2] + values[(n - 1) / 2])
        }
        let span = median(\.eyeSpan), x = median(\.centerX), y = median(\.centerY), level = median(\.level)
        for probe in probes {
            guard abs(probe.eyeSpan / span - 1) <= 0.12, hypot(probe.centerX - x, probe.centerY - y) < 0.35 * span,
                  abs(probe.level - level) < 50
            else { return Plan(shots: [], estimatedMillis: 0, status: .inconsistentScene) }
        }

        var travel = [Int](repeating: 0, count: positions)
        for p in 1..<positions {
            travel[p] = travel[p - 1] + timings[p * offsets.count].focusMillis + settleMillis
        }
        // Bounded exact subset search. The remaining-coverage mask and the
        // first incumbent prune branches without a dependency on the JVM.
        var rejected = Set<Int>()
        var best = 0, shortest = Int.max, count = maxFrames + 1
        func search(_ last: Int, _ mask: Int, _ passed: Int, _ positions: Int, _ evs: Int, _ elapsed: Int) {
            let size = mask.nonzeroBitCount
            guard elapsed <= maxMillis, passed | remaining[last + 1] == all, size <= count else { return }
            if passed == all, positions.nonzeroBitCount >= 2, evs.nonzeroBitCount >= 2, !rejected.contains(mask) {
                if size < count || elapsed < shortest {
                    best = mask
                    shortest = elapsed
                    count = size
                }
                return
            }
            guard size < maxFrames, size < count else { return }
            for i in (last + 1)..<n where cover[i] != 0 {
                let position = i / offsets.count, ev = i % offsets.count
                var time = elapsed
                if last >= 0 {
                    let before = last / offsets.count
                    time += timings[last].captureMillis + timings[i].exposureMillis
                    time += before == position ? settleMillis : travel[position] - travel[before]
                }
                search(i, mask | (1 << i), passed | cover[i], positions | (1 << position), evs | (1 << ev), time)
            }
        }
        for _ in 0..<4 {
            search(-1, 0, 0, 0, 0, 0)
            if best == 0 { break }
            let indices = probes.indices.filter { (best & (1 << $0)) != 0 }
            if let trial, try !trial(indices) {
                rejected.insert(best)
                best = 0
                shortest = Int.max
                count = maxFrames + 1
                continue
            }
            var previous = 0
            let shots = indices.map { i in
                let position = i / offsets.count
                defer { previous = position }
                return Shot(
                    index: i, position: position, evOffset: offsets[i % offsets.count], driveCommands: position - previous)
            }
            return Plan(shots: shots, estimatedMillis: shortest, status: trial == nil ? .proposed : .validated)
        }
        return Plan(shots: [], estimatedMillis: 0, status: rejected.isEmpty ? .exceedsLimits : .rejectedByTrial)
    }
}
