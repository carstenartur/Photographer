import Foundation

/// Full-size 14-bit Canon mosaics from the four ColorData layouts exercised
/// by Photographer's Java Cr2Decoder. Reduced-size sRAW/mRAW are unsupported.
public enum CR2Decoder {
    public static func decode(_ data: Data) throws -> RawImage {
        try data.withUnsafeBytes { bytes in
            let tiff = try TIFFReader(bytes)
            guard tiff.littleEndian, try tiff.u32(8) == 0x0002_5243 else {
                throw PhotographyError.malformed("CR2 signature")
            }
            let root = try tiff.directory(tiff.root, tags: [272, 34665])
            let raw = try tiff.directory(tiff.u32(12), tags: [259, 273, 279, 50752])
            let exif = try tiff.directory(root.scalar(34665, type: 4), tags: [37500])
            let note = try exif.field(37500, types: [7], maximum: 1 << 24)
            let maker = try tiff.directory(note.offset, tags: [224, 0x4001])
            let name = try root.field(272, types: [2], maximum: 256)
            let model = try String(decoding: tiff.region(name.offset, name.count).prefix { $0 != 0 }, as: UTF8.self)
            let version: Int
            switch model {
            case "Canon EOS 7D": version = 7
            case "Canon EOS 5D Mark III", "Canon EOS 6D": version = 10
            case "Canon EOS 80D": version = 13
            default: throw PhotographyError.unsupported("CR2 camera model")
            }
            let sensor = try maker.values(224, maximum: 17, types: [3])
            let color = try maker.field(0x4001, types: [3], maximum: 65536)
            guard sensor.count == 17, color.count >= 67, try tiff.u16(color.offset) == version,
                  try raw.scalar(259, type: 3) == 6 else {
                throw PhotographyError.unsupported("Canon SensorInfo, ColorData or RAW compression")
            }
            let width = sensor[1], height = sensor[2]
            let active = PixelRect(x: sensor[5], y: sensor[6], width: sensor[7] + 1 - sensor[5],
                                   height: sensor[8] + 1 - sensor[6])
            guard active.x % 2 == 0, active.y % 2 == 0, active.width >= 2, active.height >= 2,
                  active.fits(width: width, height: height), width * height <= 40_000_000 else {
                throw PhotographyError.invalidDimensions
            }
            let red = try tiff.u16(color.offset + 126)
            let green = try tiff.u16(color.offset + 128)
            let blue = try tiff.u16(color.offset + 132)
            guard red > 0, blue > 0, max(red, blue) < green * 16 else {
                throw PhotographyError.malformed("Canon white balance")
            }
            let gains = RGBGains(red: Double(red) / Double(green), green: 1, blue: Double(blue) / Double(green))
            let slices = try raw.values(50752, maximum: 3, types: [3])
            guard slices.count == 3, slices[0] <= 64, slices[1] > 0, slices[2] > 0,
                  slices[0] * slices[1] + slices[2] == width else {
                throw PhotographyError.malformed("CR2 slice layout")
            }
            let offset = try raw.scalar(273, type: 4)
            let length = try raw.scalar(279, type: 4)
            guard offset >= 16, offset + length <= 128 << 20, length * 8 >= width * height else {
                throw PhotographyError.malformed("CR2 compressed size")
            }
            var jpeg = try LosslessJPEG(tiff.region(offset, length))
            var samples = [UInt16](repeating: 0, count: width * height)
            // JPEG rows may cross a slice boundary. Consume arbitrary row
            // fragments directly into the final sensor buffer.
            var x = 0, y = 0, slice = 0
            // The slice widths sum to width. Every span consists of exactly
            // height rows, so each fragment fits inside both borrowed buffers.
            try samples.withUnsafeMutableBufferPointer { samples in
                try jpeg.decode(width: width, height: height, precision: 14, canon: true) { _, row in
                    row.withUnsafeBufferPointer { row in
                        var source = 0
                        while source < width {
                            let span = slice == slices[0] ? slices[2] : slices[1]
                            let length = min(width - source, span - x)
                            let dest = y * width + slice * slices[1] + x
                            samples.baseAddress!.advanced(by: dest).update(
                                from: row.baseAddress!.advanced(by: source), count: length)
                            source += length
                            x += length
                            if x == span {
                                x = 0
                                y += 1
                                if y == height { y = 0; slice += 1 }
                            }
                        }
                    }
                }
            }
            return try RawImage(width: width, height: height, bitsPerSample: 14, samples: samples,
                                pattern: version == 7 ? .gbrg : .rggb, blackLevel: version == 13 ? 512 : 2048,
                                activeArea: active, gains: gains)
        }
    }
}
