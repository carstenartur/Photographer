import Foundation

/// Classic-TIFF DNG v1 sensor import, based on Photographer's Java DngLayout.
/// Preserves the stored raster and applies LinearizationTable when present.
/// For development, a repeating BlackLevel is reduced to its rounded mean
/// and channel-specific WhiteLevel values to their minimum. Native samples
/// remain available independently of these display approximations.
public enum DNGDecoder {
    private static let tags: Set<Int> = [
        254, 256, 257, 258, 259, 262, 266, 273, 277, 278, 279, 284, 317, 322, 323, 324, 325,
        330, 339, 33421, 33422, 50706, 50710, 50711, 50712, 50713, 50714, 50717, 50728, 50829
    ]

    public static func decode(_ data: Data) throws -> RawImage {
        try data.withUnsafeBytes { bytes in
            let reader = try TIFFReader(bytes)
            let root = try reader.directory(reader.root, tags: tags)
            let version = try root.values(50706, maximum: 4, types: [1])
            guard version.count == 4, version[0] == 1 else {
                throw PhotographyError.unsupported("DNG version")
            }
            // The first IFD can be a reduced JPEG preview, with the sensor
            // image in a SubIFD or in the next directory.
            var pending = [reader.root]
            var seen = Set<Int>()
            while !pending.isEmpty {
                let position = pending.removeFirst()
                guard seen.insert(position).inserted, seen.count <= 32 else {
                    throw PhotographyError.malformed("DNG directory cycle or count")
                }
                let dir = position == reader.root ? root : try reader.directory(position, tags: tags)
                let photo = try dir.scalar(262, default: 0)
                if (photo == 32803 || photo == 34892), try dir.scalar(254, default: 0) & 1 == 0 {
                    return try image(root: root, dir: dir, bands: photo == 34892 ? 3 : 1)
                }
                if dir.entries[330] != nil {
                    pending += try dir.values(330, maximum: 32, types: [4, 13])
                }
                if dir.next != 0 { pending.append(dir.next) }
                guard pending.count <= 32 else { throw PhotographyError.malformed("DNG directory count") }
            }
            throw PhotographyError.unsupported("No full-resolution DNG Bayer or LinearRaw image")
        }
    }

    private static func image(root: TIFFReader.Directory, dir: TIFFReader.Directory, bands: Int) throws -> RawImage {
        let w = try dir.scalar(256), h = try dir.scalar(257)
        guard (2...65536).contains(w), (2...65536).contains(h),
              w * h <= 64_000_000, w * h * bands <= 96_000_000 else {
            throw PhotographyError.invalidDimensions
        }
        let depths = try dir.values(258, maximum: bands), bits = depths[0]
        let compression = try dir.scalar(259, default: 1)
        guard depths.count == bands, [10, 12, 14, 16].contains(bits), depths.allSatisfy({ $0 == bits }),
              compression == 1 || compression == 7, try dir.scalar(277, default: 1) == bands,
              try dir.scalar(284, default: 1) == 1, try dir.scalar(266, default: 1) == 1,
              try dir.scalar(317, default: 1) == 1, try dir.scalar(50711, default: 1) == 1 else {
            throw PhotographyError.unsupported("DNG sample layout or compression")
        }
        if dir.entries[339] != nil, try !dir.values(339, maximum: bands).allSatisfy({ $0 == 1 }) {
            throw PhotographyError.unsupported("DNG requires unsigned integer samples")
        }
        var active: PixelRect?
        if dir.entries[50829] != nil {
            let a = try dir.values(50829, maximum: 4)
            guard a.count == 4 else { throw PhotographyError.malformed("DNG ActiveArea") }
            active = PixelRect(x: a[1], y: a[0], width: a[3] - a[1], height: a[2] - a[0])
            guard active?.fits(width: w, height: h) == true else { throw PhotographyError.invalidDimensions }
        }
        let pattern = bands == 3 ? BayerPattern.linearRGB : try bayer(dir, active)
        let neutral = dir.entries[50728] == nil ? root : dir
        var gains: RGBGains?
        if neutral.entries[50728] != nil {
            let v = try neutral.numbers(50728, maximum: 3)
            guard v.count == 3, v.allSatisfy({ $0 > 0 }) else {
                throw PhotographyError.malformed("DNG AsShotNeutral")
            }
            gains = RGBGains(red: v[1] / v[0], green: 1, blue: v[1] / v[2])
        }
        let levels = try levels(dir, bands: bands, bits: bits)
        let table = dir.entries[50712] == nil ? nil : try dir.values(50712, maximum: 65536, types: [3])
        let layout = try Layout(dir: dir, width: w, height: h, bands: bands, bits: bits, compression: compression)
        var samples = [UInt16](repeating: 0, count: w * h * bands)
        for i in layout.offsets.indices {
            let block = try dir.reader.region(layout.offsets[i], layout.sizes[i])
            let x = i % layout.across * layout.tileWidth
            let y = i / layout.across * layout.tileHeight
            let rows = layout.tiled ? layout.tileHeight : min(layout.tileHeight, h - y)
            let count = min(w - x, layout.tileWidth) * bands
            // Discard padding on the bottom and right of edge tiles.
            func accept(_ row: Int, _ values: [UInt16]) throws {
                guard y + row < h else { return }
                let start = ((y + row) * w + x) * bands
                if let table {
                    for j in 0..<count {
                        let code = Int(values[j])
                        guard code < table.count else { throw PhotographyError.malformed("DNG linearization index") }
                        samples[start + j] = UInt16(table[code])
                    }
                } else {
                    samples[start..<(start + count)] = values[..<count]
                }
            }
            let stride = layout.tileWidth * bands
            if compression == 7 {
                var decoder = LosslessJPEG(block)
                try decoder.decode(width: stride, height: rows, precision: bits, row: accept)
            } else {
                try unpack(block, bits: bits, little: dir.reader.littleEndian, stride: stride, rows: rows, row: accept)
            }
        }
        return try RawImage(width: w, height: h, bitsPerSample: table == nil ? bits : 16, samples: samples,
                            pattern: pattern, blackLevel: levels.black, whiteLevel: levels.white,
                            activeArea: active, gains: gains)
    }

