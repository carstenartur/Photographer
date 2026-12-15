package com.photographer.focusstack.cr3.raw.codec;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Compare the buffered row reader with separate flag, unary and remainder reads. */
class CrxDetailRowsTest {
    @Test
    void allPrefixAndNeighbourTransitionsAgreeWithTheRiceRule() {
        var table = CrxWaveletDetail.nextWidths();
        for (int k = 0; k <= 15; k++) {
            for (int prefix = 0; prefix < 64; prefix++) {
                // Add a one after the prefix so even 000000 has a terminator.
                int word = (prefix << 25) | (1 << 24);
                int zeros = Integer.numberOfLeadingZeros(word) - 1;
                int remainder = (word >>> (30 - zeros - k)) & ((1 << k) - 1);
                int width = CrxEntropyState.adaptK(k, (zeros << k) | remainder);
                for (int above = 0; above <= 15; above++) {
                    int expected = width + (width + 1 < above ? 1 : 0);
                    assertEquals(expected, table[above * 1024 + k * 64 + prefix]);
                }
            }
        }
    }

    @Test
    void matchesEveryInitialByteAcrossGuardedAndUnguardedSites() throws IOException {
        // A single column has no run guard. Wider rows can enter run mode
        // and must also decode the interruption without another guard.
        byte[] data = new byte[128];
        Arrays.fill(data, (byte) 0x55);
        for (int first = 0; first < 256; first++) {
            data[1] = (byte) first;
            compare(data, 1, 8, 1);
            compare(data, 17, 8, 1);
        }
    }

    @Test
    void matchesSequentialRowsAndBitPositionsAcrossRefills() throws IOException {
        var random = new Random(500);
        for (int width : new int[]{1, 2, 3, 7, 16, 63, 64, 65, 337, 1344}) {
            for (int factor : new int[]{0, 1, 64, 2047}) {
                byte[] data = new byte[width * 128 + 64];
                random.nextBytes(data);
                compare(data, width, 16, factor);
            }
        }
        byte[] allRuns = new byte[512];
        Arrays.fill(allRuns, (byte) 0xff);
        compare(allRuns, 127, 19, 8);
    }

    @Test
    void resumesAfterAGuardedEscapeAndRejectsEveryTruncatedPrefix() throws IOException {
        byte[] data = new byte[256];
        new Random(91).nextBytes(data);
        // Zero guard, 41 zeros, unary terminator and a 21-bit all-ones literal.
        byte[] first = HexFormat.of().parseHex("00000000003fffff");
        System.arraycopy(first, 0, data, 1, first.length);
        int length = compare(data, 19, 7, 1);
        for (int n = 0; n < length; n++) {
            var bits = new BitReader(data, 1, n);
            var rows = CrxWaveletDetail.band(bits, 19, 7, 1).rows();
            assertThrows(IOException.class, () -> {
                for (int y = 0; y < 7; y++) rows.read(new int[19]);
            });
            assertEquals(n, bits.consumedBytes());
        }
    }

    @Test
    void reportsTheConsumedCodeOnOverflowAndRejectsExcessiveQuotients() throws IOException {
        // With a one-column band there is no guard. The first code has value 3, hence coefficient -2.
        byte[] data = new byte[8];
        data[0] = 0x10;
        var bits = new BitReader(data);
        var rows = CrxWaveletDetail.band(bits, 1, 1, Integer.MAX_VALUE).rows();
        assertTrue(assertThrows(IOException.class, () -> rows.read(new int[1])).getMessage().contains("exceeds"));
        assertEquals(4, position(bits));
        var invalid = CrxWaveletDetail.band(new BitReader(new byte[16]), 1, 1, 1).rows();
        assertTrue(assertThrows(IOException.class, () -> invalid.read(new int[1])).getMessage().contains("quotient"));
    }

    private static long position(BitReader bits) {
        return 8L * bits.bytePosition() + (-bits.bufferedCount() & 7);
    }

    private static int compare(byte[] data, int width, int height, int factor) throws IOException {
        var bits = new BitReader(data, 1, data.length - 1);
        var state = new CrxEntropyState(bits, 0);
        int[] widths = new int[width];
        boolean[] nonzero = new boolean[width];
        int[][] expected = new int[height][width];
        long[] positions = new long[height];
        for (int y = 0; y < height; y++) {
            int x = 0;
            while (x < width) {
                boolean guarded = x + 1 < width && !nonzero[x] && !nonzero[x + 1] && (x == 0 || !nonzero[x - 1]);
                if (guarded && bits.readBit() == 1) {
                    int end = x + state.readRunLength(width - x);
                    Arrays.fill(widths, x, end, 0);
                    Arrays.fill(nonzero, x, end, false);
                    x = end;
                    if (x == width) break;
                }
                int quotient = bits.readUnary(41);
                int value = quotient == 41 ? bits.readBits(21) : (quotient << state.k()) | bits.readBits(state.k());
                state.updateK(value);
                if (x + 1 < width && state.k() + 1 < widths[x + 1]) state.setK(state.k() + 1);
                int symbol = value + (guarded ? 1 : 0);
                nonzero[x] = symbol != 0;
                widths[x] = state.k();
                expected[y][x++] = Math.multiplyExact((symbol >>> 1) ^ -(symbol & 1), factor);
            }
            positions[y] = position(bits);
        }
        int count = bits.consumedBytes();
        var actual = new BitReader(data, 1, count);
        var rows = CrxWaveletDetail.band(actual, width, height, factor).rows();
        int[] row = new int[width];
        for (int y = 0; y < height; y++) {
            Arrays.fill(row, Integer.MIN_VALUE);
            rows.read(row);
            assertArrayEquals(expected[y], row);
            assertEquals(positions[y], position(actual));
        }
        return count;
    }
}
