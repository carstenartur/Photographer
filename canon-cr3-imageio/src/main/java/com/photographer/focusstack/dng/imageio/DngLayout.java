package com.photographer.focusstack.dng.imageio;

import static com.photographer.focusstack.dng.imageio.DngTags.*;

import java.awt.Rectangle;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import javax.imageio.IIOException;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.plugins.tiff.TIFFDirectory;
import javax.imageio.stream.ImageInputStream;

/** Bounded classic TIFF walk. Offsets remain relative to the original stream position. */
final class DngLayout {
    private static final Set<Integer> FIELDS = Set.of(254, 256, 257, 258, 259, 262, 266, 273, 274, 277,
            278, 279, 284, 317, 322, 323, 324, 325, 330, 339, 33421, 33422, 50706, 50710, 50711, 50712, 50717);
    private final long base;
    private final ByteOrder order;
    private final Map<Integer, long[]> fields;
    final int width, height, bands, bits, compression;
    final ImageTypeSpecifier type;
    private final int tileWidth, tileHeight, across;
    private final long[] offsets, sizes;
    private final boolean tiled;

    private static void require(boolean valid) throws IIOException {
        if (!valid) throw new IIOException("Invalid or unsupported DNG layout");
    }

    static DngLayout find(ImageInputStream in) throws IOException {
        long base = in.getStreamPosition();
        ByteOrder saved = in.getByteOrder();
        in.mark();
        try {
            int marker = in.readUnsignedShort();
            if (marker != 0x4949 && marker != 0x4d4d) return null;
            in.setByteOrder(marker == 0x4949 ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
            if (in.readUnsignedShort() != 42) return null;
            var pending = new ArrayDeque<Long>();
            var seen = new HashSet<Long>();
            pending.add(in.readUnsignedInt());
            Map<Integer, long[]> root = null;
            int budget = 1 << 20;
            while (!pending.isEmpty()) {
                long offset = pending.remove();
                require(offset >= 8 && seen.size() < 32 && seen.add(offset));
                in.seek(Math.addExact(base, offset));
                int entries = in.readUnsignedShort();
                require(entries <= 2048);
                var tags = new HashMap<Integer, long[]>();
                for (int i = 0; i < entries; i++) {
                    int tag = in.readUnsignedShort(), kind = in.readUnsignedShort();
                    long count = in.readUnsignedInt(), pos = in.getStreamPosition();
                    int bytes = switch (kind) { case 1 -> 1; case 3 -> 2; case 4, 13 -> 4; default -> 0; };
                    if (FIELDS.contains(tag) && bytes != 0) {
                        require(count > 0 && count <= 131072 && (budget -= (int) count) >= 0);
                        if (count * bytes > 4) in.seek(Math.addExact(base, in.readUnsignedInt()));
                        long[] values = new long[(int) count];
                        for (int j = 0; j < count; j++) {
                            values[j] = bytes == 1 ? in.readUnsignedByte()
                                    : bytes == 2 ? in.readUnsignedShort() : in.readUnsignedInt();
                        }
                        require(tags.put(tag, values) == null);
                    }
                    in.seek(pos + 4);
                }
                if (root == null) {
                    root = tags;
                    var version = root.get(50706);
                    if (version == null || version.length != 4 || version[0] != 1) return null;
                }
                long photo = scalar(tags, 262, 0);
                if ((photo == 32803 || photo == 34892) && (scalar(tags, 254, 0) & 1) == 0) {
                    tags.put(50706, root.get(50706));
                    if (root.containsKey(274)) tags.putIfAbsent(274, root.get(274));
                    return new DngLayout(base, in.getByteOrder(), tags);
                }
                long[] children = tags.getOrDefault(330, new long[0]);
                require(children.length + pending.size() <= 32);
                for (long child : children) pending.add(child);
                long next = in.readUnsignedInt();
                if (next != 0) pending.add(next);
            }
            return null;
        } catch (EOFException | ArithmeticException ex) {
            throw new IIOException("Truncated or oversized DNG directory", ex);
        } finally {
            in.setByteOrder(saved);
            in.reset();
        }
    }

    private static long scalar(Map<Integer,long[]> tags, int tag, int fallback) throws IIOException {
        long[] values = tags.get(tag);
        if (values == null) return fallback;
        require(values.length == 1);
        return values[0];
    }

    private int number(int tag, int fallback) throws IIOException {
        return Math.toIntExact(scalar(fields, tag, fallback));
    }

    private DngLayout(long base, ByteOrder order, Map<Integer,long[]> fields) throws IIOException {
        this.base = base;
        this.order = order;
        this.fields = fields;
        width = number(256, 0);
        height = number(257, 0);
        bands = number(262, 0) == 34892 ? 3 : 1;
        require(width >= 2 && height >= 2 && width <= 65536 && height <= 65536
                && (long) width * height <= 64_000_000 && (long) width * height * bands <= 96_000_000);
        long[] depths = fields.get(258);
        require(depths != null && depths.length == bands);
        bits = Math.toIntExact(depths[0]);
        compression = number(259, 1);
        require((bits == 10 || bits == 12 || bits == 14 || bits == 16)
                && Arrays.stream(depths).allMatch(b -> b == bits) && (compression == 1 || compression == 7)
                && number(277, 1) == bands && number(284, 1) == 1 && number(266, 1) == 1
                && number(317, 1) == 1 && number(50711, 1) == 1
                && Arrays.stream(fields.getOrDefault(339, new long[]{1})).allMatch(v -> v == 1));
        if (bands == 1) {
            require(Arrays.equals(fields.get(33421), new long[]{2,2}));
            long[] cfa = fields.get(33422);
            require(cfa != null && cfa.length == 4);
            var colors = fields.getOrDefault(50710, new long[]{0,1,2});
            long[] pattern = new long[4];
            for (int i = 0; i < 4; i++) {
                require(cfa[i] < colors.length);
                pattern[i] = colors[(int) cfa[i]];
            }
            require((pattern[0] == 1 && pattern[3] == 1 && redBlue(pattern[1], pattern[2]))
                    || (pattern[1] == 1 && pattern[2] == 1 && redBlue(pattern[0], pattern[3])));
            fields.put(33422, pattern);
        }
        tiled = fields.containsKey(324);
        tileWidth = tiled ? number(322, 0) : width;
        tileHeight = tiled ? number(323, 0) : (int) Math.min(height, scalar(fields, 278, height));
        require(tileWidth > 0 && tileHeight > 0 && tileWidth <= 65536 && tileHeight <= 65536);
        across = Math.ceilDiv(width, tileWidth);
        long count = (long) across * Math.ceilDiv(height, tileHeight);
        offsets = fields.get(tiled ? 324 : 273);
        sizes = fields.get(tiled ? 325 : 279);
        require(offsets != null && sizes != null && count == offsets.length && count == sizes.length
                && count * tileWidth * tileHeight * bands <= 128_000_000);
        long budget = 256L << 20;
        for (int i = 0; i < sizes.length; i++) {
            require(offsets[i] >= 8 && sizes[i] > 0 && (budget -= sizes[i]) >= 0);
        }
        type = bands == 1 ? ImageTypeSpecifier.createFromBufferedImageType(BufferedImage.TYPE_USHORT_GRAY)
                : ImageTypeSpecifier.createInterleaved(ColorSpace.getInstance(ColorSpace.CS_LINEAR_RGB),
                        new int[]{0,1,2}, DataBuffer.TYPE_USHORT, false, false);
    }

    private static boolean redBlue(long a, long b) {
        return (a == 0 && b == 2) || (a == 2 && b == 0);
    }

    TIFFDirectory directory() throws IIOException {
        var dir = emptyDirectory();
        dir.addTIFFField(longs(256, width));
        dir.addTIFFField(longs(257, height));
        dir.addTIFFField(shorts(258, Arrays.stream(fields.get(258)).mapToInt(Math::toIntExact).toArray()));
        dir.addTIFFField(shorts(259, compression));
        dir.addTIFFField(shorts(262, number(262, 0)));
        dir.addTIFFField(shorts(277, bands));
        dir.addTIFFField(shorts(274, number(274, 1)));
        for (int tag : new int[]{50706, 33422, 33421}) {
            if (!fields.containsKey(tag) || (bands == 3 && tag != 50706)) continue;
            int[] values = Arrays.stream(fields.get(tag)).mapToInt(Math::toIntExact).toArray();
            dir.addTIFFField(tag == 33421 ? shorts(tag, values) : bytes(tag, values));
        }
        return dir;
    }

    void read(ImageInputStream in, BufferedImage image, Rectangle src, Rectangle dst, ImageReadParam param)
            throws IOException {
        int dx = param == null ? 1 : param.getSourceXSubsampling();
        int dy = param == null ? 1 : param.getSourceYSubsampling();
        int[] from = param == null ? null : param.getSourceBands();
        int[] to = param == null ? null : param.getDestinationBands();
        int n = from == null ? bands : from.length;
        long[] table = fields.get(50712);
        var raster = image.getRaster();
        for (int i = 0; i < offsets.length; i++) {
            int x = i % across * tileWidth, y = i / across * tileHeight;
            int rows = tiled ? tileHeight : Math.min(tileHeight, height - y);
            if (!src.intersects(x, y, tileWidth, rows)) continue;
            long position = Math.addExact(base, offsets[i]);
            require(in.length() < 0 || sizes[i] <= in.length() - position);
            int stride = tileWidth * bands;
            if (compression == 1) require(sizes[i] >= (long) rows * Math.ceilDiv(stride * bits, 8));
            byte[] data = new byte[(int) sizes[i]];
            in.seek(position);
            in.readFully(data);
            short[] values = new short[rows * stride];
            if (compression == 7) LosslessJpeg.decode(data, stride, rows, values);
            else unpack(data, values, stride, rows);
            int endY = Math.min(dst.height, Math.ceilDiv(y + rows - src.y, dy));
            int endX = Math.min(dst.width, Math.ceilDiv(x + tileWidth - src.x, dx));
            for (int v = Math.max(0, Math.ceilDiv(y - src.y, dy)); v < endY; v++) {
                for (int u = Math.max(0, Math.ceilDiv(x - src.x, dx)); u < endX; u++) {
                    int pos = (src.y + v * dy - y) * stride + (src.x + u * dx - x) * bands;
                    for (int b = 0; b < n; b++) {
                        int code = values[pos + (from == null ? b : from[b])] & 65535;
                        if (table != null) {
                            require(code < table.length && table[code] <= 65535);
                            code = (int) table[code];
                        }
                        raster.setSample(dst.x + u, dst.y + v, to == null ? b : to[b], code);
                    }
                }
            }
        }
    }

    private void unpack(byte[] data, short[] samples, int stride, int rows) {
        int p = 0;
        for (int y = 0; y < rows; y++) {
            int value = 0, left = 0;
            for (int x = 0; x < stride; x++) {
                if (bits == 16 && order == ByteOrder.LITTLE_ENDIAN) {
                    samples[y * stride + x] = (short) ((data[p] & 255) | data[p + 1] << 8);
                    p += 2;
                } else {
                    while (left < bits) {
                        value = value << 8 | (data[p++] & 255);
                        left += 8;
                    }
                    left -= bits;
                    samples[y * stride + x] = (short) ((value >>> left) & ((1 << bits) - 1));
                }
            }
        }
    }
}
