import Foundation

/// Detect by content, never by extension or a preview embedded in an original.
public enum RawDecoder {
    public enum Format: Sendable { case cr2, cr3, dng }

    public static func format(of data: Data) throws -> Format {
        let header = Array(data.prefix(12))
        guard header.count == 12 else { throw PhotographyError.malformed("Short RAW header") }
        if header[4...11].elementsEqual("ftypcrx ".utf8) { return .cr3 }
        if header[8...11].elementsEqual([67, 82, 2, 0]), header.starts(with: [73, 73, 42, 0]) { return .cr2 }
        // Classic TIFF is only a candidate. The DNG decoder verifies DNGVersion and the sensor IFD.
        if header.starts(with: [73, 73, 42, 0]) || header.starts(with: [77, 77, 0, 42]) { return .dng }
        throw PhotographyError.unsupported("Expected CR2, CR3 or DNG")
    }

    public static func decode(_ data: Data) throws -> RawImage {
        try Task.checkCancellation()
        switch try format(of: data) {
        case .cr2: return try CR2Decoder.decode(data)
        case .cr3: return try CR3Decoder.decode(data)
        case .dng: return try DNGDecoder.decode(data)
        }
    }

    public static func develop(_ data: Data, options: Development = Development()) throws -> RGB16Image {
        var result = RGBCollector()
        try developRows(data, options: options) { _, row in result.append(row) }
        return try result.image()
    }

    /// CR3 streams into a three-row CPU window or bounded Metal strips.
    /// CR2 and DNG currently materialize one native raster before emitting RGB rows.
    /// Discard output if the producer or consumer throws, even after the last requested row.
    public static func developRows(
        _ data: Data, options: Development = Development(), _ consume: (Int, [UInt16]) throws -> Void
    ) throws {
        try Task.checkCancellation()
        guard try format(of: data) == .cr3 else {
            return try decode(data).developRows(options, consume)
        }
        var rows: DevelopmentRows?
        try CR3Decoder.decodeRows(data, maxWorkers: options.maxWorkers) { info, y, codes in
            if y == 0 {
                rows = try DevelopmentRows(
                    width: info.width, height: info.height, pattern: info.pattern,
                    black: info.blackLevel, white: info.whiteLevel, activeArea: info.activeArea,
                    gains: info.gains, options: options)
            }
            try rows?.push(y, codes[...], consume)
        }
    }
}
