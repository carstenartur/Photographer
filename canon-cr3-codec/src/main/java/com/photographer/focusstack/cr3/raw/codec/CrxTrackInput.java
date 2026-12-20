package com.photographer.focusstack.cr3.raw.codec;

import javax.imageio.stream.ImageInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.Objects;

/**
 * Random access to the selected CRX sample. The sample origin is a position in the backing input and
 * window offsets are relative to that origin. Each active entropy stream owns its
 * mutable read-ahead window. The caller owns the backing channel, stream or array.
 */
final class CrxTrackInput {
    private static final int READ_AHEAD = 32 * 1024;
    @FunctionalInterface
    private interface Reader {
        void readFully(long position, ByteBuffer target) throws IOException;
    }

    private final byte[] bytes;
    private final Reader reader;
    private final long start;
    final int length;

    private CrxTrackInput(byte[] bytes, Reader reader, long start, int length) {
        this.bytes = bytes;
        this.reader = reader;
        this.start = start;
        this.length = length;
    }

    static CrxTrackInput fromArray(byte[] bytes) {
        return new CrxTrackInput(bytes, null, 0, bytes.length);
    }

    static CrxTrackInput fromStream(ImageInputStream input, long start, int length) throws IOException {
        Objects.requireNonNull(input);
        long end = checkedEnd(start, length);
        synchronized (input) {
            // Entropy readers may legitimately finish before the last padding byte.
            long fileLength = input.length();
            if (fileLength < 0) {
                input.seek(end - 1);
                input.readUnsignedByte();
            } else if (end > fileLength) {
                throw new EOFException("Incomplete CRX track");
            }
        }
        return new CrxTrackInput(null, (position, target) -> {
            synchronized (input) {
                input.seek(position);
                input.readFully(target.array(), 0, target.remaining());
            }
        }, start, length);
    }

    static CrxTrackInput fromChannel(FileChannel channel, long start, int length) throws IOException {
        Objects.requireNonNull(channel);
        if (checkedEnd(start, length) > channel.size()) {
            throw new EOFException("Incomplete CRX track");
        }
        return new CrxTrackInput(null, (position, target) -> {
            while (target.hasRemaining()) {
                int n = channel.read(target, position + target.position());
                if (n < 0) throw new EOFException("Incomplete CRX byte slice");
                if (n == 0) throw new IOException("No progress reading CRX byte slice");
            }
        }, start, length);
    }

    private static long checkedEnd(long start, int length) throws IOException {
        if (start < 0 || length <= 0 || start > Long.MAX_VALUE - length) {
            throw new IOException("Invalid CRX track extent");
        }
        return start + length;
    }

    Window window(int offset, int count) {
        return window(offset, count, READ_AHEAD);
    }

    Window window(int offset, int count, int readAhead) {
        if (offset < 0 || count < 0 || offset > length - count) {
            throw new IllegalArgumentException("Invalid CRX byte slice");
        }
        if (readAhead < Long.BYTES) {
            throw new IllegalArgumentException("CRX read-ahead must fit an entropy word");
        }
        return bytes != null ? new Window(bytes, offset, count)
                : new Window(reader, start + offset, count, new byte[Math.min(count, readAhead)]);
    }

    /** The caller consumes one window completely before lending its buffer again. */
    Window losslessWindow(int offset, int count, byte[] buffer) {
        if (bytes != null) return window(offset, count);
        if (offset < 0 || count < 0 || offset > length - count || buffer.length < Long.BYTES) {
            throw new IllegalArgumentException("Invalid lossless CRX window");
        }
        return new Window(reader, start + offset, count, buffer);
    }

    byte[] losslessBuffer() {
        return bytes == null ? new byte[Math.min(length, 16 * 1024)] : null;
    }

    /** Positions are slice-relative. Array slices share storage and stream slices refill within their extent. */
    static final class Window {
        private final byte[] data;
        private final Reader reader;
        private final ByteBuffer target;
        private final long start;
        final int length;
        private int base;
        private int limit;

        Window(byte[] bytes, int offset, int length) {
            if (offset < 0 || length < 0 || offset > bytes.length - length) {
                throw new IllegalArgumentException("Invalid CRX byte slice");
            }
            this.data = bytes;
            this.reader = null;
            this.target = null;
            this.start = 0;
            this.length = length;
            this.base = -offset;
            this.limit = length;
        }

        private Window(Reader reader, long start, int length, byte[] buffer) {
            this.reader = reader;
            this.start = start;
            this.length = length;
            data = buffer;
            target = ByteBuffer.wrap(data);
        }

        int unsignedByte(int pos) throws IOException {
            return data[index(pos, 1)] & 255;
        }

        int unsignedShort(int pos) throws IOException {
            int i = index(pos, 2);
            return (data[i] & 255) << 8 | (data[i + 1] & 255);
        }

        int word(int pos) throws IOException {
            return CodecPlatform.word(data, index(pos, Integer.BYTES));
        }

        long longWord(int pos) throws IOException {
            return CodecPlatform.longWord(data, index(pos, Long.BYTES));
        }

        private int index(int pos, int count) throws IOException {
            if (pos < 0 || pos < base || pos > limit - count) {
                refill(pos, count);
            }
            return pos - base;
        }

        private void refill(int pos, int count) throws IOException {
            if (pos < 0 || pos > length - count || reader == null) {
                throw new EOFException("Read outside CRX byte slice");
            }
            int available = Math.min(data.length, length - pos);
            reader.readFully(start + pos, target.clear().limit(available));
            base = pos;
            limit = pos + available;
        }
    }
}
