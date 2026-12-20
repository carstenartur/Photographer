package com.photographer.focusstack.dng.imageio;

import java.nio.ByteBuffer;
import java.nio.BufferUnderflowException;
import javax.imageio.IIOException;

/** One lossless (SOF3) scan, component order as stored, without restart intervals. */
final class LosslessJpeg {
    private final ByteBuffer input;
    private int bits, remaining;

    private LosslessJpeg(byte[] data) {
        input = ByteBuffer.wrap(data);
    }

    static void decode(byte[] data, int width, int height, short[] samples) throws IIOException {
        try {
            new LosslessJpeg(data).scan(width, height, samples);
        } catch (BufferUnderflowException ex) {
            throw new IIOException("Truncated SOF3 segment", ex);
        }
    }

    private static void check(boolean valid) throws IIOException {
        if (!valid) throw new IIOException("Unsupported or damaged DNG lossless JPEG");
    }

    private int octet() { return input.get() & 255; }
    private int word() { return input.getShort() & 65535; }

    private final class Table {
        final int[] limit = new int[16], offset = new int[16], symbols = new int[256];

        Table() throws IIOException {
            int[] counts = new int[16];
            for (int i = 0; i < 16; i++) counts[i] = octet();
            int code = 0, last = 0;
            for (int i = 0; i < 16; i++) {
                int count = counts[i];
                check(code + count <= (2 << i) && last + count <= symbols.length);
                limit[i] = code + count;
                offset[i] = last - code;
                for (int j = 0; j < count; j++) {
                    int symbol = octet();
                    check(symbol <= 16);
                    symbols[last++] = symbol;
                }
                code = limit[i] << 1;
            }
        }

        int difference() throws IIOException {
            int code = 0;
            for (int i = 0; i < 16; i++) {
                code = code * 2 + take(1);
                if (code >= limit[i]) continue;
                int n = symbols[code + offset[i]];
                if (n == 0) return 0;
                if (n == 16) return -32768;
                int value = take(n);
                return value < (1 << (n - 1)) ? value + 1 - (1 << n) : value;
            }
            throw new IIOException("Invalid SOF3 Huffman code");
        }
    }

    private int take(int n) throws IIOException {
        while (remaining < n) {
            int next = octet();
            if (next == 255) check(octet() == 0);
            bits = bits << 8 | next;
            remaining += 8;
        }
        remaining -= n;
        return (bits >>> remaining) & ((1 << n) - 1);
    }

    private void scan(int width, int height, short[] samples) throws IIOException {
        check(word() == 0xffd8);
        var tables = new Table[4];
        int precision = 0;
        int[] ids = null;
        while (true) {
            int marker = word(), length = word();
            check(length >= 2 && length - 2 <= input.remaining());
            int end = input.position() + length - 2;
            if (marker == 0xffc3) {
                check(ids == null);
                precision = octet();
                int rows = word(), columns = word(), channels = octet();
                check(precision >= 2 && precision <= 16 && channels > 0 && channels <= 4
                        && columns * channels == width && rows == height);
                ids = new int[channels];
                for (int i = 0; i < channels; i++) {
                    ids[i] = octet();
                    for (int j = 0; j < i; j++) check(ids[j] != ids[i]);
                    check(octet() == 17 && octet() == 0);
                }
            } else if (marker == 0xffc4) {
                while (input.position() < end) {
                    int id = octet();
                    check(id < tables.length);
                    tables[id] = new Table();
                }
            } else if (marker == 0xffda) {
                check(ids != null && octet() == ids.length);
                var scan = new Table[ids.length];
                for (int i = 0; i < ids.length; i++) {
                    check(octet() == ids[i]);
                    int selector = octet();
                    check((selector & 15) == 0 && selector < 64);
                    scan[i] = tables[selector >>> 4];
                    check(scan[i] != null);
                }
                int mode = octet();
                check(mode >= 1 && mode <= 7 && octet() == 0);
                int shift = octet();
                check(shift < precision && input.position() == end);
                reconstruct(width, height, samples, scan, mode, shift, precision);
                check(word() == 0xffd9);
                return;
            } else {
                check(marker == 0xfffe || (marker >= 0xffe0 && marker <= 0xffef));
                input.position(end);
            }
            check(input.position() == end);
        }
    }

    private void reconstruct(int width, int height, short[] samples, Table[] scan,
                             int mode, int shift, int precision) throws IIOException {
        int step = scan.length;
        int mid = 1 << (precision - shift - 1);
        for (int y = 0, index = 0; y < height; y++) {
            for (int x = 0; x < width; x++, index++) {
                int a = x < step ? mid : (samples[index - step] & 65535) >>> shift;
                int b = y == 0 ? mid : (samples[index - width] & 65535) >>> shift;
                int predicted = y == 0 ? a : b;
                if (y != 0 && x >= step) {
                    int c = (samples[index - width - step] & 65535) >>> shift;
                    predicted = switch (mode) {
                        case 1 -> a;
                        case 2 -> b;
                        case 3 -> c;
                        case 4 -> a + b - c;
                        case 5 -> a + ((b - c) >> 1);
                        case 6 -> b + ((a - c) >> 1);
                        default -> (a + b) >> 1;
                    };
                }
                samples[index] = (short) ((predicted + scan[x % step].difference()) << shift);
            }
        }
    }
}
