import Foundation

/// Writes a full Bayer mosaic as a single uncompressed 16-bit DNG strip.
/// This product includes DNG technology under license by Adobe.
public enum DNGEncoder {
    /// Supply the actual camera's nine row-major XYZ-to-camera ColorMatrix1
    /// coefficients for D65. No profile, thumbnail or EXIF data is synthesized.
    /// Source sensor values are neither scaled nor cropped.
    public static func encode(_ image: RawImage, cameraModel: String, colorMatrix1: [Double]) throws -> Data {
        guard image.pattern != .linearRGB else { throw PhotographyError.unsupported("Expected a Bayer mosaic") }
        guard (2...65536).contains(image.width), (2...65536).contains(image.height),
              image.samples.count <= 64_000_000 else { throw PhotographyError.invalidDimensions }
        guard (1...255).contains(cameraModel.utf8.count),
              cameraModel.utf8.allSatisfy({ (32...126).contains($0) }),
              !cameraModel.trimmingCharacters(in: .whitespaces).isEmpty,
              colorMatrix1.count == 9,
              colorMatrix1.allSatisfy({ $0.isFinite && abs($0) <= 2000 }) else {
            throw PhotographyError.invalidSamples
        }

        let area = image.visibleArea
        let phase = (area.x & 1) | ((area.y & 1) << 1)
        let sites: [UInt8]
        switch image.pattern {
        case .rggb: sites = [0, 1, 1, 2]
        case .grbg: sites = [1, 0, 2, 1]
        case .gbrg: sites = [1, 2, 0, 1]
        case .bggr: sites = [2, 1, 1, 0]
        case .linearRGB: throw PhotographyError.unsupported("Expected a Bayer mosaic")
        }
        let name = Array(cameraModel.utf8) + [0]
        let matrix = colorMatrix1.flatMap { le(Int32(($0 * 1_000_000).rounded())) + le(UInt32(1_000_000)) }
        var entries = [
            Field.long(254, 0), Field.long(256, image.width), Field.long(257, image.height),
            Field.short(258, 16), Field.short(259, 1), Field.short(262, 32803),
            Field.long(273, 0), Field.short(274, 1), Field.short(277, 1),
            Field.long(278, image.height), Field.long(279, image.samples.count * 2),
            Field.short(284, 1), Field.short(339, 1),
            Field(33421, 3, 2, [2, 0, 2, 0]), Field(33422, 1, 4, (0..<4).map { sites[$0 ^ phase] }),
            Field(50706, 1, 4, [1, 1, 0, 0]), Field(50707, 1, 4, [1, 1, 0, 0]),
            Field(50708, 2, name.count, name), Field(50710, 1, 3, [0, 1, 2]), Field.short(50711, 1),
            Field.short(50714, image.blackLevel), Field.long(50717, Int(image.whiteLevel)),
            Field(50721, 10, 9, matrix), Field.short(50778, 21),
            Field(50829, 4, 4, [area.y, area.x, area.y + area.height, area.x + area.width].flatMap { le(UInt32($0)) })
        ]
        if let g = image.gains {
            let maximum = max(g.red, g.green, g.blue)
            let channels = [g.red, g.green, g.blue].map { ($0 / maximum * 1_000_000_000).rounded() }
            guard channels.allSatisfy({ $0 >= 1 }) else { throw PhotographyError.invalidSamples }
            // Reciprocal relative gains, normalized to a maximum neutral of 1.
            let minimum = UInt32(min(channels[0], channels[1], channels[2]))
            entries.append(Field(50728, 5, 3, channels.flatMap { le(minimum) + le(UInt32($0)) }))
        }

        let headerSize = 8 + 2 + 12 * entries.count + 4
        var output = Data([73, 73, 42, 0, 8, 0, 0, 0])
        output.reserveCapacity(headerSize + 512 + image.samples.count * 2)
        output.append(contentsOf: le(UInt16(entries.count)))
        var extra = Data()
        var stripPosition = 0
        for field in entries.sorted(by: { $0.tag < $1.tag }) {
            output.append(contentsOf: le(field.tag) + le(field.type) + le(field.count))
            if field.tag == 273 { stripPosition = output.count }
            if field.bytes.count > 4 {
                output.append(contentsOf: le(UInt32(headerSize + extra.count)))
                extra.append(contentsOf: field.bytes)
                if extra.count % 2 == 1 { extra.append(0) }
            } else {
                output.append(contentsOf: field.bytes + Array(repeating: 0, count: 4 - field.bytes.count))
            }
        }
        output.append(contentsOf: le(UInt32(0)))
        output.append(extra)
        output.replaceSubrange(stripPosition..<(stripPosition + 4), with: le(UInt32(output.count)))
        #if _endian(little)
        image.samples.withUnsafeBytes { output.append(contentsOf: $0) }
        #else
        for sample in image.samples { output.append(contentsOf: le(sample)) }
        #endif
        return output
    }

    private static func le<T: FixedWidthInteger>(_ x: T) -> [UInt8] {
        withUnsafeBytes(of: x.littleEndian) { Array($0) }
    }

    private struct Field {
        let tag, type: UInt16
        let count: UInt32
        let bytes: [UInt8]

        init(_ tag: UInt16, _ type: UInt16, _ count: Int, _ bytes: [UInt8]) {
            self.tag = tag
            self.type = type
            self.count = UInt32(count)
            self.bytes = bytes
        }

        static func short(_ tag: UInt16, _ x: UInt16) -> Field { Field(tag, 3, 1, le(x)) }
        static func long(_ tag: UInt16, _ x: Int) -> Field { Field(tag, 4, 1, le(UInt32(x))) }
    }
}
