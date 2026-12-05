package com.photographer.focusstack.astro;

import java.math.BigInteger;
import java.util.Arrays;

/** Exact contrast variance on small connected graphs, after discarding unused sensors and grounding one sky node. */
final class SkyContrastVariance {
    private SkyContrastVariance() {}

    static String worst(int[][] laplacian, boolean[] active, int skyStart) {
        if (laplacian.length - skyStart == 1) return "0";
        int[] indices = new int[active.length];
        Arrays.fill(indices, -1);
        int n = 0;
        int ground = active.length - 1;
        for (int i = 0; i < ground; i++) if (active[i]) indices[i] = n++;
        BigInteger[][] augmented = new BigInteger[n][2 * n];
        for (int i = 0; i < ground; i++) {
            if (!active[i]) continue;
            var row = augmented[indices[i]];
            Arrays.fill(row, BigInteger.ZERO);
            for (int j = 0; j < ground; j++) if (active[j]) row[indices[j]] = BigInteger.valueOf(laplacian[i][j]);
            row[n + indices[i]] = BigInteger.ONE;
        }
        BigInteger determinant = fractionFreeInverse(augmented);
        BigInteger maximum = BigInteger.ZERO;
        for (int a = skyStart; a < ground; a++) {
            int i = indices[a];
            maximum = maximum.max(augmented[i][n+i]);
            for (int b = a + 1; b < ground; b++) {
                int j = indices[b];
                BigInteger contrast = augmented[i][n+i].add(augmented[j][n+j]).subtract(augmented[i][n+j].shiftLeft(1));
                maximum = maximum.max(contrast);
            }
        }
        BigInteger divisor = maximum.gcd(determinant);
        BigInteger denominator = determinant.divide(divisor);
        return maximum.divide(divisor) + (denominator.equals(BigInteger.ONE) ? "" : "/" + denominator);
    }

    /** Fraction-free Gauss-Jordan on [A|I]. SPD guarantees positive pivots. The right half ends at adj(A). */
    private static BigInteger fractionFreeInverse(BigInteger[][] m) {
        BigInteger previous = BigInteger.ONE;
        for (int k = 0; k < m.length; k++) {
            BigInteger pivot = m[k][k];
            if (pivot.signum() <= 0) throw new IllegalStateException("Disconnected grounded graph");
            for (int i = 0; i < m.length; i++) {
                if (i == k) continue;
                var factor = m[i][k];
                for (int j = 0; j < m[i].length; j++) {
                    if (j != k) m[i][j] = pivot.multiply(m[i][j]).subtract(factor.multiply(m[k][j])).divide(previous);
                }
                m[i][k] = BigInteger.ZERO;
            }
            previous = pivot;
        }
        return previous;
    }

    static int compare(String left, String right) {
        String[] a = left.split("/"), b = right.split("/");
        var ad = a.length == 1 ? BigInteger.ONE : new BigInteger(a[1]);
        var bd = b.length == 1 ? BigInteger.ONE : new BigInteger(b[1]);
        return new BigInteger(a[0]).multiply(bd).compareTo(new BigInteger(b[0]).multiply(ad));
    }
}
