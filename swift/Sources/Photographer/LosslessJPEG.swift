// Port of LosslessJpeg.java. One interleaved SOF3 scan with no restart
// intervals. The JPEG prediction grid is independent of Canon's slice grid.
struct LosslessJPEG {
    private let bytes: UnsafeRawBufferPointer
    private var cursor = 0
    private var buffer: UInt64 = 0
    private var bits = 0

    init(_ bytes: UnsafeRawBufferPointer) {
        self.bytes = bytes
    }

    private mutating func byte() throws -> Int {
        guard cursor < bytes.count else { throw PhotographyError.malformed("Truncated JPEG") }
        defer { cursor += 1 }
        return Int(bytes[cursor])
    }

    private mutating func word() throws -> Int { try byte() << 8 | byte() }

    // Do not consume a marker while looking ahead for a short Huffman code.
    @inline(__always)
    private mutating func refill(_ n: Int) {
        // At entry fewer than 16 bits remain. Append four whole bytes when
        // none is FF. The zero-byte test on the complement detects both
        // stuffed bytes and markers, which need the checked byte reader.
        if bytes.count - cursor >= 4 {
            let word = bytes.loadUnaligned(fromByteOffset: cursor, as: UInt32.self)
            let inv = ~word
            if ((inv &- 0x01010101) & ~inv & 0x80808080) == 0 {
                cursor += 4
                buffer = buffer << 32 | UInt64(UInt32(bigEndian: word))
                bits += 32
                return
            }
        }
        refillBytes(n)
    }

    private mutating func refillBytes(_ n: Int) {
        while bits < n, cursor < bytes.count {
            let b = Int(bytes[cursor])
            if b == 255 {
                guard cursor + 1 < bytes.count, bytes[cursor + 1] == 0 else { return }
                cursor += 1
            }
            cursor += 1
            buffer = buffer << 8 | UInt64(b)
            bits += 8
        }
    }

    private mutating func take(_ n: Int) throws -> Int {
        if bits < n { refill(n) }
        guard bits >= n else { throw PhotographyError.malformed("Short JPEG entropy scan") }
        bits -= n
        return Int((buffer >> bits) & ((1 << n) - 1))
    }

    private struct Table {
        var limit = [Int]()
        var offset = [Int]()
        var symbols = [Int]()
        var prefix = [Int32]()
        static let prefixBits = 13

        static func extend(_ d: Int, size: Int) -> Int {
            if size == 16 { return -32768 }
            return size > 0 && d < 1 << (size - 1) ? d + 1 - (1 << size) : d
        }

        init(_ scan: inout LosslessJPEG, fast: Bool) throws {
            let counts = try (1...16).map { _ in try scan.byte() }
            if fast { prefix = [Int32](repeating: 0, count: 1 << Self.prefixBits) }
            var code = 0
            for n in 1...16 {
                let count = counts[n - 1]
                guard code + count <= 1 << n, symbols.count + count <= 256 else {
                    throw PhotographyError.malformed("Oversubscribed JPEG Huffman table")
                }
                limit.append(code + count)
                offset.append(symbols.count - code)
                for _ in 0..<count {
                    let size = try scan.byte()
                    guard size <= 16 else { throw PhotographyError.malformed("JPEG residual size") }
                    symbols.append(size)
                    // Store the signed residual and total bits consumed for common codes.
                    let remaining = Self.prefixBits - n
                    if fast && remaining >= 0 {
                        for i in (code << remaining)..<((code + 1) << remaining) {
                            if size == 16 {
                                // Category 16 has no magnitude payload.
                                prefix[i] = Int32((-32768 << 5) | n)
                            } else if remaining >= size {
                                let d = (i >> (remaining - size)) & ((1 << size) - 1)
                                prefix[i] = Int32(Self.extend(d, size: size) << 5 | (n + size))
                            } else {
                                // Total length > prefixBits. Save the category
                                // so the caller need only read the magnitude.
                                prefix[i] = Int32((size << 5) | (n + size))
                            }
                        }
                    }
                    code += 1
                }
                code <<= 1
            }
        }
    }

    private mutating func difference(_ table: Table) throws -> Int {
        if !table.prefix.isEmpty {
            let n = Table.prefixBits
            if bits < n { refill(n) }
            if bits >= n {
                let item = Int(table.prefix[prefixIndex()])
                if item != 0 { return try consume(item) }
            }
        }
        return try slowDifference(table)
    }

    @inline(__always)
    private func prefixIndex() -> Int {
        let n = Table.prefixBits
        return Int((buffer &>> (bits &- n)) & ((1 << n) - 1))
    }

    @inline(__always)
    private mutating func consume(_ entry: Int) throws -> Int {
        let length = entry & 31
        if length <= Table.prefixBits {
            bits &-= length
            return entry >> 5
        }
        let size = entry >> 5
        bits -= length - size
        return try Table.extend(take(size), size: size)
    }

    @inline(never)
    private mutating func slowDifference(_ table: Table) throws -> Int {
        var code = 0
        for i in 0..<16 {
            code = try code * 2 + take(1)
            if code < table.limit[i] {
                let n = table.symbols[code + table.offset[i]]
                return n == 16 ? -32768 : try Table.extend(take(n), size: n)
            }
        }
        throw PhotographyError.malformed("Invalid JPEG Huffman code")
    }

