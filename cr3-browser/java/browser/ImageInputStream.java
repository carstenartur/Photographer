package browser;

import java.io.EOFException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;

/** Seekable in-memory input for the BMFF parser. */
public final class ImageInputStream {
    private final ByteBuffer buffer;
    private final ArrayDeque<Integer> marks = new ArrayDeque<>();

    public ImageInputStream(byte[] bytes) { buffer = ByteBuffer.wrap(bytes); }
    public long length() { return buffer.limit(); }
    public long getStreamPosition() { return buffer.position(); }
    public void mark() { marks.push(buffer.position()); }
    public void reset() { buffer.position(marks.pop()); }
    public void seek(long offset) throws EOFException {
        if (offset < 0 || offset > length()) throw new EOFException();
        buffer.position((int) offset);
    }
    public void skipBytes(int count) throws EOFException { seek(getStreamPosition() + count); }
    public ByteOrder getByteOrder() { return buffer.order(); }
    public void setByteOrder(ByteOrder order) { buffer.order(order); }
    public int read() { return buffer.hasRemaining() ? buffer.get() & 255 : -1; }
    public byte readByte() throws EOFException { require(1); return buffer.get(); }
    public int readUnsignedByte() throws EOFException { return readByte() & 255; }
    public short readShort() throws EOFException { require(2); return buffer.getShort(); }
    public int readUnsignedShort() throws EOFException { return readShort() & 65535; }
    public int readInt() throws EOFException { require(4); return buffer.getInt(); }
    public long readUnsignedInt() throws EOFException { return readInt() & 0xffffffffL; }
    public long readLong() throws EOFException { require(8); return buffer.getLong(); }
    public void readFully(byte[] data) throws EOFException { readFully(data, 0, data.length); }
    public void readFully(byte[] data, int offset, int count) throws EOFException {
        require(count);
        buffer.get(data, offset, count);
    }
    public void readFully(short[] data, int offset, int count) throws EOFException {
        for (int i = 0; i < count; i++) data[offset + i] = readShort();
    }
    private void require(int count) throws EOFException {
        if (buffer.remaining() < count) throw new EOFException();
    }
}
