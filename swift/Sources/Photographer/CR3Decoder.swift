import Dispatch
import Foundation

/// Native 14-bit Canon CRX still photographs. No preview fallback or pixel normalization.
/// Container and calibration logic follow Photographer's Cr3Parser, Iad1Box and Cr3ColorData.
public enum CR3Decoder {
    public struct Metadata: Sendable {
        public let width: Int
        public let height: Int
        public let pattern: BayerPattern
        public let activeArea: PixelRect?
        public let gains: RGBGains?
        public let blackLevel: UInt16
        public let whiteLevel: UInt16
        public let bitsPerSample = 14
    }

    public static func decode(_ data: Data) throws -> RawImage {
        try decode(data, maxWorkers: min(4, ProcessInfo.processInfo.activeProcessorCount))
    }

    /// The complete native raster is the only full-size allocation. Decode
    /// into its final storage, including the SIMD plane interleave.
    public static func decode(_ data: Data, maxWorkers: Int) throws -> RawImage {
        guard maxWorkers > 0 else { throw PhotographyError.invalidDimensions }
        try Task.checkCancellation()
        return try data.withUnsafeBytes { bytes in
            let file = try CR3Still(bytes)
            let info = file.metadata
            let planes = try file.planes()
            var samples = [UInt16](repeating: 0, count: info.width * info.height)
            try samples.withUnsafeMutableBufferPointer { out in
                try read(planes, info.height, maxWorkers, blockRows: 128) { y, fill in
                    let first = y * info.width
                    try fill(.init(rebasing: out[first..<(first + info.width)]))
                }
            }
            return try RawImage(
                width: info.width, height: info.height, bitsPerSample: info.bitsPerSample, samples: samples,
                pattern: info.pattern, blackLevel: info.blackLevel, whiteLevel: info.whiteLevel,
                activeArea: info.activeArea, gains: info.gains
            )
        }
    }

    /// The serial overload does no speculative work. Consumer callbacks in
    /// both modes run on the calling thread, in increasing sensor y order.
    public static func decodeRows(
        _ data: Data, _ consume: (Metadata, Int, [UInt16]) throws -> Void
    ) throws {
        try decodeRows(data, maxWorkers: 1, consume)
    }

    /// Parallel workers can prefetch up to 64 sensor rows. Discard partial
    /// output if the producer or the consumer throws.
    public static func decodeRows(
        _ data: Data, maxWorkers: Int, _ consume: (Metadata, Int, [UInt16]) throws -> Void
    ) throws {
        guard maxWorkers > 0 else { throw PhotographyError.invalidDimensions }
        try Task.checkCancellation()
        try data.withUnsafeBytes { bytes in
            let file = try CR3Still(bytes)
            let streams = try file.planes()
            var row = [UInt16](repeating: 0, count: file.metadata.width)
            try read(streams, file.metadata.height, maxWorkers, blockRows: 64) { y, fill in
                try row.withUnsafeMutableBufferPointer { try fill($0) }
                try consume(file.metadata, y, row)
            }
        }
    }

    private typealias Fill = (UnsafeMutableBufferPointer<UInt16>) throws -> Void

    private static func read(
        _ streams: [CR3Plane], _ height: Int, _ limit: Int, blockRows: Int,
        _ emit: (Int, Fill) throws -> Void
    ) throws {
        let count = min(limit, streams.count)
        let half = streams.count / 2
        let workers = count == 1 ? [] : (0..<count).map { worker in
            PlaneWorker(stride(from: worker, to: streams.count, by: count).map { streams[$0] })
        }
        // Whole-raster decoding trades the smaller UInt16 prefetch buffers
        // for fewer joins. Streaming retains its original read-ahead limit.
        let block = workers.isEmpty ? 1 : blockRows
        for first in stride(from: 0, to: height, by: block) {
            try Task.checkCancellation()
            let end = min(first + block, height)
            if !workers.isEmpty {
                // Synchronous barrier. The input Data and every borrowed subband
                // remain alive until all workers have completed, even on error.
                DispatchQueue.concurrentPerform(iterations: count) { index in
                    workers[index].run(rows: (end - first) / 2)
                }
                for worker in workers {
                    if let failure = worker.failure { throw failure }
                }
            }
            for y in first..<end {
                try Task.checkCancellation()
                let start = (y & 1) * half
                try emit(y) { row in
                    for i in stride(from: start, to: start + half, by: 2) {
                        let a = streams[i], b = streams[i + 1]
                        if workers.isEmpty {
                            try a.read()
                            try b.read()
                        }
                        a.merge(with: b, offset: workers.isEmpty ? nil : (y - first) / 2, into: row)
                    }
                }
            }
        }
    }
}

