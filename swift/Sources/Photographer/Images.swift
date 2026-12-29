import Foundation

public enum PhotographyError: Error, Equatable, LocalizedError {
    case invalidDimensions
    case invalidSamples
    case malformed(String)
    case unsupported(String)

    public var errorDescription: String? {
        switch self {
        case .invalidDimensions: return "Invalid image dimensions or region."
        case .invalidSamples: return "Invalid pixel data or calibration."
        case .malformed(let detail): return "Malformed image: " + detail
        case .unsupported(let detail): return "Unsupported image: " + detail
        }
    }
}

public struct PixelRect: Equatable, Sendable {
    public let x, y, width, height: Int

    public init(x: Int, y: Int, width: Int, height: Int) {
        self.x = x
        self.y = y
        self.width = width
        self.height = height
    }

    func fits(width w: Int, height h: Int) -> Bool {
        x >= 0 && y >= 0 && width > 0 && height > 0 && x <= w - width && y <= h - height
    }
}

public struct RGBGains: Equatable, Sendable {
    public let red, green, blue: Double

    public init(red: Double, green: Double, blue: Double) {
        self.red = red
        self.green = green
        self.blue = blue
    }

    var valid: Bool { [red, green, blue].allSatisfy { $0.isFinite && $0 > 0 && $0 <= 65535 } }
}

public enum BayerPattern: String, Sendable, CaseIterable {
    case rggb, grbg, gbrg, bggr
    /// Three interleaved samples per pixel, already demosaiced.
    case linearRGB
}

private func validate(width: Int, height: Int, channels: Int, count: Int) throws {
    guard width > 0, height > 0, width <= Int.max / channels / height else {
        throw PhotographyError.invalidDimensions
    }
    guard count == width * height * channels else { throw PhotographyError.invalidSamples }
}

/// Row-major native sample codes. The pattern starts at the top left of the *stored* raster.
public struct RawImage: Equatable, Sendable {
    public let width, height, bitsPerSample: Int
    public let samples: [UInt16]
    public let pattern: BayerPattern
    public let blackLevel, whiteLevel: UInt16
    public let activeArea: PixelRect?
    public let gains: RGBGains?

    public init(
        width: Int, height: Int, bitsPerSample: Int, samples: [UInt16], pattern: BayerPattern = .rggb,
        blackLevel: UInt16 = 0, whiteLevel: UInt16? = nil, activeArea: PixelRect? = nil, gains: RGBGains? = nil
    ) throws {
        try validate(width: width, height: height, channels: pattern == .linearRGB ? 3 : 1, count: samples.count)
        guard activeArea?.fits(width: width, height: height) != false else {
            throw PhotographyError.invalidDimensions
        }
        guard (1...16).contains(bitsPerSample), gains?.valid != false else { throw PhotographyError.invalidSamples }
        let white = whiteLevel ?? UInt16((1 << bitsPerSample) - 1)
        guard white > blackLevel else { throw PhotographyError.invalidSamples }
        self.width = width
        self.height = height
        self.bitsPerSample = bitsPerSample
        self.samples = samples
        self.pattern = pattern
        self.blackLevel = blackLevel
        self.whiteLevel = white
        self.activeArea = activeArea
        self.gains = gains
    }

    public var visibleArea: PixelRect { activeArea ?? PixelRect(x: 0, y: 0, width: width, height: height) }
}

/// Row-major, unsigned, interleaved R, G, B. Use the same transfer function throughout a series.
public struct RGB16Image: Equatable, Sendable {
    public let width, height: Int
    public let samples: [UInt16]

    public init(width: Int, height: Int, samples: [UInt16]) throws {
        try validate(width: width, height: height, channels: 3, count: samples.count)
        self.width = width
        self.height = height
        self.samples = samples
    }
}
