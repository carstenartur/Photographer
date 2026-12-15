package com.photographer.focusstack.analysis.service;

import jdk.incubator.vector.IntVector;
import jdk.incubator.vector.VectorSpecies;

import static jdk.incubator.vector.VectorOperators.ASHR;
import static jdk.incubator.vector.VectorOperators.LSHR;

/** Optional Java 25 kernel. All channels and intermediate values are signed 32-bit integers. */
final class FocusGradientVectors extends FocusGradients {
    private static final VectorSpecies<Integer> LANES = IntVector.SPECIES_PREFERRED;

    @Override
    void fill(int[] a, int[] b, int[] result, int start, int end, int offsetA, int offsetB) {
        int x = start;
        for (; x <= end - LANES.length(); x += LANES.length()) {
            var first = IntVector.fromArray(LANES, a, x + offsetA);
            var second = IntVector.fromArray(LANES, b, x + offsetB);
            var r = first.lanewise(LSHR, 16).and(255).sub(second.lanewise(LSHR, 16).and(255));
            var g = first.lanewise(LSHR, 8).and(255).sub(second.lanewise(LSHR, 8).and(255));
            var blue = first.and(255).sub(second.and(255));
            var luminance = r.mul(54).add(g.mul(183)).add(blue.mul(19)).abs().add(128).lanewise(LSHR, 8);
            var colour = r.abs().max(g.abs()).max(blue.abs());
            // For a negative numerator the non-negative luminance wins either rounding rule.
            luminance.max(colour.sub(6).lanewise(ASHR, 1)).intoArray(result, x);
        }
        super.fill(a, b, result, x, end, offsetA, offsetB);
    }
}
