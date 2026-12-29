import Dispatch
import Foundation
import Glibc
import Photographer

// Linux process probe for benchmark-cr3.py. Include worker CPU time.
private func cpuTime() -> Int {
    var now = timespec()
    precondition(clock_gettime(CLOCK_PROCESS_CPUTIME_ID, &now) == 0)
    return now.tv_sec * 1_000_000_000 + now.tv_nsec
}

private func memoryKiB(_ field: String) throws -> Int {
    let status = try String(contentsOfFile: "/proc/self/status", encoding: .utf8)
    for line in status.split(separator: "\n") where line.hasPrefix(field) {
        if let n = Int(line.split(whereSeparator: { $0.isWhitespace })[1]) { return n }
    }
    fatalError("Missing " + field)
}

@inline(never)
private func run(_ bytes: Data, workers: Int, trial: Int) throws {
    let cpuStart = cpuTime()
    let start = DispatchTime.now().uptimeNanoseconds
    #if BASELINE
        let image = try CR3Decoder.decode(bytes)
    #else
        let image = try CR3Decoder.decode(bytes, maxWorkers: workers)
    #endif
    let elapsed = DispatchTime.now().uptimeNanoseconds - start
    let cpu = cpuTime() - cpuStart
    precondition(image.samples.count == image.width * image.height)
    let hash = image.samples.reduce(UInt64(0xcbf29ce484222325)) { ($0 ^ UInt64($1)) &* 0x100000001b3 }
    let hex = String(hash, radix: 16)
    let padded = String(repeating: "0", count: 16 - hex.count) + hex
    print(trial, image.width, image.height, padded, elapsed, cpu, try memoryKiB("VmHWM:"))
}

let workers = Int(CommandLine.arguments[2])!
let warmup = Int(CommandLine.arguments[3])!
let trials = Int(CommandLine.arguments[4])!
let bytes = try Data(contentsOf: URL(fileURLWithPath: CommandLine.arguments[1]))
print(try memoryKiB("VmRSS:"))
for trial in (1 - warmup)...trials {
    try run(bytes, workers: workers, trial: trial)
}
