#!/bin/sh
set -eu
export OMP_NUM_THREADS=1
for i in 1 2 3; do
  for f in sample eosr-iso-low; do
    file="../canon-cr3-imageio/src/test/resources/samples/$f.cr3"
    for engine in "$@"; do
      for mode in raw rgb preview neutral; do
        if [ "$engine" = "../baseline/index.js" ] && [ "$mode" = neutral ]; then continue; fi
        if [ "$engine" = libraw ]; then
          case "$mode" in raw|rgb) target/libraw "$mode" "$file";; esac
        else
          node bench/node.mjs "$engine" "$mode" "$file"
        fi
      done
    done
  done
done
