package com.photographer.focusstack.cr3.raw.codec;

import java.io.IOException;

/**
 * Bitwise reader for binary data streams.
 *
 * <p>Reads individual bits and variable-length codes from a bounded byte window.
 * Used by {@link RiceGolombDecoder} and {@link CrxLosslessRawDecoder} to
 * parse the entropy-coded CRX bitstream.</p>
 *
 * <p>Bits are read MSB-first (big-endian bit order) within each byte.</p>
 */
public final class BitReader {
    static final int POSITIVE_RUN = -1;

    private final CrxTrackInput.Window data;
    private int nextByte;
    // Unread bits are left-aligned, with the next bit at the sign bit.
    private long buffer;
    private int available;

    /**
     * Creates a new BitReader over the given data.
     *
     * @param data the byte array to read from
     */
    public BitReader(byte[] data) {
        this(data, 0, data.length);
    }

    /**
     * Creates a new BitReader over a slice of the given data.
     *
     * <p>Reads from {@code data[offset]} to {@code data[offset + length - 1]}
     * without copying the underlying array.</p>
     *
     * @param data   the byte array to read from
     * @param offset start offset within the array
     * @param length number of bytes to read
     */
    public BitReader(byte[] data, int offset, int length) {
        this(new CrxTrackInput.Window(data, offset, length));
    }

    BitReader(CrxTrackInput.Window data) {
        this.data = data;
    }

    /**
     * Reads a single bit.
     *
     * @return 0 or 1
     * @throws IOException if end of data is reached
     */
    public int readBit() throws IOException {
        if (available == 0) {
            refill();
        }
        int bit = (int) (buffer >>> 63);
        consume(1);
        return bit;
    }

    /**
     * Reads the specified number of bits as an unsigned integer.
     *
     * @param count number of bits to read (0-32)
     * @return the unsigned value
     * @throws IOException if end of data is reached
     */
    public int readBits(int count) throws IOException {
        if (count < 0 || count > 32) {
            throw new IllegalArgumentException("Invalid bit count: " + count);
        }
        if (count == 0) {
            return 0;
        }
        while (available < count) {
            refill();
        }
        int value = (int) (buffer >>> (64 - count));
        consume(count);
        return value;
    }

    /**
     * Reads a unary code (count of 0-bits before the first 1-bit).
     *
     * @return the unary value
     * @throws IOException if end of data is reached
     */
    public int readUnary() throws IOException {
        return readUnary(Integer.MAX_VALUE);
    }

    /** A native Rice symbol has a bounded unary prefix, including the escape code. */
    int readUnary(int maximum) throws IOException {
        int count = 0;
        while (true) {
            if (available == 0) {
                refill();
            }
            int zeros = Math.min(Long.numberOfLeadingZeros(buffer), available);
            if (zeros > maximum - count) {
                throw new IOException("Unsupported CRX Rice quotient");
            }
            count += zeros;
            if (zeros < available) {
                consume(zeros + 1);
                return count;
            }
            consume(zeros);
        }
    }

    /** Reads a native Rice symbol in one reservoir shift when the entire code is buffered. */
    int readRice(int k, int escapeQuotient, int literalBits) throws IOException {
        if (available < 32 && data.length - nextByte >= Long.BYTES) {
            refill();
        }
        int quotient = Long.numberOfLeadingZeros(buffer);
        int width = quotient + 1 + k;
        if (quotient < escapeQuotient && width <= available) {
            int remainder = (int) (buffer >>> (64 - width)) & ((1 << k) - 1);
            consume(width);
            return (quotient << k) | remainder;
        }
        quotient = readUnary(escapeQuotient);
        return quotient == escapeQuotient ? readBits(literalBits) : (quotient << k) | readBits(k);
    }

    /** Returns a packed detail symbol or {@link #POSITIVE_RUN} if the optional run flag is set. */
    int readDetailRice(int k, boolean runFlag) throws IOException {
        long word = buffer;
        if (runFlag && word < 0) {
            buffer = word << 1;
            available--;
            return POSITIVE_RUN;
        }
        // A zero run flag extends the leading-zero count by one.
        int leading = Long.numberOfLeadingZeros(word);
        int quotient = leading - (runFlag ? 1 : 0);
        int width = leading + 1 + k;
        if (quotient < CrxEntropyState.ESCAPE_QUOTIENT && width <= available) {
            // The extracted bits contain the unary terminator as well as the remainder.
            int value = ((quotient - 1) << k) + (int) (word >>> (Long.SIZE - width));
            buffer = word << width;
            available -= width;
            return CrxEntropyState.packDetailCode(k, value, quotient);
        }
        return readDetailRiceSequentially(k, runFlag);
    }

    private int readDetailRiceSequentially(int k, boolean runFlag) throws IOException {
        if (runFlag && readBit() == 1) {
            return POSITIVE_RUN;
        }
        int quotient = readUnary(CrxEntropyState.ESCAPE_QUOTIENT);
        int value = quotient == CrxEntropyState.ESCAPE_QUOTIENT
                ? readBits(CrxEntropyState.LITERAL_BITS) : (quotient << k) | readBits(k);
        // An escape changes the coded quotient, but adaptation still depends on the literal value.
        return CrxEntropyState.packDetailCode(k, value, value >>> k);
    }

    // A prediction or detail row borrows the left-aligned word until a run, a refill or the end of the row.
    long bufferedWord() {
        return buffer;
    }

    int bufferedCount() {
        return available;
    }

    void commitBufferedWord(int remaining) {
        assert remaining >= 0 && remaining <= available;
        consume(available - remaining);
    }

    boolean refillDetailWord() throws IOException {
        if (available < Integer.SIZE && data.length - nextByte >= Long.BYTES) {
            refill();
            return true;
        }
        return false;
    }

    private void consume(int bits) {
        // A Java long shift by 64 uses a shift distance of zero.
        buffer = bits == Long.SIZE ? 0 : buffer << bits;
        available -= bits;
    }

    private void refill() throws IOException {
        int remaining = data.length - nextByte;
        if (remaining >= Long.BYTES) {
            // Only append whole bytes so nextByte still points to an unread byte.
            int bytes = (Long.SIZE - available) / Byte.SIZE;
            int filled = available + bytes * Byte.SIZE;
            long word = data.longWord(nextByte) >>> available;
            buffer |= word & (-1L << (Long.SIZE - filled));
            nextByte += bytes;
            available = filled;
        } else if (remaining >= Integer.BYTES) {
            long word = Integer.toUnsignedLong(data.word(nextByte));
            buffer |= word << (32 - available);
            nextByte += Integer.BYTES;
            available += Integer.SIZE;
        } else if (nextByte < data.length) {
            buffer |= ((long) data.unsignedByte(nextByte++)) << (56 - available);
            available += Byte.SIZE;
        } else {
            // Match sequential reads: a truncated multi-bit value consumes the slice through EOF.
            consume(available);
            throw new IOException("BitReader: end of data at byte " + length());
        }
    }

    /** Returns the number of complete bytes consumed relative to the start offset. */
    public int bytePosition() { return nextByte - Math.ceilDiv(available, 8); }

    /** Includes a partially consumed final byte, excluding prefetched bytes. */
    int consumedBytes() { return nextByte - available / 8; }

    /** Returns the total number of bytes in this reader's slice. */
    public int length() { return data.length; }

    /** Returns whether there is more data to read. */
    public boolean hasMore() { return available > 0 || nextByte < data.length; }
}
