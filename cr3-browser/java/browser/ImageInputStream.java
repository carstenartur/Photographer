package browser;

import java.io.EOFException;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import org.teavm.jso.JSBody;
import org.teavm.jso.typedarrays.Int8Array;

/** Seekable JS buffer. Only copy the ranges currently required by the codec. */
public final class ImageInputStream {
    private final Int8Array source;
    private final ArrayDeque<Integer> marks = new ArrayDeque<>();
    private final int length;
    private int pos;
    private ByteOrder order = ByteOrder.BIG_ENDIAN;

    public ImageInputStream(Int8Array bytes) {
        source = bytes;
        length = bytes.getLength();
    }

    public long length() { return length; }
    public long getStreamPosition() { return pos; }
    public void mark() { marks.push(pos); }
    public void reset() { pos = marks.pop(); }
    public void seek(long offset) throws EOFException {
        if (offset < 0 || offset > length) throw new EOFException();
        pos = (int) offset;
    }
    public void skipBytes(int count) throws EOFException { seek((long) pos + count); }
    public ByteOrder getByteOrder() { return order; }
    public void setByteOrder(ByteOrder value) { order = value; }
    public int read() { return pos < length ? source.get(pos++) & 255 : -1; }
    public byte readByte() throws EOFException {
        if (pos == length) throw new EOFException();
        return source.get(pos++);
    }
    public int readUnsignedByte() throws EOFException { return readByte() & 255; }
    public short readShort() throws EOFException {
        int a = readUnsignedByte(), b = readUnsignedByte();
        return (short) (order == ByteOrder.BIG_ENDIAN ? a << 8 | b : b << 8 | a);
    }
    public int readUnsignedShort() throws EOFException { return readShort() & 65535; }
    public int readInt() throws EOFException {
        int a = readUnsignedShort(), b = readUnsignedShort();
        return order == ByteOrder.BIG_ENDIAN ? a << 16 | b : b << 16 | a;
    }
    public long readUnsignedInt() throws EOFException { return readInt() & 0xffffffffL; }
    public long readLong() throws EOFException {
        long a = readUnsignedInt(), b = readUnsignedInt();
        return order == ByteOrder.BIG_ENDIAN ? a << 32 | b : b << 32 | a;
    }
    @JSBody(params = {"src", "start", "end"}, script = "return src.subarray(start, end);")
    static native Int8Array slice(Int8Array src, int start, int end);

    public void readFully(byte[] data) throws EOFException { readFully(data, 0, data.length); }
    public void readFully(byte[] data, int offset, int count) throws EOFException {
        if (count < 0 || count > length - pos) throw new EOFException();
        System.arraycopy(slice(source, pos, pos + count).copyToJavaArray(), 0, data, offset, count);
        pos += count;
    }
    public void readFully(short[] data, int offset, int count) throws EOFException {
        for (int i = 0; i < count; i++) data[offset + i] = readShort();
    }
}
