package browser;

/** Allocation-free reads for the entropy stream after CrxTrackInput has checked the range. */
public final class BigEndian {
    private BigEndian() {}

    public static int word(byte[] data, int i) {
        return (data[i] << 24) | ((data[i + 1] & 255) << 16)
                | ((data[i + 2] & 255) << 8) | (data[i + 3] & 255);
    }

    public static long longWord(byte[] data, int i) {
        return ((long) word(data, i) << 32) | (word(data, i + 4) & 0xffffffffL);
    }
}
