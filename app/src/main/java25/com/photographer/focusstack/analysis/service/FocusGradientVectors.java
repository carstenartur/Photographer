package com.photographer.focusstack.analysis.service;

import jdk.incubator.vector.ByteVector;
import jdk.incubator.vector.FloatVector;
import jdk.incubator.vector.IntVector;
import jdk.incubator.vector.VectorSpecies;

import static com.photographer.focusstack.analysis.service.AdaptiveFocusFusion.BASE_WEIGHT;
import static com.photographer.focusstack.analysis.service.AdaptiveFocusFusion.PEAK_NEIGHBOURS;
import static com.photographer.focusstack.analysis.service.AdaptiveFocusFusion.RESPONSE_SCALE;
import static com.photographer.focusstack.analysis.service.AdaptiveFocusFusion.STRONG_RESPONSE;
import static jdk.incubator.vector.VectorOperators.ASHR;
import static jdk.incubator.vector.VectorOperators.GE;
import static jdk.incubator.vector.VectorOperators.GT;
import static jdk.incubator.vector.VectorOperators.I2F;
import static jdk.incubator.vector.VectorOperators.LSHR;

/** Java 25 row kernels. Preserve scalar evaluation order, including rounding before each addition. */
final class FocusGradientVectors extends FocusGradients implements FocusGradients.Blend {
    private static final VectorSpecies<Integer> LANES = IntVector.SPECIES_PREFERRED;
    private static final VectorSpecies<Float> FLOATS = LANES.withLanes(float.class);
    private static final VectorSpecies<Byte> AGES = LANES.length() == 16
            ? ByteVector.SPECIES_128 : ByteVector.SPECIES_64;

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

    @Override
    Blend blend() {
        // The narrowest byte vector holds eight ages. Smaller SIMD widths still accelerate fill().
        return LANES.length() == AGES.length() ? this : null;
    }

    @Override
    public int lanes() {
        return LANES.length();
    }

    @Override
    public void strength(int from, int end, int[] above, int[] below, float[] values,
                         float area, float noise, float variance) {
        for (int x = from; x < end; x += LANES.length()) {
            var a = IntVector.fromArray(LANES, above, x - 1);
            var b = IntVector.fromArray(LANES, above, x);
            var c = IntVector.fromArray(LANES, below, x - 1);
            var d = IntVector.fromArray(LANES, below, x);
            var two = a.add(b).min(c.add(d)).min(a.min(b).add(c.min(d)));
            var local = ((FloatVector) two.convert(I2F, 0)).mul(0.5f);
            var wide = FloatVector.fromArray(FLOATS, values, x).div(area);
            var activity = local.div(local.add(64f).add(8f * noise));
            var limited = wide.min(local.mul(4f).add(wide.div(128f).max(64f)));
            limited.add(activity.mul(local.sub(limited))).div(variance).intoArray(values, x);
        }
    }

    @Override
    public void accumulate(int from, int end, int offset, int[] rgb, float[] strengths, byte[] ageRow,
                           AdaptiveFocusFusion target) {
        for (int x = from; x < end; x += LANES.length()) {
            int p = x + offset;
            var old = FloatVector.fromArray(FLOATS, target.peak, p);
            var strength = FloatVector.fromArray(FLOATS, strengths, x);
            var ages = ByteVector.fromArray(AGES, ageRow, x);
            var distant = ages.compare(GT, (byte) PEAK_NEIGHBOURS).cast(FLOATS);
            var wins = strength.compare(GT, old);
            var skip = distant.and(old.compare(GE, STRONG_RESPONSE)).andNot(wins);
            var reset = distant.and(wins).and(strength.compare(GE, STRONG_RESPONSE));
            old.blend(strength, wins).intoArray(target.peak, p);
            ages.blend((byte) 0, wins.cast(AGES)).intoArray(ageRow, x);

            var v = strength.add(2.25f).div(RESPONSE_SCALE);
            var squared = v.mul(v);
            var fourth = squared.mul(squared);
            var weight = fourth.mul(fourth).add(BASE_WEIGHT).blend(0f, skip);
            var pixels = IntVector.fromArray(LANES, rgb, x);
            var red = (FloatVector) pixels.lanewise(LSHR, 16).and(255).convert(I2F, 0);
            var green = (FloatVector) pixels.lanewise(LSHR, 8).and(255).convert(I2F, 0);
            var blue = (FloatVector) pixels.and(255).convert(I2F, 0);
            FloatVector.fromArray(FLOATS, target.weights, p).blend(0f, reset).add(weight).intoArray(target.weights, p);
            FloatVector.fromArray(FLOATS, target.red, p).blend(0f, reset).add(weight.mul(red)).intoArray(target.red, p);
            FloatVector.fromArray(FLOATS, target.green, p).blend(0f, reset).add(weight.mul(green)).intoArray(target.green, p);
            FloatVector.fromArray(FLOATS, target.blue, p).blend(0f, reset).add(weight.mul(blue)).intoArray(target.blue, p);
        }
    }
}
