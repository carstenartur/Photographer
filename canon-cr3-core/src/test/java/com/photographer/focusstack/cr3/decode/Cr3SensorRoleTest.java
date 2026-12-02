package com.photographer.focusstack.cr3.decode;

import org.junit.jupiter.api.Test;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

class Cr3SensorRoleTest {
    private static byte[] control() throws IOException {
        try (var in = Cr3SensorRoleTest.class.getResourceAsStream("/raw-frames/control.cr3")) { return in.readAllBytes(); }
    }
    private static int find(byte[] data, String type) { return new String(data, StandardCharsets.ISO_8859_1).indexOf(type); }
    private static void rename(byte[] data, String from, String to) {
        ByteBuffer.wrap(data).position(find(data, from)).put(to.getBytes(StandardCharsets.US_ASCII));
    }
    private static void assertSelection(byte[] data, int index, int count) throws Exception {
        try (var in = new MemoryCacheImageInputStream(new ByteArrayInputStream(data)); var decoder = new Cr3Decoder()) {
            decoder.setInput(in);
            assertEquals(count, decoder.getFrameCount());
            assertEquals(index, decoder.primaryTrack() == null ? -1 : decoder.primaryTrack().index());
            assertTrue(decoder.getRawTracks().stream().allMatch(t -> t.sampleCount() > 0));
            assertThrows(IndexOutOfBoundsException.class, () -> decoder.copyEncodedSample(0, 0, OutputStream.nullOutputStream()));
            if (index >= 0) {
                var out = new ByteArrayOutputStream();
                decoder.copyEncodedSample(index,0,out);
                assertEquals(140, out.size());
            }
        }
    }

    @Test void structuralJpegWrapperIsExcludedWhenNoDescriptorsAreAvailable() throws Exception {
        var file = control();
        rename(file, "CCTP", "free");
        rename(file, "CMP1", "JPEG");
        assertSelection(file, 1, 1);
    }

    @Test void explicitJpegOrConflictingDeclarationsCannotBecomeRaw() throws Exception {
        var jpeg = control();
        rename(jpeg, "CRAW", "jpeg");
        assertSelection(jpeg, -1, 0);
        var conflict = control();
        int second = new String(conflict, StandardCharsets.ISO_8859_1).lastIndexOf("CCDT");
        ByteBuffer.wrap(conflict).putInt(second + 16, 1);
        assertSelection(conflict, -1, 0);
    }

    @Test void truncatedCompressionDescriptorCannotBorrowBytesFromTheFollowingBox() throws Exception {
        var file = control();
        ByteBuffer.wrap(file).putInt(find(file, "CMP1") - 4, 8);
        assertSelection(file, -1, 0);
    }

    @Test void ambiguousFallbackAndOrphanMappingsAreDeclined() throws Exception {
        var file = control();
        rename(file, "CCTP", "free");
        assertSelection(file, -1, 0);
        rename(file, "stsz", "free");
        rename(file, "co64", "free");
        try (var in = new MemoryCacheImageInputStream(new ByteArrayInputStream(file)); var decoder = new Cr3Decoder()) {
            assertThrows(IOException.class, () -> decoder.setInput(in));
        }
        rename(file, "stsc", "free");
        rename(file, "stts", "free");
        assertSelection(file, 1, 1);
    }
}
