package com.photographer.focusstack.cr3.container;

import org.junit.jupiter.api.Test;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import static org.assertj.core.api.Assertions.*;

class Cr3SampleTableTest {
    static byte[] control() throws IOException {
        try (var source = Cr3SampleTableTest.class.getResourceAsStream("/raw-frames/control.cr3")) {
            return source.readAllBytes();
        }
    }

    @Test void heterogeneousRunsAndSeparateMediaBoxesRespectStreamOrigin() throws Exception {
        byte[] file = control();
        var joined = ByteBuffer.allocate(file.length + 37).position(37).put(file);
        try (var in = new MemoryCacheImageInputStream(new ByteArrayInputStream(joined.array()))) {
            in.seek(37);
            var tracks = Cr3Parser.parse(in).tracks();
            var main = tracks.getFirst();
            var extra = tracks.getLast();
            assertThat(main.sampleCount()).isEqualTo(3);
            assertThat(extra.sampleCount()).isOne();
            assertThat(extra.type()).isEqualTo(Cr3Track.TrackType.CRX_DUAL_PIXEL);
            assertThat(main.sample(1).offset()).isEqualTo(main.dataOffset() + 140);
            assertThat(extra.sample(0).offset()).isEqualTo(main.dataOffset() + 280);
            assertThat(main.sample(2).offset()).isEqualTo(37 + file.length - 140);
            assertThat(main.sample(2).decodeTime()).isEqualTo(10);
            assertThat(main.sample(2).duration()).isEqualTo(7);
            assertThat(main.timeScale()).isEqualTo(1000);
        }
    }

    @Test void honorsDifferentPerSampleLengthsInsideOneChunk() throws Exception {
        byte[] file = control();
        int table = locate(file, "stsz");
        ByteBuffer.wrap(file).putInt(table + 16, 139).putInt(table + 20, 141);
        try (var in = new MemoryCacheImageInputStream(new ByteArrayInputStream(file))) {
            var track = Cr3Parser.parse(in).tracks().getFirst();
            assertThat(track.sample(1).offset()).isEqualTo(track.dataOffset() + 139);
            assertThat(track.sample(1).size()).isEqualTo(141);
            assertThat(track.sample(2).size()).isEqualTo(140);
        }
    }

    @Test void rejectsAmbiguousOrUnboundedMappings() throws Exception {
        for (String mutation : new String[]{"no stsc", "description", "chunk count", "mapping", "overflow",
                "outside media", "truncated table", "excess samples", "timing"}) {
            byte[] data = control();
            var bytes = ByteBuffer.wrap(data);
            int runs = locate(data, "stsc"), offsets = locate(data, "co64"), sizes = locate(data, "stsz");
            switch (mutation) {
                case "no stsc" -> bytes.putInt(runs, 0x66726565);
                case "description" -> bytes.putInt(runs + 20, 2);
                case "chunk count" -> bytes.putInt(offsets + 8, 99999);
                case "mapping" -> bytes.putInt(runs + 16, 3);
                case "overflow" -> bytes.putLong(offsets + 12, Long.MAX_VALUE);
                case "outside media" -> bytes.putLong(offsets + 12, data.length - 10);
                case "truncated table" -> bytes.putInt(sizes + 12, 4);
                case "excess samples" -> { bytes.putInt(sizes + 8, 140); bytes.putInt(sizes + 12, -1); }
                case "timing" -> bytes.putInt(locate(data, "stts") + 12, 3);
            }
            try (var in = new MemoryCacheImageInputStream(new ByteArrayInputStream(data))) {
                assertThatThrownBy(() -> Cr3Parser.parse(in)).as(mutation).isInstanceOf(IOException.class);
            }
        }
    }

    private static int locate(byte[] data, String type) {
        return new String(data, StandardCharsets.ISO_8859_1).indexOf(type);
    }
}
