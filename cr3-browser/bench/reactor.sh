#!/bin/sh
# Linux, after Maven verify with -Pbrowser. Run from cr3-browser.
set -eu
export OMP_NUM_THREADS=1
cp="target:$(cat target/jvm-classpath)"
javac -proc:none -cp "$cp" -d target bench/Measure.java
cc -O2 bench/libraw.c -o target/libraw $(pkg-config --cflags --libs libraw)
echo "engine mode dimensions ms peakMiB"
for file in "${@:-../canon-cr3-imageio/src/test/resources/samples/sample.cr3}"; do
  echo "# $file"
  for mode in raw rgb preview; do
    java -Xmx1500m -cp "$cp" Measure "$mode" "$file" >target/measure.log
    grep '^Java ' target/measure.log
    node bench/node.mjs target/npm/index.js "$mode" "$file"
    if [ "$mode" != preview ]; then target/libraw "$mode" "$file"; fi
  done
done
