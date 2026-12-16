package com.photographer.focusstack.analysis.service;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.awt.image.SinglePixelPackedSampleModel;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/**
 * Streaming, colour-aware fusion in acquisition order. The first frame fixes the canvas.
 * Only actual overlap contributes, so registering a frame cannot introduce a black border.
 */
final class AdaptiveFocusFusion implements FocusFusion.Accumulator {
    private static final int RADIUS = 5;
    private static final int WINDOW = RADIUS * 2;
    // For independent Gaussian noise, the smaller of two squared parallel differences
    // has mean 2 * (1 - 2/pi) variances. Four supported gradients give about 2.91.
    // Add this much baseline evidence to avoid choosing a single noisy exposure.
    private static final float NOISE_RESPONSE = (float) (8 * (1 - 2 / Math.PI));
    static final float RESPONSE_SCALE = 64 * (2.25f + NOISE_RESPONSE);
    static final float BASE_WEIGHT = responseWeight(NOISE_RESPONSE) - responseWeight(0);
    static final float STRONG_RESPONSE = 64;
    static final int PEAK_NEIGHBOURS = 2;
    private final int width, height;
    private final FocusRegistration registration;
    private int[] converted;
    // Shared with the optional vector kernel. Each task writes only its own rows.
    final float[] red, green, blue, weights, peak;
    // Eight saturating two-bit ages per short. Each band expands only one
    // row for scalar or SIMD updates. Pad the row so bands never share a word.
    private static final long AGE_BITS = 0x0303030303030303L;
    private static final VarHandle AGE_BYTES = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);
    final short[] peakAge;
    private final int ageStride;
    private final FocusGradients gradients;
    private final int[] guardReference;
    private final byte[] strokeReference;
    private final FocusGradients.Blend vector;
    private final Band[] bands;
    private final Executor executor;
    private int globallyAdjusted, locallyAdjusted;

    AdaptiveFocusFusion(BufferedImage first, Executor executor, int bandCount) {
        this(first, executor, bandCount, FocusGradients.INSTANCE);
    }

    AdaptiveFocusFusion(BufferedImage first, Executor executor, int bandCount, FocusGradients gradients) {
        this(first, executor, bandCount, gradients, FocusFusion.ADAPTIVE);
    }

    AdaptiveFocusFusion(BufferedImage first, Executor executor, int bandCount,
                        FocusGradients gradients, FocusFusion mode) {
        this.gradients = gradients;
        vector = gradients.blend();
        this.executor = executor;
        width = first.getWidth();
        height = first.getHeight();
        guardReference = mode == FocusFusion.ADAPTIVE_GUARDED ? first.getRGB(0, 0, width, height, null, 0, width) : null;
        strokeReference = guardReference == null ? null : new byte[guardReference.length];
        registration = mode == FocusFusion.ADAPTIVE_FIXED ? null
                : new FocusRegistration(width, height, mode == FocusFusion.ADAPTIVE_AUTO);
        int size = Math.multiplyExact(width, height);
        red = new float[size];
        green = new float[size];
        blue = new float[size];
        weights = new float[size];
        peak = new float[size];
        ageStride = Math.ceilDiv(width, 8);
        peakAge = new short[ageStride * height];
        bands = new Band[bandCount];
        Arrays.setAll(bands, i -> new Band());
    }

    static int bandCount(int height, int workers, boolean fastRaw) {
        // Vector blending leaves more of the RAW pipeline's work in the decoder.
        int share = fastRaw ? workers / 2 : workers - workers / 3;
        return Math.max(1, Math.min(height / 128, share));
    }

    static long workingBytes(int width, int height, int workers) {
        // Five floats, worst-case RGB conversion, registration pyramids (< 5/3 bytes per pixel
        // since the moving base is borrowed) and sparse registration. Count packed ages separately.
        // Each band has colour rows, local cells, window history, columns and four gradient rows.
        int rows = (RADIUS + 2) + (RADIUS + 1) + WINDOW + 1 + 4;
        // Reserve the largest band count and the additional vector strength row.
        long ageWords = Math.ceilDiv(width, 8);
        long bandBytes = (long) (rows * Integer.BYTES + Float.BYTES) * width + 8 * ageWords;
        return 26L * width * height + 2 * ageWords * height + bandBytes * bandCount(height, workers, false);
    }

    @Override
    public void add(BufferedImage image) {
        if (image.getWidth() != width || image.getHeight() != height) {
            throw new IllegalArgumentException("All frames must have identical dimensions");
        }
        int[] input = packedInput(image);
        var map = registration == null ? FocusRegistration.Mapping.IDENTITY : registration.estimate(input);
        if (registration != null && registration.locallyAdjusted()) locallyAdjusted++;
        else if (!map.equals(FocusRegistration.Mapping.IDENTITY)) globallyAdjusted++;
        float noise = noisePower(input);
        if (bands.length == 1) {
            bands[0].process(0, map, noise, input);
        } else {
            var pending = new CompletableFuture<?>[bands.length - 1];
            for (int i = 0; i < pending.length; i++) {
                int band = i;
                pending[i] = CompletableFuture.runAsync(() -> bands[band].process(band, map, noise, input), executor);
            }
            bands[pending.length].process(pending.length, map, noise, input);
            CompletableFuture.allOf(pending).join();
        }
    }

    // Borrow a dense sRGB raster only for this add(). Subimages and other colour
    // models use a single conversion buffer regardless of the number of frames.
    private int[] packedInput(BufferedImage image) {
        int[] samples = denseRgb(image);
        if (samples != null) return samples;
        if (converted == null) converted = new int[width * height];
        return image.getRGB(0, 0, width, height, converted, 0, width);
    }

    private int[] denseRgb(BufferedImage image) {
        if (image == null || image.getWidth() != width || image.getHeight() != height) return null;
        var raster = image.getRaster();
        if (image.getClass() == BufferedImage.class && image.getType() == BufferedImage.TYPE_INT_RGB
                && image.getColorModel().getColorSpace().isCS_sRGB()
                && raster.getSampleModelTranslateX() == 0 && raster.getSampleModelTranslateY() == 0
                && raster.getSampleModel() instanceof SinglePixelPackedSampleModel layout
                && layout.getScanlineStride() == width
                && raster.getDataBuffer() instanceof DataBufferInt data && data.getNumBanks() == 1
                && data.getOffset() == 0 && data.getSize() == width * height) {
            int[] samples = data.getData();
            if (samples.length == width * height) return samples;
        }
        return null;
    }

    @Override
    public int adjustedFrames() {
        return globallyAdjusted + locallyAdjusted;
    }

    @Override
    public int locallyAdjustedFrames() {
        return locallyAdjusted;
    }

    // Median absolute diagonal difference. A 2x2 mixed derivative has twice the
    // standard deviation of independent Gaussian samples. Clamp in highly textured scenes.
    private float noisePower(int[] input) {
        int[] histogram = new int[17];
        int n = 0;
        for (int y = 0; y + 1 < height; y += Math.max(2, height / 96)) {
            for (int x = 0; x + 1 < width; x += Math.max(2, width / 96)) {
                int i = y * width + x;
                int d = grey(input[i]) - grey(input[i + 1]) - grey(input[i + width]) + grey(input[i + width + 1]);
                histogram[Math.min(Math.abs(d), histogram.length - 1)]++;
                n++;
            }
        }
        int median = 0;
        for (int count = (n + 1) / 2; count > histogram[median]; median++) count -= histogram[median];
        float sigma = median / 1.349f;
        return sigma * sigma;
    }

    static short advanceAges(short word) {
        return (short) (word + (~(word & (word >>> 1)) & 0x5555));
    }

    private static int grey(int v) {
        return (54 * (v >> 16 & 255) + 183 * (v >> 8 & 255) + 19 * (v & 255) + 128) >> 8;
    }

    private void accumulate(int p, int rgb, float strength, byte[] ages, int x) {
        // Keep a soft blend around the strongest observed plane. A competing sharp
        // peak separated by more than two exposures must win before it can contribute.
        boolean distant = ages[x] > PEAK_NEIGHBOURS;
        if (distant && peak[p] >= STRONG_RESPONSE && strength <= peak[p]) return;
        if (strength > peak[p]) {
            if (distant && strength >= STRONG_RESPONSE) {
                weights[p] = red[p] = green[p] = blue[p] = 0;
            }
            ages[x] = 0;
            peak[p] = strength;
        }
        float weight = BASE_WEIGHT + responseWeight(strength);
        weights[p] += weight;
        red[p] += weight * (rgb >> 16 & 255);
        green[p] += weight * (rgb >> 8 & 255);
        blue[p] += weight * (rgb & 255);
    }

    private static float responseWeight(float strength) {
        // At most 4 * 255^2 before scaling. The eighth power leaves room for
        // thousands of weighted 8-bit values in a float. Scaling the noise response
        // to a power of two also makes equal-weight sums exact on flat frames.
        float v = (2.25f + strength) / RESPONSE_SCALE;
        float squared = v * v;
        float fourth = squared * squared;
        return fourth * fourth;
    }

    @Override
    public BufferedImage image() {
        return finish(null);
    }

    @Override
    public BufferedImage finish(BufferedImage image) {
        int[] result = denseRgb(image);
        if (result == null) {
            image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            result = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        }
        for (int i = 0; i < result.length; i++) {
            result[i] = Math.round(red[i] / weights[i]) << 16 | Math.round(green[i] / weights[i]) << 8
                    | Math.round(blue[i] / weights[i]);
        }
        if (guardReference != null) {
            int count = DoubleContours.correct(guardReference, strokeReference, result, width, height);
            System.getLogger(AdaptiveFocusFusion.class.getName()).log(System.Logger.Level.INFO,
                    "Corrected {0} pixels with the adaptive edge guard", count);
        }
        return image;
    }

    // Every band has private rolling rows. Read the halo directly from the input,
    // write disjoint output rows, then join before advancing the focus curve.
    private final class Band {
        private final byte[] ages = new byte[ageStride * 8];
        private final int[][] colors = new int[RADIUS + 2][width];
        private final int[][] cells = new int[RADIUS + 1][width];
        private final int[][] history = new int[WINDOW][width];
        private final int[] columns = new int[width];
        private final int[] horizontal = new int[width], wideHorizontal = new int[width];
        private final int[] nextWide = new int[width], verticalWide = new int[width];
        private final float[] strengths = vector == null ? null : new float[width];

        void process(int band, FocusRegistration.Mapping map, float noise, int[] input) {
            int left = 0, right = width - 1, top = 0, bottom = height - 1;
            while (map.sourceX(left, width) < 0) left++;
            while (map.sourceX(right, width) > width - 1) right--;
            while (map.sourceY(top, height) < 0) top++;
            while (map.sourceY(bottom, height) > height - 1) bottom--;
            int start = (int) ((long) band * height / bands.length);
            int end = (int) ((long) (band + 1) * height / bands.length);
            // Increment even skipped borders. A field equal to 11 receives
            // zero, all others receive one, so carries never cross a field.
            for (int p = start * ageStride; p < end * ageStride; p++) {
                peakAge[p] = advanceAges(peakAge[p]);
            }
            int from = Math.max(top, start);
            int to = Math.min(bottom + 1, end);
            if (from >= to) return;
            Arrays.fill(columns, 0);
            int begin = Math.max(top, from - RADIUS);
            if (begin > top) load(input, map, begin - 1, left, right);
            load(input, map, begin, left, right);
            if (begin < bottom) {
                load(input, map, begin + 1, left, right);
                gradients.horizontal(colors[begin % colors.length], horizontal, wideHorizontal, left, right);
            }
            for (int row = begin; row < to + RADIUS - 1; row++) {
                int[] expired = history[row % WINDOW];
                if (row >= begin + WINDOW) {
                    for (int x = left; x < right; x++) columns[x] -= expired[x];
                }
                if (row < bottom) {
                    if (row + 2 <= bottom) load(input, map, row + 2, left, right);
                    score(row, expired, left, right, top, bottom);
                }
                int y = row - RADIUS + 1;
                if (y >= from) blend(y, left, right, top, bottom, noise);
            }
        }

        private void load(int[] input, FocusRegistration.Mapping map, int y, int left, int right) {
            int[] row = colors[y % colors.length];
            if (map.equals(FocusRegistration.Mapping.IDENTITY)) {
                System.arraycopy(input, y * width, row, 0, width);
                if (registration != null) registration.correctRow(input, row, y);
                return;
            }
            double v = map.sourceY(y, height);
            int first = Math.min((int) v, height - 2);
            int fy = (int) Math.round((v - first) * 256);
            for (int x = left; x <= right; x++) {
                double u = map.sourceX(x, width);
                int start = Math.min((int) u, width - 2);
                int fx = (int) Math.round((u - start) * 256);
                int p = first * width + start;
                row[x] = FocusRegistration.sample(input, width, p, fx, fy);
            }
        }

        private void score(int y, int[] row, int left, int right, int top, int bottom) {
            int[] local = cells[y % cells.length];
            int[] before = colors[Math.max(top, y - 1) % colors.length];
            int[] after = colors[Math.min(bottom, y + 2) % colors.length];
            int[] a = colors[y % colors.length], b = colors[(y + 1) % colors.length];
            // Only the bottom row is new. Keep its horizontal contrasts for the next pair.
            // Reuse the two expired score rows as scratch until their last read below.
            gradients.horizontal(b, local, nextWide, left, right);
            gradients.fill(a, b, row, left, right + 1, 0, 0);
            gradients.fill(before, after, verticalWide, left, right + 1, 0, 0);
            for (int x = left; x < right; x++) {
                int dx = Math.min(horizontal[x], local[x]);
                int wx = Math.min(wideHorizontal[x], nextWide[x]);
                horizontal[x] = local[x];
                wideHorizontal[x] = nextWide[x];
                int dy = Math.min(row[x], row[x + 1]);
                int wy = Math.min(verticalWide[x], verticalWide[x + 1]);
                local[x] = dx * dx + dy * dy;
                row[x] = local[x] + wx * wx + wy * wy;
                columns[x] += row[x];
            }
        }

        private void blend(int y, int left, int right, int top, int bottom, float noise) {
            int offset = y * ageStride;
            for (int i = 0; i < ageStride; i++) {
                AGE_BYTES.set(ages, i * 8, Long.expand(peakAge[offset + i], AGE_BITS));
            }
            int[] rgb = colors[y % colors.length];
            if (strokeReference != null) {
                DoubleContours.keepSharpRuns(strokeReference, y * width, rgb, left, right);
            }
            int[] above = cells[Math.max(top, y - 1) % cells.length];
            int[] below = cells[Math.max(top, Math.min(y, bottom - 1)) % cells.length];
            int rows = Math.min(y + RADIUS, bottom) - Math.max(y - RADIUS, top);
            // Keep the gentle attenuation near the quantisation floor. At higher
            // noise levels measure gradient energy in units of the estimated variance.
            float variance = Math.max(1 + 0.25f * noise, noise);
            int sum = 0;
            for (int i = left; i < Math.min(left + RADIUS, right); i++) sum += columns[i];
            // Only complete windows have a common area. Keep clipped edges and tails scalar.
            int first = left + RADIUS;
            int interior = Math.max(0, right - left + 1 - WINDOW);
            int count = vector == null || rows == 0 ? 0 : interior / vector.lanes() * vector.lanes();
            int end = first + count;
            for (int x = left; x <= right; x++) {
                if (x >= first && x < end) {
                    strengths[x] = sum;
                } else {
                    float strength = 0;
                    if (rows > 0 && right > left) {
                        int l = Math.max(left, x - 1), r = Math.min(x, right - 1);
                        int cols = Math.min(x + RADIUS, right) - Math.max(x - RADIUS, left);
                        float wide = (float) sum / (rows * cols);
                        // The two weaker cells of the central 2x2 reject an edge supported
                        // only on the far side of the pixel. Normalise both windows by area.
                        int a = above[l], b = above[r], c = below[l], d = below[r];
                        float local = 0.5f * Math.min(Math.min(a + b, c + d), Math.min(a, b) + Math.min(c, d));
                        float activity = local / (local + 64 + 8 * noise);
                        // Limit bleed from the stronger side but retain a proportional
                        // response between the transitions of a broad stripe.
                        float limited = Math.min(wide, 4 * local + Math.max(64, wide / 128));
                        strength = (limited + activity * (local - limited)) / variance;
                    }
                    accumulate(y * width + x, rgb[x], strength, ages, x);
                }
                if (x >= first) sum -= columns[x - RADIUS];
                if (x + RADIUS < right) sum += columns[x + RADIUS];
            }
            if (count > 0) {
                vector.strength(first, end, above, below, strengths, rows * WINDOW, noise, variance);
                vector.accumulate(first, end, y * width, rgb, strengths, ages, AdaptiveFocusFusion.this);
            }
            for (int i = 0; i < ageStride; i++) {
                peakAge[offset + i] = (short) Long.compress((long) AGE_BYTES.get(ages, i * 8), AGE_BITS);
            }
        }
    }
}
