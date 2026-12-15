package com.photographer.focusstack.cr3.raw.codec;

import java.io.IOException;
import java.util.Arrays;

/** Sequential high-frequency coefficient rows from one independently coded CRX subband. */
final class CrxWaveletDetail implements CrxWaveletTile.RowReader {
    private static final int NONZERO = 1 << CrxEntropyState.RICE_WIDTH_BITS;

    private static final int PREFIX_BITS = 6;
    private static final int PREFIX_MASK = (1 << PREFIX_BITS) - 1;
    private static final int WIDTH_MASK = CrxEntropyState.MAX_RICE_WIDTH;
    private static final int ABOVE_SHIFT = PREFIX_BITS + CrxEntropyState.RICE_WIDTH_BITS;
    private static final byte[] NEXT_WIDTH = nextWidths();

    // A six-bit prefix distinguishes quotients >= 6, 3..5, 1..2 and zero.
    // Only zero needs the high remainder bit (10 lowers k, 11 keeps k).
    // For k=0 both choices clamp to zero. Missing low bits at the word
    // boundary therefore never affect a complete symbol. Include the
    // above-right correction in the same 16 KiB table for all detail bands.
    static byte[] nextWidths() {
        byte[] next = new byte[1 << (ABOVE_SHIFT + CrxEntropyState.RICE_WIDTH_BITS)];
        for (int i = 0; i < next.length; i++) {
            int prefix = i & PREFIX_MASK;
            int k = (i >>> PREFIX_BITS) & WIDTH_MASK;
            int above = i >>> ABOVE_SHIFT;
            if (prefix == 0) {
                k += 2;
            } else if (prefix < 8) {
                k++;
            } else if ((prefix >>> 4) == 2) {
                k--;
            }
            next[i] = (byte) correctedWidth(Math.clamp(k, 0, WIDTH_MASK), above);
        }
        return next;
    }

    private static int correctedWidth(int k, int aboveRight) {
        return k + 1 < (aboveRight & WIDTH_MASK) ? k + 1 : k;
    }

    private final BitReader bits;
    private final CrxEntropyState state;
    private final int width;
    private final int height;
    private final int factor;
    // Each byte holds the Rice width and the nonzero flag for the quantized coefficient.
    private final byte[] history;
    private int row;

    private CrxWaveletDetail(BitReader bits, int width, int height, int factor) {
        this.bits = bits;
        this.state = new CrxEntropyState(bits, 0);
        this.width = width;
        this.height = height;
        this.factor = factor;
        history = new byte[width];
    }

    static CrxWaveletTile.Band band(byte[] data, int offset, int length, int width, int height, int factor)
            throws IOException {
        if (offset < 0 || length < 0 || offset > data.length - length) {
            throw new IOException("Invalid CRX detail payload extent");
        }
        return band(new BitReader(data, offset, length), width, height, factor);
    }

    static CrxWaveletTile.Band band(BitReader bits, int width, int height, int factor) throws IOException {
        if (width <= 0 || height <= 0 || (long) width * height > Integer.MAX_VALUE - 8 || factor < 0) {
            throw new IOException("Invalid CRX detail geometry or quantization factor");
        }
        return new CrxWaveletTile.Band(width, height, new CrxWaveletDetail(bits, width, height, factor));
    }

    @Override
    public void read(int[] output) throws IOException {
        // The left state belongs to this row. Above and aboveRight still belong to the previous row.
        // The guard uses quantized coefficients even when dequantization maps them to zero.
        int x = 0;
        int k = state.k();
        int left = 0;
        int above = history[0];
        long word = bits.bufferedWord();
        int remaining = bits.bufferedCount();
        while (x < width) {
            int aboveRight = x + 1 < width ? history[x + 1] : 0;
            boolean guard = x + 1 < width && ((left | above | aboveRight) & NONZERO) == 0;
            int leading = Long.numberOfLeadingZeros(word);
            int size = leading + k + 1;
            int quotient = leading - (guard ? 1 : 0);
            int symbol;
            if (quotient >= 0 && quotient < CrxEntropyState.ESCAPE_QUOTIENT && size <= remaining) {
                // A zero guard extends the prefix. The extracted remainder includes the terminator.
                int value = ((quotient - 1) << k) + (int) (word >>> (Long.SIZE - size));
                // Align past the optional run flag so the width lookup always
                // takes the high six bits. The reservoir still advances by size.
                int prefix = (int) ((word << (guard ? 1 : 0)) >>> (Long.SIZE - PREFIX_BITS));
                k = NEXT_WIDTH[((aboveRight & WIDTH_MASK) << ABOVE_SHIFT) | (k << PREFIX_BITS) | prefix];
                symbol = value + (guard ? 1 : 0);
                word <<= size;
                remaining -= size;
            } else {
                bits.commitBufferedWord(remaining);
                if (size > remaining && bits.refillDetailWord()) {
                    word = bits.bufferedWord();
                    remaining = bits.bufferedCount();
                    continue;
                }
                int code = bits.readDetailRice(k, guard);
                if (code == BitReader.POSITIVE_RUN) {
                    int end = x + state.readRunLength(width - x);
                    Arrays.fill(history, x, end, (byte) 0);
                    Arrays.fill(output, x, end, 0);
                    x = end;
                    if (x == width) {
                        remaining = bits.bufferedCount();
                        break;
                    }
                    aboveRight = x + 1 < width ? history[x + 1] : 0;
                    // An interruption keeps the bias but has no extra run flag.
                    code = bits.readDetailRice(k, false);
                }
                k = correctedWidth(code & WIDTH_MASK, aboveRight);
                symbol = (code >>> CrxEntropyState.RICE_WIDTH_BITS) + (guard ? 1 : 0);
                word = bits.bufferedWord();
                remaining = bits.bufferedCount();
            }
            int coefficient = (symbol >>> 1) ^ -(symbol & 1);
            long expanded = (long) coefficient * factor;
            if (expanded < Integer.MIN_VALUE || expanded > Integer.MAX_VALUE) {
                bits.commitBufferedWord(remaining);
                throw new IOException("CRX dequantized detail coefficient exceeds the signed integer range");
            }
            output[x] = (int) expanded;
            left = k | ((-symbol >> 31) & NONZERO);
            history[x++] = (byte) left;
            above = aboveRight;
        }
        bits.commitBufferedWord(remaining);
        state.setK(k);
        if (++row == height && bits.consumedBytes() != bits.length()) {
            throw new IOException("Unconsumed bytes at the end of a CRX detail subband");
        }
    }
}
