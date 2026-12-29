import Foundation

/// Camera RGB to linear display RGB, after sensor correction and white balance.
/// The built-in D65 approximations come from Photographer's CameraColorMatrixRegistry.
public struct ColorMatrix: Equatable, Sendable {
    let red, green, blue: SIMD3<Double>

    public init(red: SIMD3<Double>, green: SIMD3<Double>, blue: SIMD3<Double>) {
        self.red = red
        self.green = green
        self.blue = blue
    }

    public static let canonCompact = ColorMatrix(
        red: [1.18, -0.28, 0.10], green: [-0.08, 1.28, -0.20], blue: [0.02, -0.22, 1.20])
    public static let canonEOSR = ColorMatrix(
        red: [1.15, -0.25, 0.10], green: [-0.10, 1.30, -0.20], blue: [0.02, -0.18, 1.16])

    fileprivate func apply(_ value: SIMD3<Double>) -> SIMD3<Double> {
        func dot(_ row: SIMD3<Double>) -> Double {
            let v = row * value
            return v.x + v.y + v.z
        }
        return SIMD3(dot(red), dot(green), dot(blue))
    }

    fileprivate var valid: Bool {
        [red, green, blue].allSatisfy { row in
            (0..<3).allSatisfy { row[$0].isFinite && abs(row[$0]) <= 65535 }
        }
    }
}

public enum TransferFunction: Sendable {
    case linear, sRGB

    func encode(_ linear: Double) -> UInt16 {
        if linear <= 0 { return 0 }
        if linear >= 1 { return .max }
        let value: Double
        switch self {
        case .linear: value = linear
        case .sRGB: value = linear <= 0.0031308 ? 12.92 * linear : 1.055 * pow(linear, 1.0 / 2.4) - 0.055
        }
        return UInt16((value * 65535).rounded())
    }
}

/// A nil matrix keeps the camera primaries. Applying the sRGB transfer function alone
/// does not calibrate those primaries. The default crop follows the RAW active area.
public struct Development: Sendable {
    public let transfer: TransferFunction
    public let matrix: ColorMatrix?
    public let gains: RGBGains?
    public let region: PixelRect?
    public let maxDimension: Int?
    /// Upper bound for parallel CR3 plane readers. One preserves exact pull semantics.
    public let maxWorkers: Int
    /// Optional GPU processing after sensor decoding. Uses single-precision arithmetic.
    public let metal: MetalProcessor?

    public init(
        transfer: TransferFunction = .sRGB, matrix: ColorMatrix? = nil, gains: RGBGains? = nil,
        region: PixelRect? = nil, maxDimension: Int? = nil, maxWorkers: Int = 1, metal: MetalProcessor? = nil
    ) {
        self.transfer = transfer
        self.matrix = matrix
        self.gains = gains
        self.region = region
        self.maxDimension = maxDimension
        self.maxWorkers = maxWorkers
        self.metal = metal
    }
}

extension RawImage {
    /// Develop sampled RGB16 without ever allocating a full-size RGB image for previews.
    public func develop(_ options: Development = Development()) throws -> RGB16Image {
        var result = RGBCollector()
        try developRows(options) { _, row in result.append(row) }
        return try result.image()
    }

    /// The callback owns each interleaved output row. Throw to stop processing immediately.
    public func developRows(
        _ options: Development = Development(), _ consume: (Int, [UInt16]) throws -> Void
    ) throws {
        var rows = try DevelopmentRows(
            width: width, height: height, pattern: pattern, black: blackLevel, white: whiteLevel,
            activeArea: activeArea, gains: gains, options: options)
        let stride = pattern == .linearRGB ? width * 3 : width
        for y in 0..<height {
            try rows.push(y, samples[(y * stride)..<((y + 1) * stride)], consume)
        }
    }
}

struct RGBCollector {
    private var width = 0
    private var samples = [UInt16]()

    mutating func append(_ row: [UInt16]) {
        width = row.count / 3
        samples.append(contentsOf: row)
    }

    func image() throws -> RGB16Image {
        guard width > 0 else { throw PhotographyError.invalidDimensions }
        return try RGB16Image(width: width, height: samples.count / 3 / width, samples: samples)
    }
}

/// Rgb16Developer's three-row interpolation window. The full stored sensor raster,
/// including a one-pixel halo around the crop, determines edge interpolation.
struct DevelopmentRows {
    private let width, height, step: Int
    private let pattern: BayerPattern
    private let black: Int
    private let range: Double
    private let gains: SIMD3<Double>
    private let region: PixelRect
    private let options: Development
    private var ring: [[Double]]
    private var next = 0
    #if canImport(Metal)
    private var metalRows: MetalDevelopmentRows?
    #endif

