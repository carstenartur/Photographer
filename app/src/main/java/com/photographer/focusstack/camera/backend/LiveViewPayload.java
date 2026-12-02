package com.photographer.focusstack.camera.backend;

import java.io.IOException;
import java.io.InputStream;

/** Shared encoded byte budget for interactive frames. Read one extra byte to detect unknown-length overflow. */
public final class LiveViewPayload {
    public static final int MAX_BYTES = 8 * 1024 * 1024;
    private LiveViewPayload() {}

    public static byte[] read(InputStream input, long declaredLength) throws IOException {
        if (declaredLength > MAX_BYTES) throw new IOException("Live view frame exceeds size limit");
        byte[] bytes = input.readNBytes(MAX_BYTES + 1);
        if (bytes.length > MAX_BYTES) throw new IOException("Live view frame exceeds size limit");
        return bytes;
    }
}
