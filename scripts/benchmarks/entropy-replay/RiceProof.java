package com.photographer.focusstack.cr3.raw.codec;

/** Exhaust the ordinary CRX Rice words and check the position of the next bit. */
final class RiceProof {
    public static void main(String[] args) throws Exception {
        byte[] buffer = new byte[Long.BYTES];
        long count = 0;
        for (int k = 0; k <= 15; k++) {
            for (int q = 0; q <= 40; q++) {
                int width = q + 1 + k;
                for (int r = 0; r < (1 << k); r++) {
                    int next = (q + r) & 1;
                    long word = (long) ((1 << k) + r) << (64 - width);
                    word |= (long) next << (63 - width);
                    for (int i = 0; i < buffer.length; i++) {
                        buffer[i] = (byte) (word >>> (56 - i * 8));
                    }
                    var reader = new BitReader(buffer);
                    int value = reader.readRice(k, 41, 21);
                    if (value != ((q << k) | r) || reader.readBit() != next) {
                        throw new AssertionError("q=" + q + ", k=" + k + ", r=" + r);
                    }
                    count++;
                }
            }
        }
        System.out.println(count + " ordinary words and successor bits verified");
    }
}
