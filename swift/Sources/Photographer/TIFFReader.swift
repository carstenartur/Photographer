// Port of the bounded directory readers in DngLayout and Cr2Decoder.
// All offsets are relative to the TIFF header, including Canon MakerNote fields.
struct TIFFReader {
    private let bytes: UnsafeRawBufferPointer
    let littleEndian: Bool
    let root: Int

    init(_ bytes: UnsafeRawBufferPointer) throws {
        guard bytes.count >= 8, bytes[0] == bytes[1], bytes[0] == 73 || bytes[0] == 77 else {
            throw PhotographyError.malformed("TIFF byte order")
        }
        let little = bytes[0] == 73
        let magic = bytes.loadUnaligned(fromByteOffset: 2, as: UInt16.self)
        guard (little ? UInt16(littleEndian: magic) : UInt16(bigEndian: magic)) == 42 else {
            throw PhotographyError.unsupported("Expected classic TIFF")
        }
        let offset = bytes.loadUnaligned(fromByteOffset: 4, as: UInt32.self)
        self.bytes = bytes
        littleEndian = little
        root = Int(little ? UInt32(littleEndian: offset) : UInt32(bigEndian: offset))
    }

    // Only the fields used for decoding are dereferenced. In particular previews,
    // embedded originals and private blobs are never materialized.
    func region(_ position: Int, _ length: Int) throws -> UnsafeRawBufferPointer {
        guard position >= 0, length >= 0, position <= bytes.count - length else {
            throw PhotographyError.malformed("TIFF offset or byte count")
        }
        return UnsafeRawBufferPointer(rebasing: bytes[position..<(position + length)])
    }

    func u16(_ position: Int) throws -> Int {
        let v = try region(position, 2).loadUnaligned(as: UInt16.self)
        return Int(littleEndian ? UInt16(littleEndian: v) : UInt16(bigEndian: v))
    }

    func u32(_ position: Int) throws -> Int {
        let v = try region(position, 4).loadUnaligned(as: UInt32.self)
        return Int(littleEndian ? UInt32(littleEndian: v) : UInt32(bigEndian: v))
    }

    struct Directory {
        let reader: TIFFReader
        let entries: [Int: Int]
        let next: Int

        func field(_ tag: Int, types: [Int], maximum: Int) throws -> (offset: Int, count: Int, type: Int) {
            guard let p = entries[tag] else {
                throw PhotographyError.malformed("Missing TIFF tag \(tag)")
            }
            let type = try reader.u16(p + 2)
            let count = try reader.u32(p + 4)
            guard types.contains(type), count > 0, count <= maximum else {
                throw PhotographyError.malformed("TIFF field \(tag) type or size")
            }
            let size: Int
            switch type {
            case 1, 2, 7: size = 1
            case 3: size = 2
            case 4, 13: size = 4
            case 5: size = 8
            default: throw PhotographyError.unsupported("TIFF field type")
            }
            let length = count * size
            let pos = length <= 4 ? p + 8 : try reader.u32(p + 8)
            _ = try reader.region(pos, length)
            return (pos, count, type)
        }

        func values(_ tag: Int, maximum: Int = 1, types: [Int] = [1, 3, 4, 13]) throws -> [Int] {
            let (start, count, type) = try field(tag, types: types, maximum: maximum)
            switch type {
            case 1: return try reader.region(start, count).map(Int.init)
            case 3: return try (0..<count).map { try reader.u16(start + 2 * $0) }
            case 4, 13: return try (0..<count).map { try reader.u32(start + 4 * $0) }
            default: throw PhotographyError.unsupported("Expected integer TIFF field")
            }
        }

        func scalar(_ tag: Int, default fallback: Int? = nil, type: Int? = nil) throws -> Int {
            if let fallback, entries[tag] == nil { return fallback }
            if let type { return try values(tag, types: [type])[0] }
            return try values(tag)[0]
        }

        func numbers(_ tag: Int, maximum: Int) throws -> [Double] {
            let (start, count, type) = try field(tag, types: [3, 4, 5], maximum: maximum)
            guard type == 5 else { return try values(tag, maximum: maximum).map(Double.init) }
            return try (0..<count).map {
                let p = start + 8 * $0
                let denominator = try reader.u32(p + 4)
                guard denominator != 0 else { throw PhotographyError.malformed("TIFF rational") }
                return try Double(reader.u32(p)) / Double(denominator)
            }
        }
    }

    func directory(_ position: Int, tags: Set<Int>) throws -> Directory {
        let n = try u16(position)
        guard position >= 8, n <= 2048 else { throw PhotographyError.malformed("TIFF directory") }
        let next = try u32(position + 2 + 12 * n)
        var entries = [Int: Int]()
        for i in 0..<n {
            let p = position + 2 + i * 12
            let tag = try u16(p)
            guard tags.contains(tag) else { continue }
            guard entries.updateValue(p, forKey: tag) == nil else {
                throw PhotographyError.malformed("Duplicate TIFF tag \(tag)")
            }
        }
        return Directory(reader: self, entries: entries, next: next)
    }
}
