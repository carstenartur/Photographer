package com.photographer.focusstack.common.camera;

import org.junit.jupiter.api.Test;
import java.io.ByteArrayInputStream;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

class CapturePayloadTest {
    @Test void declaredAndStagedUnknownLengthOriginalsHaveIdenticalBytes() throws Exception {
        byte[] source = new byte[160 * 1024 + 17];
        new java.util.Random(43).nextBytes(source);
        assertArrayEquals(source, CapturePayload.read(new ByteArrayInputStream(source), source.length));
        assertArrayEquals(source, CapturePayload.read(new ByteArrayInputStream(source), -1));
    }

    @Test void rejectsSourceThatShrinksOrGrowsAgainstItsDeclaredLength() {
        byte[] data = {1, 2};
        assertThrows(IOException.class, () -> CapturePayload.read(new ByteArrayInputStream(data), 3));
        assertThrows(IOException.class, () -> CapturePayload.read(new ByteArrayInputStream(data), 1));
    }
}
