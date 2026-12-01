package com.photographer.focusstack.cr3.container;

import com.photographer.focusstack.cr3.bmff.IsoBox;
import javax.imageio.stream.ImageInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Unfragmented ISO BMFF tables. Only the first sample description is interpreted by the codec. */
final class Cr3SampleTable {
    static final int MAX_SAMPLES = 262_144;
    private Cr3SampleTable() {}

    static List<Cr3Sample> read(ImageInputStream in, IsoBox table, List<IsoBox> media,
                                long origin, int remaining) throws IOException {
        var seen = new java.util.HashSet<String>();
        for (var child : table.children()) {
            switch (child.type()) {
                case "stsd", "stsz", "stsc", "stts", "stco", "co64" ->
                        require(seen.add(child.type()), "duplicate " + child.type());
            }
        }
        var sizesBox = table.findChild("stsz");
        var stco = table.findChild("stco");
        var co64 = table.findChild("co64");
        if (sizesBox == null && stco == null && co64 == null) {
            require(!seen.contains("stsc") && !seen.contains("stts"), "orphan chunk mapping or timing");
            return List.of();
        }
        require(sizesBox != null && (stco == null ^ co64 == null), "missing or ambiguous sample tables");
        start(in, sizesBox, 12);
        long fixed = in.readUnsignedInt();
        int count = count(in, remaining);
        require(count > 0, "empty sample table");
        space(sizesBox, 12, count, fixed == 0 ? 4 : 0);
        long[] sizes = new long[count];
        for (int i = 0; i < count; i++) {
            sizes[i] = fixed == 0 ? in.readUnsignedInt() : fixed;
            require(sizes[i] > 0, "empty sample");
        }

        var offsetsBox = co64 == null ? stco : co64;
        start(in, offsetsBox, 8);
        int chunks = count(in, count);
        require(chunks > 0, "missing chunks");
        space(offsetsBox, 8, chunks, co64 == null ? 4 : 8);
        long[] offsets = new long[chunks];
        for (int i = 0; i < chunks; i++) {
            long relative = co64 == null ? in.readUnsignedInt() : in.readLong();
            offsets[i] = add(origin, relative);
        }

        var mapping = table.findChild("stsc");
        int[] perChunk = new int[chunks];
        if (mapping == null) {
            require(count == 1 && chunks == 1, "missing chunk mapping");
            perChunk[0] = 1;
        } else {
            start(in, mapping, 8);
            int runs = count(in, chunks);
            space(mapping, 8, runs, 12);
            int previous = 0, previousSize = 0;
            for (int i = 0; i < runs; i++) {
                int first = count(in, chunks);
                int size = count(in, count);
                require(first > previous && (i > 0 || first == 1) && size > 0
                        && in.readUnsignedInt() == 1, "invalid chunk mapping or sample description");
                if (previous > 0) java.util.Arrays.fill(perChunk, previous - 1, first - 1, previousSize);
                previous = first;
                previousSize = size;
            }
            require(previous > 0, "empty chunk mapping");
            java.util.Arrays.fill(perChunk, previous - 1, chunks, previousSize);
        }

        long[] durations = durations(in, table.findChild("stts"), count);
        var samples = new ArrayList<Cr3Sample>(count);
        long tick = 0;
        for (int chunk = 0; chunk < chunks; chunk++) {
            long offset = offsets[chunk];
            for (int j = 0; j < perChunk[chunk]; j++) {
                int i = samples.size();
                require(i < count, "excess chunk samples");
                long end = add(offset, sizes[i]);
                long duration = durations == null ? -1 : durations[i];
                samples.add(new Cr3Sample(offset, sizes[i], durations == null ? -1 : tick, duration));
                if (durations != null) tick = add(tick, duration);
                offset = end;
            }
            validateChunk(in, media, offsets[chunk], offset);
        }
        require(samples.size() == count, "sample count mismatch");
        return samples;
    }

    private static void validateChunk(ImageInputStream in, List<IsoBox> media, long start, long end)
            throws IOException {
        // Media boxes are in ascending physical order.
        int lo = 0, hi = media.size();
        while (lo < hi) {
            int middle = (lo + hi) >>> 1;
            if (media.get(middle).dataOffset() <= start) lo = middle + 1;
            else hi = middle;
        }
        require(lo > 0, "chunk outside media");
        var box = media.get(lo - 1);
        require(box.size() == 0 || end <= add(box.offset(), box.size()), "chunk outside media");
        if (in.length() < 0) {
            in.seek(end - 1);
            require(in.read() >= 0, "truncated media");
        }
    }

    static long timeScale(ImageInputStream in, IsoBox header) throws IOException {
        if (header == null) return 0;
        require(header.dataSize() >= 4, "truncated media header");
        in.seek(header.dataOffset());
        int version = in.readUnsignedByte();
        int skip = version == 1 ? 20 : 12;
        require((version == 0 || version == 1) && header.dataSize() >= skip + 4, "invalid media header");
        in.seek(header.dataOffset() + skip);
        return in.readUnsignedInt();
    }

    private static long[] durations(ImageInputStream in, IsoBox table, int count) throws IOException {
        if (table == null) return null;
        start(in, table, 8);
        int runs = count(in, count);
        space(table, 8, runs, 8);
        long[] result = new long[count];
        int i = 0;
        for (int r = 0; r < runs; r++) {
            int n = count(in, count - i);
            require(n > 0, "empty timing run");
            java.util.Arrays.fill(result, i, i + n, in.readUnsignedInt());
            i += n;
        }
        require(i == count, "sample timing count mismatch");
        return result;
    }

    private static void start(ImageInputStream in, IsoBox box, int size) throws IOException {
        require(box.dataSize() >= size, "truncated " + box.type());
        in.seek(box.dataOffset());
        require(in.readInt() == 0, "unsupported " + box.type() + " version or flags");
    }

    private static void space(IsoBox box, int header, int count, int width) throws IOException {
        require((long) count * width <= box.dataSize() - header, "truncated " + box.type());
    }

    private static int count(ImageInputStream in, int max) throws IOException {
        long value = in.readUnsignedInt();
        require(value <= max, "entry count exceeds bound");
        return (int) value;
    }

    private static long add(long a, long b) throws IOException {
        require(b >= 0 && a <= Long.MAX_VALUE - b, "offset or time overflow");
        return a + b;
    }

    private static void require(boolean valid, String message) throws IOException {
        if (!valid) throw new IOException("CR3 sample table: " + message);
    }
}
