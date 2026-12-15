package com.photographer.focusstack.cr3.raw.codec;

import com.photographer.focusstack.cr3.container.Cr3Parser;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import javax.imageio.stream.FileImageInputStream;

/** Replay the physical detail rows of the fixed V1 and V2 C-RAW originals. */
final class DetailRows {
    private record Band(byte[] track, int start, int count, int width, int height, int factor) {
        BitReader reader() {
            return new BitReader(track, start, count);
        }
        CrxWaveletTile.RowReader rows(BitReader reader) throws Exception {
            return CrxWaveletDetail.band(reader, width, height, factor).rows();
        }
    }

    private static List<Band> bands(Path path) throws Exception {
        var bands = new ArrayList<Band>();
        try (var input = new FileImageInputStream(path.toFile())) {
            var raw = Cr3Parser.parse(input).primaryRawTrack();
            var cmp = raw.cmp1();
            if (cmp.waveletLevels() != 3) throw new IllegalArgumentException("Expected C-RAW");
            var sample = raw.sample(0);
            byte[] data = new byte[Math.toIntExact(sample.size())];
            input.seek(sample.offset());
            input.readFully(data);
            boolean adaptive = cmp.version() == 0x200;
            var header = adaptive
                    ? CrxAdaptiveLossyDecoder.readDirectory(CrxTrackInput.fromArray(data), cmp.mdatHeaderSize()).header()
                    : CrxHeader.parseDirectory(data, cmp.mdatHeaderSize(), CrxHeader.CodecVersion.V1);
            for (int index = 0; index < header.tiles().size(); index++) {
                var tile = header.tiles().get(index);
                var shapes = CrxWaveletTile.shapes(cmp.tileWidth() / 2, cmp.imageHeight() / 2,
                        index > 0, index + 1 < header.tiles().size());
                for (var plane : tile.planes()) {
                    for (int i = 1; i < shapes.length; i++) {
                        var band = plane.subbands().get(i);
                        int factor = adaptive ? 1 : CrxLossyDecoder.uniformQuantizationStep(band.quantValue());
                        bands.add(new Band(data, Math.toIntExact(band.dataOffset()),
                                Math.toIntExact(band.dataSize()) - band.paddingBytes(),
                                shapes[i].width(), shapes[i].height(), factor));
                    }
                }
            }
        }
        return bands;
    }

    // Include the exact position, even for an incomplete byte. Exclude prefetched bits.
    private static String verify(List<Band> bands) throws Exception {
        var sha = MessageDigest.getInstance("SHA-256");
        Field next = BitReader.class.getDeclaredField("nextByte");
        Field available = BitReader.class.getDeclaredField("available");
        next.setAccessible(true);
        available.setAccessible(true);
        for (var b : bands) {
            var bits = b.reader();
            var rows = b.rows(bits);
            int[] row = new int[b.width()];
            var bytes = ByteBuffer.allocate(Long.BYTES + Integer.BYTES * row.length);
            for (int y = 0; y < b.height(); y++) {
                rows.read(row);
                bytes.clear().putLong(8L * next.getInt(bits) - available.getInt(bits));
                bytes.asIntBuffer().put(row);
                sha.update(bytes.array());
            }
        }
        return HexFormat.of().formatHex(sha.digest());
    }

    public static void main(String[] args) throws Exception {
        var path = Path.of(args[0]);
        var bands = bands(path);
        System.out.printf("CHECK %s %d %d %s%n", path.getFileName(), bands.size(),
                bands.stream().mapToInt(Band::height).sum(), verify(bands));
        var threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        for (int i = -Integer.parseInt(args[1]); i < Integer.parseInt(args[2]); i++) {
            long bytes = threads.getCurrentThreadAllocatedBytes();
            long cpu = threads.getCurrentThreadCpuTime();
            long start = System.nanoTime();
            int check = decode(bands);
            long elapsed = System.nanoTime() - start;
            if (i >= 0) System.out.printf("ROW %d %d %d %d%n", elapsed,
                    threads.getCurrentThreadCpuTime() - cpu, threads.getCurrentThreadAllocatedBytes() - bytes, check);
        }
    }

    private static int decode(List<Band> bands) throws Exception {
        int check = 0;
        for (var band : bands) {
            int[] row = new int[band.width()];
            var rows = band.rows(band.reader());
            for (int y = 0; y < band.height(); y++) {
                rows.read(row);
                check = check * 31 + row[y % row.length];
            }
        }
        return check;
    }
}
