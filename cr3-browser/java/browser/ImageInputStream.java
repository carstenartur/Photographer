package browser;

import java.io.EOFException;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import org.teavm.jso.JSBody;
import org.teavm.jso.JSFunctor;
import org.teavm.jso.JSObject;
import org.teavm.jso.typedarrays.Int8Array;

/** Seekable JS buffer. Only copy the ranges currently required by the codec. */
public final class ImageInputStream {
    @JSFunctor
    public interface RangeReader extends JSObject {
        Int8Array read(int start, int end);
    }

    private final RangeReader reader;
    private Int8Array page;
    private int base;

    public ImageInputStream(int length, RangeReader reader) {
        this.length = length;
        this.reader = reader;
    }

    private byte next() {
        if (page == null || pos < base || pos - base >= page.getLength()) {
            base = pos;
            page = reader.read(base, Math.min(length, base + 4096));
        }
        return page.get(pos++ - base);
    }
    private final ArrayDeque<Integer> marks = new ArrayDeque<>();
    private final int length;
    private int pos;
    private ByteOrder order = ByteOrder.BIG_ENDIAN;

    public ImageInputStream(Int8Array bytes) {
        page = bytes;
        reader = (start, end) -> slice(bytes, start, end);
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
    public int read() { return pos < length ? next() & 255 : -1; }
    public byte readByte() throws EOFException {
        if (pos == length) throw new EOFException();
        return next();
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
        System.arraycopy(reader.read(pos, pos + count).copyToJavaArray(), 0, data, offset, count);
        pos += count;
    }
    public void readFully(short[] data, int offset, int count) throws EOFException {
        for (int i = 0; i < count; i++) data[offset + i] = readShort();
    }
}
