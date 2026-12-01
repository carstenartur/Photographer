package com.photographer.focusstack.cr3.bmff;

import com.photographer.focusstack.cr3.container.Cr3Parser;
import com.photographer.focusstack.cr3.testutil.Cr3TestData;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.*;
import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BoundedSensorInspectionTest {
    @Test void declaredCoverSizesAreRejectedBeforePayloadReads() throws Exception {
        for (String type : new String[]{"PRVW", "THMB"}) {
            byte[] data = new byte[24];
            ByteBuffer.wrap(data).putInt(type.equals("PRVW") ? 20 : 16, (32 << 20) + 1);
            try (var in = new MemoryCacheImageInputStream(new ByteArrayInputStream(data))) {
                var box = new IsoBox(type, (32L << 20) + 32, 0);
                assertThrowsExactly(IOException.class, () -> {
                    if (type.equals("PRVW")) PrvwBox.parse(in, box); else ThmbBox.parse(in, box);
                });
            }
        }
    }

    @Test void sensorInspectionSeeksAcrossOptionalCoverWithoutReadingAJpegByte() throws Exception {
        byte[] file;
        try (var in = getClass().getResourceAsStream("/raw-frames/control.cr3")) { file = in.readAllBytes(); }
        var preview = ByteBuffer.allocate(16 + 2048).putInt(12, 2048).array();
        byte[] uuid = Cr3TestData.concat(IsoBmffReader.UUID_CANON_PRVW, new byte[8], Cr3TestData.buildBox("PRVW", preview));
        byte[] source = Cr3TestData.concat(file, Cr3TestData.buildBox("uuid", uuid));
        long start = source.length - 2048;
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(source)) {
            @Override public int read(byte[] b, int off, int len) throws IOException {
                long pos = getStreamPosition();
                if (pos < source.length && pos + len > start) fail("Read embedded preview bytes");
                return super.read(b, off, len);
            }
            @Override public int read() throws IOException {
                long pos = getStreamPosition();
                if (pos >= start && pos < source.length) fail("Read embedded preview byte");
                return super.read();
            }
        }) {
            var container = Cr3Parser.parseSensorTracks(input);
            assertNull(container.prvwBox());
            assertEquals(3, container.primaryRawTrack().sampleCount());
        }
    }
}