// One exclusive owner per stream. The partition is fixed for the whole decode.
// Only its owner mutates a plane during concurrentPerform. The caller reads
// failures and merges buffers after the barrier and before starting another.
private final class PlaneWorker: @unchecked Sendable {
    private let planes: [CR3Plane]
    private(set) var failure: Error?

    init(_ planes: [CR3Plane]) { self.planes = planes }

    func run(rows: Int) {
        do {
            for plane in planes { try plane.prefetch(rows) }
        } catch { failure = error }
    }
}

/// All borrowed buffers below live exclusively within the synchronous withUnsafeBytes scope.
/// Every fixed-offset field is read from an already length-checked containing record.
struct CR3Bytes {
    let raw: UnsafeRawBufferPointer
    var count: Int { raw.count }

    func slice(_ offset: Int, _ length: Int) throws -> Self {
        guard offset >= 0, length >= 0, offset <= count - length else {
            throw PhotographyError.malformed("CR3 byte range outside its parent")
        }
        return Self(raw: .init(rebasing: raw[offset..<(offset + length)]))
    }

    func u16(_ i: Int) -> Int { Int(UInt16(bigEndian: raw.loadUnaligned(fromByteOffset: i, as: UInt16.self))) }
    func u32(_ i: Int) -> Int { Int(UInt32(bigEndian: raw.loadUnaligned(fromByteOffset: i, as: UInt32.self))) }
    func le16(_ i: Int) -> Int { Int(UInt16(littleEndian: raw.loadUnaligned(fromByteOffset: i, as: UInt16.self))) }
    func le32(_ i: Int) -> Int { Int(UInt32(littleEndian: raw.loadUnaligned(fromByteOffset: i, as: UInt32.self))) }
    func u64(_ i: Int) throws -> Int {
        let n = UInt64(bigEndian: raw.loadUnaligned(fromByteOffset: i, as: UInt64.self))
        guard let value = Int(exactly: n) else { throw PhotographyError.malformed("CR3 integer overflow") }
        return value
    }
}

private struct CR3Box {
    let name: String
    let body: CR3Bytes
    let offset: Int
}

private extension CR3Bytes {
    func boxes(after start: Int = 0) throws -> [CR3Box] {
        var offset = start
        var boxes: [CR3Box] = []
        guard start <= count else { throw PhotographyError.malformed("Short CR3 box") }
        while offset < count {
            guard count - offset >= 8, boxes.count < 4096 else {
                throw PhotographyError.malformed("Invalid CR3 box list")
            }
            let size = u32(offset)
            let header = size == 1 ? 16 : 8
            guard count - offset >= header else { throw PhotographyError.malformed("Short CR3 box header") }
            let extent = size == 1 ? try u64(offset + 8) : (size == 0 ? count - offset : size)
            let name = String(decoding: raw[(offset + 4)..<(offset + 8)], as: UTF8.self)
            let data = try slice(offset + header, extent - header)
            boxes.append(CR3Box(name: name, body: data, offset: offset + header))
            offset += extent
        }
        return boxes
    }
}

private extension Array where Element == CR3Box {
    func single(_ name: String) throws -> CR3Bytes? {
        var value: CR3Bytes?
        for box in self where box.name == name {
            guard value == nil else { throw PhotographyError.malformed("Duplicate \(name) box") }
            value = box.body
        }
        return value
    }

    func required(_ name: String, _ minimum: Int = 0) throws -> CR3Bytes {
        guard let data = try single(name), data.count >= minimum else {
            throw PhotographyError.malformed("Missing or short \(name) box")
        }
        return data
    }

