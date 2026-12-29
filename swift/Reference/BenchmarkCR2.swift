import Dispatch
import Foundation
import Photographer

// One synchronous invocation and a fresh native raster per trial.
// Hash the entire output after the clock stops, as in BenchmarkCR2.java.
@inline(never)
private func run(_ bytes: Data, trial: Int) throws {
    let start = DispatchTime.now().uptimeNanoseconds
    let image = try CR2Decoder.decode(bytes)
    let elapsed = DispatchTime.now().uptimeNanoseconds - start
    let hash = image.samples.reduce(UInt64(0xcbf29ce484222325)) { ($0 ^ UInt64($1)) &* 0x100000001b3 }
    let hex = String(hash, radix: 16)
    let padded = String(repeating: "0", count: 16 - hex.count) + hex
    print("Swift", trial, image.width, image.height, padded, elapsed)
}

let bytes = try Data(contentsOf: URL(fileURLWithPath: CommandLine.arguments[1]))
for trial in -1...5 { try run(bytes, trial: trial) }
