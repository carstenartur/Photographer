package com.photographer.focusstack.cr3.raw.codec;

import java.io.IOException;

/**
 * Adaptive Rice remainder width and run index for one encoded CRX subband.
 * Both states carry across row boundaries. Copying a run can change the run index
 * while leaving the Rice width unchanged.
 */
final class CrxEntropyState {
    static final int ESCAPE_QUOTIENT = 41;
    static final int LITERAL_BITS = 21;
    static final int RICE_WIDTH_BITS = 4;
    static final int MAX_RICE_WIDTH = (1 << RICE_WIDTH_BITS) - 1;
    private static final int[] RUN_REMAINDER_BITS = {
            0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3,
            4, 4, 5, 5, 6, 6, 7, 7, 8, 9, 10, 11, 12, 13, 14, 15
    };

    // A row carries the width from one site to the next. The last threshold
    // is 12 half-units, so four bits suffice for the saturated statistic.
    private static final byte[] PREDICTION_WIDTHS = new byte[16 * 16];
    static {
        for (int i = 0; i < PREDICTION_WIDTHS.length; i++) {
            PREDICTION_WIDTHS[i] = (byte) adaptHalfUnits(i >>> 4, i & 15);
        }
    }

    // Packed symbol and length for codes wholly contained in the next byte.
    // Zero entries need more bits and must go through the bounded reader.
    private static final short[] PREFIX = new short[8 * 256];
    static {
        for (int k = 0; k < 8; k++) {
            for (int prefix = 1; prefix < 256; prefix++) {
                int zeros = Integer.numberOfLeadingZeros(prefix) - 24;
                int size = zeros + 1 + k;
                if (size > 8) continue;
                int symbol = ((zeros - 1) << k) + (prefix >>> (8 - size));
                PREFIX[(k << 8) + prefix] = (short) ((symbol << 4) | size);
            }
        }
    }

    static int prefix(int k, long word) {
        return k < 8 ? PREFIX[(k << 8) + (int) (word >>> 56)] : 0;
    }

    private final BitReader bits;
    private int k;
    private int runIndex;

    CrxEntropyState(BitReader bits, int initialK) {
        this.bits = bits;
        this.k = initialK;
    }

    int k() {
        return k;
    }

    void setK(int k) {
        this.k = k;
    }

    // Prediction planes commonly encode a complete symbol in the bit reservoir.
    int readPredictionResidual() throws IOException {
        return readPredictionResidual(k);
    }

    int readPredictionResidual(int k) throws IOException {
        bits.refillRiceWord();
        int entry = prefix(k, bits.bufferedWord());
        if (entry != 0 && bits.bufferedCount() >= 8) {
            bits.commitBufferedWord(bits.bufferedCount() - (entry & 15));
            return entry >>> 4;
        }
        return bits.readRice(k, ESCAPE_QUOTIENT, LITERAL_BITS);
    }

    /**
     * Extends the first copy signaled by the already consumed positive-run flag.
     * The result is bounded by the number of sites remaining in the row.
     */
    int readRunLength(int remaining) throws IOException {
        long copies = 1;
        while (copies < remaining) {
            int remainderBits = RUN_REMAINDER_BITS[runIndex];
            if (bits.readBit() == 0) {
                copies += bits.readBits(remainderBits);
                runIndex = Math.max(0, runIndex - 1);
                break;
            }
            copies += 1 << remainderBits;
            if (copies <= remaining && runIndex + 1 < RUN_REMAINDER_BITS.length) {
                runIndex++;
            }
        }
        return (int) Math.min(copies, remaining);
    }

    /** Packs a detail residual with the updated Rice width in the low four bits. */
    static int packDetailCode(int k, int value, int quotient) {
        // As in adaptK, decrease below half the scale and increase at the third and sixth multiples.
        int decrease = (2 * value - (1 << k)) >> 31;
        int increase = ((2 - quotient) >>> 31) + ((5 - quotient) >>> 31);
        int width = Math.clamp(k + decrease + increase, 0, MAX_RICE_WIDTH);
        return (value << RICE_WIDTH_BITS) | width;
    }

    void updateK(int value) {
        k = adaptK(k, value);
    }

    static int adaptK(int k, int value) {
        // Express the statistic in half-units of 2^k. Its three thresholds then
        // stay at 1, 6 and 12 for all widths. Even a 21-bit residual plus a
        // difference of signed approximation coefficients can safely be doubled.
        return adaptHalfUnits(k, (value << 1) >>> k);
    }

    static int predictionWidth(int k, int symbol, int gradient) {
        // Double the statistic after discarding the residual sign bit.
        int halfUnits = ((symbol & ~1) + 2 * gradient) >>> k;
        return PREDICTION_WIDTHS[(k << 4) + Math.min(halfUnits, 12)];
    }

    private static int adaptHalfUnits(int k, int halfUnits) {
        int decrease = (halfUnits - 1) >> 31;
        int increase = ((5 - halfUnits) >>> 31) + ((11 - halfUnits) >>> 31);
        return Math.clamp(k + decrease + increase, 0, MAX_RICE_WIDTH);
    }
}
