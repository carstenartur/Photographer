import Foundation

/// Statistics for an RGB raster, not an estimate of the sensor's remaining headroom.
/// The clipping fraction counts pixels with at least one channel at the upper limit.
public struct FrameStatistics: Sendable, Equatable {
    public let brightness: Double
    public let clippedFraction: Double
    public let darkFraction: Double
    public let sharpness: Double

    public init(_ image: RGB16Image) {
        let n = image.width * image.height
        var total = 0.0, clipped = 0, dark = 0
        for p in stride(from: 0, to: image.samples.count, by: 3) {
            let r = Int(image.samples[p]), g = Int(image.samples[p + 1]), b = Int(image.samples[p + 2])
            let luma = Double(54 * r + 183 * g + 19 * b) / (256 * 65535)
            total += luma
            if max(r, g, b) == 65535 { clipped += 1 }
            if luma <= 0.01 { dark += 1 }
        }
        brightness = total / Double(n)
        clippedFraction = Double(clipped) / Double(n)
        darkFraction = Double(dark) / Double(n)
        sharpness = FocusAnalysis.sharpness(image)
    }
}

/// FocusStackCoverage prefix test plus exposure checks for registered, static scenes.
/// All indices are zero-based. The advisor never issues camera commands. Start a new
/// instance after moving the camera or changing scene, framing or development options.
public struct CaptureAdvisor: Sendable {
    public enum Advice: Equatable, Sendable {
        case shorterExposure
        case longerExposure
        case changeFocus
        case complete
        case budgetExhausted
    }

    public struct Report: Equatable, Sendable {
        public let frameCount: Int
        public let requiredTiles: Int
        public let unresolvedTiles: [Int]
        public let advice: Advice
    }

    private let threshold: Double, tolerance: Double
    private let blockSize: Int, limit: Int
    private let targets: Set<Int>?
    private var width = 0, height = 0, count = 0
    private var outstanding = Set<Int>()
    private var requiredCount = 0
    private var highlights = false, shadows = false

    public init(
        threshold: Double, blockSize: Int = 64, tiles: Set<Int>? = nil,
        clippingTolerance: Double = 0.01, maxFrames: Int = 12
    ) throws {
        guard threshold > 0 && threshold <= 1, (0...1).contains(clippingTolerance),
            blockSize >= 3, (1...48).contains(maxFrames), tiles?.isEmpty != true
        else { throw PhotographyError.invalidSamples }
        self.threshold = threshold
        self.tolerance = clippingTolerance
        self.blockSize = blockSize
        self.limit = maxFrames
        self.targets = tiles
    }

    public mutating func observe(_ image: RGB16Image) throws -> Report {
        guard count < limit else { throw PhotographyError.unsupported("Frame budget exhausted") }
        guard count == 0 || (image.width == width && image.height == height) else {
            throw PhotographyError.invalidDimensions
        }
        let map = try FocusAnalysis.tiles(image, blockSize: blockSize)
        if count == 0 {
            // The score needs a 3×3 neighbourhood. Never ask the photographer to
            // fill a last row/column too small to contain one.
            let usable = Set(map.scores.indices.filter { tile in
                image.width - (tile % map.columns) * blockSize >= 3
                    && image.height - (tile / map.columns) * blockSize >= 3
            })
            let required = targets ?? usable
            guard !required.isEmpty, required.isSubset(of: usable) else { throw PhotographyError.invalidDimensions }
            width = image.width
            height = image.height
            outstanding = required
            requiredCount = required.count
        }
        let stats = FrameStatistics(image)
        // An almost empty or completely saturated frame is not evidence that
        // missing detail was recovered at the opposite end of the histogram.
        if stats.darkFraction + stats.clippedFraction < 0.99 {
            highlights = highlights || stats.clippedFraction <= tolerance
            shadows = shadows || stats.darkFraction <= tolerance
            outstanding = outstanding.filter { map.scores[$0] < threshold }
        }
        count += 1
        let action: Advice
        if highlights && shadows && outstanding.isEmpty { action = .complete }
        else if count == limit { action = .budgetExhausted }
        else if stats.darkFraction >= 0.99 { action = .longerExposure }
        else if !highlights { action = .shorterExposure }
        else if !shadows { action = .longerExposure }
        else { action = .changeFocus }
        return Report(
            frameCount: count, requiredTiles: requiredCount,
            unresolvedTiles: outstanding.sorted(), advice: action)
    }
}

/// Port of observer-core BirdTriggerPolicy. A detector supplies the observations.
/// An interrupted stream is never evidence that a bird has left.
public struct BirdTriggerPolicy: Sendable {
    private let continuity, absence, repeatDelay: TimeInterval
    private var previous, absentSince, lastCapture: Date?

    public init(intervalMs: Int = 500, repeatSeconds: Int = 5, absenceSeconds: Int = 3) throws {
        guard (200...5000).contains(intervalMs), (0...3600).contains(repeatSeconds),
            (1...60).contains(absenceSeconds) else { throw PhotographyError.invalidSamples }
        continuity = max(2, Double(intervalMs) * 0.003)
        absence = Double(absenceSeconds)
        repeatDelay = Double(repeatSeconds)
    }

    public mutating func shouldCapture(at time: Date, birdPresent: Bool) -> Bool {
        guard time.timeIntervalSinceReferenceDate.isFinite else { gap(); return false }
        if let previous {
            let elapsed = time.timeIntervalSince(previous)
            if elapsed <= 0 { gap(); return false }
            if elapsed > continuity { gap() }
        }
        previous = time
        if !birdPresent {
            if let absentSince {
                if time.timeIntervalSince(absentSince) >= absence { lastCapture = nil }
            } else {
                absentSince = time
            }
            return false
        }
        absentSince = nil
        guard let lastCapture else { return true }
        return repeatDelay > 0 && time.timeIntervalSince(lastCapture) >= repeatDelay
    }

    /// Call after committing the request, including an ambiguous shutter response.
    public mutating func captureCommitted(at time: Date) {
        lastCapture = time
        absentSince = nil
    }

    public mutating func gap() { absentSince = nil }
}