    // Only the single-sample, single-chunk still-image layout is admitted here.
    func sample(in file: CR3Bytes, media: [CR3Box]) throws -> CR3Bytes {
        let sizes = try required("stsz", 12)
        guard sizes.u32(0) == 0, sizes.u32(8) == 1 else {
            throw PhotographyError.unsupported("CR3 multi-sample track")
        }
        let length = sizes.u32(4) == 0 ? try sizes.slice(12, 4).u32(0) : sizes.u32(4)
        let short = try single("stco"), long = try single("co64")
        guard (short == nil) != (long == nil), let table = short ?? long,
              table.count >= (short == nil ? 16 : 12), table.u32(0) == 0, table.u32(4) == 1 else {
            throw PhotographyError.malformed("Invalid CR3 chunk table")
        }
        if let mapping = try single("stsc") {
            guard mapping.count >= 20, mapping.u32(0) == 0, mapping.u32(4) == 1,
                  mapping.u32(8) == 1, mapping.u32(12) == 1, mapping.u32(16) == 1 else {
                throw PhotographyError.unsupported("CR3 chunk mapping")
            }
        }
        let offset = short == nil ? try table.u64(8) : table.u32(8)
        guard length > 0, media.contains(where: {
            offset >= $0.offset && offset - $0.offset <= $0.body.count - length
        }) else { throw PhotographyError.malformed("CR3 sample outside mdat") }
        return try file.slice(offset, length)
    }

    /// CCTP labels the full image separately from the small raw and dual-pixel tracks.
    func sensorTrack() throws -> Int? {
        let uuid: [UInt8] = [0x85, 0xc0, 0xb6, 0x87, 0x82, 0x0f, 0x11, 0xe0,
                            0x81, 0x11, 0xf4, 0xce, 0x46, 0x2b, 0x6a, 0x48]
        var track: Int?
        for box in self where box.name == "uuid" && box.body.raw.prefix(16).elementsEqual(uuid) {
            guard let cctp = try box.body.boxes(after: 16).single("CCTP") else { continue }
            for child in try cctp.boxes(after: 12) where child.name == "CCDT" {
                guard child.body.count >= 16 else { throw PhotographyError.malformed("Truncated CCDT") }
                if try child.body.u64(0) == 0 {
                    guard track == nil else { throw PhotographyError.unsupported("Multiple primary tracks") }
                    track = child.body.u32(12)
                }
            }
            guard track != nil else { throw PhotographyError.unsupported("No full-resolution CR3 track") }
        }
        return track
    }

    func activeArea(width: Int, height: Int) throws -> PixelRect? {
        guard let cdi = try single("CDI1"), let area = try cdi.boxes(after: 4).single("IAD1"),
              area.count >= 48 else { return nil }
        let x = area.u16(40), y = area.u16(42)
        let right = Swift.min(area.u16(44) + 1, width), bottom = Swift.min(area.u16(46) + 1, height)
        guard right > x, bottom > y, right > 1 || bottom > 1 else { return nil }
        return PixelRect(x: x, y: y, width: right - x, height: bottom - y)
    }
}

struct CR3Still {
    let metadata: CR3Decoder.Metadata
    let sample: CR3Bytes
    let tileWidth: Int
    let headerSize: Int
    let adaptive: Bool
    let wavelet: Bool

