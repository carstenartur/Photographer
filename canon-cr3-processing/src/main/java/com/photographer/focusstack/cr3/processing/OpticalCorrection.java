package com.photographer.focusstack.cr3.processing;

import com.photographer.focusstack.cr3.raw.Cr3Workers;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.awt.image.WritableRaster;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Centered rectilinear lens calibration at one focal length, aperture and focus distance.
 * The PTLens polynomial maps ideal coordinates back into the source. The red and blue
 * scale factors describe constant lateral chromatic aberration relative to green. The
 * PA polynomial describes source illumination relative to the center. See the
 * <a href="https://lensfun.github.io/manual/latest/group__Lens.html">published models</a>.
 * All coefficients are dimensionless. Identity uses zero polynomial coefficients and
 * unit red and blue scales.
 */
public record OpticalCorrection(double a, double b, double c, double redScale, double blueScale,
                                double k1, double k2, double k3, double radiusScale) {
    /** Original short-side normalization for the packaged profiles. */
    public OpticalCorrection(double a, double b, double c, double redScale, double blueScale,
                             double k1, double k2, double k3) {
        this(a, b, c, redScale, blueScale, k1, k2, k3, 1);
    }

    public OpticalCorrection {
        if (!Double.isFinite(radiusScale) || radiusScale <= 0 || !Double.isFinite(a) || !Double.isFinite(b) || !Double.isFinite(c)
                || !Double.isFinite(k1) || !Double.isFinite(k2) || !Double.isFinite(k3)
                || !Double.isFinite(redScale) || redScale <= 0
                || !Double.isFinite(blueScale) || blueScale <= 0) {
            throw new IllegalArgumentException("Invalid radial lens coefficients");
        }
    }

    /**
     * Conservatively estimates extra heap for one complete optical remap. This includes
     * the scratch output channel, radial lookup tables and axes, first-use sRGB
     * tables, a generic raster's write row and fixed-size working tiles for the actual
     * worker count. The caller's existing RGB storage is excluded.
     *
     * @param width complete developed image width
     * @param height complete developed image height
     * @param bits unsigned sample precision, either 8 or 16
     * @param maxWorkers worker limit, or zero to use the available processors
     * @return conservative additional bytes for decoder memory planning
     */
    public static long estimatedWorkspaceBytes(int width, int height, int bits, int maxWorkers) {
        if (width < 1 || height < 1 || (bits != 8 && bits != 16)) {
            throw new IllegalArgumentException("Expected positive RGB dimensions and 8- or 16-bit samples");
        }
        int workers = Cr3Workers.count(maxWorkers, Pixels.maxStripes(width, height));
        if (width < 2 || height < 2) return 0;
        long plane = (long) Math.multiplyExact(width, height) * (bits / Byte.SIZE);
        long tables = Double.BYTES * (2L * (Frame.INTERVALS + 2) + width + height + 65536 + 256)
                + Srgb16Encoder.TABLE_BYTES;
        long writeRow = (long) Integer.BYTES * width;
        // Tile padding covers its array/object headers and the worker references. The
        // remaining allowance covers the fixed lookup/axis/output array headers.
        return plane + tables + writeRow + workers * Tile.RESERVED_BYTES + 4096;
    }

    /**
     * Correct a complete, exclusively owned active-area development at its original dimensions.
     * Output pixels sample the largest centered valid field up to the input scale that
     * preserves the source sampling density on axis. Rotation
     * or mirroring about the image center commutes with these radial models. Crop and
     * subsampling requests should be applied to the result.
     *
     * <p>Each bilinear source tap is shaded in linear light before interpolation. Each band
     * is resampled once and committed before starting the next. Dense even-sized sRGB16 images use
     * two strips of pending rows. Other layouts keep a single scratch plane.</p>
     *
     * @param image developed RGB image with three unsigned 8- or 16-bit samples
     * @param srgb whether the samples use the sRGB transfer function
     * @param maxWorkers worker limit, or zero to use the available processors
     * @return the corrected image, reusing the input storage
     */
    public BufferedImage applyToOwned(BufferedImage image, boolean srgb, int maxWorkers) {
        return applyToOwned(image, srgb, maxWorkers, 1);
    }

    /**
     * Apply geometry and color-channel registration, scaling only the optical shading gain.
     * A strength of zero keeps scene brightness and one applies the complete calibrated gain.
     * The valid image field is determined from the full calibration at every strength, so
     * bracketing the amount of shading correction never moves the subject.
     *
     * @param image complete, exclusively owned RGB development
     * @param srgb whether the source samples use the sRGB transfer function
     * @param maxWorkers maximum worker count, or zero for automatic selection
     * @param shadingStrength fraction of the calibrated gain above or below unity, from zero to one
     * @return the input image after correction
     */
    public BufferedImage applyToOwned(BufferedImage image, boolean srgb, int maxWorkers, double shadingStrength) {
        if (!Double.isFinite(shadingStrength) || shadingStrength < 0 || shadingStrength > 1) {
            throw new IllegalArgumentException("Shading strength must be in [0, 1]");
        }
        var raster = image.getRaster();
        int bits = raster.getSampleModel().getSampleSize(0);
        if ((bits != 8 && bits != 16)
                || !Arrays.equals(raster.getSampleModel().getSampleSize(), new int[]{bits, bits, bits})) {
            throw new IllegalArgumentException("Lens correction requires three 8- or 16-bit RGB bands");
        }
        int width = image.getWidth(), height = image.getHeight();
        int workers = Cr3Workers.count(maxWorkers, Pixels.maxStripes(width, height));
        if (width < 2 || height < 2 || (a == 0 && b == 0 && c == 0 && redScale == 1
                && blueScale == 1 && k1 == 0 && k2 == 0 && k3 == 0)) {
            return image;
        }

        return correct(image, srgb, workers, bits, new Frame(width, height, shadingStrength));
    }

    private BufferedImage correct(BufferedImage image, boolean srgb, int workers, int bits, Frame frame) {
        int width = frame.width, height = frame.height;
        var raster = image.getRaster();
        short[][] banks = Pixels.denseRgb16Bands(image);
        int count = Math.multiplyExact(width, height);
        boolean mirrored = banks != null && srgb && frame.canMirror();
        int outputSize = mirrored ? frame.windowSize() : count;
        short[] output16 = bits == 16 ? new short[outputSize] : null;
        byte[] output8 = bits == 8 ? new byte[count] : null;
        double[] decode = srgb ? (bits == 16 ? InverseSrgb.USHORT : InverseSrgb.BYTE) : null;
        var packed = Pixels.packed(image);
        Tile[] tiles = new Tile[workers];
        for (int worker = 0; worker < workers; worker++) tiles[worker] = new Tile();
        for (int band = 0; band < 3; band++) {
            final int channel = band;
            double colorScale = band == 0 ? redScale : band == 2 ? blueScale : 1;
            Source source;
            if (banks != null) {
                short[] bank = banks[band];
                source = (x, y) -> bank[y * width + x] & 0xffff;
            } else if (packed != null) {
                int shift = 16 - 8 * band;
                source = (x, y) -> (packed.data()[packed.rowStart(y) + x] >>> shift) & 255;
            } else {
                source = (x, y) -> raster.getSample(x, y, channel);
            }
            if (mirrored) {
                frame.renderMirrors(colorScale, banks[band], decode, output16, tiles, source);
                continue;
            }
            Cr3Workers.run(workers, worker -> {
                int first = Pixels.stripeStart(worker, height, workers);
                int end = Pixels.stripeStart(worker + 1, height, workers);
                frame.renderStripe(first, end, colorScale, source, decode, output16, output8, tiles[worker]);
            });
            if (banks != null) {
                System.arraycopy(output16, 0, banks[band], 0, count);
            } else {
                writeBand(raster, band, width, height, output16, output8);
            }
        }
        return image;
    }

    /**
     * Plans a window of a full sRGB16 development. All coordinates refer to the
     * oriented active area. Develop the returned source rectangle at unit stride.
     */
    public Selection select16(int width, int height, Rectangle region, int xStep, int yStep, double strength) {
        if (width < 2 || height < 2 || (long) width * height > Integer.MAX_VALUE
                || !new Rectangle(width, height).contains(region) || region.isEmpty()
                || xStep <= 0 || yStep <= 0 || !(strength >= 0 && strength <= 1)) {
            throw new IllegalArgumentException("Invalid optical selection");
        }
        return new Selection(new Frame(width, height, strength), new Rectangle(region), xStep, yStep);
    }

    /** Source support and sampling grid for a single optical correction. */
    public final class Selection {
        private final Frame frame;
        private final Rectangle region, source;
        private final int xStep, yStep, columns, rows;

        private Selection(Frame frame, Rectangle region, int xStep, int yStep) {
            this.frame = frame;
            this.region = region;
            this.xStep = xStep;
            this.yStep = yStep;
            columns = Math.ceilDiv(region.width, xStep);
            rows = Math.ceilDiv(region.height, yStep);
            source = support();
        }

        /** Includes both bilinear taps of every requested colour channel. */
        public Rectangle sourceBounds() {
            return new Rectangle(source);
        }

        private Rectangle support() {
            // Avoid a second grid walk for broad requests. A small window can
            // also save most of the Bayer and demosaicing storage.
            if (region.width > frame.width / 2 && region.height > frame.height / 2) {
                return new Rectangle(frame.width, frame.height);
            }
            int left = frame.width, right = 0, top = frame.height, bottom = 0;
            for (double channel : new double[]{redScale, 1, blueScale}) {
                for (int j = 0; j < rows; j++) {
                    int y = region.y + j * yStep;
                    for (int i = 0; i < columns; i++) {
                        int x = region.x + i * xStep;
                        double scale = channel * Frame.lookup(frame.geometry, frame.xSquare[x] + frame.ySquare[y]);
                        int sx = Math.clamp((int) (frame.cx + (x - frame.cx) * scale), 0, frame.width - 2);
                        int sy = Math.clamp((int) (frame.cy + (y - frame.cy) * scale), 0, frame.height - 2);
                        left = Math.min(left, sx);
                        right = Math.max(right, sx);
                        top = Math.min(top, sy);
                        bottom = Math.max(bottom, sy);
                    }
                }
            }
            return new Rectangle(left, top, right - left + 2, bottom - top + 2);
        }

        private boolean fullFrame() {
            return columns == frame.width && rows == frame.height;
        }

        /** Peak additional storage for this selection, including the first use of shared tables. */
        public long workspaceBytes(int maxWorkers) {
            long full = estimatedWorkspaceBytes(frame.width, frame.height, 16, maxWorkers);
            long tables = full - 2L * frame.width * frame.height;
            if (!fullFrame()) return tables + 6L * columns * rows;
            return frame.canMirror() ? tables + 2L * frame.windowSize() : full;
        }

        /**
         * Remap the requested sites from a dense planar sRGB16 crop. A full
         * resolution selection reuses and overwrites the supplied image.
         */
        public BufferedImage render(BufferedImage crop, int maxWorkers) {
            short[][] input = Pixels.denseRgb16Bands(crop);
            if (input == null || !crop.getColorModel().getColorSpace().isCS_sRGB()
                    || crop.getWidth() != source.width || crop.getHeight() != source.height) {
                throw new IllegalArgumentException("Expected a dense sRGB16 image spanning the source bounds");
            }
            int workers = Cr3Workers.count(maxWorkers, Pixels.maxStripes(columns, rows));
            if (fullFrame()) return correct(crop, true, workers, 16, frame);
            var raster = crop.getRaster().createCompatibleWritableRaster(columns, rows);
            var result = new BufferedImage(crop.getColorModel(), raster, false, null);
            short[][] output = Pixels.denseRgb16Bands(result);
            for (int band = 0; band < 3; band++) {
                short[] samples = input[band], out = output[band];
                double channel = band == 0 ? redScale : band == 2 ? blueScale : 1;
                Source read = (x, y) -> samples[(y - source.y) * source.width + x - source.x] & 0xffff;
                Cr3Workers.run(workers, worker -> {
                    int end = Pixels.stripeStart(worker + 1, rows, workers);
                    for (int j = Pixels.stripeStart(worker, rows, workers); j < end; j++) {
                        int y = region.y + j * yStep;
                        for (int i = 0; i < columns; i++) {
                            int x = region.x + i * xStep;
                            double v = frame.interpolate(x, y, channel, read, InverseSrgb.USHORT);
                            out[j * columns + i] = Srgb16Encoder.encode(v / 65535);
                        }
                    }
                });
            }
            return result;
        }
    }

    private static void writeBand(WritableRaster raster, int band, int width, int height, short[] high, byte[] low) {
        int[] row = new int[width];
        for (int y = 0; y < height; y++) {
            int offset = y * width;
            for (int x = 0; x < width; x++) {
                row[x] = high == null ? low[offset + x] & 255 : high[offset + x] & 0xffff;
            }
            raster.setSamples(0, y, width, 1, band, row);
        }
    }

    @FunctionalInterface
    private interface Source {
        int at(int x, int y);
    }

    private static final class Tile {
        static final int EDGE = 32;
        // Actual array payload is 56 bytes per output site; reserve 64 for planning.
        static final long RESERVED_BYTES = 64L * EDGE * EDGE;
        final int[] left = new int[EDGE * EDGE], top = new int[EDGE * EDGE];
        final double[] fx = new double[EDGE * EDGE], fy = new double[EDGE * EDGE];
        final double[] radiance = new double[4 * EDGE * EDGE];
    }

    private static final class InverseSrgb {
        static final double[] USHORT = codes(65535), BYTE = codes(255);
        private static double[] codes(int maximum) {
            double[] values = new double[maximum + 1];
            for (int i = 0; i <= maximum; i++) {
                double v = (double) i / maximum;
                values[i] = maximum * (v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4));
            }
            return values;
        }
    }

    double distortionScale(double r) {
        r *= radiusScale;
        return ((a * r + b) * r + c) * r + (1 - a - b - c);
    }

    double attenuation(double rSquared) {
        return 1 + rSquared * (k1 + rSquared * (k2 + rSquared * k3));
    }

    private final class Frame {
        private static final int INTERVALS = 16384;
        final int width, height;
        final double cx, cy, diagonal, shortRadius;
        final double[] xSquare, ySquare;
        final double[] geometry = new double[INTERVALS + 2], gain = new double[INTERVALS + 2];
        final double validSourceRadius, validTargetRadius;

        Frame(int width, int height, double shadingStrength) {
            this.width = width;
            this.height = height;
            cx = (width - 1) * 0.5;
            cy = (height - 1) * 0.5;
            diagonal = Math.hypot(cx, cy);
            shortRadius = Math.min(cx, cy);
            xSquare = axis(width, cx, diagonal);
            ySquare = axis(height, cy, diagonal);
            // A polynomial calibrated for the visible image circle may cross zero before
            // reaching the extreme RAW corner. Use its continuous center branch only.
            int lastPositive = 0, lastIncreasing = 0;
            double previousRadius = -1;
            for (int i = 0; i <= INTERVALS; i++) {
                double t = (double) i / INTERVALS;
                double illumination = attenuation(t);
                if (illumination > 0 && i <= lastPositive + 1) {
                    gain[i] = 1 + shadingStrength * (1 / illumination - 1);
                    lastPositive = i;
                }
                double r = Math.sqrt(t) * diagonal / shortRadius;
                double sourceRadius = r * distortionScale(r);
                if (sourceRadius > previousRadius && i <= lastIncreasing + 1) {
                    lastIncreasing = i;
                }
                previousRadius = sourceRadius;
            }
            validSourceRadius = diagonal * Math.sqrt((double) lastPositive / INTERVALS);
            validTargetRadius = diagonal * Math.sqrt((double) lastIncreasing / INTERVALS);
            double crop = cropScale();
            for (int i = 0; i <= INTERVALS; i++) {
                double r = crop * diagonal / shortRadius * Math.sqrt((double) i / INTERVALS);
                geometry[i] = crop * distortionScale(r);
            }
            gain[INTERVALS + 1] = gain[INTERVALS];
            geometry[INTERVALS + 1] = geometry[INTERVALS];
        }

        private double[] axis(int size, double center, double halfDiagonal) {
            double[] values = new double[size];
            for (int i = 0; i < size; i++) {
                double radius = (i - center) / halfDiagonal;
                values[i] = radius * radius * INTERVALS;
            }
            return values;
        }

        private double cropScale() {
            // The center slope of the backward PTLens map is d = 1-a-b-c. When d > 1,
            // an output pixel at native scale spans more than one source pixel near the
            // center and shrinks the subject. Preserve that detail, then check the borders.
            double upper = Math.min(1, 1 / distortionScale(0));
            if (upper <= 0) throw new IllegalArgumentException("Lens calibration folds at its center");
            if (fits(upper)) return upper;
            double low = 0, high = upper;
            for (int i = 0; i < 32; i++) {
                double mid = (low + high) * 0.5;
                if (fits(mid)) low = mid;
                else high = mid;
            }
            if (low == 0) throw new IllegalArgumentException("Lens calibration has no valid image field");
            return low;
        }

        private boolean fits(double crop) {
            if (crop * diagonal > validTargetRadius) return false;
            // On the monotone radial branch the extrema of each coordinate lie on
            // the perimeter. Axis symmetry reduces the check to two half edges.
            double outerBand = Math.max(1, Math.max(redScale, blueScale));
            for (int x = width / 2; x < width; x++) {
                if (!fitsPoint(x - cx, cy, crop, outerBand)) return false;
            }
            for (int y = height / 2; y < height; y++) {
                if (!fitsPoint(cx, y - cy, crop, outerBand)) return false;
            }
            return true;
        }

        private boolean fitsPoint(double dx, double dy, double crop, double outerBand) {
            double r = Math.hypot(dx, dy) * crop / shortRadius;
            double scale = crop * distortionScale(r) * outerBand;
            double x = dx * scale, y = dy * scale;
            return scale > 0 && x <= cx && y <= cy && (validSourceRadius == diagonal
                    || Math.hypot(Math.ceil(cx + x) - cx, Math.ceil(cy + y) - cy) <= validSourceRadius);
        }

        // A 28-pixel output block leaves room for both bilinear taps and a
        // small displacement inside each 32-pixel source patch. The four
        // mirrored patches share the existing tile's radiance storage.
        private static final int BLOCK = 28;
        private static final int STRIP = 4 * BLOCK;
        private static final int BLOCKS_PER_CLAIM = 4;
        private static final int EDGE = Tile.EDGE;
        private static final int PATCH = EDGE * EDGE;

        private boolean canMirror() {
            return width >= EDGE && height >= EDGE && (width & 1) == 0 && (height & 1) == 0;
        }

        // A radial scale s moves a row toward the nearer edge by at most
        // cy * (abs(s) - 1). Linear interpolation cannot exceed the largest
        // absolute knot. Allow half a patch plus one row for rounding and taps.
        // Cap before converting to int, including for non-finite projections.
        private int windowSize() {
            double maximum = 0;
            for (double value : geometry) maximum = Math.max(maximum, Math.abs(value));
            maximum *= Math.max(1, Math.max(redScale, blueScale));
            double lag = Math.max(0, maximum - 1) * cy;
            int half = height / 2;
            int rows = lag < half ? Math.min(half, STRIP + EDGE / 2 + 1 + (int) Math.ceil(lag)) : half;
            return 2 * rows * width;
        }

        // Work towards the centre from both edges. Some blocks need a second
        // pass for outlying taps. Claim small batches so one slow column range
        // cannot hold up an entire strip. Join before overwriting source rows.
        private void renderMirrors(double scale, short[] bank, double[] decode, short[] output,
                                   Tile[] tiles, Source source) {
            int rows = output.length / width / 2;
            int columns = Math.ceilDiv(width / 2, BLOCK);
            int workers = Math.min(tiles.length, columns);
            int committed = 0;
            for (int first = 0; first < height / 2; first += STRIP) {
                int from = first, to = Math.min(height / 2, first + STRIP);
                int blocks = columns * Math.ceilDiv(to - from, BLOCK);
                var next = new AtomicInteger();
                Cr3Workers.run(workers, worker -> {
                    Tile tile = tiles[worker];
                    for (int start; (start = next.getAndAdd(BLOCKS_PER_CLAIM)) < blocks;) {
                        int end = Math.min(start + BLOCKS_PER_CLAIM, blocks);
                        for (int item = start; item < end; item++) {
                            int y = from + (item / columns) * BLOCK;
                            int bottom = Math.min(to, y + BLOCK);
                            int x = item % columns * BLOCK;
                            int right = Math.min(width / 2, x + BLOCK);
                            if (!renderFour(x, y, right, bottom, scale, bank, decode, output, tile.radiance)) {
                                // A patch missed a tap. Replay all four blocks before committing them.
                                int rx = width - right, ry = height - bottom;
                                renderTile(x, y, right, bottom, scale, source, decode, output, null, tile);
                                renderTile(rx, y, width - x, bottom, scale, source, decode, output, null, tile);
                                renderTile(x, ry, right, height - y, scale, source, decode, output, null, tile);
                                renderTile(rx, ry, width - x, height - y, scale, source, decode, output, null, tile);
                            }
                        }
                    }
                });
                int limit = to == height / 2 ? to : to - (rows - STRIP);
                while (committed < limit) {
                    int slot = committed % rows;
                    int count = Math.min(limit - committed, rows - slot);
                    System.arraycopy(output, slot * width, bank, committed * width, count * width);
                    System.arraycopy(output, output.length - (slot + count) * width, bank,
                            (height - committed - count) * width, count * width);
                    committed += count;
                }
            }
        }

        private int rowStart(int y, short[] output) {
            if (output.length == width * height) return y * width;
            int rows = output.length / width / 2;
            if (y < height / 2) return y % rows * width;
            return output.length - (1 + (height - 1 - y) % rows) * width;
        }

        private boolean renderFour(int x0, int y0, int x1, int y1, double colorScale, short[] bank,
                                   double[] decode, short[] output, double[] shaded) {
            // The projected midpoint is a hint, never a bound. Verify every
            // footprint below before reading any of its four source taps.
            int midX = (x0 + x1) >>> 1, midY = (y0 + y1) >>> 1;
            double midScale = colorScale * lookup(geometry, xSquare[midX] + ySquare[midY]);
            int sx0 = Math.clamp((int) (cx + (midX - cx) * midScale) - (EDGE / 2 - 1), 0, width - EDGE);
            int sy0 = Math.clamp((int) (cy + (midY - cy) * midScale) - (EDGE / 2 - 1), 0, height - EDGE);
            for (int y = sy0, i = 0; y < sy0 + EDGE; y++) {
                int top = y * width;
                int bottom = (height - 1 - y) * width;
                double ry = ySquare[y];
                for (int x = sx0; x < sx0 + EDGE; x++, i++) {
                    double correction = lookup(gain, xSquare[x] + ry);
                    int rx = width - 1 - x;
                    shaded[i] = decode[bank[top + x] & 0xffff] * correction;
                    shaded[i + PATCH] = decode[bank[top + rx] & 0xffff] * correction;
                    shaded[i + 2 * PATCH] = decode[bank[bottom + x] & 0xffff] * correction;
                    shaded[i + 3 * PATCH] = decode[bank[bottom + rx] & 0xffff] * correction;
                }
            }
            int sx2 = width - 1 - sx0, sy2 = height - 1 - sy0;
            for (int y = y0; y < y1; y++) {
                int top = rowStart(y, output), bottom = output.length - width - top;
                double ry = ySquare[y], dy = y - cy;
                for (int x = x0; x < x1; x++) {
                    double scale = colorScale * lookup(geometry, xSquare[x] + ry);
                    // Opposite source sites have the same squared radius. Form
                    // each coordinate independently so both rounding and tap
                    // order match the ordinary sampler, even at integer sites.
                    double dx = (x - cx) * scale, shiftY = dy * scale;
                    double sx = cx + dx, mx = cx - dx, sy = cy + shiftY, my = cy - shiftY;
                    int left = (int) sx - sx0, right = sx2 - (int) mx;
                    int upper = (int) sy - sy0, lower = sy2 - (int) my;
                    // Mirrored patches have decreasing indices, so the second
                    // tap there is at index - 1 instead of index + 1.
                    if ((left | upper | (right - 1) | (lower - 1)) < 0
                            || left >= EDGE - 1 || upper >= EDGE - 1 || right >= EDGE || lower >= EDGE
                            || !(sx >= 0 && sy >= 0 && scale > 0)) {
                        return false;
                    }
                    int rx = width - 1 - x;
                    double fx = sx - (int) sx, gx = mx - (int) mx;
                    double fy = sy - (int) sy, gy = my - (int) my;
                    output[top + x] = sample(shaded, upper * EDGE + left, 1, EDGE, fx, fy);
                    output[top + rx] = sample(shaded, PATCH + upper * EDGE + right, -1, EDGE, gx, fy);
                    output[bottom + x] = sample(shaded, 2 * PATCH + lower * EDGE + left, 1, -EDGE, fx, gy);
                    output[bottom + rx] = sample(shaded, 3 * PATCH + lower * EDGE + right, -1, -EDGE, gx, gy);
                }
            }
            return true;
        }

        private static short sample(double[] src, int i, int dx, int dy, double fx, double fy) {
            double tl = src[i], tr = src[i + dx], bl = src[i + dy], br = src[i + dy + dx];
            double upper = tl + fx * (tr - tl);
            double value = upper + fy * (bl + fx * (br - bl) - upper);
            return Srgb16Encoder.encode(value / 65535);
        }

        void renderStripe(int first, int end, double colorScale, Source source, double[] decode,
                          short[] high, byte[] low, Tile tile) {
            for (int y = first; y < end; y += Tile.EDGE) {
                int bottom = Math.min(y + Tile.EDGE, end);
                for (int x = 0; x < width; x += Tile.EDGE) {
                    renderTile(x, y, Math.min(x + Tile.EDGE, width), bottom,
                            colorScale, source, decode, high, low, tile);
                }
            }
        }

        private void renderTile(int firstX, int firstY, int endX, int endY, double colorScale,
                                Source source, double[] decode, short[] high, byte[] low, Tile tile) {
            int minX = width, maxX = 0, minY = height, maxY = 0;
            int i = 0;
            for (int y = firstY; y < endY; y++) {
                for (int x = firstX; x < endX; x++, i++) {
                    double scale = colorScale * lookup(geometry, xSquare[x] + ySquare[y]);
                    double sx = Math.clamp(cx + (x - cx) * scale, 0, width - 1);
                    double sy = Math.clamp(cy + (y - cy) * scale, 0, height - 1);
                    int left = Math.min((int) sx, width - 2), top = Math.min((int) sy, height - 2);
                    tile.left[i] = left;
                    tile.top[i] = top;
                    tile.fx[i] = sx - left;
                    tile.fy[i] = sy - top;
                    minX = Math.min(minX, left);
                    maxX = Math.max(maxX, left);
                    minY = Math.min(minY, top);
                    maxY = Math.max(maxY, top);
                }
            }
            int sourceWidth = maxX - minX + 2, sourceHeight = maxY - minY + 2;
            if ((long) sourceWidth * sourceHeight > tile.radiance.length) {
                for (int y = firstY; y < endY; y++) {
                    renderRow(y, firstX, endX, colorScale, source, decode, high, low);
                }
                return;
            }
            // Shade each source site once in double precision, before any interpolation.
            // Bounds come from every actual tap, so no radial monotonicity is assumed here.
            for (int y = minY, offset = 0; y < minY + sourceHeight; y++) {
                for (int x = minX; x < minX + sourceWidth; x++, offset++) {
                    tile.radiance[offset] = radiance(source, decode, x, y);
                }
            }
            int max = high == null ? 255 : 65535;
            i = 0;
            for (int y = firstY; y < endY; y++) {
                for (int x = firstX; x < endX; x++, i++) {
                    int sourceOffset = (tile.top[i] - minY) * sourceWidth + tile.left[i] - minX;
                    double fx = tile.fx[i], fy = tile.fy[i];
                    double tl = tile.radiance[sourceOffset], tr = tile.radiance[sourceOffset + 1];
                    double bl = tile.radiance[sourceOffset + sourceWidth];
                    double br = tile.radiance[sourceOffset + sourceWidth + 1];
                    double upper = tl + fx * (tr - tl);
                    double value = upper + fy * (bl + fx * (br - bl) - upper);
                    int code;
                    if (decode == null) {
                        code = (int) Math.round(Math.clamp(value, 0, max));
                    } else {
                        int encoded = Srgb16Encoder.encode(value / max) & 0xffff;
                        code = high == null ? (encoded + 128) / 257 : encoded;
                    }
                    if (high == null) low[y * width + x] = (byte) code;
                    else high[rowStart(y, high) + x] = (short) code;
                }
            }
        }

        private void renderRow(int y, int firstX, int endX, double colorScale, Source source,
                               double[] decode, short[] high, byte[] low) {
            int max = high == null ? 255 : 65535;
            for (int x = firstX; x < endX; x++) {
                double value = interpolate(x, y, colorScale, source, decode);
                int code;
                if (decode == null) {
                    code = (int) Math.round(Math.clamp(value, 0, max));
                } else {
                    int encoded = Srgb16Encoder.encode(value / max) & 0xffff;
                    code = high == null ? (encoded + 128) / 257 : encoded;
                }
                if (high == null) low[y * width + x] = (byte) code;
                else high[rowStart(y, high) + x] = (short) code;
            }
        }

        private double interpolate(int x, int y, double colorScale, Source source, double[] decode) {
            double scale = colorScale * lookup(geometry, xSquare[x] + ySquare[y]);
            double sx = Math.clamp(cx + (x - cx) * scale, 0, width - 1);
            double sy = Math.clamp(cy + (y - cy) * scale, 0, height - 1);
            int left = Math.min((int) sx, width - 2), top = Math.min((int) sy, height - 2);
            double fx = sx - left, fy = sy - top;
            double tl = radiance(source, decode, left, top);
            double tr = radiance(source, decode, left + 1, top);
            double bl = radiance(source, decode, left, top + 1);
            double br = radiance(source, decode, left + 1, top + 1);
            double upper = tl + fx * (tr - tl);
            return upper + fy * (bl + fx * (br - bl) - upper);
        }

        private double radiance(Source source, double[] decode, int x, int y) {
            int code = source.at(x, y);
            return (decode == null ? code : decode[code]) * lookup(gain, xSquare[x] + ySquare[y]);
        }

        private static double lookup(double[] table, double index) {
            int i = (int) index;
            return table[i] + (index - i) * (table[i + 1] - table[i]);
        }
    }
}
