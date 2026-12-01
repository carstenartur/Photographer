package com.photographer.focusstack.cr3.decode;

import com.photographer.focusstack.cr3.Cr3Exception;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.Rectangle;
import java.io.*;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class Cr3SelectionTest {
    @Test void unsupportedSecondaryPayloadRemainsExactlyExtractable() throws Exception {
        byte[] file;
        try (var source = getClass().getResourceAsStream("/raw-frames/control.cr3")) { file = source.readAllBytes(); }
        int start;
        try (var in = new MemoryCacheImageInputStream(new ByteArrayInputStream(file)); var decoder = new Cr3Decoder()) {
            decoder.setInput(in);
            start = (int) decoder.getRawTracks().getLast().dataOffset();
        }
        file[start] = 0;
        try (var in = new MemoryCacheImageInputStream(new ByteArrayInputStream(file)); var decoder = new Cr3Decoder()) {
            decoder.setInput(in);
            assertThrows(Cr3Exception.class, () -> decoder.readSecondarySensor(1, 0, 1));
            var encoded = new ByteArrayOutputStream();
            decoder.copyEncodedSample(1, 0, encoded);
            assertArrayEquals(java.util.Arrays.copyOfRange(file, start, start + 140), encoded.toByteArray());
        }
    }

    @Test void distinctFramesAndSecondaryOnStreamAndChannel(@TempDir Path temp) throws Exception {
        byte[] file;
        try (var source = getClass().getResourceAsStream("/raw-frames/control.cr3")) {
            file = source.readAllBytes();
        }
        var path = Files.write(temp.resolve("control.cr3"), file);
        try (var in = new MemoryCacheImageInputStream(new ByteArrayInputStream(file)); var root = new Cr3Decoder()) {
            for (boolean stream : new boolean[]{true, false}) {
                if (stream) root.setInput(in); else root.setInput(path);
                assertEquals(3, root.getFrameCount());
                assertEquals(2, root.getRawTracks().size());
                for (int i : new int[]{2, 0, 1}) {
                    int base = new int[]{1000, 5000, 11000}[i];
                    try (var view = root.selectFrame(i)) {
                        var region = view.decodeRawRegion(Cr3DecodeOptions.rawSensor(), new Rectangle(1, 0, 1, 2), 1, 1);
                        assertArrayEquals(new int[]{base + 1, base + 3}, region.getRaster().getPixels(0,0,1,2,(int[]) null));
                        assertNotNull(view.decode(Cr3DecodeOptions.rawProcessed()));
                        if (i > 0) {
                            assertNull(view.getMetadata());
                            assertNull(view.getCaptureColorData());
                            assertThrows(Cr3Exception.class, () -> view.decode(Cr3DecodeOptions.defaults()));
                        }
                    }
                    var copied = new ByteArrayOutputStream();
                    root.copyEncodedSample(0, i, copied);
                    int start = (int) root.primaryTrack().sample(i).offset();
                    assertArrayEquals(java.util.Arrays.copyOfRange(file, start, start + 140), copied.toByteArray());
                }
                var secondary = root.readSecondarySensor(1, 0, 1);
                assertEquals(3200, secondary.getRaster().getSample(0, 0, 0));
                assertThrows(IllegalArgumentException.class, () -> root.readSecondarySensor(0, 0, 1));
                assertThrows(IndexOutOfBoundsException.class, () -> root.selectFrame(3));
            }
        }
    }
}