    init(_ raw: UnsafeRawBufferPointer) throws {
        let file = CR3Bytes(raw: raw)
        let boxes = try file.boxes()
        let ftyp = try boxes.required("ftyp", 8)
        let brand = 0x63727820 // "crx "
        guard ftyp.count <= 1032, ftyp.u32(0) == brand ||
                stride(from: 8, through: ftyp.count - 4, by: 4).contains(where: { ftyp.u32($0) == brand }) else {
            throw PhotographyError.unsupported("Expected a CR3 file")
        }
        let movie = try boxes.required("moov").boxes()
        let media = boxes.filter { $0.name == "mdat" }
        let primary = try movie.sensorTrack()
        var candidate: (CR3Bytes, [CR3Box], CR3Bytes)?
        var color: CR3Color?
        for (index, track) in movie.filter({ $0.name == "trak" }).enumerated() {
            let mdia = try track.body.boxes().required("mdia")
            let table = try mdia.boxes().required("minf").boxes().required("stbl").boxes()
            guard let desc = try table.single("stsd"), desc.count >= 8 else { continue }
            guard desc.u32(0) == 0, desc.u32(4) == 1 else {
                throw PhotographyError.unsupported("CR3 sample descriptions")
            }
            let entries = try desc.boxes(after: 8)
            guard entries.count == 1, let entry = entries.first else {
                throw PhotographyError.malformed("Invalid CR3 sample description")
            }
            if entry.name == "CTMD" {
                color = try CR3Color.read(table.sample(in: file, media: media))
            } else if entry.name == "CRAW", primary == nil || primary == index + 1 {
                let children = try entry.body.boxes(after: 82)
                if children.contains(where: { $0.name == "JPEG" || $0.name == "jpeg" }) { continue }
                let cmp = try children.required("CMP1", 33)
                guard candidate == nil else { throw PhotographyError.unsupported("Ambiguous CR3 sensor track") }
                candidate = (cmp, children, try table.sample(in: file, media: media))
            }
        }
        guard let (cmp, children, data) = candidate else { throw PhotographyError.unsupported("Missing CR3 sensor") }
        let width = cmp.u32(8), height = cmp.u32(12)
        let patterns: [BayerPattern] = [.rggb, .grbg, .gbrg, .bggr]
        let cfa = Int(cmp.raw[25] & 15)
        tileWidth = cmp.u32(16)
        wavelet = cmp.raw[26] == 3
        adaptive = cmp.u16(4) == 0x200
        guard cmp.raw[24] == 14, cmp.raw[25] >> 4 == 4, cfa < patterns.count,
              cmp.raw[26] == 0 || wavelet, cmp.raw[32] & 0x80 == 0,
              cmp.u16(4) == 0x100 || (adaptive && wavelet && cmp.raw[27] & 0x80 == 0) else {
            throw PhotographyError.unsupported("CRX compression profile")
        }
        guard (2...65534).contains(width), (2...65534).contains(height), width * height <= 100_000_000,
              width % 2 == 0, height % 2 == 0, cmp.u32(20) == height,
              tileWidth > 0, tileWidth <= width, tileWidth % 2 == 0,
              (width + tileWidth - 1) / tileWidth <= 16 else { throw PhotographyError.invalidDimensions }
        if wavelet && (height < 16 || tileWidth < 16 ||
                       (width != tileWidth && (adaptive || width != 2 * tileWidth))) {
            throw PhotographyError.unsupported("CRX wavelet geometry")
        }
        headerSize = cmp.u32(28)
        sample = data
        metadata = CR3Decoder.Metadata(
            width: width, height: height, pattern: patterns[cfa],
            activeArea: try children.activeArea(width: width, height: height), gains: color?.gains,
            blackLevel: color?.black ?? 0, whiteLevel: color?.white ?? 16383
        )
    }
}

// CTMD records are little endian. Only the bounded ColorData field is needed from the MakerNote.
private struct CR3Color {
    let gains: RGBGains
    let black: UInt16
    let white: UInt16

    static func read(_ data: CR3Bytes) throws -> Self? {
        var offset = 0
        while data.count - offset >= 12 {
            let size = data.le32(offset)
            guard size >= 12, size <= data.count - offset else { return nil }
            if data.le16(offset + 4) == 8 {
                var block = offset + 12
                while offset + size - block >= 8 {
                    let length = data.le32(block)
                    guard length >= 8, length <= offset + size - block else { return nil }
                    if data.le32(block + 4) == 0x927c {
                        return try colorData(data.slice(block + 8, length - 8))
                    }
                    block += length
                }
            }
            offset += size
        }
        return nil
    }

    private static func colorData(_ tiff: CR3Bytes) throws -> Self? {
        guard tiff.count >= 8, tiff.le32(0) == 0x002a4949 else { return nil }
        let ifd = tiff.le32(4)
        guard ifd <= tiff.count - 2 else { return nil }
        let count = tiff.le16(ifd)
        guard count <= (tiff.count - ifd - 2) / 12 else { return nil }
        for i in 0..<count {
            let entry = ifd + 2 + i * 12
            guard tiff.le16(entry) == 0x4001, tiff.le16(entry + 2) == 3 else { continue }
            let words = tiff.le32(entry + 4), start = tiff.le32(entry + 8)
            guard words > 0, words * 2 <= tiff.count - start else { return nil }
            func word(_ index: Int) -> Int { tiff.le16(start + 2 * index) }
            let gain: Int, black: Int
            switch word(0) {
            case 16...19: (gain, black) = (71, 792)
            case 32, 33: (gain, black) = (85, 806)
            case 48: (gain, black) = (105, 636)
            case 65: (gain, black) = (105, 656)
            default: return nil
            }
            guard words > black + 5 else { return nil }
            let white = word(black + 5)
            guard white <= 16383, (0..<4).allSatisfy({ word(gain + $0) > 0 && word(black + $0) < white }) else {
                return nil
            }
            let green = Double(word(gain + 1) + word(gain + 2)) / 2
            let average = (0..<4).reduce(0) { $0 + word(black + $1) } / 4
            let gains = RGBGains(red: Double(word(gain)) / green, green: 1, blue: Double(word(gain + 3)) / green)
            return Self(gains: gains, black: UInt16(average), white: UInt16(white))
        }
        return nil
    }
}
