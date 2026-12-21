package com.photographer.focusstack.cr3.raw.codec;

import com.photographer.focusstack.cr3.Cr3Exception;
import java.io.IOException;

/**
 * Sequential predictor for a native lossless plane or the coarsest C-RAW approximation.
 * Both layouts share the adaptive Rice and run rules. Sensor reconstruction validates
 * unsigned samples, while approximation decoding retains signed coefficients for lifting.
 */
final class CrxNativeLosslessPlane {
    private static final int HALF_RANGE = 8192;
    private final BitReader bits;
    private final CrxEntropyState state;
    private final boolean sensorValues;

    private CrxNativeLosslessPlane(BitReader bits, boolean sensorValues) {
        this.bits = bits;
        this.state = new CrxEntropyState(bits, 2);
        this.sensorValues = sensorValues;
    }

    static void decodeSensor(byte[] compressed, int start, int length, int width, int height,
                             int x, int y, CrxSensorDecoder.RowConsumer consumer) throws IOException {
        decodeSensor(new BitReader(compressed, start, length), width, height, x, y, consumer);
    }

    static void decodeSensor(BitReader bits, int width, int height,
                             int x, int y, CrxSensorDecoder.RowConsumer consumer) throws IOException {
        decodeSensor(bits, width, height, x, y, consumer, new Rows());
    }

    /** Worker-local scanlines. The last tile may have a shorter borrowed row. */
    static final class Rows {
        private int[] first, second;

        private void resize(int width) {
            if (first == null || first.length != width) {
                first = new int[width];
                second = new int[width];
            }
        }
    }

    static void decodeSensor(BitReader bits, int width, int height, int x, int y,
                             CrxSensorDecoder.RowConsumer consumer, Rows scratch) throws IOException {
        var plane = new CrxNativeLosslessPlane(bits, true);
        scratch.resize(width);
        int[] current = scratch.first;
        int[] previous = scratch.second;
        plane.readFirstRow(current, width);
        consumer.write(x, y, current);
        for (int row = 1; row < height; row++) {
            int[] swap = previous;
            previous = current;
            current = swap;
            plane.readRow(previous, current, width);
            consumer.write(x, y + 2 * row, current);
        }
    }

    /** Independent state for a plane that pauses between complete sensor rows. */
    static CrxTileDecoder.PlaneStream stream(BitReader bits, int width) {
        var plane = new CrxNativeLosslessPlane(bits, true);
        return new CrxTileDecoder.PlaneStream() {
            private int[] previous;
            private int[] next = new int[width];

            @Override
            public int[] next() throws Cr3Exception {
                try {
                    if (previous == null) plane.readFirstRow(next, width);
                    else plane.readRow(previous, next, width);
                    int[] row = next;
                    next = previous == null ? new int[width] : previous;
                    previous = row;
                    return row;
                } catch (IOException e) {
                    throw CrxNativeLosslessImage.invalidPayload(e);
                }
            }
        };
    }

    /** Sequential, signed rows of the coarsest C-RAW approximation band. */
    static CrxWaveletTile.Band approximation(byte[] compressed, int start, int length, int width, int height) {
        return approximation(new BitReader(compressed, start, length), width, height);
    }

    static CrxWaveletTile.Band approximation(BitReader bits, int width, int height) {
        if (width <= 0 || height <= 0 || (long) width * height > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Invalid approximation band geometry");
        }
        var plane = new CrxNativeLosslessPlane(bits, false);
        return new CrxWaveletTile.Band(width, height, new CrxWaveletTile.RowReader() {
            private final int[] previous = new int[width];
            private int row;

            @Override
            public void read(int[] output) throws IOException {
                if (row == 0) {
                    plane.readFirstRow(output, width);
                } else {
                    plane.readRow(previous, output, width);
                }
                System.arraycopy(output, 0, previous, 0, width);
                if (++row == height && bits.consumedBytes() != bits.length()) {
                    throw new IOException("CRX approximation band byte count differs from its declared entropy length");
                }
            }
        });
    }