    init(
        width: Int, height: Int, pattern: BayerPattern, black: UInt16, white: UInt16,
        activeArea: PixelRect?, gains: RGBGains?, options: Development
    ) throws {
        let crop = options.region ?? activeArea ?? PixelRect(x: 0, y: 0, width: width, height: height)
        let limit = options.maxDimension ?? max(crop.width, crop.height)
        guard width > 0, height > 0, width <= Int.max / 3 / height,
            crop.fits(width: width, height: height), limit > 0
        else { throw PhotographyError.invalidDimensions }
        let balance = options.gains ?? gains ?? RGBGains(red: 1, green: 1, blue: 1)
        guard white > black, balance.valid, options.matrix?.valid != false else {
            throw PhotographyError.invalidSamples
        }
        self.width = width
        self.height = height
        self.pattern = pattern
        self.black = Int(black)
        self.range = Double(white - black)
        self.gains = SIMD3(balance.red, balance.green, balance.blue)
        self.region = crop
        self.options = options
        self.step = 1 + (max(crop.width, crop.height) - 1) / limit
        #if canImport(Metal)
        if let metal = options.metal {
            self.metalRows = try MetalDevelopmentRows(
                metal: metal, width: width, height: height, pattern: pattern, black: black, white: white,
                gains: self.gains, region: crop, step: self.step, options: options)
            self.ring = []
            return
        }
        #endif
        self.ring = Array(repeating: Array(repeating: 0, count: width + 2), count: 3)
    }

    // Site constants are indices in RGB order. The parity of the red site
    // determines the green direction even on odd crop origins.
    private var redX: Int { pattern == .grbg || pattern == .bggr ? 1 : 0 }
    private var redY: Int { pattern == .gbrg || pattern == .bggr ? 1 : 0 }

    private func channel(_ x: Int, _ y: Int) -> Int {
        (x & 1 == redX ? 0 : 1) + (y & 1 == redY ? 0 : 1)
    }

    private func selected(_ y: Int) -> Bool {
        y >= region.y && y < region.y + region.height && (y - region.y) % step == 0
    }

    private func corrected(_ value: UInt16, _ c: Int) -> Double {
        Double(max(0, Int(value) - black)) * gains[c] / range
    }

    mutating func push(
        _ y: Int, _ codes: ArraySlice<UInt16>, _ consume: (Int, [UInt16]) throws -> Void
    ) throws {
        try Task.checkCancellation()
        guard y == next, y < height, codes.count == width * (pattern == .linearRGB ? 3 : 1) else {
            throw PhotographyError.invalidSamples
        }
        next += 1
        #if canImport(Metal)
        if let metalRows { return try metalRows.push(y, codes, consume) }
        #endif
        if pattern == .linearRGB {
            guard selected(y) else { return }
            try emit(y, consume) { x in
                let p = codes.startIndex + x * 3
                return SIMD3(corrected(codes[p], 0), corrected(codes[p + 1], 1), corrected(codes[p + 2], 2))
            }
            return
        }
        guard selected(y - 1) || selected(y) || selected(y + 1) else { return }
        let slot = y % 3
        let first = max(0, region.x - 1)
        let last = min(width, region.x + region.width + 1)
        for phase in 0...1 {
            let gain = gains[channel(phase, y)]
            for x in stride(from: first + ((first ^ phase) & 1), to: last, by: 2) {
                let v = max(0, Int(codes[codes.startIndex + x]) - black)
                ring[slot][x + 1] = Double(v) * gain / range
            }
        }
        if selected(y - 1) { try interpolate(y - 1, consume) }
        if y == height - 1 && selected(y) { try interpolate(y, consume) }
    }

    private func interpolate(_ y: Int, _ consume: (Int, [UInt16]) throws -> Void) throws {
        let mid = ring[y % 3]
        let top = ring[(y + 2) % 3]
        let bottom = ring[(y + 1) % 3]
        let v = (y > 0 ? 1 : 0) + (y + 1 < height ? 1 : 0)
        let redRow = y & 1 == redY
        try emit(y, consume) { x in
            let i = x + 1
            let h = (x > 0 ? 1 : 0) + (x + 1 < width ? 1 : 0)
            let horizontal = mid[i - 1] + mid[i + 1]
            let vertical = (y > 0 ? top[i] : 0) + (y + 1 < height ? bottom[i] : 0)
            if channel(x, y) == 1 {
                let across = horizontal / Double(max(1, h))
                let along = vertical / Double(max(1, v))
                return SIMD3(redRow ? across : along, mid[i], redRow ? along : across)
            }
            let green = (horizontal + vertical) / Double(max(1, h + v))
            var sum = y > 0 ? top[i - 1] + top[i + 1] : 0
            if y + 1 < height { sum += bottom[i - 1] + bottom[i + 1] }
            let diagonal = sum / Double(max(1, v * h))
            return SIMD3(redRow ? mid[i] : diagonal, green, redRow ? diagonal : mid[i])
        }
    }

    private func emit(
        _ y: Int, _ consume: (Int, [UInt16]) throws -> Void, pixel: (Int) -> SIMD3<Double>
    ) throws {
        var row = [UInt16]()
        row.reserveCapacity((1 + (region.width - 1) / step) * 3)
        for x in stride(from: region.x, to: region.x + region.width, by: step) {
            let rgb = pixel(x)
            let output = options.matrix?.apply(rgb) ?? rgb
            row.append(options.transfer.encode(output.x))
            row.append(options.transfer.encode(output.y))
            row.append(options.transfer.encode(output.z))
        }
        try consume((y - region.y) / step, row)
    }
}
