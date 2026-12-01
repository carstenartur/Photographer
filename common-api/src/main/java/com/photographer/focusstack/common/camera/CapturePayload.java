package com.photographer.focusstack.common.camera;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;

import static java.nio.file.StandardOpenOption.*;

/** Byte budget for capture APIs that must return one in-memory original. */
public final class CapturePayload {
    public static final int MAX_BYTES = 128 * 1024 * 1024;
    private static final int BLOCK = 64 * 1024;

    private CapturePayload() {}

    public static final class TooLarge extends RuntimeException {
        public TooLarge() { super("Captured image exceeds the 128 MiB transfer limit"); }
    }

    /** Caller owns the stream. Never reserve a full-frame heap buffer for an unmeasured body. */
    public static byte[] read(InputStream input, long declaredLength) throws IOException {
        if (declaredLength > MAX_BYTES) throw new TooLarge();
        if (declaredLength >= 0) {
            byte[] data = new byte[(int) declaredLength];
            new DataInputStream(input).readFully(data);
            if (input.read() >= 0) {
                if (declaredLength == MAX_BYTES) throw new TooLarge();
                throw new IOException("Captured image exceeds its declared length");
            }
            return data;
        }

        byte[] block = input.readNBytes(BLOCK);
        if (block.length < BLOCK) return block;
        Path stage = Files.createTempFile("photographer-capture-", ".part");
        try (FileChannel file = FileChannel.open(stage, READ, WRITE, DELETE_ON_CLOSE)) {
            long length = 0;
            int count = block.length;
            while (count != -1) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("Capture interrupted");
                if (count == 0) throw new IOException("Capture transfer made no progress");
                if (length + count > MAX_BYTES) throw new TooLarge();
                ByteBuffer bytes = ByteBuffer.wrap(block, 0, count);
                while (bytes.hasRemaining()) file.write(bytes);
                length += count;
                count = input.read(block, 0, (int) Math.min(BLOCK, MAX_BYTES + 1L - length));
            }
            file.position(0);
            ByteBuffer data = ByteBuffer.allocate((int) length);
            while (data.hasRemaining()) {
                if (file.read(data) < 0) throw new IOException("Truncated capture staging file");
            }
            return data.array();
        } finally {
            Files.deleteIfExists(stage);
        }
    }
}
