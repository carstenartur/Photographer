import Foundation

/// Display-referred exposure fusion for already aligned, stationary sRGB16
/// brackets. Adapts PortraitExposure's EV correction, tone curve and peak
/// reliability to equal-focus pixels. The first frame supplies the fallback
/// wherever every donor is black or clipped. No deghosting is performed.
public struct HDRFusion: Sendable {
    private var width = 0, height = 0
    private var count = 0
    private var samples = [UInt16]()
    private var weights = [Float]()

    public init() {}

    /// Add one exposure at a time to keep memory independent of series length.
    public mutating func add(_ image: RGB16Image, evOffset: Double) throws {
        guard count < 48 else { throw PhotographyError.unsupported("At most 48 bracketed exposures") }
        let curve = try ExposureCurve(evOffset)
        if count == 0 {
            width = image.width
            height = image.height
            samples = [UInt16](repeating: 0, count: image.samples.count)
            weights = [Float](repeating: 0, count: width * height)
        }
        guard width == image.width && height == image.height else { throw PhotographyError.invalidDimensions }
        for p in weights.indices {
            let i = p * 3
            let peak = ExposureCurve.peak(image.samples, i)
            let raw = Double((peak + 128) / 257)
            if count > 0 && (raw <= 2 || raw >= 254) { continue }
            let usable = min(1, raw / 94, (255 - raw) / 28)
            let weight = 0.00001 + usable * usable
            let total = Double(weights[p]) + weight
            let fraction = weight / total
            for c in 0..<3 {
                let value = curve.normalized(image.samples[i + c], peak: peak)
                let initial = Double(samples[i + c])
                samples[i + c] = UInt16((initial + fraction * (Double(value) - initial)).rounded())
            }
            weights[p] = Float(total)
        }
        count += 1
    }

    public func result() throws -> RGB16Image {
        guard count >= 2 else { throw PhotographyError.unsupported("At least two exposures required") }
        return try RGB16Image(width: width, height: height, samples: samples)
    }

    public static func merge(_ images: [RGB16Image], evOffsets: [Double]) throws -> RGB16Image {
        guard images.count == evOffsets.count else { throw PhotographyError.invalidSamples }
        var fusion = HDRFusion()
        for (frame, ev) in zip(images, evOffsets) { try fusion.add(frame, evOffset: ev) }
        return try fusion.result()
    }
}

/// Same relative exposure normalization for fusion and calibrated portrait
/// measurements. One gain for all channels preserves the original chromaticity.
struct ExposureCurve {
    private let gains: [Double]

    init(_ evOffset: Double) throws {
        guard evOffset.isFinite && abs(evOffset) <= 20 else { throw PhotographyError.invalidSamples }
        let scale = pow(2.0, -evOffset)
        gains = TransferFunction.linearSRGB.map { value in
            let peak = scale * value
            let lifted = peak * (1 + 1.35 * exp(-peak / 0.081))
            let display = lifted <= 0.6 ? lifted : 1 - 0.16 / (lifted - 0.2)
            return peak == 0 ? 0 : display / value
        }
    }

    static func peak(_ samples: [UInt16], _ i: Int) -> Int {
        Int(max(samples[i], samples[i + 1], samples[i + 2]))
    }

    func normalized(_ code: UInt16, peak: Int) -> UInt16 {
        let v = TransferFunction.linearSRGB[Int(code)] * gains[peak]
        // Match the Java 20-bit linear-light encoding table without storing it.
        return TransferFunction.sRGB.encode((v * 1_048_576).rounded() / 1_048_576)
    }
}
