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
