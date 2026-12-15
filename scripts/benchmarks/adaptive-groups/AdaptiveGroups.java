package com.photographer.focusstack.cr3.raw.codec;

import com.photographer.focusstack.cr3.container.Cr3Parser;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import javax.imageio.stream.FileImageInputStream;

/** Replay the same entropy-decoded V2 detail rows with each revision of the expansion loop. */
final class AdaptiveGroups {
    private record Band(int index, int gain, int[][] coefficients) {
        CrxWaveletTile.RowReader expanded(CrxAdaptiveQuantization map) {
            var source = new CrxWaveletTile.RowReader() {
                private int next;
                @Override
                public void read(int[] output) {
                    System.arraycopy(coefficients[next++], 0, output, 0, output.length);
                }
            };
            var band = new CrxWaveletTile.Band(coefficients[0].length, coefficients.length, source);
            return map.expand(band, index, gain).rows();
        }
    }

    private record Frame(CrxAdaptiveQuantization map, List<Band> bands) {}

    private static Frame read(Path path) throws Exception {
        try (var input = new FileImageInputStream(path.toFile())) {
            var raw = Cr3Parser.parse(input).primaryRawTrack();
            var cmp = raw.cmp1();
            if (cmp.version() != 0x200 || cmp.waveletLevels() != 3) {
                throw new IllegalArgumentException("Expected a V2 C-RAW original");
            }
            var sample = raw.sample(0);
            byte[] data = new byte[Math.toIntExact(sample.size())];
            input.seek(sample.offset());
            input.readFully(data);
            var dir = CrxAdaptiveLossyDecoder.readDirectory(CrxTrackInput.fromArray(data), cmp.mdatHeaderSize());
            var map = CrxAdaptiveQuantization.read(new BitReader(data, dir.header().headerSize(), dir.mapLength()),
                    cmp.imageWidth(), cmp.imageHeight());
            var shapes = CrxWaveletTile.shapes(cmp.imageWidth() / 2, cmp.imageHeight() / 2, false, false);
            var bands = new ArrayList<Band>();
            for (var plane : dir.header().tiles().getFirst().planes()) {
                for (int i = 4; i < shapes.length; i++) {
                    var band = plane.subbands().get(i);
                    var shape = shapes[i];
                    var rows = CrxWaveletDetail.band(data, Math.toIntExact(band.dataOffset()),
                            Math.toIntExact(band.dataSize()) - band.paddingBytes(),
                            shape.width(), shape.height(), 1).rows();
                    int[][] values = new int[shape.height()][shape.width()];
                    for (int[] row : values) rows.read(row);
                    bands.add(new Band(i, i == 9 ? 16 : i == 4 || i == 5 ? 4 : 8, values));
                }
            }
            return new Frame(map, bands);
        }
    }

    private static int expand(Frame frame, MessageDigest digest) throws Exception {
        int check = 0;
        for (var band : frame.bands) {
            var reader = band.expanded(frame.map);
            int[] row = new int[band.coefficients[0].length];
            var bytes = digest == null ? null : ByteBuffer.allocate(Integer.BYTES * row.length);
            for (int y = 0; y < band.coefficients.length; y++) {
                reader.read(row);
                check = 31 * check + row[y % row.length];
                if (bytes != null) {
                    bytes.asIntBuffer().put(row);
                    digest.update(bytes.array());
                }
            }
        }
        return check;
    }

    public static void main(String[] args) throws Exception {
        var frame = read(Path.of(args[0]));
        var sha = MessageDigest.getInstance("SHA-256");
        expand(frame, sha);
        System.out.println("SHA256 " + HexFormat.of().formatHex(sha.digest()));
        var threads = ManagementFactory.getThreadMXBean();
        for (int i = -Integer.parseInt(args[1]); i < Integer.parseInt(args[2]); i++) {
            long cpu = threads.getCurrentThreadCpuTime();
            long start = System.nanoTime();
            int check = expand(frame, null);
            long elapsed = System.nanoTime() - start;
            if (i >= 0) System.out.printf("GROUP %d %d %d%n", elapsed,
                    threads.getCurrentThreadCpuTime() - cpu, check);
        }
    }
}