    private static func levels(_ dir: TIFFReader.Directory, bands: Int, bits: Int) throws
        -> (black: UInt16, white: UInt16)
    {
        var white = (1 << bits) - 1
        if dir.entries[50717] != nil {
            let values = try dir.values(50717, maximum: bands)
            guard values.count == 1 || values.count == bands, values.allSatisfy({ (1...65535).contains($0) }) else {
                throw PhotographyError.malformed("DNG WhiteLevel")
            }
            white = values.reduce(65535, min)
        }
        guard dir.entries[50714] != nil else { return (0, UInt16(white)) }
        let repeatSize = dir.entries[50713] == nil ? [1, 1] : try dir.values(50713, maximum: 2, types: [3])
        let black = try dir.numbers(50714, maximum: 4096)
        guard repeatSize.count == 2, repeatSize[0] * repeatSize[1] * bands == black.count,
              black.allSatisfy({ $0 < Double(white) }) else {
            throw PhotographyError.malformed("DNG BlackLevel")
        }
        return (UInt16((black.reduce(0, +) / Double(black.count)).rounded()), UInt16(white))
    }

    private static func bayer(_ dir: TIFFReader.Directory, _ area: PixelRect?) throws -> BayerPattern {
        let cfa = try dir.values(33422, maximum: 4)
        let colors = dir.entries[50710] == nil ? [0, 1, 2] : try dir.values(50710, maximum: 4)
        guard try dir.values(33421, maximum: 2) == [2, 2], cfa.count == 4,
              cfa.allSatisfy({ $0 < colors.count }) else {
            throw PhotographyError.unsupported("DNG CFA dimensions or plane order")
        }
        // DNG's CFA origin is the top left of ActiveArea. RawImage stores
        // the phase at the top left of the uncropped sensor.
        let phase = ((area?.x ?? 0) & 1) | (((area?.y ?? 0) & 1) << 1)
        switch (0..<4).map({ colors[cfa[$0 ^ phase]] }) {
        case [0, 1, 1, 2]: return .rggb
        case [1, 0, 2, 1]: return .grbg
        case [1, 2, 0, 1]: return .gbrg
        case [2, 1, 1, 0]: return .bggr
        default: throw PhotographyError.unsupported("DNG non-Bayer CFA")
        }
    }

    // Validate all block sizes before allocating the output. These geometry
    // and compressed-byte budgets match the Java reader.
    private struct Layout {
        let tiled: Bool
        let tileWidth, tileHeight, across: Int
        let offsets, sizes: [Int]

        init(dir: TIFFReader.Directory, width: Int, height: Int, bands: Int, bits: Int, compression: Int) throws {
            tiled = dir.entries[324] != nil
            tileWidth = tiled ? try dir.scalar(322) : width
            tileHeight = tiled ? try dir.scalar(323) : try min(height, dir.scalar(278, default: height))
            guard (1...65536).contains(tileWidth), (1...65536).contains(tileHeight) else {
                throw PhotographyError.invalidDimensions
            }
            across = (width + tileWidth - 1) / tileWidth
            let count = across * ((height + tileHeight - 1) / tileHeight)
            guard count <= 131072, count * tileWidth * tileHeight * bands <= 128_000_000 else {
                throw PhotographyError.invalidDimensions
            }
            offsets = try dir.values(tiled ? 324 : 273, maximum: count)
            sizes = try dir.values(tiled ? 325 : 279, maximum: count)
            guard offsets.count == count, sizes.count == count else {
                throw PhotographyError.malformed("DNG strip or tile count")
            }
            var budget = 256 << 20
            for i in sizes.indices {
                let rows = tiled ? tileHeight : min(tileHeight, height - i * tileHeight)
                let stride = tileWidth * bands
                let minimum = compression == 1 ? ((stride * bits + 7) / 8) * rows : (rows * stride + 7) / 8
                guard offsets[i] >= 8, sizes[i] >= minimum, sizes[i] <= budget else {
                    throw PhotographyError.malformed("DNG block size")
                }
                _ = try dir.reader.region(offsets[i], sizes[i])
                budget -= sizes[i]
            }
        }
    }

    private static func unpack(_ bytes: UnsafeRawBufferPointer, bits: Int, little: Bool,
                               stride: Int, rows: Int, row: (Int, [UInt16]) throws -> Void) throws {
        var values = [UInt16](repeating: 0, count: stride)
        let mask = (1 << bits) - 1
        var p = 0
        for y in 0..<rows {
            try Task.checkCancellation()
            var value = 0, left = 0
            for x in 0..<stride {
                if bits == 16 && little {
                    values[x] = UInt16(bytes[p]) | (UInt16(bytes[p + 1]) << 8)
                    p += 2
                } else {
                    while left < bits {
                        value = value << 8 | Int(bytes[p])
                        p += 1
                        left += 8
                    }
                    left -= bits
                    values[x] = UInt16((value >> left) & mask)
                }
            }
            try row(y, values)
        }
    }
}
