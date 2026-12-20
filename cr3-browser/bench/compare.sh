#!/bin/sh
# Linux, Node 24, libraw-dev, and the previous npm package unpacked in $1.
set -eu
export OMP_NUM_THREADS=1
old=${1:-../alpha2}
for round in 1 2 3; do
  for name in sample eosr-iso-low; do
    file="../canon-cr3-imageio/src/test/resources/samples/$name.cr3"
    target/libraw raw "$file"
    target/libraw rgb "$file"
    if [ "$round" = 2 ]; then set -- . "$old"; else set -- "$old" .; fi
    previous=
    for dir do
      line=$(node bench/stages.mjs "$dir" "$file")
      echo "$line"
      hash=${line##* }
      if [ -n "$previous" ] && [ "$previous" != "$hash" ]; then
        echo "RGB16 mismatch for $name" >&2
        exit 1
      fi
      previous=$hash
      node bench/node.mjs "$dir/index.js" raw "$file"
    done
  done
done