    mutating func decode(width: Int, height: Int, precision: Int, canon: Bool = false,
                         row: (Int, [UInt16]) throws -> Void) throws {
        guard try word() == 0xffd8 else { throw PhotographyError.malformed("JPEG start") }
        var tables = [Int: Table]()
        var ids = [Int]()
        var markers = 0
        while cursor < bytes.count {
            let marker = try word()
            let size = try word() - 2
            let end = cursor + size
            markers += 1
            guard size >= 0, end <= bytes.count, markers <= 128 else {
                throw PhotographyError.malformed("JPEG segment length or count")
            }
            switch marker {
            case 0xffc3:
                let depth = try byte(), rows = try word(), columns = try word(), channels = try byte()
                guard ids.isEmpty, depth == precision, rows == height, columns * channels == width,
                      (1...4).contains(channels), !canon || channels == 2 || channels == 4 else {
                    throw PhotographyError.unsupported("JPEG sample geometry")
                }
                for _ in 0..<channels {
                    let id = try byte()
                    guard !ids.contains(id), try byte() == 17, try byte() == 0 else {
                        throw PhotographyError.unsupported("JPEG component or sampling")
                    }
                    ids.append(id)
                }
            case 0xffc4:
                while cursor < end {
                    let id = try byte()
                    guard id < 4, tables[id] == nil else {
                        throw PhotographyError.unsupported("JPEG Huffman table ID")
                    }
                    tables[id] = try Table(&self, fast: width * height >= 4096)
                }
            case 0xffda:
                guard !ids.isEmpty, try byte() == ids.count else {
                    throw PhotographyError.malformed("JPEG scan components")
                }
                var scan = [Table]()
                for id in ids {
                    let component = try byte(), selector = try byte()
                    guard component == id, selector & 15 == 0, let table = tables[selector >> 4] else {
                        throw PhotographyError.unsupported("JPEG component or table order")
                    }
                    scan.append(table)
                }
                let mode = try byte(), spectral = try byte(), shift = try byte()
                guard (1...7).contains(mode), spectral == 0, shift < precision, cursor == end else {
                    throw PhotographyError.unsupported("JPEG predictor or point transform")
                }
                try reconstruct(width: width, height: height, precision: precision, scan: scan,
                                mode: mode, shift: shift, row: row)
                guard bits < 8, try word() == 0xffd9 else {
                    throw PhotographyError.malformed("Missing JPEG end marker")
                }
                return
            case 0xfffe, 0xffe0...0xffef: cursor = end
            default: throw PhotographyError.unsupported("JPEG marker \(marker)")
            }
            guard cursor == end else { throw PhotographyError.malformed("JPEG segment size") }
        }
        throw PhotographyError.malformed("Missing JPEG scan")
    }

    // Predictor 1 uses the previous sample of each component, except at
    // the left edge where the first sample in the previous row is used.
    // Canon can declare separate tables with identical codebooks. Keep
    // just one hot lookup range when their fast entries agree. Longer
    // codes always use the current component's complete table.
    private mutating func horizontal(width: Int, height: Int, precision: Int, scan: [Table],
                                     row: (Int, [UInt16]) throws -> Void) throws {
        let n = Table.prefixBits
        let shared = scan.dropFirst().allSatisfy { $0.prefix == scan[0].prefix }
        let prefix = shared ? scan[0].prefix : scan.flatMap(\.prefix)
        let step = scan.count
        let channelMask = shared ? 0 : step - 1
        let mask = (1 << precision) - 1
        var line = [UInt16](repeating: UInt16(1 << (precision - 1)), count: width)
        try prefix.withUnsafeBufferPointer { lookup in
            for y in 0..<height {
                try Task.checkCancellation()
                try line.withUnsafeMutableBufferPointer { output in
                    for x in 0..<width {
                        if bits < n { refill(n) }
                        let base = (x & channelMask) << n
                        let entry = bits >= n ? Int(lookup[base + prefixIndex()]) : 0
                        let residual = try entry == 0
                            ? slowDifference(scan[x & (step - 1)]) : consume(entry)
                        let previous = Int(output[x < step ? x : x - step])
                        output[x] = UInt16(truncatingIfNeeded: (previous &+ residual) & mask)
                    }
                }
                try row(y, line)
            }
        }
    }

    private mutating func reconstruct(width: Int, height: Int, precision: Int, scan: [Table],
                                      mode: Int, shift: Int,
                                      row: (Int, [UInt16]) throws -> Void) throws {
        let step = scan.count
        if mode == 1, shift == 0, step.nonzeroBitCount == 1, scan.allSatisfy({ !$0.prefix.isEmpty }) {
            return try horizontal(width: width, height: height, precision: precision, scan: scan, row: row)
        }
        let midpoint = 1 << (precision - shift - 1)
        let mask = (1 << precision) - 1
        var previous = [UInt16](repeating: 0, count: width)
        var current = [UInt16](repeating: 0, count: width)
        for y in 0..<height {
            try Task.checkCancellation()
            for x in 0..<width {
                let a = x < step ? midpoint : Int(current[x - step]) >> shift
                let prediction: Int
                if y == 0 || (mode == 1 && x >= step) {
                    prediction = a
                } else {
                    let b = Int(previous[x]) >> shift
                    let c = x < step ? midpoint : Int(previous[x - step]) >> shift
                    switch x < step ? 2 : mode {
                    case 2: prediction = b
                    case 3: prediction = c
                    case 4: prediction = a + b - c
                    case 5: prediction = a + ((b - c) >> 1)
                    case 6: prediction = b + ((a - c) >> 1)
                    default: prediction = (a + b) >> 1
                    }
                }
                let value = try prediction + difference(scan[x % step])
                current[x] = UInt16((value << shift) & mask)
            }
            try row(y, current)
            swap(&current, &previous)
        }
    }
}
