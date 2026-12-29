import Foundation

/// Uncompressed unsigned RGB16 with a single contiguous strip. The writer streams
/// rows into a unique sibling, writes the final geometry, then moves the completed
/// file into place. It never replaces an existing original or copies its metadata.
public enum RGB16TIFF {
    public static func write(_ image: RGB16Image, to file: URL) throws {
        try write(to: file) { output in
            let stride = image.width * 3
            for y in 0..<image.height {
                try output(y, Array(image.samples[(y * stride)..<((y + 1) * stride)]))
            }
        }
    }

    public static func develop(_ data: Data, to file: URL, options: Development = Development()) throws {
        try write(to: file) { output in try RawDecoder.developRows(data, options: options, output) }
    }

    private static func write(to file: URL, producer: ((Int, [UInt16]) throws -> Void) throws -> Void) throws {
        guard file.isFileURL else { throw PhotographyError.unsupported("Expected a file URL") }
        let manager = FileManager.default
        let temp = file.deletingLastPathComponent().appendingPathComponent(UUID().uuidString)
        let placeholder = header(width: 0, height: 0)
        try placeholder.write(to: temp, options: .withoutOverwriting)
        defer { try? manager.removeItem(at: temp) }
        let out = try FileHandle(forWritingTo: temp)
        do {
            try out.seekToEnd()
            var width = 0, height = 0
            try producer { y, row in
                try Task.checkCancellation()
                if y == 0 { width = row.count / 3 }
                guard y == height, width > 0, row.count == width * 3,
                    width <= (Int(UInt32.max) - placeholder.count) / 6 / (y + 1)
                else { throw PhotographyError.invalidDimensions }
                #if _endian(little)
                    try out.write(contentsOf: row.withUnsafeBytes { Data($0) })
                #else
                    try out.write(contentsOf: row.map { $0.littleEndian }.withUnsafeBytes { Data($0) })
                #endif
                height += 1
            }
            guard height > 0 else { throw PhotographyError.invalidDimensions }
            try out.seek(toOffset: 0)
            try out.write(contentsOf: header(width: width, height: height))
            try out.close()
        } catch {
            try? out.close()
            throw error
        }
        try Task.checkCancellation()
        try manager.moveItem(at: temp, to: file)
    }

    private static func header(width: Int, height: Int) -> Data {
        var data = Data()
        func short(_ x: Int) {
            var value = UInt16(x).littleEndian
            withUnsafeBytes(of: &value) { data.append(contentsOf: $0) }
        }
        func long(_ x: Int) {
            var value = UInt32(x).littleEndian
            withUnsafeBytes(of: &value) { data.append(contentsOf: $0) }
        }
        func field(_ tag: Int, _ type: Int, _ value: Int, count: Int = 1) {
            short(tag)
            short(type)
            long(count)
            long(value)
        }
        let fields = 10
        let bits = 8 + 2 + fields * 12 + 4
        short(0x4949)
        short(42)
        long(8)
        short(fields)
        field(256, 4, width)
        field(257, 4, height)
        field(258, 3, bits, count: 3)
        field(259, 3, 1)
        field(262, 3, 2)
        field(273, 4, bits + 6)
        field(277, 3, 3)
        field(278, 4, height)
        field(279, 4, width * height * 6)
        field(284, 3, 1)
        long(0)
        for _ in 0..<3 { short(16) }
        return data
    }
}
