package com.photographer.focusstack.analysis.service;

/** Colour-aware contrast along a row, with the same scalar rule at clipped edges and SIMD tails. */
class FocusGradients {
    static final FocusGradients INSTANCE = load();

    private static FocusGradients load() {
        if (Runtime.version().feature() == 25 && ModuleLayer.boot().findModule("jdk.incubator.vector").isPresent()) {
            try {
                return Class.forName("com.photographer.focusstack.analysis.service.FocusGradientVectors")
                        .asSubclass(FocusGradients.class).getDeclaredConstructor().newInstance();
            } catch (ClassNotFoundException | LinkageError unavailable) {
                // A build without the optional Java 25 kernel still supports adaptive fusion.
            } catch (ReflectiveOperationException error) {
                throw new ExceptionInInitializerError(error);
            }
        }
        return new FocusGradients();
    }

    /** Optional kernel for full windows. The strength pass replaces the window sums in place. */
    interface Blend {
        int lanes();
        void strength(int from, int end, int[] above, int[] below, float[] values,
                      float area, float noise, float variance);
        void accumulate(int from, int end, int offset, int[] rgb, float[] strengths, byte[] ageRow,
                        AdaptiveFocusFusion target);
    }

    Blend blend() {
        return null;
    }

    final void horizontal(int[] rgb, int[] narrow, int[] wide, int left, int right) {
        if (right <= left) return;
        fill(rgb, rgb, narrow, left, right, 0, 1);
        wide[left] = contrast(rgb[left], rgb[Math.min(left + 2, right)]);
        wide[right - 1] = contrast(rgb[Math.max(right - 2, left)], rgb[right]);
        fill(rgb, rgb, wide, left + 1, right - 1, -1, 2);
    }

    void fill(int[] a, int[] b, int[] result, int start, int end, int offsetA, int offsetB) {
        for (int x = start; x < end; x++) {
            result[x] = contrast(a[x + offsetA], b[x + offsetB]);
        }
    }

    // Keep an isoluminant edge visible, but attenuate colour-only noise.
    static int contrast(int a, int b) {
        int r = (a >> 16 & 255) - (b >> 16 & 255);
        int g = (a >> 8 & 255) - (b >> 8 & 255);
        int blue = (a & 255) - (b & 255);
        int luminance = (Math.abs(54 * r + 183 * g + 19 * blue) + 128) >> 8;
        int colour = Math.max(Math.abs(r), Math.max(Math.abs(g), Math.abs(blue)));
        return Math.max(luminance, (colour - 6) / 2);
    }
}
