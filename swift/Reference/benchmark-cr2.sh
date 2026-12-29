#!/usr/bin/env bash
# From the repository root, with Swift 5.9+ and JDK 21+ on PATH:
# bash swift/Reference/benchmark-cr2.sh /path/to/799.cr2 [/path/to/771.cr2 ...]
#
# Local smoke measurement of header parsing, fresh mosaic allocation and decoding.
# Read each input into memory before measuring. No development, file I/O or
# checksum work in the timed region. Trials -1 and 0 warm up each runtime.
# Use the same physical host and comparable load when interpreting timings.
set -euo pipefail
export LC_ALL=C
if (( $# == 0 )); then
    echo "Usage: $0 FILE.cr2 [FILE.cr2 ...]" >&2
    exit 2
fi
root=$(cd "$(dirname "$0")/../.." && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
ref="$root/swift/Reference"
src="$root/canon-cr3-imageio/src/main/java/com/photographer/focusstack/dng/imageio"
javac -proc:none -d "$work" "$src"/{Cr2Decoder,LosslessJpeg}.java "$ref/BenchmarkCR2.java"
# SWIFT_BIN may point to a matching, already built SwiftPM release directory.
if [[ -z "${SWIFT_BIN:-}" ]]; then
    swift build --package-path "$root" -c release --target Photographer -j 1 >&2
    SWIFT_BIN=$(swift build --package-path "$root" -c release --show-bin-path)
fi
swiftc -O -I "$SWIFT_BIN/Modules" "$ref/BenchmarkCR2.swift" \
    -I "$SWIFT_BIN/CPhotographerSIMD.build" "$SWIFT_BIN"/CPhotographerSIMD.build/*.o \
    "$SWIFT_BIN"/Photographer.build/*.swift.o -o "$work/swift-cr2"
java -version
swiftc --version
# Both codecs use one synchronous worker. On Linux, also constrain all
# runtime threads to the same CPU, including the JVM's collector and JIT.
pin=()
if command -v taskset >/dev/null && [[ -r /proc/self/status ]]; then
    cpu=$(awk '/^Cpus_allowed_list:/{split($2,a,/[-,]/); print a[1]}' /proc/self/status)
    pin=(taskset -c "$cpu")
    echo "CPU $cpu"
fi
for file in "$@"; do
    echo "$file"
    echo "runtime trial width height sample_fingerprint elapsed_ns"
    {
        "${pin[@]}" java -Djava.awt.headless=true -XX:ActiveProcessorCount=1 -XX:+UseSerialGC \
            -cp "$work" BenchmarkCR2 "$file"
        "${pin[@]}" "$work/swift-cr2" "$file"
    } | tee "$work/samples"
    awk '
        NR == 1 { expected = $3 ":" $4 ":" $5 }
        NF != 6 || ($3 ":" $4 ":" $5) != expected { bad = 1 }
        { count[$1]++ }
        END {
            if (bad || count["Swift"] != 7 || count["Java"] != 7) {
                print "Sensor mismatch or missing trial" > "/dev/stderr"
                exit 1
            }
        }
    ' "$work/samples"
    for runtime in Java Swift; do
        awk -v name="$runtime" '$1 == name && $2 > 0 {print $6}' "$work/samples" | \
            sort -n | awk -v name="$runtime" 'NR == 3 { printf "%s median %.3f ms (5 measured trials)\n", name, $1/1000000 }'
    done
done
