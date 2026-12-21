package com.photographer.focusstack.dng.imageio;

import java.nio.ByteBuffer;
import java.nio.BufferUnderflowException;
import javax.imageio.IIOException;
import javax.imageio.stream.ImageInputStream;
import java.io.IOException;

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
        } catch (IOException ex) {
            if (ex instanceof IIOException imageError) throw imageError;
            throw new IIOException("Invalid JPEG input",ex);
        }
    }

    private static final int PREFIX = 13;
    private ImageInputStream stream;
    private int unread, slices, span, tail;

    @FunctionalInterface
    interface Segment {
        void accept(short[] samples, int offset, int x, int y, int length) throws IOException;
    }
    private Segment sink;

    static void decodeCanon(ImageInputStream stream, int length, int width, int height,
                            short[] data, int slices, int span, int tail, Segment sink) throws IOException {
        byte[] block = new byte[Math.min(length,65536)];
        stream.readFully(block);
        var decoder = new LosslessJpeg(block);
        decoder.stream = stream;
        decoder.sink = sink;
        decoder.unread = length-block.length;
        decoder.slices = slices;
        decoder.span = span;
        decoder.tail = tail;
        try {
            decoder.scan(width,height,data);
        } catch (BufferUnderflowException ex) {
            throw new IIOException("Truncated CR2 lossless JPEG",ex);
        }
    }

    private int next() throws IOException {
        if (!input.hasRemaining()) {
            check(unread > 0);
            int n = Math.min(input.capacity(),unread);
            stream.readFully(input.array(),0,n);
            input.clear().limit(n);
            unread -= n;
        }
        return octet();
    }

    private boolean ended;
    private void refill() throws IOException {
        // Two unstuffed bytes fit whenever the prefix lookup needs more bits.
        if (!ended && remaining <= 16 && input.remaining() >= 2) {
            int pair = input.getShort(input.position()) & 65535;
            if (pair < 0xff00 && (pair & 255) != 255) {
                bits = (bits << 16) | pair;
                remaining += 16;
                input.position(input.position()+2);
                return;
            }
        }
        while (!ended && remaining <= 16) {
            int v = next();
            if (v == 255) {
                int marker = next();
                if (marker == 217) {
                    ended = true;
                    break;
                }
                check(marker == 0);
            }
            bits = bits<<8 | v;
            remaining += 8;
        }
    }

    private int slow(Table table) throws IOException {
        int code = 0;
        for (int i=0; i<16; i++) {
            if (remaining == 0) refill();
            check(remaining > 0);
            code = 2*code + ((bits >>> --remaining)&1);
            if (code >= table.limit[i]) continue;
            int n = table.symbols[code+table.offset[i]];
            check(n <= 14);
            if (remaining < n) refill();
            check(remaining >= n);
            remaining -= n;
            return extend((bits >>> remaining)&((1<<n)-1),n);
        }
        throw new IIOException("Invalid CR2 Huffman code");
    }

    private static int extend(int d,int size) {
        return size > 0 && d < (1<<(size-1)) ? d+1-(1<<size) : d;
    }

    // Pack the difference above the five bits recording total code length.
    private static int[] fused(Table table) {
        int[] lut = new int[1<<PREFIX];
        for (int i=0; i<lut.length; i++) {
            for (int n=1; n<=PREFIX; n++) {
                int code = i >>> (PREFIX-n);
                if (code >= table.limit[n-1]) continue;
                int size = table.symbols[code+table.offset[n-1]];
                if (n+size <= PREFIX) {
                    int d = (i >>> (PREFIX-n-size))&((1<<size)-1);
                    lut[i] = (extend(d,size)<<5) | (n+size);
                }
                break;
            }
        }
        return lut;
    }

    private void canon(int width,int height,short[] data,Table[] scan) throws IOException {
        int step = scan.length;
        check(step == 2 || step == 4);
        int[][] lut = new int[step][];
        int[] first = new int[step], previous = new int[step];
        for (int i=0; i<step; i++) {
            first[i] = 8192;
            int same = 0;
            while (same < i && scan[same] != scan[i]) same++;
            lut[i] = same == i ? fused(scan[i]) : lut[same];
        }
        // Prediction resets at JPEG row boundaries, independent of output slices.
        int x = 0;
        for (int slice=0; slice<=slices; slice++) {
            int n = slice == slices ? tail : span;
            for (int y=0; y<height; y++) {
                int start = sink == null ? y*width + slice*span : 0;
                for (int pos=start; pos<start+n; pos++) {
                    int c = x & (step-1);
                    if (remaining < PREFIX) refill();
                    int entry = remaining < PREFIX ? 0 :
                            lut[c][(bits >>> (remaining-PREFIX))&((1<<PREFIX)-1)];
                    int delta;
                    if (entry == 0) delta = slow(scan[c]);
                    else {
                        remaining -= entry&31;
                        delta = entry>>5;
                    }
                    int value = ((x<step ? first[c] : previous[c])+delta)&16383;
                    if (x<step) first[c] = value;
                    previous[c] = value;
                    data[pos] = (short)value;
                    if (++x == width) x = 0;
                }
                if (sink != null) sink.accept(data,0,slice*span,y,n);
            }
        }
        check(remaining < 8 && (ended || (next()==255 && next()==217)));
    }

    private static void check(boolean valid) throws IIOException {
        if (!valid) throw new IIOException("Unsupported or damaged lossless JPEG");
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

    private void scan(int width, int height, short[] samples) throws IOException {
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
                if (stream != null) {
                    if (mode == 1 && shift == 0 && precision == 14) {
                        canon(width,height,samples,scan);
                    } else {
                        // General SOF3 fallback retains the other spatial predictors.
                        byte[] bytes = java.util.Arrays.copyOf(input.array(),input.capacity()+unread);
                        stream.readFully(bytes,input.capacity(),unread);
                        short[] flat = new short[width*height];
                        decode(bytes,width,height,flat);
                        int source = 0;
                        for (int slice=0; slice<=slices; slice++) {
                            int n = slice == slices ? tail : span;
                            for (int y=0; y<height; y++) {
                                if (sink == null) System.arraycopy(flat,source,samples,y*width+slice*span,n);
                                else sink.accept(flat,source,slice*span,y,n);
                                source += n;
                            }
                        }
                    }
                    return;
                }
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
