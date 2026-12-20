# Rice prefix test design

The offline design tool uses the Regelsuche optimization SDK 0.5.5.
Run `java -cp "$REGELSUCHE_CLASSPATH" PrefixDesign.java` with the SDK
and its dependencies on the classpath. Neither decoder ships the SDK.

Each input byte contributes cases across eight Rice widths. The design
distinguishes incomplete codes, zero, maximal and interior suffixes, and
codes ending at or before the byte boundary. Identical and strictly
dominated feature sets are removed before the cover search.

The one-million-node search returned SEARCH_LIMIT with a checked cover
of 44 features using 128, 0, 96, 254, 1, 2, 4, 8, 16, 32 and 255.
Minimality is unproven. Both implementations also test the entire table
and check that larger widths take the general path. Java uses the table
for the first row and final symbols. The Java inner loop keeps the direct
Rice reader for refills. A table lookup at that site increased the sample
JMH decode time from 172 to 198 ms. Wasm also uses the table on its
bounded residual path. Complete buffered symbols use leading-zero counts.

## Scratch reuse

Run `java -cp "$REGELSUCHE_CLASSPATH" ScratchDesign.java` with the same SDK.
The search and independent plan check require no clearing between the Java
upper halo and rotating interior, or between consumed file bytes and a live
RGB strip in Wasm. Removing the incoming red write requires resetting cell 0.
The model checks read/write order at the range level. Pixel bounds, ring
capacity and worker joins are checked separately by the decoder tests.

The full import comparison reports the largest per-round ratios for elapsed
time and peak process RSS relative to LibRaw. Each ratio uses the same input,
mode and round. A ratio above 0.8 for time or at least 1 for memory misses
the target. A passing row alone cannot qualify another mode or capture.
The isolated JVM run measures the effect of collection between imports.
