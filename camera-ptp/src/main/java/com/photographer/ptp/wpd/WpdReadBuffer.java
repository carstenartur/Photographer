package com.photographer.ptp.wpd;

import com.photographer.ptp.core.PtpException;
import java.io.ByteArrayOutputStream;

/** Budget the requested WPD transfer chunk as well as the bytes retained from its response. */
final class WpdReadBuffer {
    private static final int CHUNK = 512 * 1024;
    private final int limit;
    private final ByteArrayOutputStream output = new ByteArrayOutputStream();

    WpdReadBuffer(int limit) {
        if (limit < 0) throw new IllegalArgumentException("Invalid WPD transfer limit");
        this.limit = limit;
    }

    int nextChunk(int optimal) {
        int wanted = optimal > 0 ? Math.min(CHUNK, optimal) : CHUNK;
        return (int) Math.min(wanted, 1L + limit - output.size());
    }

    static void checkNativeLength(int length, int requested) {
        if (length < 0 || length > requested) throw new PtpException("Invalid WPD transfer buffer length");
    }

    void append(byte[] chunk, int received, int requested) {
        checkNativeLength(chunk.length, requested);
        if (received < 0 || received > chunk.length || received > limit - output.size()) {
            throw new PtpException("WPD transfer exceeds requested bounds");
        }
        output.write(chunk, 0, received);
    }

    byte[] bytes() { return output.toByteArray(); }
}