    private void readFirstRow(int[] output, int width) throws IOException {
        // The physical opening consumes 64 bits in both layouts. Approximation
        // bands can use the full 21-bit residual, including values outside the
        // sensor range. The verified lossless sensor profile uses 14 bits.
        int literalBits = sensorValues ? 14 : 21;
        int prefix = sensorValues ? 128 : 1;
        if (bits.readBits(32) != 0 || bits.readBits(32 - literalBits) != prefix) {
            throw new IOException("Unsupported opening of a 14-bit CRX plane");
        }
        int value = reconstruct(HALF_RANGE, bits.readBits(literalBits));
        output[0] = value;
        for (int x = 1; x < width; x++) {
            int unsigned = state.readPredictionResidual();
            value = reconstruct(value, unsigned);
            output[x] = value;
            state.updateK(unsigned);
        }
    }

    private void readRow(int[] previousRow, int[] output, int width) throws IOException {
        int x = 0;
        int last = width - 1;
        // At the left edge, the missing left and above-left samples both start at above.
        int above = previousRow[0];
        int left = above;
        int aboveLeft = above;
        int k = state.k();
        long word = bits.bufferedWord();
        int remaining = bits.bufferedCount();
        while (x < last) {
            int aboveRight = previousRow[x + 1];
            int prediction;
            if (((left ^ above) | (above ^ aboveRight)) == 0) {
                // Both a zero flag and the first sample following a run predict from above.
                bits.commitBufferedWord(remaining);
                if (bits.readBit() == 1) {
                    int end = x + state.readRunLength(width - x);
                    while (x < end) {
                        output[x++] = left;
                    }
                    if (x >= last) {
                        state.setK(k);
                        if (x == last) {
                            readLastSample(output, x, previousRow[x]);
                        }
                        return;
                    }
                    above = previousRow[x];
                    aboveRight = previousRow[x + 1];
                }
                prediction = above;
                word = bits.bufferedWord();
                remaining = bits.bufferedCount();
            } else {
                prediction = CrxMedPredictor.med(left, above, aboveLeft);
            }

            // Consume complete Rice codes locally. Refills, escapes and short tails
            // still go through the bounded reader, including its quotient checks.
            int zeros = Long.numberOfLeadingZeros(word);
            int size = zeros + 1 + k;
            int unsigned;
            if (size <= remaining && zeros < CrxEntropyState.ESCAPE_QUOTIENT) {
                unsigned = ((zeros - 1) << k) + (int) (word >>> (Long.SIZE - size));
                remaining -= size;
                word <<= size;
            } else {
                bits.commitBufferedWord(remaining);
                unsigned = bits.readRice(k, CrxEntropyState.ESCAPE_QUOTIENT, CrxEntropyState.LITERAL_BITS);
                word = bits.bufferedWord();
                remaining = bits.bufferedCount();
            }
            left = reconstruct(prediction, unsigned, remaining);
            output[x++] = left;
            k = CrxEntropyState.predictionWidth(k, unsigned, Math.abs(aboveRight - above));
            aboveLeft = above;
            above = aboveRight;
        }
        bits.commitBufferedWord(remaining);
        state.setK(k);
        readLastSample(output, last, CrxMedPredictor.med(left, above, aboveLeft));
    }

    private void readLastSample(int[] output, int x, int prediction) throws IOException {
        int unsigned = state.readPredictionResidual();
        output[x] = reconstruct(prediction, unsigned);
        // Without a right neighbour, adaptation uses the whole residual symbol.
        state.updateK(unsigned);
    }

    private int reconstruct(int prediction, int unsigned) throws IOException {
        return reconstruct(prediction, unsigned, bits.bufferedCount());
    }

    private int reconstruct(int prediction, int unsigned, int remaining) throws IOException {
        int value = prediction + CrxResidualSignMapper.decode(unsigned, CrxResidualSignMapper.Mapping.ZIG_ZAG);
        if (!sensorValues && (value < -(1 << 20) || value >= 1 << 20)) {
            bits.commitBufferedWord(remaining);
            throw new IOException("CRX approximation coefficient outside the signed 21-bit range: " + value);
        }
        if (sensorValues && (value < 0 || value >= 2 * HALF_RANGE)) {
            bits.commitBufferedWord(remaining);
            throw new IOException("CRX sample outside the 14-bit sensor range: " + value);
        }
        return value;
    }
}
